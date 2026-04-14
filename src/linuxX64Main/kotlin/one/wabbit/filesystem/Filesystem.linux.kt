@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.linux_clone.kotlin_filesystem_linux_ficlone
import one.wabbit.filesystem.linux_fastcopy.kotlin_filesystem_linux_copy_file_range
import one.wabbit.filesystem.linux_fastcopy.kotlin_filesystem_linux_sendfile
import one.wabbit.filesystem.linux_timestamps.kotlin_filesystem_linux_utimensat_set
import one.wabbit.filesystem.move_noreplace.kotlin_filesystem_linux_move_noreplace
import one.wabbit.filesystem.move_noreplace.kotlin_filesystem_linux_move_noreplace_at
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_at_empty_path
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_at_fdcwd
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_at_symlink_follow
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.get
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.io.files.Path
import kotlin.random.Random
import kotlin.time.Instant
import one.wabbit.filesystem.statx.kotlin_filesystem_statx_btime
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_futimens_set
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_linkat
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_o_tmpfile
import platform.posix.EACCES
import platform.posix.EEXIST
import platform.posix.EISDIR
import platform.posix.EINVAL
import platform.posix.ELOOP
import platform.posix.ENOENT
import platform.posix.ENOTSUP
import platform.posix.ENOTTY
import platform.posix.ENOSYS
import platform.posix.EOPNOTSUPP
import platform.posix.EPERM
import platform.posix.EXDEV
import platform.posix.O_APPEND
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_DIRECTORY
import platform.posix.O_EXCL
import platform.posix.O_NOFOLLOW
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.close as posixClose
import platform.posix.errno
import platform.posix.fdatasync
import platform.posix.fstat
import platform.posix.open as posixOpen
import platform.posix.posix_fallocate
import platform.posix.syscall
import platform.posix.stat as PosixStat

private const val SYS_FALLOCATE_LINUX_X64: Long = 285L
private const val SYS_GETRANDOM_LINUX_X64: Long = 318L
private const val SYS_OPENAT2_LINUX_X64: Long = 437L
private const val FALLOC_FL_KEEP_SIZE: Int = 0x01
private const val FALLOC_FL_PUNCH_HOLE: Int = 0x02
private const val LINUX_TEMP_TOKEN_BYTE_COUNT: Int = 16
private const val LINUX_TMPFILE_LINK_ATTEMPTS: Int = 128
private const val LINUX_FAST_COPY_CHUNK_SIZE: Long = 1L shl 30
private const val RESOLVE_NO_SYMLINKS_LINUX: ULong = 0x04u
private const val RESOLVE_BENEATH_LINUX: ULong = 0x08u
private const val RESOLVE_IN_ROOT_LINUX: ULong = 0x10u

internal actual val POSIX_SEEK_DATA_WHENCE: Int = 3

internal actual val POSIX_SEEK_HOLE_WHENCE: Int = 4

