@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlin.random.Random
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.io.files.Path
import platform.posix.EACCES
import platform.posix.EAGAIN
import platform.posix.EEXIST
import platform.posix.EINVAL
import platform.posix.EISDIR
import platform.posix.ENOSPC
import platform.posix.ENOSYS
import platform.posix.ENOENT
import platform.posix.ENOTDIR
import platform.posix.ENOTEMPTY
import platform.posix.ENOTSUP
import platform.posix.EOPNOTSUPP
import platform.posix.EPERM
import platform.posix.EXDEV
import platform.posix.F_RDLCK
import platform.posix.F_SETLK
import platform.posix.F_SETLKW
import platform.posix.F_UNLCK
import platform.posix.F_WRLCK
import platform.posix.MAP_FAILED
import platform.posix.MAP_PRIVATE
import platform.posix.MAP_SHARED
import platform.posix.MS_SYNC
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.PROT_READ
import platform.posix.PROT_WRITE
import platform.posix.SEEK_SET
import platform.posix.S_IFDIR
import platform.posix.S_IFLNK
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.close as posixClose
import platform.posix.closedir
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fstat
import platform.posix.fsync
import platform.posix.ftruncate
import platform.posix.getpagesize
import platform.posix.lstat
import platform.posix.memcpy
import platform.posix.mkdir
import platform.posix.mmap
import platform.posix.msync
import platform.posix.munmap
import platform.posix.open
import platform.posix.pread
import platform.posix.pwrite
import platform.posix.readdir
import platform.posix.remove
import platform.posix.rename
import platform.posix.stat
import platform.posix.strerror
import platform.posix.stat as PosixStat

private const val DEFAULT_FILE_MODE = 438
private const val DEFAULT_DIRECTORY_MODE = 511

internal expect fun clearPosixErrno()

