@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.move_noreplace.kotlin_filesystem_linux_move_noreplace
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.io.files.Path
import kotlin.time.Instant
import one.wabbit.filesystem.statx.kotlin_filesystem_statx_btime
import platform.posix.EINVAL
import platform.posix.ENOSYS
import platform.posix.EOPNOTSUPP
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
            moveNoReplace = ::linuxMoveNoReplace,
            preallocate = ::linuxPreallocate,
            punchHole = ::linuxPunchHole,
        )

    actual fun open(path: Path, options: OpenOptions): FileHandle = delegate.open(path, options)

    actual fun stat(path: Path, followSymlinks: Boolean): FileMetadata = delegate.stat(path, followSymlinks)

    actual fun createDirectory(path: Path) {
        delegate.createDirectory(path)
    }

    actual fun list(path: Path): List<Path> = delegate.list(path)

    actual fun createTempFile(directory: Path, prefix: String, suffix: String): Path =
        delegate.createTempFile(directory, prefix, suffix)

    actual fun move(source: Path, target: Path, replaceExisting: Boolean, atomic: Boolean) {
        delegate.move(source, target, replaceExisting, atomic)
    }

    actual fun syncDirectory(path: Path) {
        delegate.syncDirectory(path)
    }

    actual fun deleteLeaf(path: Path, ignoreMissing: Boolean) {
        delegate.deleteLeaf(path, ignoreMissing)
    }
}

private fun linuxMetadata(
    path: Path,
    stat: PosixStat,
    followSymlinks: Boolean,
): FileMetadata {
    val type = entryTypeOf(stat)
    return FileMetadata(
        path = path,
        type = type,
        size = logicalMetadataSize(type, stat.st_size),
        createdAt = linuxCreatedAt(path, followSymlinks),
        modifiedAt = instantOrNull(stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec),
        accessedAt = instantOrNull(stat.st_atim.tv_sec, stat.st_atim.tv_nsec),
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

private val LINUX_FILESYSTEM_CAPABILITIES =
    FilesystemCapabilities(
        dataOnlySync = CapabilitySupport.SUPPORTED,
        fullSync = CapabilitySupport.SUPPORTED,
        directorySync = CapabilitySupport.SUPPORTED,
        atomicReplace = CapabilitySupport.SUPPORTED,
        replaceDurability = ReplaceDurability.FULLY_DURABLE,
        preallocation = CapabilitySupport.EMULATED,
        holePunching = CapabilitySupport.SUPPORTED,
        rangeLocks = CapabilitySupport.SUPPORTED,
        memoryMap = CapabilitySupport.SUPPORTED,
        directMappedViews = CapabilitySupport.SUPPORTED,
        creationTimestamp = CapabilitySupport.EMULATED,
    )

private fun linuxDataSync(
    path: Path,
    fd: Int,
) {
    if (fdatasync(fd) != 0) {
        throw errnoException("fdatasync", path)
    }
}

private fun linuxFullSync(
    path: Path,
    fd: Int,
) {
    if (platform.posix.fsync(fd) != 0) {
        throw errnoException("fsync", path)
    }
}

private fun linuxMoveNoReplace(
    source: Path,
    target: Path,
    atomic: Boolean,
) {
    if (kotlin_filesystem_linux_move_noreplace(source.toString(), target.toString()) != 0) {
        throw errnoException(if (atomic) "rename-atomic" else "rename", target)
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