internal actual object PlatformFilesystem {
    actual fun capabilities(): FilesystemCapabilities = LINUX_FILESYSTEM_CAPABILITIES

    actual fun metadataPreservationCapabilities(): MetadataPreservationCapabilities =
        LINUX_METADATA_PRESERVATION_CAPABILITIES

    private val delegate =
        PosixFilesystemDelegate(
            capabilities = LINUX_FILESYSTEM_CAPABILITIES,
            dataSync = ::linuxDataSync,
            fullSync = ::linuxFullSync,
            metadataFromStat = ::linuxMetadata,
            setTimestampsImpl = ::linuxSetTimestamps,
            copyTimestamps = ::linuxCopyTimestamps,
            copyTimestampsToHandle = ::linuxCopyTimestampsToHandle,
            moveNoReplace = ::linuxMoveNoReplace,
            moveNoReplaceRelative = ::linuxMoveNoReplaceRelative,
            preallocate = ::linuxPreallocate,
            punchHole = ::linuxPunchHole,
        )

    actual fun open(path: Path, options: OpenOptions): FileHandle = delegate.open(path, options)

    actual fun openRejectingSymlinksInPathOrNull(
        path: Path,
        options: OpenOptions,
    ): FileHandle? {
        val creationMode =
            if (options.create || options.createNew) {
                posixFileCreationMode(path, options.creationAttributes, "open")
            } else {
                0
            }
        val fd =
            linuxOpenAt2(
                path = path,
                flags = linuxOpenFlags(options),
                mode = creationMode,
                operation = "open",
            ) ?: return null
        return try {
            if (openedPosixType(path, fd) == EntryType.DIRECTORY) {
                throw FilesystemException(
                    "Path is a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.IS_DIRECTORY,
                    operation = "open",
                )
            }
            PosixFileHandle(path, fd, ::linuxDataSync, ::linuxFullSync, ::linuxPreallocate, ::linuxPunchHole)
        } catch (t: Throwable) {
            posixClose(fd)
            throw t
        }
    }

    actual fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle = delegate.openDirectory(path, followSymlinks)

    actual fun openDirectoryRejectingSymlinksInPathOrNull(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle? {
        val flags = O_RDONLY or O_DIRECTORY or (if (!followSymlinks) O_NOFOLLOW else 0) or O_CLOEXEC
        val fd = linuxOpenAt2(path, flags, mode = 0, operation = "open-directory")
            ?: return null
        return try {
            if (openedPosixType(path, fd) != EntryType.DIRECTORY) {
                throw FilesystemException(
                    "Path is not a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.NOT_DIRECTORY,
                    operation = "open-directory",
                )
            }
            PosixDirectoryHandle(
                path = path,
                fd = fd,
                metadataFromStat = ::linuxMetadata,
                dataSync = ::linuxDataSync,
                fullSync = ::linuxFullSync,
                moveNoReplaceRelative = ::linuxMoveNoReplaceRelative,
                preallocate = ::linuxPreallocate,
                punchHole = ::linuxPunchHole,
            )
        } catch (t: Throwable) {
            posixClose(fd)
            throw t
        }
    }

    actual fun createAtomicReplaceTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): AtomicReplaceTempFile =
        linuxCreateAtomicReplaceTempFileOrNull(directory, prefix, suffix, creationAttributes)
            ?: delegate.createAtomicReplaceTempFile(directory, prefix, suffix, creationAttributes)

    actual fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle = delegate.openAtomicAppend(path, create, followSymlinks, creationAttributes)

    actual fun openAtomicAppendRejectingSymlinksInPathOrNull(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle? {
        val creationMode =
            if (create) {
                posixFileCreationMode(path, creationAttributes, "open-atomic-append")
            } else {
                0
            }
        val flags =
            O_WRONLY or
                O_APPEND or
                O_CLOEXEC or
                (if (create) O_CREAT else 0) or
                (if (!followSymlinks) O_NOFOLLOW else 0)
        val fd = linuxOpenAt2(path, flags, creationMode, "open-atomic-append")
            ?: return null
        return try {
            if (openedPosixType(path, fd) == EntryType.DIRECTORY) {
                throw FilesystemException(
                    "Path is a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.IS_DIRECTORY,
                    operation = "open-atomic-append",
                )
            }
            PosixAtomicAppendingFileHandle(path, fd, ::linuxDataSync, ::linuxFullSync)
        } catch (t: Throwable) {
            posixClose(fd)
            throw t
        }
    }

    actual fun tempDirectory(): Path = delegate.tempDirectory()

    actual fun stat(path: Path, followSymlinks: Boolean): FileMetadata = delegate.stat(path, followSymlinks)

    actual fun sameFile(first: Path, second: Path, followSymlinks: Boolean): Boolean =
        delegate.sameFile(first, second, followSymlinks)

    actual fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        followSymlinks: Boolean,
    ) {
        delegate.setTimestamps(path, update, followSymlinks)
    }

    actual fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        followSymlinks: Boolean,
    ) {
        delegate.setPosixPermissions(path, permissions, followSymlinks)
    }

    actual fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        followSymlinks: Boolean,
    ) {
        delegate.setDosAttributes(path, attributes, followSymlinks)
    }

    actual fun setOwner(
        path: Path,
        owner: FileOwner,
        followSymlinks: Boolean,
    ) {
        delegate.setOwner(path, owner, followSymlinks)
    }

    actual fun setGroup(
        path: Path,
        group: FileGroup,
        followSymlinks: Boolean,
    ) {
        delegate.setGroup(path, group, followSymlinks)
    }

    actual fun readAcl(
        path: Path,
        followSymlinks: Boolean,
    ): FileAcl =
        throw FilesystemException(
            "ACL queries are not yet supported on this Linux backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "get-acl",
        )

    actual fun setAcl(
        path: Path,
        acl: FileAcl,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "ACL updates are not yet supported on this Linux backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-acl",
        )
    }

    actual fun listExtendedAttributes(
        path: Path,
        followSymlinks: Boolean,
    ): List<ExtendedAttributeName> =
        throw FilesystemException(
            "Extended attributes are not yet supported on this Linux backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "list-extended-attributes",
        )

    actual fun readExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        followSymlinks: Boolean,
    ): ByteArray? =
        throw FilesystemException(
            "Extended attributes are not yet supported on this Linux backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "read-extended-attribute",
        )

    actual fun writeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        value: ByteArray,
        mode: ExtendedAttributeWriteMode,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "Extended attributes are not yet supported on this Linux backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-extended-attribute",
        )
    }

    actual fun removeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        ignoreMissing: Boolean,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "Extended attributes are not yet supported on this Linux backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "remove-extended-attribute",
        )
    }

    actual fun readWindowsSecurityDescriptor(
        path: Path,
        followSymlinks: Boolean,
    ): WindowsSecurityDescriptor =
        throw FilesystemException(
            "Windows security descriptors are not supported on this Linux backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "read-windows-security-descriptor",
        )

    actual fun setWindowsSecurityDescriptor(
        path: Path,
        descriptor: WindowsSecurityDescriptor,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "Windows security descriptors are not supported on this Linux backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-windows-security-descriptor",
        )
    }

    actual fun setPosixFileFlags(
        path: Path,
        flags: PosixFileFlags,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "POSIX file flags are not supported on this Linux backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-posix-file-flags",
        )
    }

    actual fun createDirectory(
        path: Path,
        creationAttributes: CreationAttributes,
    ) {
        delegate.createDirectory(path, creationAttributes)
    }

    actual fun listEach(
        path: Path,
        emit: (Path) -> Unit,
    ) {
        delegate.listEach(path, emit)
    }

    actual fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path = delegate.createTempFile(directory, prefix, suffix, creationAttributes)

    actual fun createTempDirectory(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path = delegate.createTempDirectory(directory, prefix, suffix, creationAttributes)

    actual fun createSymbolicLink(link: Path, target: Path, targetIsDirectory: Boolean?) {
        delegate.createSymbolicLink(link, target, targetIsDirectory)
    }

    actual fun readLinkInfo(path: Path): LinkInfo = delegate.readLinkInfo(path)

    actual fun readLink(path: Path): Path = delegate.readLink(path)

    actual fun createHardLink(link: Path, existing: Path) {
        delegate.createHardLink(link, existing)
    }

    actual fun createLinkFromInfo(
        link: Path,
        info: LinkInfo,
    ) {
        delegate.createLinkFromInfo(link, info)
    }

    actual fun copyFileMetadata(
        source: Path,
        target: Path,
        followSourceSymlinks: Boolean,
        followTargetSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile =
        delegate.copyFileMetadata(
            source,
            target,
            followSourceSymlinks,
            followTargetSymlinks,
            sourceMetadataSnapshot,
            preservation,
        )

    actual fun copyFileMetadataToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle?,
        target: Path,
        targetHandle: WritableFileHandle,
        followSourceSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile? =
        delegate.copyFileMetadataToOpenHandle(
            source,
            sourceHandle,
            target,
            targetHandle,
            followSourceSymlinks,
            sourceMetadataSnapshot,
            preservation,
        )

    actual fun cloneFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): Boolean = linuxCloneFileToOpenHandle(source, sourceHandle, target, targetHandle)

    actual fun fastCopyFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): CopyResult? = linuxFastCopyFileToOpenHandle(source, sourceHandle, target, targetHandle)

    actual fun sparseCopyFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
        bufferSize: Int,
    ): CopyResult? = posixSparseCopyFileToOpenHandle(source, sourceHandle, target, targetHandle, bufferSize)

    actual fun move(source: Path, target: Path, replaceExisting: Boolean, atomic: Boolean) {
        delegate.move(source, target, replaceExisting, atomic)
    }

    actual fun syncDirectory(path: Path) {
        delegate.syncDirectory(path)
    }

    actual fun deleteLeaf(path: Path, ignoreMissing: Boolean) {
        delegate.deleteLeaf(path, ignoreMissing)
    }

    internal fun openPosixRawDirectory(
        path: PosixRawPath,
        followSymlinks: Boolean,
    ): PosixRawDirectoryHandle = delegate.openRawDirectory(path, followSymlinks)

    internal fun openPosixRaw(
        path: PosixRawPath,
        options: OpenOptions,
    ): PosixRawFileHandle = delegate.openRaw(path, options)

    internal fun statPosixRaw(
        path: PosixRawPath,
        followSymlinks: Boolean,
    ): PosixRawFileMetadata = delegate.statRaw(path, followSymlinks)

    internal fun readPosixRawLink(path: PosixRawPath): PosixRawPath = delegate.readRawLink(path)
}

