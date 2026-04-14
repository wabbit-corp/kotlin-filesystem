@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.apple_copyfile.kotlin_filesystem_apple_fcopyfile_clone_force
import one.wabbit.filesystem.apple_copyfile.kotlin_filesystem_apple_fcopyfile_data
import one.wabbit.filesystem.apple_timestamps.kotlin_filesystem_apple_utimensat_set
import one.wabbit.filesystem.move_noreplace.kotlin_filesystem_apple_move_noreplace
import one.wabbit.filesystem.move_noreplace.kotlin_filesystem_apple_move_noreplace_at
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_futimens_set
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_stat_blocks
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_stat_device_id
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_stat_flags
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_stat_gid
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_stat_inode
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_stat_nlink
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_stat_permissions
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_stat_uid
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.io.files.Path
import kotlin.time.Instant
import platform.posix.AT_FDCWD
import platform.posix.AT_SYMLINK_NOFOLLOW
import platform.posix.EINVAL
import platform.posix.ENOSPC
import platform.posix.ENOSYS
import platform.posix.ENOTSUP
import platform.posix.EOPNOTSUPP
import platform.posix.EXDEV
import platform.posix.F_ALLOCATEALL
import platform.posix.F_ALLOCATECONTIG
import platform.posix.F_FULLFSYNC
import platform.posix.F_PEOFPOSMODE
import platform.posix.F_PREALLOCATE
import platform.posix.UTIME_OMIT
import platform.posix.errno
import platform.posix.chflags
import platform.posix.fcntl
import platform.posix.lchflags
import platform.posix.fsync
import platform.posix.fstore_t
import platform.posix.ftruncate
import platform.posix.lstat
import platform.posix.stat as PosixStat
import platform.posix.timespec
import platform.posix.utimensat

internal actual val POSIX_SEEK_DATA_WHENCE: Int = 4

internal actual val POSIX_SEEK_HOLE_WHENCE: Int = 3

internal actual object PlatformFilesystem {
    actual fun capabilities(): FilesystemCapabilities = APPLE_FILESYSTEM_CAPABILITIES

    actual fun metadataPreservationCapabilities(): MetadataPreservationCapabilities =
        APPLE_METADATA_PRESERVATION_CAPABILITIES

    private val delegate =
        PosixFilesystemDelegate(
            capabilities = APPLE_FILESYSTEM_CAPABILITIES,
            dataSync = ::appleDataSync,
            fullSync = ::appleFullSync,
            metadataFromStat = ::appleMetadata,
            setTimestampsImpl = ::appleSetTimestamps,
            copyTimestamps = ::appleCopyTimestamps,
            copyTimestampsToHandle = ::appleCopyTimestampsToHandle,
            moveNoReplace = ::appleMoveNoReplace,
            moveNoReplaceRelative = ::appleMoveNoReplaceRelative,
            preallocate = ::applePreallocate,
            punchHole = ::applePunchHole,
        )

    actual fun open(path: Path, options: OpenOptions): FileHandle = delegate.open(path, options)

    actual fun openRejectingSymlinksInPathOrNull(
        path: Path,
        options: OpenOptions,
    ): FileHandle? = null

    actual fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle = delegate.openDirectory(path, followSymlinks)

    actual fun openDirectoryRejectingSymlinksInPathOrNull(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle? = null

    actual fun createAtomicReplaceTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): AtomicReplaceTempFile =
        delegate.createAtomicReplaceTempFile(directory, prefix, suffix, creationAttributes)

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
    ): AtomicAppendingFileHandle? = null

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
            "ACL queries are not yet supported on this Apple backend for $path",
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
            "ACL updates are not yet supported on this Apple backend for $path",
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
            "Extended attributes are not yet supported on this Apple backend for $path",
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
            "Extended attributes are not yet supported on this Apple backend for $path",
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
            "Extended attributes are not yet supported on this Apple backend for $path",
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
            "Extended attributes are not yet supported on this Apple backend for $path",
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
            "Windows security descriptors are not supported on this Apple backend for $path",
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
            "Windows security descriptors are not supported on this Apple backend for $path",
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
        val rc =
            if (followSymlinks) {
                retryPosixIntCall { chflags(path.toString(), flags.rawBits.toUInt()) }
            } else {
                val nofollowPath = normalizeNofollowPath(path)
                retryPosixIntCall { lchflags(nofollowPath.toString(), flags.rawBits.toUInt()) }
            }
        if (rc != 0) {
            throw errnoException("set-posix-file-flags", path, errno)
        }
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
    ): Boolean = appleCloneFileToOpenHandle(source, sourceHandle, target, targetHandle)

    actual fun fastCopyFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): CopyResult? = appleFastCopyFileToOpenHandle(source, sourceHandle, target, targetHandle)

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
    appleDataSync(path, fd)
}