internal class PosixFilesystemDelegate(
    private val capabilities: FilesystemCapabilities,
    private val dataSync: (Path, Int) -> Unit,
    private val fullSync: (Path, Int) -> Unit,
    private val metadataFromStat: (Path, PosixStat, Boolean) -> FileMetadata,
    private val moveNoReplace: (Path, Path, Boolean) -> Unit,
    private val preallocate: (Path, Int, Long) -> PreallocationResult,
    private val punchHole: (Path, Int, Long, Long) -> HolePunchResult,
) {
    fun capabilities(): FilesystemCapabilities = capabilities

    fun open(
        path: Path,
        options: OpenOptions,
    ): FileHandle {
        val flags =
            (when {
                options.read && options.write -> O_RDWR
                options.write -> O_WRONLY
                else -> O_RDONLY
            }) or
                (if (options.create) O_CREAT else 0) or
                (if (options.createNew) (O_CREAT or O_EXCL) else 0) or
                (if (options.truncateExisting) O_TRUNC else 0)

        val fd = open(path.toString(), flags, DEFAULT_FILE_MODE)
        if (fd < 0) {
            throw errnoException("open", path)
        }
        return PosixFileHandle(path, fd, dataSync, fullSync, preallocate, punchHole)
    }

    fun stat(
        path: Path,
        followSymlinks: Boolean,
    ): FileMetadata =
        memScoped {
            val syscallPath =
                if (followSymlinks) {
                    path
                } else {
                    normalizeNofollowPath(path)
                }
            val info = alloc<PosixStat>()
            val rc =
                if (followSymlinks) {
                    stat(syscallPath.toString(), info.ptr)
                } else {
                    lstat(syscallPath.toString(), info.ptr)
                }

            if (rc != 0) {
                val err = errno
                if (err == ENOENT || err == ENOTDIR) {
                    return@memScoped FileMetadata.missing(path)
                }
                throw errnoException("stat", path, err)
            }

            metadataFromStat(path, info, followSymlinks)
        }

    fun createDirectory(path: Path) {
        if (mkdir(path.toString(), DEFAULT_DIRECTORY_MODE.convert()) == 0) {
            return
        }

        val err = errno
        if (err == EEXIST && stat(path, followSymlinks = true).isDirectory) {
            return
        }
        throw errnoException("mkdir", path, err)
    }

    fun list(path: Path): List<Path> {
        val directory = opendirChecked(path)
        try {
            return listDirectoryEntries(
                path = path,
                directory = directory,
                readEntryName = { handle ->
                    clearPosixErrno()
                    readdir(handle)?.pointed?.d_name?.toKString()
                },
                errnoProvider = { errno },
            )
        } finally {
            closedir(directory)
        }
    }

    fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
    ): Path {
        repeat(128) {
            val candidate = childOf(directory, "$prefix${randomHexToken()}$suffix")
            val fd = open(candidate.toString(), O_RDWR or O_CREAT or O_EXCL, DEFAULT_FILE_MODE)
            if (fd >= 0) {
                if (posixClose(fd) != 0) {
                    val err = errno
                    remove(candidate.toString())
                    throw errnoException("close", candidate, err)
                }
                return candidate
            }

            if (errno != EEXIST) {
                throw errnoException("open-temp", candidate)
            }
        }

        throw FilesystemException(
            "Failed to create a unique temp file in $directory after repeated attempts",
            path = directory,
            code = FilesystemErrorCode.IO,
            operation = "create-temp",
        )
    }

    fun move(
        source: Path,
        target: Path,
        replaceExisting: Boolean,
        atomic: Boolean,
    ) {
        if (!replaceExisting) {
            moveNoReplace(source, target, atomic)
            return
        }

        if (rename(source.toString(), target.toString()) != 0) {
            throw errnoException(if (atomic) "rename-atomic" else "rename", source)
        }
    }

    fun syncDirectory(path: Path) {
        val metadata = stat(path, followSymlinks = true)
        when {
            !metadata.exists ->
                throw FilesystemException(
                    "Path does not exist: $path",
                    path = path,
                    code = FilesystemErrorCode.NOT_FOUND,
                    operation = "sync-directory",
                )
            !metadata.isDirectory ->
                throw FilesystemException(
                    "Path is not a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.NOT_DIRECTORY,
                    operation = "sync-directory",
                )
        }

        val fd = open(path.toString(), O_RDONLY, 0)
        if (fd < 0) {
            throw errnoException("open-directory", path)
        }
        try {
            if (fsync(fd) != 0) {
                throw errnoException("fsync-directory", path)
            }
        } finally {
            posixClose(fd)
        }
    }

    fun deleteLeaf(
        path: Path,
        ignoreMissing: Boolean,
    ) {
        if (remove(path.toString()) == 0) {
            return
        }

        val err = errno
        if (ignoreMissing && err == ENOENT) {
            return
        }
        throw errnoException("remove", path, err)
    }

    private fun opendirChecked(path: Path): CPointer<platform.posix.DIR> =
        platform.posix.opendir(path.toString()) ?: throw errnoException("opendir", path)
}

internal fun <T> listDirectoryEntries(
    path: Path,
    directory: T,
    readEntryName: (T) -> String?,
    errnoProvider: () -> Int,
): List<Path> {
    val entries = ArrayList<Path>()
    while (true) {
        val name = readEntryName(directory)
        if (name == null) {
            val err = errnoProvider()
            if (err == 0) {
                return entries.sortedBy { it.toString() }
            }
            throw errnoException("list", path, err)
        }
        if (name != "." && name != "..") {
            entries += childOf(path, name)
        }
    }
}