internal actual fun platformOpenPosixRawDirectory(
    path: PosixRawPath,
    followSymlinks: Boolean,
): PosixRawDirectoryHandle = PlatformFilesystem.openPosixRawDirectory(path, followSymlinks)

internal actual fun posixImportedDataSync(path: Path, fd: Int) {
    linuxDataSync(path, fd)
}

internal actual fun posixImportedFullSync(path: Path, fd: Int) {
    linuxFullSync(path, fd)
}

internal actual fun posixImportedPreallocate(
    path: Path,
    fd: Int,
    size: Long,
): PreallocationResult = linuxPreallocate(path, fd, size)

internal actual fun posixImportedPunchHole(
    path: Path,
    fd: Int,
    offset: Long,
    length: Long,
): HolePunchResult = linuxPunchHole(path, fd, offset, length)

internal actual fun platformOpenPosixRaw(
    path: PosixRawPath,
    options: OpenOptions,
): PosixRawFileHandle = PlatformFilesystem.openPosixRaw(path, options)

internal actual fun platformStatPosixRaw(
    path: PosixRawPath,
    followSymlinks: Boolean,
): PosixRawFileMetadata = PlatformFilesystem.statPosixRaw(path, followSymlinks)

internal actual fun platformReadPosixRawLink(path: PosixRawPath): PosixRawPath =
    PlatformFilesystem.readPosixRawLink(path)

private fun linuxOpenFlags(options: OpenOptions): Int =
    (when {
        options.read && options.write -> O_RDWR
        options.write -> O_WRONLY
        else -> O_RDONLY
    }) or
        O_CLOEXEC or
        (if (options.create) O_CREAT else 0) or
        (if (options.createNew) (O_CREAT or O_EXCL) else 0) or
        (if (options.truncateExisting) O_TRUNC else 0) or
        (if (!options.followSymlinks) O_NOFOLLOW else 0)