internal actual fun posixImportedFullSync(path: Path, fd: Int) {
    appleFullSync(path, fd)
}

internal actual fun posixImportedPreallocate(
    path: Path,
    fd: Int,
    size: Long,
): PreallocationResult = applePreallocate(path, fd, size)

internal actual fun posixImportedPunchHole(
    path: Path,
    fd: Int,
    offset: Long,
    length: Long,
): HolePunchResult = applePunchHole(path, fd, offset, length)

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

private fun appleCloneFileToOpenHandle(
    source: Path,
    sourceHandle: ReadableFileHandle,
    target: Path,
    targetHandle: WritableFileHandle,
): Boolean {
    val sourceFd = (sourceHandle as? PosixDescriptorHandle)?.fd ?: return false
    val targetFd = (targetHandle as? PosixDescriptorHandle)?.fd ?: return false
    if (kotlin_filesystem_apple_fcopyfile_clone_force(sourceFd, targetFd) == 0) {
        targetHandle.truncate(sourceHandle.size())
        return true
    }

    return when (val error = errno) {
        EINVAL,
        ENOSYS,
        ENOTSUP,
        EOPNOTSUPP,
        EXDEV,
        -> false
        else -> throw errnoException("clone", source, error, targetPath = target)
    }
}

private fun appleFastCopyFileToOpenHandle(
    source: Path,
    sourceHandle: ReadableFileHandle,
    target: Path,
    targetHandle: WritableFileHandle,
): CopyResult? {
    val sourceFd = (sourceHandle as? PosixDescriptorHandle)?.fd ?: return null
    val targetFd = (targetHandle as? PosixDescriptorHandle)?.fd ?: return null
    if (kotlin_filesystem_apple_fcopyfile_data(sourceFd, targetFd) == 0) {
        val copied = sourceHandle.size()
        targetHandle.truncate(copied)
        return CopyResult(bytesCopied = copied, method = CopyMethod.FAST_COPY)
    }

    return when (val error = errno) {
        EINVAL,
        ENOSYS,
        ENOTSUP,
        EOPNOTSUPP,
        EXDEV,
        -> {
            targetHandle.truncate(0L)
            null
        }
        else ->
            throw errnoException(
                "copy-fast",
                source,
                error,
                targetPath = target,
                operationKind = FilesystemOperation.COPY_FAST,
            )
    }
}

internal fun appleMetadata(
    path: Path,
    stat: PosixStat,
    @Suppress("UNUSED_PARAMETER") followSymlinks: Boolean,
): FileMetadata {
    val type = entryTypeOf(stat)
    val logicalSize = logicalMetadataSize(type, stat.st_size)
    val statFields = appleStatFields(stat)
    return FileMetadata(
        path = path,
        type = type,
        size = logicalSize,
        fileIdentity =
            FileIdentity.fromUtf8(
                "apple:${statFields.deviceId}:${statFields.inode}",
                objectId = PosixFileObjectId(deviceId = statFields.deviceId, inode = statFields.inode),
            ),
        allocation = appleAllocationInfo(statFields.blocks, logicalSize),
        createdAt = appleCreatedAt(stat),
        modifiedAt = instantOrNull(stat.st_mtimespec.tv_sec, stat.st_mtimespec.tv_nsec),
        accessedAt = instantOrNull(stat.st_atimespec.tv_sec, stat.st_atimespec.tv_nsec),
        changedAt = instantOrNull(stat.st_ctimespec.tv_sec, stat.st_ctimespec.tv_nsec),
        permissions = PosixPermissions(statFields.permissionBits),
        owner = FileOwner(id = Uid(statFields.ownerId)),
        group = FileGroup(id = Gid(statFields.groupId)),
        linkCount = statFields.linkCount,
        posixFileFlags = PosixFileFlags(statFields.flags),
    )
}

private data class AppleStatFields(
    val deviceId: ULong,
    val inode: ULong,
    val blocks: Long,
    val permissionBits: Int,
    val ownerId: ULong,
    val groupId: ULong,
    val linkCount: Long,
    val flags: ULong,
)