private class PosixFileHandle(
    override val path: Path,
    internal val fd: Int,
    private val dataSync: (Path, Int) -> Unit,
    private val fullSync: (Path, Int) -> Unit,
    private val preallocate: (Path, Int, Long) -> PreallocationResult,
    private val punchHole: (Path, Int, Long, Long) -> HolePunchResult,
) : FileHandle {
    private val lifecycle = HandleLifecycleState()

    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        checkOpen()
        requireOffset(offset)
        requireSlice(destination.size, destinationOffset, byteCount)
        if (byteCount == 0) return 0

        destination.usePinned { pinned ->
            val read = pread(fd, pinned.addressOf(destinationOffset), byteCount.convert(), offset.convert())
            if (read < 0) {
                throw errnoException("pread", path)
            }
            return read.toInt()
        }
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        checkOpen()
        requireOffset(offset)
        requireSlice(source.size, sourceOffset, byteCount)
        if (byteCount == 0) return 0

        source.usePinned { pinned ->
            val written = pwrite(fd, pinned.addressOf(sourceOffset), byteCount.convert(), offset.convert())
            if (written < 0) {
                throw errnoException("pwrite", path)
            }
            return written.toInt()
        }
    }

    override fun size(): Long {
        checkOpen()
        return memScoped {
            val info = alloc<PosixStat>()
            if (fstat(fd, info.ptr) != 0) {
                throw errnoException("fstat", path)
            }
            info.st_size
        }
    }

    override fun truncate(size: Long) {
        checkOpen()
        requireOffset(size)
        if (ftruncate(fd, size.convert()) != 0) {
            throw errnoException("ftruncate", path)
        }
    }

    override fun sync(mode: SyncMode) {
        checkOpen()
        when (mode) {
            SyncMode.DATA -> dataSync(path, fd)
            SyncMode.FULL -> fullSync(path, fd)
        }
    }

    override fun preallocate(size: Long): PreallocationResult {
        checkOpen()
        requireOffset(size)
        val current = this.size()
        if (size <= current) {
            return PreallocationResult.UNCHANGED
        }
        return preallocate(path, fd, size)
    }

    override fun punchHole(
        offset: Long,
        length: Long,
    ): HolePunchResult {
        checkOpen()
        requireOffset(offset)
        requirePositiveLength(length)
        return punchHole(path, fd, offset, length)
    }

    override fun tryLock(
        kind: LockKind,
        offset: Long,
        length: Long,
    ): FileRangeLock? {
        checkOpen()
        requireOffset(offset)
        requireLength(length)
        return lockImpl(kind, offset, length, blocking = false)
    }

    override fun lock(
        kind: LockKind,
        offset: Long,
        length: Long,
    ): FileRangeLock {
        checkOpen()
        requireOffset(offset)
        requireLength(length)
        return lockImpl(kind, offset, length, blocking = true)
            ?: throw FilesystemException("Failed to acquire advisory lock for $path", path = path)
    }

    override fun mapReadOnly(
        offset: Long,
        length: Long,
    ): ReadableMemoryMappedRegion = mapPosix(offset, length, MemoryMapMode.READ_ONLY)

    override fun mapReadWrite(
        offset: Long,
        length: Long,
    ): MemoryMappedRegion = mapPosix(offset, length, MemoryMapMode.READ_WRITE)

    override fun mapPrivate(
        offset: Long,
        length: Long,
    ): MemoryMappedRegion = mapPosix(offset, length, MemoryMapMode.PRIVATE)

    override fun close() {
        if (lifecycle.isClosed) {
            return
        }
        if (posixClose(fd) != 0) {
            throw errnoException("close", path)
        }
        lifecycle.close()
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path)
    }

    private fun mapPosix(
        offset: Long,
        length: Long,
        mode: MemoryMapMode,
    ): MemoryMappedRegion {
        checkOpen()
        prepareFileMapping(this, offset, length, mode)
        return buildPosixMemoryMappedRegion(path, fd, offset, length, mode)
    }

    private fun lockImpl(
        kind: LockKind,
        offset: Long,
        length: Long,
        blocking: Boolean,
    ): FileRangeLock? =
        memScoped {
            val lock = alloc<platform.posix.flock>()
            lock.l_type =
                when (kind) {
                    LockKind.SHARED -> F_RDLCK.convert()
                    LockKind.EXCLUSIVE -> F_WRLCK.convert()
                }
            lock.l_whence = SEEK_SET.convert()
            lock.l_start = offset.convert()
            lock.l_len = length.convert()

            val command = if (blocking) F_SETLKW else F_SETLK
            val rc = fcntl(fd, command, lock.ptr)
            if (rc == 0) {
                return@memScoped PosixFileRangeLock(path, kind, offset, length, fd, lifecycle)
            }

            val err = errno
            if (!blocking && (err == EACCES || err == EAGAIN)) {
                return@memScoped null
            }
            throw errnoException(if (blocking) "fcntl-lock" else "fcntl-tryLock", path, err)
        }
}