private fun linuxOpenAt2(
    path: Path,
    flags: Int,
    mode: Int,
    operation: String,
): Int? {
    val plan = rootOpenPlan(path)
    val baseFd =
        openPosixDescriptorWithCloseOnExec(
            path = plan.basePath,
            flags = O_RDONLY or O_DIRECTORY,
            operation = "open-directory",
        ) { openFlags ->
            posixOpen(plan.basePath.toString(), openFlags, 0)
        }
    if (baseFd < 0) {
        throw errnoException("open-directory", plan.basePath)
    }
    try {
        val relativePath = if (plan.relativePath.isEmpty) "." else plan.relativePath.toString()
        val resolveFlags =
            RESOLVE_NO_SYMLINKS_LINUX or
                if (plan.basePath.toString() == ".") {
                    RESOLVE_BENEATH_LINUX
                } else {
                    RESOLVE_IN_ROOT_LINUX
                }

        val result =
            memScoped {
                val how = allocArray<ULongVar>(3)
                how[0] = flags.toULong()
                how[1] = if (flags and O_CREAT != 0) mode.toULong() else 0u
                how[2] = resolveFlags
                val relativeBytes = relativePath.encodeToByteArray() + byteArrayOf(0)
                relativeBytes.usePinned { pinned ->
                    retryPosixSsizeCall {
                        syscall(
                            SYS_OPENAT2_LINUX_X64,
                            baseFd,
                            pinned.addressOf(0),
                            how,
                            sizeOf<ULongVar>().toLong() * 3L,
                        )
                    }
                }
            }
        if (result >= 0L) {
            return result.toInt()
        }

        val err = errno
        if (err == ENOSYS) {
            return null
        }
        if (err == ELOOP) {
            throw FilesystemException(
                "Path contains a symbolic link and rejectSymlinksInPath=true: $path",
                path = path,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = operation,
                platformError =
                    FilesystemPlatformError.PosixErrno(err),
            )
        }
        throw errnoException(operation, path, err)
    } finally {
        posixClose(baseFd)
    }
}

private fun linuxCreateAtomicReplaceTempFileOrNull(
    directory: Path,
    prefix: String,
    suffix: String,
    creationAttributes: CreationAttributes,
): AtomicReplaceTempFile? {
    val tmpfileFlag = kotlin_filesystem_posix_o_tmpfile()
    if (tmpfileFlag == 0) {
        return null
    }

    val advisoryPath = linuxTempCandidatePath(directory, prefix, suffix)
    val creationMode = posixFileCreationMode(advisoryPath, creationAttributes, "create-temp")
    val fd =
        openPosixDescriptorWithCloseOnExec(
            path = directory,
            flags = O_RDWR or tmpfileFlag,
            operation = "create-temp",
        ) { openFlags ->
            posixOpen(directory.toString(), openFlags, creationMode)
        }
    if (fd < 0) {
        val error = errno
        if (linuxTmpfileFallbackError(error)) {
            return null
        }
        throw errnoException("create-temp", advisoryPath, error)
    }

    try {
        return LinuxUnnamedAtomicReplaceTempFile(
            delegate = PosixFileHandle(advisoryPath, fd, ::linuxDataSync, ::linuxFullSync, ::linuxPreallocate, ::linuxPunchHole),
            initialIdentity = linuxHandleIdentity(advisoryPath, fd),
            directory = directory,
            prefix = prefix,
            suffix = suffix,
        )
    } catch (t: Throwable) {
        posixClose(fd)
        throw t
    }
}

private fun linuxCloneFileToOpenHandle(
    source: Path,
    sourceHandle: ReadableFileHandle,
    target: Path,
    targetHandle: WritableFileHandle,
): Boolean {
    val sourceFd = (sourceHandle as? PosixDescriptorHandle)?.fd ?: return false
    val targetFd = (targetHandle as? PosixDescriptorHandle)?.fd ?: return false
    if (kotlin_filesystem_linux_ficlone(targetFd, sourceFd) == 0) {
        return true
    }

    return when (val error = errno) {
        EINVAL,
        ENOTSUP,
        ENOTTY,
        ENOSYS,
        EOPNOTSUPP,
        EXDEV,
        -> false
        else -> throw errnoException("clone", source, error, targetPath = target)
    }
}

private fun linuxFastCopyFileToOpenHandle(
    source: Path,
    sourceHandle: ReadableFileHandle,
    target: Path,
    targetHandle: WritableFileHandle,
): CopyResult? {
    val sourceFd = (sourceHandle as? PosixDescriptorHandle)?.fd ?: return null
    val targetFd = (targetHandle as? PosixDescriptorHandle)?.fd ?: return null
    return linuxCopyWithCopyFileRange(source, target, sourceFd, targetFd, targetHandle)
        ?: linuxCopyWithSendfile(source, target, sourceFd, targetFd, targetHandle)
}

