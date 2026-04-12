@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.linux_clone.kotlin_filesystem_linux_ficlone
import one.wabbit.filesystem.linux_timestamps.kotlin_filesystem_linux_utimensat_set
import one.wabbit.filesystem.move_noreplace.kotlin_filesystem_linux_move_noreplace
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.get
import kotlinx.cinterop.usePinned
import kotlinx.io.files.Path
import kotlin.time.Instant
import one.wabbit.filesystem.statx.kotlin_filesystem_statx_btime
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_futimens_set
import platform.posix.EINVAL
import platform.posix.ENOTSUP
import platform.posix.ENOTTY
import platform.posix.ENOSYS
import platform.posix.EOPNOTSUPP
import platform.posix.EXDEV
import platform.posix.errno
import platform.posix.fdatasync
import platform.posix.posix_fallocate
import platform.posix.syscall
import platform.posix.stat as PosixStat

private const val SYS_FALLOCATE_LINUX_X64: Long = 285L
private const val FALLOC_FL_KEEP_SIZE: Int = 0x01
private const val FALLOC_FL_PUNCH_HOLE: Int = 0x02

internal actual object PlatformFilesystem {
    actual fun capabilities(): FilesystemCapabilities = LINUX_FILESYSTEM_CAPABILITIES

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
            preallocate = ::linuxPreallocate,
            punchHole = ::linuxPunchHole,
        )

    actual fun open(path: Path, options: OpenOptions): FileHandle = delegate.open(path, options)

    actual fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle = delegate.openDirectory(path, followSymlinks)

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
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile =
        delegate.copyFileMetadata(
            source,
            target,
            followSourceSymlinks,
            followTargetSymlinks,
            preservation,
        )

    actual fun copyFileMetadataToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle?,
        target: Path,
        targetHandle: WritableFileHandle,
        followSourceSymlinks: Boolean,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile? =
        delegate.copyFileMetadataToOpenHandle(
            source,
            sourceHandle,
            target,
            targetHandle,
            followSourceSymlinks,
            preservation,
        )

    actual fun cloneFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): Boolean = linuxCloneFileToOpenHandle(source, sourceHandle, target, targetHandle)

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
    ): FileMetadata = delegate.statRaw(path, followSymlinks)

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
): FileMetadata = PlatformFilesystem.statPosixRaw(path, followSymlinks)

internal actual fun platformReadPosixRawLink(path: PosixRawPath): PosixRawPath =
    PlatformFilesystem.readPosixRawLink(path)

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
            FileIdentity(
                key = "linux:${stat.st_dev}:${stat.st_ino}",
                objectId = PosixFileObjectId(deviceId = stat.st_dev.toULong(), inode = stat.st_ino.toULong()),
            ),
        allocation = posixAllocationInfo(stat.st_blocks.toLong(), logicalSize),
        createdAt = linuxCreatedAt(path, followSymlinks),
        modifiedAt = instantOrNull(stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec),
        accessedAt = instantOrNull(stat.st_atim.tv_sec, stat.st_atim.tv_nsec),
        changedAt = instantOrNull(stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec),
        permissions = PosixPermissions(stat.st_mode.toInt() and 0x0FFF),
        owner = FileOwner(id = stat.st_uid.toLong()),
        group = FileGroup(id = stat.st_gid.toLong()),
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