private const val MAX_POSIX_MAPPED_SEGMENT_LENGTH: Long = Int.MAX_VALUE.toLong()

private data class PosixMappedSegment(
    val regionOffset: Long,
    val region: PosixMemoryMappedRegion,
)

private class PosixFileRangeLock(
    override val path: Path,
    override val kind: LockKind,
    override val offset: Long,
    override val length: Long,
    private val fd: Int,
    private val handleLifecycle: HandleLifecycleState,
) : FileRangeLock {
    private var released = false

    override fun release() {
        if (released || handleLifecycle.isClosed) {
            released = true
            return
        }
        memScoped {
            val lock = alloc<platform.posix.flock>()
            lock.l_type = F_UNLCK.convert()
            lock.l_whence = SEEK_SET.convert()
            lock.l_start = offset.convert()
            lock.l_len = length.convert()
            if (fcntl(fd, F_SETLK, lock.ptr) != 0) {
                throw errnoException("fcntl-unlock", path)
            }
        }
        released = true
    }
}

private class PosixMemoryMappedRegion(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val rawAddress: COpaquePointer,
    private val mappedLength: Long,
    private val windowOffset: Int,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedRegion, PosixDirectMemoryMappedRegion {
    private var unmapped = false
    private val base: CPointer<ByteVar> = rawAddress.reinterpret()

    override fun getByte(offset: Long): Byte {
        checkOpen()
        requireWindowOffset(length, offset)
        return pointer(offset)[0]
    }

    override fun setByte(
        offset: Long,
        value: Byte,
    ) {
        checkOpen()
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapping for $path"
        }
        requireWindowOffset(length, offset)
        pointer(offset)[0] = value
    }

    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        checkOpen()
        requireOffset(offset)
        requireSlice(destination.size, destinationOffset, byteCount)
        if (byteCount == 0) return 0
        if (offset >= length) return 0

        val toRead = minOf(byteCount.toLong(), length - offset).toInt()
        val pointer = pointer(offset)
        destination.usePinned {
            memcpy(it.addressOf(destinationOffset), pointer, toRead.convert())
        }
        return toRead
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        checkOpen()
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapping for $path"
        }
        requireOffset(offset)
        requireSlice(source.size, sourceOffset, byteCount)
        if (byteCount == 0) return 0
        if (offset >= length) return 0

        val toWrite = minOf(byteCount.toLong(), length - offset).toInt()
        val pointer = pointer(offset)
        source.usePinned {
            memcpy(pointer, it.addressOf(sourceOffset), toWrite.convert())
        }
        return toWrite
    }

    override fun window(
        offset: Long,
        length: Long,
    ): MemoryMappedWindow {
        lifecycle.checkOpen(path)
        val windowLength = mappedWindowLength(this.length, offset, length)
        return PosixMemoryMappedWindow(
            path = path,
            mode = mode,
            offset = this.offset + offset,
            length = windowLength,
            pointer = pointer(offset),
            lifecycle = lifecycle,
        )
    }

    override fun sync() {
        checkOpen()
        if (mode != MemoryMapMode.READ_WRITE) {
            return
        }
        if (msync(rawAddress, mappedLength.convert(), MS_SYNC) != 0) {
            throw errnoException("msync", path)
        }
    }

    override fun close() {
        lifecycle.close()
        if (unmapped) {
            return
        }
        unmapped = true
        if (munmap(rawAddress, mappedLength.convert()) != 0) {
            throw errnoException("munmap", path)
        }
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path)
    }

    override fun pointer(offset: Long): CPointer<ByteVar> {
        checkOpen()
        requireOffset(offset)
        require(offset <= length) {
            "offset $offset is past the end of mapped region with length $length"
        }
        val relativeOffset = offset.toInt()
        return (base + windowOffset + relativeOffset)
            ?: throw FilesystemException(
                "Failed to compute mapped pointer for $path at offset $offset",
                path = path,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = "mmap-direct-view",
            )
    }
}