private fun linuxCopyWithCopyFileRange(
    source: Path,
    target: Path,
    sourceFd: Int,
    targetFd: Int,
    targetHandle: WritableFileHandle,
): CopyResult? {
    var sourceOffset = 0L
    var targetOffset = 0L
    while (true) {
        val copied =
            memScoped {
                val sourceOffsetVar = alloc<LongVar>()
                val targetOffsetVar = alloc<LongVar>()
                sourceOffsetVar.value = sourceOffset
                targetOffsetVar.value = targetOffset
                val result =
                    kotlin_filesystem_linux_copy_file_range(
                        sourceFd,
                        sourceOffsetVar.ptr,
                        targetFd,
                        targetOffsetVar.ptr,
                        LINUX_FAST_COPY_CHUNK_SIZE.toULong(),
                    )
                sourceOffset = sourceOffsetVar.value
                targetOffset = targetOffsetVar.value
                result
            }
        when {
            copied > 0L -> continue
            copied == 0L -> {
                targetHandle.truncate(targetOffset)
                return CopyResult(bytesCopied = targetOffset, method = CopyMethod.FAST_COPY)
            }
            else -> {
                val error = errno
                if (linuxCopyFileRangeFallbackError(error)) {
                    targetHandle.truncate(0L)
                    return null
                }
                throw errnoException("copy-fast", source, error, targetPath = target)
            }
        }
    }
}

private fun linuxCopyWithSendfile(
    source: Path,
    target: Path,
    sourceFd: Int,
    targetFd: Int,
    targetHandle: WritableFileHandle,
): CopyResult? {
    var sourceOffset = 0L
    while (true) {
        val copied =
            memScoped {
                val sourceOffsetVar = alloc<LongVar>()
                sourceOffsetVar.value = sourceOffset
                val result =
                    kotlin_filesystem_linux_sendfile(
                        targetFd,
                        sourceFd,
                        sourceOffsetVar.ptr,
                        LINUX_FAST_COPY_CHUNK_SIZE.toULong(),
                    )
                sourceOffset = sourceOffsetVar.value
                result
            }
        when {
            copied > 0L -> continue
            copied == 0L -> {
                targetHandle.truncate(sourceOffset)
                return CopyResult(bytesCopied = sourceOffset, method = CopyMethod.FAST_COPY)
            }
            else -> {
                val error = errno
                if (linuxSendfileFallbackError(error)) {
                    targetHandle.truncate(0L)
                    return null
                }
                throw errnoException("copy-fast", source, error, targetPath = target)
            }
        }
    }
}

private fun linuxCopyFileRangeFallbackError(error: Int): Boolean =
    error == EINVAL ||
        error == ENOSYS ||
        error == ENOTSUP ||
        error == EOPNOTSUPP ||
        error == EXDEV ||
        error == EPERM

private fun linuxSendfileFallbackError(error: Int): Boolean =
    error == EINVAL ||
        error == ENOSYS ||
        error == ENOTSUP ||
        error == EOPNOTSUPP ||
        error == EXDEV ||
        error == EPERM

private fun linuxHandleIdentity(
    path: Path,
    fd: Int,
): FileIdentity? =
    memScoped {
        val info = alloc<PosixStat>()
        if (retryPosixIntCall { fstat(fd, info.ptr) } != 0) {
            throw errnoException("fstat", path)
        }
        linuxMetadata(path, info, true).fileIdentity
    }

private class LinuxUnnamedAtomicReplaceTempFile(
    internal val delegate: PosixFileHandle,
    private val initialIdentity: FileIdentity?,
    private val directory: Path,
    private val prefix: String,
    private val suffix: String,
) : AtomicReplaceTempFile, PosixDescriptorHandle, FileHandle by delegate {
    private var materializedPath: Path? = null

    override val fd: Int
        get() = delegate.fd

    override val namespacePathOrNull: Path?
        get() = materializedPath

    override fun verifyPathStillMatches() {
        val currentPath = materializedPath ?: return
        val current =
            try {
                PlatformFilesystem.stat(currentPath, followSymlinks = false)
            } catch (e: FilesystemException) {
                if (e.code == FilesystemErrorCode.NOT_FOUND) {
                    throw FilesystemException(
                        "Atomic replace temp file no longer exists at $currentPath",
                        path = currentPath,
                        code = FilesystemErrorCode.IO,
                        operation = "atomic-replace-temp-verify",
                    )
                }
                throw e
            }
        if (initialIdentity != null && current.fileIdentity != initialIdentity) {
            throw FilesystemException(
                "Atomic replace temp path no longer refers to the opened file: $currentPath",
                path = currentPath,
                code = FilesystemErrorCode.IO,
                operation = "atomic-replace-temp-verify",
            )
        }
    }

    override fun publishToTarget(
        target: Path,
        capability: CapabilityGuarantee,
        fallback: AtomicMoveFallback,
        move: (Path, Path, Boolean, Boolean) -> Unit,
    ): AtomicReplaceResult {
        val source =
            materializedPath ?: linuxMaterializeUnnamedTempFile(delegate.fd, directory, prefix, suffix).also {
                materializedPath = it
            }
        verifyPathStillMatches()
        return performAtomicReplaceMove(
            source = source,
            target = target,
            capability = capability,
            fallback = fallback,
            move = move,
        )
    }
}

