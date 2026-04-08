@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.move_noreplace.kotlin_filesystem_apple_move_noreplace
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.io.files.Path
import kotlin.time.Instant
import platform.posix.EINVAL
import platform.posix.ENOSPC
import platform.posix.ENOSYS
import platform.posix.ENOTSUP
import platform.posix.EOPNOTSUPP
import platform.posix.F_ALLOCATEALL
import platform.posix.F_ALLOCATECONTIG
import platform.posix.F_FULLFSYNC
import platform.posix.F_PEOFPOSMODE
import platform.posix.F_PREALLOCATE
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fsync
import platform.posix.fstore_t
import platform.posix.ftruncate
import platform.posix.stat as PosixStat

internal actual object PlatformFilesystem {
    actual fun capabilities(): FilesystemCapabilities = APPLE_FILESYSTEM_CAPABILITIES

    private val delegate =
        PosixFilesystemDelegate(
            capabilities = APPLE_FILESYSTEM_CAPABILITIES,
            dataSync = ::appleDataSync,
            fullSync = ::appleFullSync,
            metadataFromStat = ::appleMetadata,
            moveNoReplace = ::appleMoveNoReplace,
            preallocate = ::applePreallocate,
            punchHole = ::applePunchHole,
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

private fun appleMetadata(
    path: Path,
    stat: PosixStat,
    followSymlinks: Boolean,
): FileMetadata {
    val type = entryTypeOf(stat)
    return FileMetadata(
        path = path,
        type = type,
        size = logicalMetadataSize(type, stat.st_size),
        createdAt = appleCreatedAt(path, followSymlinks),
        modifiedAt = instantOrNull(stat.st_mtimespec.tv_sec, stat.st_mtimespec.tv_nsec),
        accessedAt = instantOrNull(stat.st_atimespec.tv_sec, stat.st_atimespec.tv_nsec),
    )
}

internal fun instantOrNull(
    seconds: Long,
    nanos: Long,
): Instant? = runCatching { Instant.fromEpochSeconds(seconds, nanos) }.getOrNull()

internal expect fun appleCreatedAt(
    path: Path,
    followSymlinks: Boolean,
): Instant?

private val APPLE_FILESYSTEM_CAPABILITIES =
    FilesystemCapabilities(
        dataOnlySync = CapabilitySupport.EMULATED,
        fullSync = CapabilitySupport.SUPPORTED,
        directorySync = CapabilitySupport.SUPPORTED,
        atomicReplace = CapabilitySupport.SUPPORTED,
        replaceDurability = ReplaceDurability.FULLY_DURABLE,
        preallocation = CapabilitySupport.EMULATED,
        holePunching = CapabilitySupport.UNSUPPORTED,
        rangeLocks = CapabilitySupport.SUPPORTED,
        memoryMap = CapabilitySupport.SUPPORTED,
        directMappedViews = CapabilitySupport.SUPPORTED,
        creationTimestamp = CapabilitySupport.SUPPORTED,
    )

private fun appleDataSync(
    path: Path,
    fd: Int,
) {
    if (fsync(fd) != 0) {
        throw errnoException("fdatasync", path)
    }
}

private fun appleFullSync(
    path: Path,
    fd: Int,
) {
    if (fcntl(fd, F_FULLFSYNC, 0) != 0) {
        throw errnoException("F_FULLFSYNC", path)
    }
}

private fun appleMoveNoReplace(
    source: Path,
    target: Path,
    atomic: Boolean,
) {
    if (kotlin_filesystem_apple_move_noreplace(source.toString(), target.toString()) != 0) {
        throw errnoException(if (atomic) "rename-atomic" else "rename", target)
    }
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