private class PosixCompositeMemoryMappedRegion(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val segments: List<PosixMappedSegment>,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedRegion, PosixDirectMemoryMappedRegion {
    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path)
        requireWindowOffset(length, offset)
        val segment = posixSegmentAt(segments, offset)
        return segment.region.getByte(offset - segment.regionOffset)
    }

    override fun setByte(
        offset: Long,
        value: Byte,
    ) {
        lifecycle.checkOpen(path)
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapping for $path"
        }
        requireWindowOffset(length, offset)
        val segment = posixSegmentAt(segments, offset)
        segment.region.setByte(offset - segment.regionOffset, value)
    }

    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path)
        requireOffset(offset)
        requireSlice(destination.size, destinationOffset, byteCount)
        if (byteCount == 0) return 0
        if (offset >= length) return 0

        var currentOffset = offset
        var currentDestinationOffset = destinationOffset
        var remaining = minOf(byteCount.toLong(), length - offset).toInt()

        while (remaining > 0) {
            val segment = posixSegmentAt(segments, currentOffset)
            val segmentLocalOffset = currentOffset - segment.regionOffset
            val segmentRemaining = segment.region.length - segmentLocalOffset
            val chunk = minOf(remaining.toLong(), segmentRemaining).toInt()
            segment.region.readAt(segmentLocalOffset, destination, currentDestinationOffset, chunk)
            currentOffset += chunk.toLong()
            currentDestinationOffset += chunk
            remaining -= chunk
        }
        return currentDestinationOffset - destinationOffset
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path)
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapping for $path"
        }
        requireOffset(offset)
        requireSlice(source.size, sourceOffset, byteCount)
        if (byteCount == 0) return 0
        if (offset >= length) return 0

        var currentOffset = offset
        var currentSourceOffset = sourceOffset
        var remaining = minOf(byteCount.toLong(), length - offset).toInt()

        while (remaining > 0) {
            val segment = posixSegmentAt(segments, currentOffset)
            val segmentLocalOffset = currentOffset - segment.regionOffset
            val segmentRemaining = segment.region.length - segmentLocalOffset
            val chunk = minOf(remaining.toLong(), segmentRemaining).toInt()
            segment.region.writeAt(segmentLocalOffset, source, currentSourceOffset, chunk)
            currentOffset += chunk.toLong()
            currentSourceOffset += chunk
            remaining -= chunk
        }
        return currentSourceOffset - sourceOffset
    }

    override fun window(
        offset: Long,
        length: Long,
    ): MemoryMappedWindow {
        lifecycle.checkOpen(path)
        val windowLength = mappedWindowLength(this.length, offset, length)
        if (windowLength == 0L && offset == this.length) {
            return PosixCompositeMemoryMappedWindow(
                region = this,
                regionOffset = offset,
                length = 0L,
                lifecycle = lifecycle,
            )
        }
        val directSegment = posixSegmentForRange(segments, offset, windowLength)
        if (directSegment != null) {
            return directSegment.region.window(offset - directSegment.regionOffset, windowLength)
        }
        return PosixCompositeMemoryMappedWindow(
            region = this,
            regionOffset = offset,
            length = windowLength,
            lifecycle = lifecycle,
        )
    }

    override fun sync() {
        lifecycle.checkOpen(path)
        if (mode != MemoryMapMode.READ_WRITE) {
            return
        }
        segments.forEach { it.region.sync() }
    }

    override fun close() {
        if (!lifecycle.close()) {
            return
        }
        segments.forEach { it.region.close() }
    }

    override fun pointer(offset: Long): CPointer<ByteVar> {
        lifecycle.checkOpen(path)
        if (offset == length) {
            val tail = segments.lastOrNull() ?: throw FilesystemException(
                "Mapped region is empty for $path",
                path = path,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = "mmap-direct-view",
            )
            return tail.region.pointer(tail.region.length)
        }
        val segment = posixSegmentAt(segments, offset)
        return segment.region.pointer(offset - segment.regionOffset)
    }
}