private fun linuxMetadata(
    path: Path,
    stat: PosixStat,
    followSymlinks: Boolean,
): FileMetadata {
    val type = entryTypeOf(stat)
    val logicalSize = logicalMetadataSize(type, stat.st_size)
    return FileMetadata(
        path = path,
        type = type,
        size = logicalSize,
        fileIdentity =
            FileIdentity.fromUtf8(
                "linux:${stat.st_dev}:${stat.st_ino}",
                objectId = PosixFileObjectId(deviceId = stat.st_dev.toULong(), inode = stat.st_ino.toULong()),
            ),
        allocation = posixAllocationInfo(stat.st_blocks.toLong(), logicalSize),
        createdAt = linuxCreatedAt(path, followSymlinks),
        modifiedAt = instantOrNull(stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec),
        accessedAt = instantOrNull(stat.st_atim.tv_sec, stat.st_atim.tv_nsec),
        changedAt = instantOrNull(stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec),
        permissions = PosixPermissions(stat.st_mode.toInt() and 0x0FFF),
        owner = FileOwner(id = Uid(stat.st_uid.toULong())),
        group = FileGroup(id = Gid(stat.st_gid.toULong())),
        linkCount = stat.st_nlink.toLong(),
    )
}

private fun linuxCreatedAt(
    path: Path,
    followSymlinks: Boolean,
): Instant? {
    val seconds = LongArray(1)
    val nanos = UIntArray(1)
    val hasBirthTime = IntArray(1)

    val rc =
        seconds.usePinned { secondsPinned ->
            nanos.usePinned { nanosPinned ->
                hasBirthTime.usePinned { hasBirthTimePinned ->
                    kotlin_filesystem_statx_btime(
                        path.toString(),
                        if (followSymlinks) 1 else 0,
                        secondsPinned.addressOf(0),
                        nanosPinned.addressOf(0),
                        hasBirthTimePinned.addressOf(0),
                    )
                }
            }
        }

    if (rc != 0 || hasBirthTime[0] == 0) {
        return null
    }
    return instantOrNull(seconds[0], nanos[0].toLong())
}

private fun instantOrNull(
    seconds: Long,
    nanos: Long,
): Instant? = runCatching { Instant.fromEpochSeconds(seconds, nanos) }.getOrNull()

private fun linuxCopyTimestamps(
    source: Path,
    stat: PosixStat,
    target: Path,
    followTargetSymlinks: Boolean,
    preservation: MetadataPreservationProfile,
): MetadataPreservationProfile {
    if (
        MetadataPreservationAspect.LAST_ACCESSED_TIME !in preservation &&
        MetadataPreservationAspect.LAST_MODIFIED_TIME !in preservation
    ) {
        return MetadataPreservationProfile.NONE
    }
    val targetPath = if (followTargetSymlinks) target else normalizeNofollowPath(target)
    if (
        retryPosixIntCall {
            kotlin_filesystem_linux_utimensat_set(
                targetPath.toString(),
                stat.st_atim.tv_sec,
                stat.st_atim.tv_nsec,
                if (MetadataPreservationAspect.LAST_ACCESSED_TIME in preservation) 0 else 1,
                stat.st_mtim.tv_sec,
                stat.st_mtim.tv_nsec,
                if (MetadataPreservationAspect.LAST_MODIFIED_TIME in preservation) 0 else 1,
                if (followTargetSymlinks) 1 else 0,
            )
        } != 0
    ) {
        throw errnoException("copy-metadata", source, targetPath = target)
    }
    return requestedTimestampPreservation(preservation, includeCreationTime = false)
}

private fun linuxCopyTimestampsToHandle(
    source: Path,
    stat: PosixStat,
    target: Path,
    targetFd: Int,
    preservation: MetadataPreservationProfile,
): MetadataPreservationProfile {
    if (
        MetadataPreservationAspect.LAST_ACCESSED_TIME !in preservation &&
        MetadataPreservationAspect.LAST_MODIFIED_TIME !in preservation
    ) {
        return MetadataPreservationProfile.NONE
    }
    if (
        retryPosixIntCall {
            kotlin_filesystem_posix_futimens_set(
                targetFd,
                stat.st_atim.tv_sec,
                stat.st_atim.tv_nsec,
                if (MetadataPreservationAspect.LAST_ACCESSED_TIME in preservation) 0 else 1,
                stat.st_mtim.tv_sec,
                stat.st_mtim.tv_nsec,
                if (MetadataPreservationAspect.LAST_MODIFIED_TIME in preservation) 0 else 1,
            )
        } != 0
    ) {
        throw errnoException("copy-metadata", source, targetPath = target)
    }
    return requestedTimestampPreservation(preservation, includeCreationTime = false)
}

private fun posixAllocationInfo(
    blockCount: Long?,
    logicalSize: Long?,
): FileAllocationInfo? {
    if (blockCount == null || blockCount < 0L) {
        return null
    }
    val allocatedSize = blockCount * 512L
    return FileAllocationInfo(
        allocatedSize = allocatedSize,
        blockCount = blockCount,
        isSparse = logicalSize?.let { allocatedSize < it },
    )
}