private fun appleStatFields(stat: PosixStat): AppleStatFields =
    AppleStatFields(
        deviceId = kotlin_filesystem_posix_stat_device_id(stat.ptr),
        inode = kotlin_filesystem_posix_stat_inode(stat.ptr),
        blocks = kotlin_filesystem_posix_stat_blocks(stat.ptr),
        permissionBits = kotlin_filesystem_posix_stat_permissions(stat.ptr),
        ownerId = kotlin_filesystem_posix_stat_uid(stat.ptr),
        groupId = kotlin_filesystem_posix_stat_gid(stat.ptr),
        linkCount = kotlin_filesystem_posix_stat_nlink(stat.ptr).toLong(),
        flags = kotlin_filesystem_posix_stat_flags(stat.ptr),
    )

internal fun instantOrNull(
    seconds: Long,
    nanos: Long,
): Instant? = runCatching { Instant.fromEpochSeconds(seconds, nanos) }.getOrNull()

private fun appleCopyTimestamps(
    source: Path,
    stat: PosixStat,
    target: Path,
    followTargetSymlinks: Boolean,
    preservation: MetadataPreservationProfile,
): MetadataPreservationProfile = memScoped {
    if (
        MetadataPreservationAspect.LAST_ACCESSED_TIME !in preservation &&
        MetadataPreservationAspect.LAST_MODIFIED_TIME !in preservation
    ) {
        return@memScoped MetadataPreservationProfile.NONE
    }
    val times = allocArray<timespec>(2)
    times[0].tv_sec = stat.st_atimespec.tv_sec
    times[0].tv_nsec = stat.st_atimespec.tv_nsec
    times[1].tv_sec = stat.st_mtimespec.tv_sec
    times[1].tv_nsec = stat.st_mtimespec.tv_nsec
    if (MetadataPreservationAspect.LAST_ACCESSED_TIME !in preservation) {
        times[0].tv_nsec = UTIME_OMIT.convert()
    }
    if (MetadataPreservationAspect.LAST_MODIFIED_TIME !in preservation) {
        times[1].tv_nsec = UTIME_OMIT.convert()
    }
    val targetPath = if (followTargetSymlinks) target else normalizeNofollowPath(target)
    val flags = if (followTargetSymlinks) 0 else AT_SYMLINK_NOFOLLOW
    if (retryPosixIntCall { utimensat(AT_FDCWD, targetPath.toString(), times, flags) } != 0) {
        throw errnoException("copy-metadata", source, targetPath = target)
    }
    requestedTimestampPreservation(preservation, includeCreationTime = false)
}

private fun appleCopyTimestampsToHandle(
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
                stat.st_atimespec.tv_sec,
                stat.st_atimespec.tv_nsec,
                if (MetadataPreservationAspect.LAST_ACCESSED_TIME in preservation) 0 else 1,
                stat.st_mtimespec.tv_sec,
                stat.st_mtimespec.tv_nsec,
                if (MetadataPreservationAspect.LAST_MODIFIED_TIME in preservation) 0 else 1,
            )
        } != 0
    ) {
        throw errnoException("copy-metadata", source, targetPath = target)
    }
    return requestedTimestampPreservation(preservation, includeCreationTime = false)
}