private interface PosixDirectMemoryMappedRegion {
    fun pointer(offset: Long = 0L): CPointer<ByteVar>
}

fun ReadableMemoryMappedRegion.pointer(offset: Long = 0L): CPointer<ByteVar> =
    (this as? PosixDirectMemoryMappedRegion)?.pointer(offset)
        ?: window(offset, 1L).pointer()

private class PosixMemoryMappedWindow(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val pointer: CPointer<ByteVar>,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedWindow, PosixDirectMemoryMappedWindow {
    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path, "Mapped window")
        requireWindowOffset(length, offset)
        return pointer[requireIntMappedLength(offset, "mapped window offset")]
    }

    override fun setByte(
        offset: Long,
        value: Byte,
    ) {
        lifecycle.checkOpen(path, "Mapped window")
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapped window for $path"
        }
        requireWindowOffset(length, offset)
        pointer[requireIntMappedLength(offset, "mapped window offset")] = value
    }

    override fun readInto(
        destination: ByteArray,
        destinationOffset: Int,
        sourceOffset: Long,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path, "Mapped window")
        requireSlice(destination.size, destinationOffset, byteCount)
        requireWindowSlice(length, sourceOffset, byteCount)
        if (byteCount == 0) return 0

        destination.usePinned {
            memcpy(
                it.addressOf(destinationOffset),
                pointer + requireIntMappedLength(sourceOffset, "mapped window offset"),
                byteCount.convert(),
            )
        }
        return byteCount
    }

    override fun writeFrom(
        source: ByteArray,
        sourceOffset: Int,
        destinationOffset: Long,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path, "Mapped window")
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapped window for $path"
        }
        requireSlice(source.size, sourceOffset, byteCount)
        requireWindowSlice(length, destinationOffset, byteCount)
        if (byteCount == 0) return 0

        source.usePinned {
            memcpy(
                pointer + requireIntMappedLength(destinationOffset, "mapped window offset"),
                it.addressOf(sourceOffset),
                byteCount.convert(),
            )
        }
        return byteCount
    }

    override fun pointer(offset: Long): CPointer<ByteVar> {
        lifecycle.checkOpen(path, "Mapped window")
        requireOffset(offset)
        require(offset <= length) {
            "offset $offset is past the end of mapped window with length $length"
        }
        val shifted = pointer + requireIntMappedLength(offset, "mapped window offset")
        return shifted ?: throw FilesystemException(
            "Failed to compute mapped pointer for $path at offset $offset",
            path = path,
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = "mmap-direct-view",
        )
    }
}