private fun linuxSetTimestamps(
    path: Path,
    update: FileTimestampUpdate,
    followSymlinks: Boolean,
) {
    if (update.createdAt != null) {
        throw FilesystemException(
            "Linux timestamp updates do not support createdAt for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-timestamps",
        )
    }
    val accessed = update.accessedAt?.toUnixTimestamp()
    val modified = update.modifiedAt?.toUnixTimestamp()
    if (
        retryPosixIntCall {
            kotlin_filesystem_linux_utimensat_set(
                path.toString(),
                accessed?.seconds ?: 0L,
                accessed?.nanoseconds ?: 0L,
                if (accessed == null) 1 else 0,
                modified?.seconds ?: 0L,
                modified?.nanoseconds ?: 0L,
                if (modified == null) 1 else 0,
                if (followSymlinks) 1 else 0,
            )
        } != 0
    ) {
        throw errnoException("set-timestamps", path)
    }
}

private val LINUX_FILESYSTEM_CAPABILITIES =
    FilesystemCapabilities(
        dataOnlySync = CapabilityGuarantee.GUARANTEED,
        fullSync = CapabilityGuarantee.GUARANTEED,
        directorySync = CapabilityGuarantee.GUARANTEED,
        atomicReplace = CapabilityGuarantee.GUARANTEED,
        noReplaceMove = CapabilityGuarantee.GUARANTEED,
        atomicAppend = CapabilityGuarantee.GUARANTEED,
        noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
        replaceDurability = ReplaceDurability.FULLY_DURABLE,
        preallocation = CapabilityGuarantee.BEST_EFFORT,
        holePunching = CapabilityGuarantee.BEST_EFFORT,
        rangeLocks = CapabilityGuarantee.GUARANTEED,
        memoryMap = CapabilityGuarantee.GUARANTEED,
        directMappedViews = CapabilityGuarantee.GUARANTEED,
        creationTimestamp = CapabilityGuarantee.BEST_EFFORT,
    )

private val LINUX_METADATA_PRESERVATION_CAPABILITIES =
    metadataPreservationCapabilitiesOf(
        MetadataPreservationAspect.POSIX_MODE to CapabilityGuarantee.GUARANTEED,
        MetadataPreservationAspect.OWNER to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.GROUP to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.LAST_MODIFIED_TIME to CapabilityGuarantee.GUARANTEED,
        MetadataPreservationAspect.LAST_ACCESSED_TIME to CapabilityGuarantee.GUARANTEED,
    )

private fun linuxDataSync(
    path: Path,
    fd: Int,
) {
    if (retryPosixIntCall { fdatasync(fd) } != 0) {
        throw errnoException("fdatasync", path)
    }
}

private fun linuxFullSync(
    path: Path,
    fd: Int,
) {
    if (retryPosixIntCall { platform.posix.fsync(fd) } != 0) {
        throw errnoException("fsync", path)
    }
}

private fun linuxMoveNoReplace(
    source: Path,
    target: Path,
    atomic: Boolean,
) {
    if (kotlin_filesystem_linux_move_noreplace(source.toString(), target.toString()) != 0) {
        throw errnoException(if (atomic) "rename-atomic" else "rename", source, targetPath = target)
    }
}

private fun linuxMoveNoReplaceRelative(
    sourceDirectoryFd: Int,
    sourceName: PosixRawName,
    sourcePath: Path,
    targetDirectoryFd: Int,
    targetName: PosixRawName,
    targetPath: Path,
    atomic: Boolean,
) {
    val rc =
        memScoped {
            val rawSource = sourceName.rawBytes().toCString(this)
            val rawTarget = targetName.rawBytes().toCString(this)
            retryPosixIntCall {
                kotlin_filesystem_linux_move_noreplace_at(
                    sourceDirectoryFd,
                    rawSource.reinterpret(),
                    targetDirectoryFd,
                    rawTarget.reinterpret(),
                )
            }
        }
    if (rc != 0) {
        throw errnoException(if (atomic) "rename-atomic" else "rename", sourcePath, errno, targetPath = targetPath)
    }
}

private fun ByteArray.toCString(scope: kotlinx.cinterop.MemScope): CPointer<ByteVar> {
    val cString = scope.allocArray<ByteVar>(size + 1)
    for (index in indices) {
        cString[index] = this[index]
    }
    cString[size] = 0
    return cString
}

private fun linuxPreallocate(
    path: Path,
    fd: Int,
    size: Long,
): PreallocationResult {
    val rc = posix_fallocate(fd, 0, size)
    return when {
        rc == 0 -> PreallocationResult.PREALLOCATED
        rc == ENOSYS || rc == EOPNOTSUPP || rc == EINVAL -> resizeOnlyPreallocate(path, fd, size)
        else -> throw errnoException("posix_fallocate", path, rc)
    }
}

private fun linuxPunchHole(
    path: Path,
    fd: Int,
    offset: Long,
    length: Long,
): HolePunchResult {
    val flags = FALLOC_FL_PUNCH_HOLE or FALLOC_FL_KEEP_SIZE
    return when {
        syscall(SYS_FALLOCATE_LINUX_X64, fd, flags, offset, length) == 0L -> HolePunchResult.PUNCHED
        platform.posix.errno == ENOSYS || platform.posix.errno == EOPNOTSUPP || platform.posix.errno == EINVAL ->
            HolePunchResult.UNSUPPORTED
        else -> throw errnoException("fallocate-punch-hole", path)
    }
}