private fun appleAllocationInfo(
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

private fun appleSetTimestamps(
    path: Path,
    update: FileTimestampUpdate,
    followSymlinks: Boolean,
) {
    if (update.createdAt != null) {
        throw FilesystemException(
            "Apple timestamp updates do not support createdAt for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-timestamps",
        )
    }
    if (!followSymlinks && appleIsSymbolicLink(path)) {
        throw FilesystemException(
            "Setting timestamps on a symbolic link without following it is not supported on this Apple backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-timestamps",
        )
    }
    val accessed = update.accessedAt?.toUnixTimestamp()
    val modified = update.modifiedAt?.toUnixTimestamp()
    if (
        kotlin_filesystem_apple_utimensat_set(
            path.toString(),
            accessed?.seconds ?: 0L,
            accessed?.nanoseconds ?: 0L,
            if (accessed == null) 1 else 0,
            modified?.seconds ?: 0L,
            modified?.nanoseconds ?: 0L,
            if (modified == null) 1 else 0,
        ) != 0
    ) {
        throw errnoException("set-timestamps", path)
    }
}

private fun appleIsSymbolicLink(path: Path): Boolean =
    memScoped {
        val info = alloc<PosixStat>()
        val syscallPath = normalizeNofollowPath(path)
        if (retryPosixIntCall { lstat(syscallPath.toString(), info.ptr) } != 0) {
            throw errnoException("set-timestamps", path)
        }
        entryTypeOf(info) == EntryType.SYMLINK
    }

internal expect fun appleCreatedAt(stat: PosixStat): Instant?

private val APPLE_FILESYSTEM_CAPABILITIES =
    FilesystemCapabilities(
        dataOnlySync = CapabilityGuarantee.BEST_EFFORT,
        fullSync = CapabilityGuarantee.GUARANTEED,
        directorySync = CapabilityGuarantee.GUARANTEED,
        atomicReplace = CapabilityGuarantee.GUARANTEED,
        noReplaceMove = CapabilityGuarantee.GUARANTEED,
        atomicAppend = CapabilityGuarantee.GUARANTEED,
        noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
        replaceDurability = ReplaceDurability.FULLY_DURABLE,
        preallocation = CapabilityGuarantee.BEST_EFFORT,
        holePunching = CapabilityGuarantee.UNAVAILABLE,
        rangeLocks = CapabilityGuarantee.GUARANTEED,
        memoryMap = CapabilityGuarantee.GUARANTEED,
        directMappedViews = CapabilityGuarantee.GUARANTEED,
        creationTimestamp = CapabilityGuarantee.BEST_EFFORT,
    )

private val APPLE_METADATA_PRESERVATION_CAPABILITIES =
    metadataPreservationCapabilitiesOf(
        MetadataPreservationAspect.POSIX_MODE to CapabilityGuarantee.GUARANTEED,
        MetadataPreservationAspect.OWNER to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.GROUP to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.LAST_MODIFIED_TIME to CapabilityGuarantee.GUARANTEED,
        MetadataPreservationAspect.LAST_ACCESSED_TIME to CapabilityGuarantee.GUARANTEED,
    )

private fun appleDataSync(
    path: Path,
    fd: Int,
) {
    if (retryPosixIntCall { fsync(fd) } != 0) {
        throw errnoException("fdatasync", path)
    }
}

private fun appleFullSync(
    path: Path,
    fd: Int,
) {
    if (retryPosixIntCall { fcntl(fd, F_FULLFSYNC, 0) } != 0) {
        throw errnoException("F_FULLFSYNC", path)
    }
}

private fun appleMoveNoReplace(
    source: Path,
    target: Path,
    atomic: Boolean,
) {
    if (kotlin_filesystem_apple_move_noreplace(source.toString(), target.toString()) != 0) {
        throw errnoException(if (atomic) "rename-atomic" else "rename", source, targetPath = target)
    }
}

private fun appleMoveNoReplaceRelative(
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
                kotlin_filesystem_apple_move_noreplace_at(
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

private fun applePreallocate(
    path: Path,
    fd: Int,
    size: Long,
): PreallocationResult =
    memScoped {
        val store = alloc<fstore_t>()
        return@memScoped applePreallocateImpl(
            path = path,
            size = size,
            resetStore = { flags ->
                store.fst_flags = flags
                store.fst_posmode = F_PEOFPOSMODE
                store.fst_offset = 0
                store.fst_length = size
                store.fst_bytesalloc = 0
            },
            preallocateCall = { fcntl(fd, F_PREALLOCATE, store.ptr) },
            ftruncateCall = { ftruncate(fd, size) },
            errnoProvider = { errno },
            resizeOnly = { resizeOnlyPreallocate(path, fd, size) },
        )
    }

internal fun applePreallocateImpl(
    path: Path,
    size: Long,
    resetStore: (UInt) -> Unit,
    preallocateCall: () -> Int,
    ftruncateCall: () -> Int,
    errnoProvider: () -> Int,
    resizeOnly: () -> PreallocationResult,
): PreallocationResult {
    resetStore(F_ALLOCATECONTIG.convert())
    if (preallocateCall() != 0) {
        resetStore(F_ALLOCATEALL.convert())
        if (preallocateCall() != 0) {
            val err = errnoProvider()
            if (err == EINVAL || err == ENOTSUP || err == EOPNOTSUPP || err == ENOSYS) {
                return resizeOnly()
            }
            throw errnoException("F_PREALLOCATE", path, err)
        }
    }

    if (ftruncateCall() != 0) {
        throw errnoException("ftruncate-preallocate", path, errnoProvider())
    }
    return PreallocationResult.PREALLOCATED
}

private fun applePunchHole(
    path: Path,
    fd: Int,
    offset: Long,
    length: Long,
): HolePunchResult = HolePunchResult.UNSUPPORTED