private class PosixCompositeMemoryMappedWindow(
    private val region: MemoryMappedRegion,
    private val regionOffset: Long,
    override val length: Long,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedWindow {
    override val path: Path
        get() = region.path

    override val mode: MemoryMapMode
        get() = region.mode

    override val offset: Long
        get() = region.offset + regionOffset

    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path, "Mapped window")
        requireWindowOffset(length, offset)
        return region.getByte(regionOffset + offset)
    }

    override fun setByte(
        offset: Long,
        value: Byte,
    ) {
        lifecycle.checkOpen(path, "Mapped window")
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapped window for $path"
        }
        requireWindowOffset(length, offset)
        region.setByte(regionOffset + offset, value)
    }

    override fun readInto(
        destination: ByteArray,
        destinationOffset: Int,
        sourceOffset: Long,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path, "Mapped window")
        requireSlice(destination.size, destinationOffset, byteCount)
        requireWindowSlice(length, sourceOffset, byteCount)
        if (byteCount == 0) return 0
        return region.readInto(destination, destinationOffset, regionOffset + sourceOffset, byteCount)
    }

    override fun writeFrom(
        source: ByteArray,
        sourceOffset: Int,
        destinationOffset: Long,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path, "Mapped window")
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapped window for $path"
        }
        requireSlice(source.size, sourceOffset, byteCount)
        requireWindowSlice(length, destinationOffset, byteCount)
        if (byteCount == 0) return 0
        return region.writeFrom(source, sourceOffset, regionOffset + destinationOffset, byteCount)
    }
}

private interface PosixDirectMemoryMappedWindow {
    fun pointer(offset: Long = 0L): CPointer<ByteVar>
}

fun ReadableMemoryMappedWindow.pointer(offset: Long = 0L): CPointer<ByteVar> =
    (this as? PosixDirectMemoryMappedWindow)?.pointer(offset)
        ?: throw FilesystemException(
            "Mapped window does not expose a direct pointer for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "mmap-direct-view",
        )

private fun buildPosixMemoryMappedRegion(
    path: Path,
    fd: Int,
    offset: Long,
    length: Long,
    mode: MemoryMapMode,
    maxSegmentLength: Long = MAX_POSIX_MAPPED_SEGMENT_LENGTH,
): MemoryMappedRegion {
    requirePositiveLength(maxSegmentLength)
    val lifecycle = MemoryMapLifecycleState()
    val pageSize = getpagesize().toLong().coerceAtLeast(4096L)
    val prot =
        PROT_READ or
            if (mode == MemoryMapMode.READ_ONLY) {
                0
            } else {
                PROT_WRITE
            }
    val flags =
        when (mode) {
            MemoryMapMode.PRIVATE -> MAP_PRIVATE
            MemoryMapMode.READ_ONLY,
            MemoryMapMode.READ_WRITE,
                -> MAP_SHARED
        }

    val segments = ArrayList<PosixMappedSegment>()
    var regionOffset = 0L
    var nextFileOffset = offset
    var remaining = length

    try {
        while (remaining > 0L) {
            val alignedOffset = (nextFileOffset / pageSize) * pageSize
            val windowOffset = requireIntMappedLength(nextFileOffset - alignedOffset, "mapped window offset")
            val segmentCapacity = maxSegmentLength - windowOffset.toLong()
            require(segmentCapacity > 0L) {
                "maxSegmentLength $maxSegmentLength is too small for aligned mapped window offset $windowOffset"
            }
            val segmentLength = minOf(remaining, segmentCapacity)
            val mappedLength = segmentLength + windowOffset.toLong()
            val raw = mmap(null, mappedLength.convert(), prot, flags, fd, alignedOffset.convert())
            if (raw == MAP_FAILED || raw == null) {
                throw errnoException("mmap", path)
            }
            segments +=
                PosixMappedSegment(
                    regionOffset = regionOffset,
                    region =
                        PosixMemoryMappedRegion(
                            path = path,
                            mode = mode,
                            offset = nextFileOffset,
                            length = segmentLength,
                            rawAddress = raw,
                            mappedLength = mappedLength,
                            windowOffset = windowOffset,
                            lifecycle = lifecycle,
                        ),
                )
            nextFileOffset += segmentLength
            regionOffset += segmentLength
            remaining -= segmentLength
        }
    } catch (e: Throwable) {
        segments.forEach { runCatching { it.region.close() } }
        throw e
    }

    return if (segments.size == 1) {
        segments.single().region
    } else {
        PosixCompositeMemoryMappedRegion(
            path = path,
            mode = mode,
            offset = offset,
            length = length,
            segments = segments,
            lifecycle = lifecycle,
        )
    }
}