private fun linuxTmpfileFallbackError(error: Int): Boolean =
    error == ENOSYS ||
        error == EOPNOTSUPP ||
        error == ENOTSUP ||
        error == EINVAL ||
        error == ENOENT ||
        error == EISDIR

private fun linuxMaterializeUnnamedTempFile(
    fd: Int,
    directory: Path,
    prefix: String,
    suffix: String,
): Path {
    repeat(LINUX_TMPFILE_LINK_ATTEMPTS) {
        val candidate = linuxTempCandidatePath(directory, prefix, suffix)
        val linked = linuxLinkUnnamedTempFile(fd, candidate)
        if (linked) {
            return candidate
        }
    }

    throw FilesystemException(
        "Failed to materialize unnamed temp file under $directory after $LINUX_TMPFILE_LINK_ATTEMPTS attempts",
        path = directory,
        code = FilesystemErrorCode.IO,
        operationKind = FilesystemOperation.ATOMIC_REPLACE_PUBLISH,
        operationDetail = "atomic-replace-publish",
    )
}

private fun linuxLinkUnnamedTempFile(
    fd: Int,
    candidate: Path,
): Boolean {
    if (linuxLinkUnnamedTempViaEmptyPath(fd, candidate)) {
        return true
    }
    return linuxLinkUnnamedTempViaProcFd(fd, candidate)
}

private fun linuxLinkUnnamedTempViaEmptyPath(
    fd: Int,
    candidate: Path,
): Boolean {
    val emptyPath = byteArrayOf(0)
    val candidateBytes = candidate.toString().encodeToByteArray() + byteArrayOf(0)
    val rc =
        emptyPath.usePinned { emptyPinned ->
            candidateBytes.usePinned { candidatePinned ->
                retryPosixIntCall {
                    kotlin_filesystem_posix_linkat(
                        fd,
                        emptyPinned.addressOf(0).reinterpret(),
                        kotlin_filesystem_posix_at_fdcwd(),
                        candidatePinned.addressOf(0).reinterpret(),
                        kotlin_filesystem_posix_at_empty_path(),
                    )
                }
            }
        }
    if (rc == 0) {
        return true
    }

    return when (val error = errno) {
        EEXIST -> false
        EPERM, EACCES, EINVAL, ENOENT -> false
        else ->
            throw errnoException(
                "atomic-replace-publish",
                candidate,
                error,
                operationKind = FilesystemOperation.ATOMIC_REPLACE_PUBLISH,
            )
    }
}

private fun linuxLinkUnnamedTempViaProcFd(
    fd: Int,
    candidate: Path,
): Boolean {
    val sourcePath = "/proc/self/fd/$fd"
    val sourceBytes = sourcePath.encodeToByteArray() + byteArrayOf(0)
    val candidateBytes = candidate.toString().encodeToByteArray() + byteArrayOf(0)
    val rc =
        sourceBytes.usePinned { sourcePinned ->
            candidateBytes.usePinned { candidatePinned ->
                retryPosixIntCall {
                    kotlin_filesystem_posix_linkat(
                        kotlin_filesystem_posix_at_fdcwd(),
                        sourcePinned.addressOf(0).reinterpret(),
                        kotlin_filesystem_posix_at_fdcwd(),
                        candidatePinned.addressOf(0).reinterpret(),
                        kotlin_filesystem_posix_at_symlink_follow(),
                    )
                }
            }
        }
    if (rc == 0) {
        return true
    }

    return when (val error = errno) {
        EEXIST -> false
        else ->
            throw errnoException(
                "atomic-replace-publish",
                Path(sourcePath),
                error,
                targetPath = candidate,
                operationKind = FilesystemOperation.ATOMIC_REPLACE_PUBLISH,
            )
    }
}

private fun linuxTempCandidatePath(
    directory: Path,
    prefix: String,
    suffix: String,
): Path = childOf(directory, "$prefix${linuxRandomHexToken()}$suffix")

private fun linuxRandomHexToken(): String {
    val bytes = ByteArray(LINUX_TEMP_TOKEN_BYTE_COUNT)
    if (!linuxFillRandom(bytes)) {
        Random.Default.nextBytes(bytes)
    }
    return buildString(bytes.size * 2) {
        bytes.forEach { value ->
            append((value.toInt() and 0xFF).toString(16).padStart(2, '0'))
        }
    }
}

private fun linuxFillRandom(bytes: ByteArray): Boolean {
    var offset = 0
    while (offset < bytes.size) {
        val count =
            bytes.usePinned { pinned ->
                retryPosixSsizeCall {
                    syscall(
                        SYS_GETRANDOM_LINUX_X64,
                        pinned.addressOf(offset),
                        (bytes.size - offset).toLong(),
                        0,
                    )
                }
            }
        if (count < 0L) {
            return when (errno) {
                ENOSYS,
                EINVAL,
                -> false
                else ->
                    throw errnoException(
                        "getrandom",
                        Path("/dev/urandom"),
                        operationKind = FilesystemOperation.GETRANDOM,
                    )
            }
        }
        offset += count.toInt()
    }
    return true
}