internal fun mapPosixForTesting(
    handle: FileHandle,
    offset: Long,
    length: Long,
    mode: MemoryMapMode,
    maxSegmentLength: Long,
): MemoryMappedRegion {
    requireOffset(offset)
    requirePositiveLength(length)
    requirePositiveLength(maxSegmentLength)
    val posixHandle =
        handle as? PosixFileHandle
            ?: throw IllegalArgumentException("Expected POSIX file handle, got ${handle::class.qualifiedName}")
    return buildPosixMemoryMappedRegion(posixHandle.path, posixHandle.fd, offset, length, mode, maxSegmentLength)
}

internal fun posixCompositeSegmentLengthForTesting(): Long = getpagesize().toLong().coerceAtLeast(4096L) + 4096L

private fun posixSegmentAt(
    segments: List<PosixMappedSegment>,
    offset: Long,
): PosixMappedSegment {
    require(offset >= 0L) {
        "offset must be >= 0, got $offset"
    }
    return segments.firstOrNull { offset < it.regionOffset + it.region.length }
        ?: throw FilesystemException(
            "offset $offset is past the end of segmented mapped region",
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = "mmap",
        )
}

private fun posixSegmentForRange(
    segments: List<PosixMappedSegment>,
    offset: Long,
    length: Long,
): PosixMappedSegment? {
    val segment = posixSegmentAt(segments, offset)
    return if (offset + length <= segment.regionOffset + segment.region.length) {
        segment
    } else {
        null
    }
}

internal fun entryTypeOf(stat: PosixStat): EntryType =
    when (stat.st_mode.toInt() and S_IFMT) {
        S_IFREG -> EntryType.FILE
        S_IFDIR -> EntryType.DIRECTORY
        S_IFLNK -> EntryType.SYMLINK
        else -> EntryType.OTHER
    }

internal fun resizeOnlyPreallocate(
    path: Path,
    fd: Int,
    size: Long,
): PreallocationResult {
    if (ftruncate(fd, size.convert()) != 0) {
        throw errnoException("ftruncate-preallocate", path)
    }
    return PreallocationResult.RESIZED_ONLY
}

internal fun errnoException(
    operation: String,
    path: Path,
    explicitErrno: Int = errno,
): FilesystemException {
    val message = strerror(explicitErrno)?.toKString() ?: "errno=$explicitErrno"
    return FilesystemException(
        "$operation failed for $path: $message",
        path = path,
        code = filesystemErrorCodeForErrno(explicitErrno),
        operation = operation,
    )
}

private fun randomHexToken(): String = Random.nextLong().toULong().toString(16).padStart(16, '0')

private fun filesystemErrorCodeForErrno(errno: Int): FilesystemErrorCode =
    when (errno) {
        ENOENT -> FilesystemErrorCode.NOT_FOUND
        EEXIST -> FilesystemErrorCode.ALREADY_EXISTS
        ENOTDIR -> FilesystemErrorCode.NOT_DIRECTORY
        EISDIR -> FilesystemErrorCode.IS_DIRECTORY
        ENOTEMPTY -> FilesystemErrorCode.DIRECTORY_NOT_EMPTY
        EACCES, EPERM -> FilesystemErrorCode.ACCESS_DENIED
        EAGAIN -> FilesystemErrorCode.WOULD_BLOCK
        EINVAL -> FilesystemErrorCode.INVALID_ARGUMENT
        EXDEV -> FilesystemErrorCode.CROSS_DEVICE
        ENOSPC -> FilesystemErrorCode.OUT_OF_SPACE
        ENOTSUP, EOPNOTSUPP, ENOSYS -> FilesystemErrorCode.UNSUPPORTED
        else -> FilesystemErrorCode.IO
    }
