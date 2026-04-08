package one.wabbit.filesystem

import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock as JvmChannelLock
import java.nio.channels.OverlappingFileLockException
import java.nio.channels.NonReadableChannelException
import java.nio.channels.NonWritableChannelException
import java.nio.file.CopyOption
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException as JvmPathException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.channels.ClosedChannelException
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import kotlinx.io.files.Path
import kotlin.time.Instant

internal class JvmFilesystemDelegate(
    private val capabilities: FilesystemCapabilities,
) {
    fun capabilities(): FilesystemCapabilities = capabilities

    fun open(
        path: Path,
        options: OpenOptions,
    ): FileHandle =
        jvmFilesystem(path, "open") {
            val openOptions: Set<StandardOpenOption> =
                buildSet {
                    if (options.read) add(StandardOpenOption.READ)
                    if (options.write) add(StandardOpenOption.WRITE)
                    if (options.create) add(StandardOpenOption.CREATE)
                    if (options.createNew) add(StandardOpenOption.CREATE_NEW)
                    if (options.truncateExisting) add(StandardOpenOption.TRUNCATE_EXISTING)
                }

            val channel = FileChannel.open(nioPathOf(path), openOptions)
            JvmFileHandle(path, channel)
        }

    fun stat(
        path: Path,
        followSymlinks: Boolean,
    ): FileMetadata {
        return try {
            val attributes =
                Files.readAttributes(
                    nioPathOf(path),
                    BasicFileAttributes::class.java,
                    *linkOptions(followSymlinks),
                )
            attributes.toFileMetadata(path)
        } catch (e: Exception) {
            if (isMissingStatException(e)) {
                return FileMetadata.missing(path)
            }
            throw jvmFilesystemException("stat", path, e)
        }
    }

    fun createDirectory(path: Path) {
        jvmFilesystem(path, "mkdir") {
            try {
                Files.createDirectory(nioPathOf(path))
            } catch (e: FileAlreadyExistsException) {
                if (!Files.isDirectory(nioPathOf(path))) {
                    throw FilesystemException(
                        "Path already exists and is not a directory: $path",
                        path = path,
                        code = FilesystemErrorCode.ALREADY_EXISTS,
                        operation = "mkdir",
                        cause = e,
                    )
                }
            }
        }
    }

    fun list(path: Path): List<Path> =
        jvmFilesystem(path, "list") {
            val directory = nioPathOf(path)
            val stream = Files.list(directory)
            try {
                stream.iterator()
                    .asSequence()
                    .map { Path(it.toString()) }
                    .toList()
                    .sortedBy { it.toString() }
            } finally {
                stream.close()
            }
        }

    fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
    ): Path =
        jvmFilesystem(directory, "create-temp") {
            Path(Files.createTempFile(nioPathOf(directory), prefix, suffix).toString())
        }

    fun move(
        source: Path,
        target: Path,
        replaceExisting: Boolean,
        atomic: Boolean,
    ) {
        jvmFilesystem(source, if (atomic) "rename-atomic" else "rename") {
            val options: List<CopyOption> =
                buildList {
                    if (replaceExisting) add(StandardCopyOption.REPLACE_EXISTING)
                    if (atomic) add(StandardCopyOption.ATOMIC_MOVE)
                }

            Files.move(nioPathOf(source), nioPathOf(target), *options.toTypedArray())
        }
    }

    fun syncDirectory(path: Path) {
        if (capabilities.directorySync == CapabilitySupport.UNSUPPORTED) {
            throw FilesystemException(
                "Directory sync is not supported on this JVM host for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = "sync-directory",
            )
        }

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

        jvmFilesystem(path, "sync-directory") {
            FileChannel.open(nioPathOf(path), StandardOpenOption.READ).use { channel ->
                channel.force(true)
            }
        }
    }

    fun deleteLeaf(
        path: Path,
        ignoreMissing: Boolean,
    ) {
        jvmFilesystem(path, "delete") {
            if (ignoreMissing) {
                Files.deleteIfExists(nioPathOf(path))
            } else {
                Files.delete(nioPathOf(path))
            }
        }
    }
}

private class JvmFileHandle(
    override val path: Path,
    internal val channel: FileChannel,
    private val lifecycle: HandleLifecycleState = HandleLifecycleState(),
) : FileHandle {
    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        requireOffset(offset)
        requireSlice(destination.size, destinationOffset, byteCount)
        if (byteCount == 0) return 0

        return jvmFilesystem(path, "pread") {
            val buffer = ByteBuffer.wrap(destination, destinationOffset, byteCount)
            val read = channel.read(buffer, offset)
            if (read < 0) 0 else read
        }
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        requireOffset(offset)
        requireSlice(source.size, sourceOffset, byteCount)
        if (byteCount == 0) return 0

        return jvmFilesystem(path, "pwrite") {
            val buffer = ByteBuffer.wrap(source, sourceOffset, byteCount)
            channel.write(buffer, offset)
        }
    }

    override fun size(): Long = jvmFilesystem(path, "size") { channel.size() }

    override fun truncate(size: Long) {
        requireOffset(size)
        jvmFilesystem(path, "truncate") {
            channel.truncate(size)
        }
    }

    override fun sync(mode: SyncMode) {
        jvmFilesystem(path, if (mode == SyncMode.DATA) "fdatasync" else "fsync") {
            channel.force(mode == SyncMode.FULL)
        }
    }

    override fun preallocate(size: Long): PreallocationResult {
        requireOffset(size)
        return jvmFilesystem(path, "preallocate") {
            val current = channel.size()
            if (size <= current) {
                return@jvmFilesystem PreallocationResult.UNCHANGED
            }
            val oneByte = ByteBuffer.wrap(byteArrayOf(0))
            channel.write(oneByte, size - 1)
            PreallocationResult.RESIZED_ONLY
        }
    }

    override fun punchHole(
        offset: Long,
        length: Long,
    ): HolePunchResult {
        requireOffset(offset)
        requirePositiveLength(length)
        return HolePunchResult.UNSUPPORTED
    }

    override fun tryLock(
        kind: LockKind,
        offset: Long,
        length: Long,
    ): FileRangeLock? {
        requireOffset(offset)
        requireLength(length)
        val jvmLength = lockLength(offset, length)
        val lock =
            try {
                channel.tryLock(offset, jvmLength, kind == LockKind.SHARED)
            } catch (_: OverlappingFileLockException) {
                null
            } catch (e: Exception) {
                throw jvmFilesystemException("tryLock", path, e)
            } ?: return null
        return JvmFileRangeLock(path, kind, offset, length, lock, lifecycle)
    }

    override fun lock(
        kind: LockKind,
        offset: Long,
        length: Long,
    ): FileRangeLock {
        requireOffset(offset)
        requireLength(length)
        val jvmLength = lockLength(offset, length)
        val lock =
            try {
                channel.lock(offset, jvmLength, kind == LockKind.SHARED)
            } catch (e: OverlappingFileLockException) {
                throw FilesystemException(
                    "Overlapping advisory lock already held in this JVM for $path",
                    path = path,
                    code = FilesystemErrorCode.WOULD_BLOCK,
                    operation = "lock",
                    cause = e,
                )
            } catch (e: Exception) {
                throw jvmFilesystemException("lock", path, e)
            }
        return JvmFileRangeLock(path, kind, offset, length, lock, lifecycle)
    }

    override fun mapReadOnly(
        offset: Long,
        length: Long,
    ): ReadableMemoryMappedRegion = mapJvm(offset, length, MemoryMapMode.READ_ONLY)

    override fun mapReadWrite(
        offset: Long,
        length: Long,
    ): MemoryMappedRegion = mapJvm(offset, length, MemoryMapMode.READ_WRITE)

    override fun mapPrivate(
        offset: Long,
        length: Long,
    ): MemoryMappedRegion = mapJvm(offset, length, MemoryMapMode.PRIVATE)

    override fun close() {
        jvmFilesystem(path, "close") {
            channel.close()
            lifecycle.close()
        }
    }

    private fun mapJvm(
        offset: Long,
        length: Long,
        mode: MemoryMapMode,
    ): MemoryMappedRegion {
        prepareFileMapping(this, offset, length, mode)
        return jvmFilesystem(path, "mmap") {
            buildJvmMemoryMappedRegion(path, channel, offset, length, mode)
        }
    }
}

private class JvmFileRangeLock(
    override val path: Path,
    override val kind: LockKind,
    override val offset: Long,
    override val length: Long,
    private val lock: JvmChannelLock,
    private val handleLifecycle: HandleLifecycleState,
) : FileRangeLock {
    private var released = false

    override fun release() {
        if (released || handleLifecycle.isClosed) {
            released = true
            return
        }
        jvmFilesystem(path, "unlock") {
            if (lock.isValid) {
                lock.release()
            }
            released = true
        }
    }
}

private const val MAX_JVM_MAPPED_SEGMENT_LENGTH: Long = Int.MAX_VALUE.toLong()

private data class JvmMappedSegment(
    val regionOffset: Long,
    val region: JvmSingleMemoryMappedRegion,
)

private interface JvmDirectMemoryMappedRegion {
    fun byteBuffer(
        offset: Long,
        length: Long,
    ): ByteBuffer
}

private interface JvmDirectMemoryMappedWindow {
    fun byteBuffer(): ByteBuffer
}

internal fun interface JvmMappedBufferCleaner {
    fun clean(buffer: MappedByteBuffer)
}

private val JVM_MAPPED_BUFFER_CLEANER: JvmMappedBufferCleaner? by lazy(::loadJvmMappedBufferCleaner)

private fun loadJvmMappedBufferCleaner(): JvmMappedBufferCleaner? =
    try {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafeField = unsafeClass.getDeclaredField("theUnsafe")
        theUnsafeField.isAccessible = true
        val unsafe = theUnsafeField.get(null)
        val invokeCleaner = unsafeClass.getMethod("invokeCleaner", ByteBuffer::class.java)
        JvmMappedBufferCleaner { buffer ->
            try {
                invokeCleaner.invoke(unsafe, buffer)
            } catch (e: InvocationTargetException) {
                val cause = e.cause
                when (cause) {
                    is RuntimeException -> throw cause
                    is Error -> throw cause
                    null -> throw e
                    else -> throw RuntimeException(cause)
                }
            }
        }
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: LinkageError) {
        null
    }

private class JvmSingleMemoryMappedRegion(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val buffer: MappedByteBuffer,
    private val lifecycle: MemoryMapLifecycleState,
    private val cleaner: JvmMappedBufferCleaner?,
) : MemoryMappedRegion, JvmDirectMemoryMappedRegion {
    private var unmapped: Boolean = false

    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path)
        requireWindowOffset(length, offset)
        return buffer.get(requireIntMappedLength(offset, "mapped byte offset"))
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
        buffer.put(requireIntMappedLength(offset, "mapped byte offset"), value)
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

        val toRead = minOf(byteCount.toLong(), length - offset).toInt()
        val duplicate = buffer.duplicate()
        duplicate.position(offset.toInt())
        duplicate.get(destination, destinationOffset, toRead)
        return toRead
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

        val toWrite = minOf(byteCount.toLong(), length - offset).toInt()
        val duplicate = buffer.duplicate()
        duplicate.position(offset.toInt())
        duplicate.put(source, sourceOffset, toWrite)
        return toWrite
    }

    override fun window(
        offset: Long,
        length: Long,
    ): MemoryMappedWindow {
        lifecycle.checkOpen(path)
        val sliceLength = mappedWindowLength(this.length, offset, length)
        val sliceLengthInt = requireIntMappedLength(sliceLength, "mapped window length")
        val duplicate = buffer.duplicate()
        duplicate.position(offset.toInt())
        duplicate.limit(offset.toInt() + sliceLengthInt)
        return JvmMemoryMappedWindow(
            path = path,
            mode = mode,
            offset = this.offset + offset,
            length = sliceLength,
            buffer = duplicate.slice(),
            lifecycle = lifecycle,
        )
    }

    override fun sync() {
        lifecycle.checkOpen(path)
        if (mode == MemoryMapMode.READ_WRITE) {
            buffer.force()
        }
    }

    override fun close() {
        if (lifecycle.close()) {
            unmap()
        }
    }

    override fun byteBuffer(
        offset: Long,
        length: Long,
    ): ByteBuffer {
        lifecycle.checkOpen(path)
        return window(offset, length).asByteBuffer()
    }

    fun unmap() {
        if (unmapped) {
            return
        }
        unmapped = true
        cleaner?.clean(buffer)
    }
}

private class JvmCompositeMemoryMappedRegion(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val segments: List<JvmMappedSegment>,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedRegion, JvmDirectMemoryMappedRegion {
    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path)
        requireWindowOffset(length, offset)
        val segment = jvmSegmentAt(segments, offset)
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
        val segment = jvmSegmentAt(segments, offset)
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
            val segment = jvmSegmentAt(segments, currentOffset)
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
            val segment = jvmSegmentAt(segments, currentOffset)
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
            return JvmCompositeMemoryMappedWindow(
                region = this,
                regionOffset = offset,
                length = 0L,
                lifecycle = lifecycle,
            )
        }
        val directSegment = jvmSegmentForRange(segments, offset, windowLength)
        if (directSegment != null) {
            return directSegment.region.window(offset - directSegment.regionOffset, windowLength)
        }
        return JvmCompositeMemoryMappedWindow(
            region = this,
            regionOffset = offset,
            length = windowLength,
            lifecycle = lifecycle,
        )
    }

    override fun sync() {
        lifecycle.checkOpen(path)
        if (mode == MemoryMapMode.READ_WRITE) {
            segments.forEach { it.region.sync() }
        }
    }

    override fun close() {
        if (lifecycle.close()) {
            segments.forEach { it.region.unmap() }
        }
    }

    override fun byteBuffer(
        offset: Long,
        length: Long,
    ): ByteBuffer {
        lifecycle.checkOpen(path)
        val directSegment = jvmSegmentForRange(segments, offset, length)
            ?: throw FilesystemException(
                "Mapped slice does not expose a direct ByteBuffer for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = "mmap-direct-view",
            )
        return directSegment.region.byteBuffer(offset - directSegment.regionOffset, length)
    }
}

private class JvmCompositeMemoryMappedWindow(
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

private class JvmMemoryMappedWindow(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val buffer: ByteBuffer,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedWindow, JvmDirectMemoryMappedWindow {
    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path, "Mapped window")
        requireWindowOffset(length, offset)
        return buffer.get(requireIntMappedLength(offset, "mapped window offset"))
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
        buffer.put(requireIntMappedLength(offset, "mapped window offset"), value)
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

        val duplicate = buffer.duplicate()
        duplicate.position(requireIntMappedLength(sourceOffset, "mapped window offset"))
        duplicate.get(destination, destinationOffset, byteCount)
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

        val duplicate = buffer.duplicate()
        duplicate.position(requireIntMappedLength(destinationOffset, "mapped window offset"))
        duplicate.put(source, sourceOffset, byteCount)
        return byteCount
    }

    override fun byteBuffer(): ByteBuffer {
        lifecycle.checkOpen(path, "Mapped window")
        return buffer.duplicate()
    }
}

fun ReadableMemoryMappedRegion.asByteBuffer(
    offset: Long = 0L,
    length: Long = this.length - offset,
): ByteBuffer =
    (this as? JvmDirectMemoryMappedRegion)?.byteBuffer(offset, length)
        ?: window(offset, length).asByteBuffer()

fun ReadableMemoryMappedWindow.asByteBuffer(): ByteBuffer =
    (this as? JvmDirectMemoryMappedWindow)?.byteBuffer()
        ?: throw FilesystemException(
            "Mapped window does not expose a direct ByteBuffer for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "mmap-direct-view",
        )

private fun buildJvmMemoryMappedRegion(
    path: Path,
    channel: FileChannel,
    offset: Long,
    length: Long,
    mode: MemoryMapMode,
    maxSegmentLength: Long = MAX_JVM_MAPPED_SEGMENT_LENGTH,
    cleaner: JvmMappedBufferCleaner? = JVM_MAPPED_BUFFER_CLEANER,
): MemoryMappedRegion {
    requirePositiveLength(maxSegmentLength)
    val lifecycle = MemoryMapLifecycleState()
    val mappedSegments = ArrayList<JvmMappedSegment>()
    var regionOffset = 0L
    var nextFileOffset = offset
    var remaining = length

    while (remaining > 0L) {
        val segmentLength = minOf(remaining, maxSegmentLength)
        val mapped =
            channel.map(
                when (mode) {
                    MemoryMapMode.READ_ONLY -> FileChannel.MapMode.READ_ONLY
                    MemoryMapMode.READ_WRITE -> FileChannel.MapMode.READ_WRITE
                    MemoryMapMode.PRIVATE -> FileChannel.MapMode.PRIVATE
                },
                nextFileOffset,
                segmentLength,
            )
        mappedSegments +=
            JvmMappedSegment(
                regionOffset = regionOffset,
                region =
                    JvmSingleMemoryMappedRegion(
                        path = path,
                        mode = mode,
                        offset = nextFileOffset,
                        length = segmentLength,
                        buffer = mapped,
                        lifecycle = lifecycle,
                        cleaner = cleaner,
                    ),
            )
        nextFileOffset += segmentLength
        regionOffset += segmentLength
        remaining -= segmentLength
    }

    return if (mappedSegments.size == 1) {
        mappedSegments.single().region
    } else {
        JvmCompositeMemoryMappedRegion(
            path = path,
            mode = mode,
            offset = offset,
            length = length,
            segments = mappedSegments,
            lifecycle = lifecycle,
        )
    }
}

internal fun mapJvmForTesting(
    handle: FileHandle,
    offset: Long,
    length: Long,
    mode: MemoryMapMode,
    maxSegmentLength: Long,
    cleaner: JvmMappedBufferCleaner? = JVM_MAPPED_BUFFER_CLEANER,
): MemoryMappedRegion {
    requireOffset(offset)
    requirePositiveLength(length)
    requirePositiveLength(maxSegmentLength)
    val jvmHandle =
        handle as? JvmFileHandle
            ?: throw IllegalArgumentException("Expected JVM file handle, got ${handle::class.qualifiedName}")
    return buildJvmMemoryMappedRegion(jvmHandle.path, jvmHandle.channel, offset, length, mode, maxSegmentLength, cleaner)
}

private fun jvmSegmentAt(
    segments: List<JvmMappedSegment>,
    offset: Long,
): JvmMappedSegment {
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

private fun jvmSegmentForRange(
    segments: List<JvmMappedSegment>,
    offset: Long,
    length: Long,
): JvmMappedSegment? {
    val segment = jvmSegmentAt(segments, offset)
    return if (offset + length <= segment.regionOffset + segment.region.length) {
        segment
    } else {
        null
    }
}

private fun nioPathOf(path: Path): java.nio.file.Path = Paths.get(path.toString())

private fun linkOptions(followSymlinks: Boolean): Array<LinkOption> =
    if (followSymlinks) {
        emptyArray()
    } else {
        arrayOf(LinkOption.NOFOLLOW_LINKS)
    }

private fun BasicFileAttributes.toFileMetadata(path: Path): FileMetadata =
    run {
        val type =
            when {
                isRegularFile -> EntryType.FILE
                isDirectory -> EntryType.DIRECTORY
                isSymbolicLink -> EntryType.SYMLINK
                else -> EntryType.OTHER
            }
        FileMetadata(
            path = path,
            type = type,
            size = logicalMetadataSize(type, size()),
            createdAt = creationTime().toInstantOrNull(),
            modifiedAt = lastModifiedTime().toInstantOrNull(),
            accessedAt = lastAccessTime().toInstantOrNull(),
        )
    }

private fun java.nio.file.attribute.FileTime.toInstantOrNull(): Instant? =
    runCatching { Instant.fromEpochMilliseconds(toMillis()) }.getOrNull()

private fun lockLength(
    offset: Long,
    length: Long,
): Long =
    if (length == 0L) {
        Long.MAX_VALUE - offset
    } else {
        length
    }

internal fun desktopJvmFilesystemCapabilities(
    osName: String = System.getProperty("os.name") ?: "unknown",
): FilesystemCapabilities =
    FilesystemCapabilities(
        dataOnlySync = CapabilitySupport.EMULATED,
        fullSync = CapabilitySupport.SUPPORTED,
        directorySync =
            if (osName.startsWith("Windows", ignoreCase = true)) {
                CapabilitySupport.UNSUPPORTED
            } else {
                CapabilitySupport.EMULATED
            },
        atomicReplace = CapabilitySupport.EMULATED,
        replaceDurability =
            if (osName.startsWith("Windows", ignoreCase = true)) {
                ReplaceDurability.NO_DIRECTORY_DURABILITY
            } else {
                ReplaceDurability.FULLY_DURABLE
            },
        preallocation = CapabilitySupport.EMULATED,
        holePunching = CapabilitySupport.UNSUPPORTED,
        rangeLocks = CapabilitySupport.SUPPORTED,
        memoryMap = CapabilitySupport.SUPPORTED,
        directMappedViews = CapabilitySupport.SUPPORTED,
        creationTimestamp = CapabilitySupport.SUPPORTED,
    )

internal val ANDROID_FILESYSTEM_CAPABILITIES =
    FilesystemCapabilities(
        dataOnlySync = CapabilitySupport.EMULATED,
        fullSync = CapabilitySupport.SUPPORTED,
        directorySync = CapabilitySupport.UNSUPPORTED,
        atomicReplace = CapabilitySupport.EMULATED,
        replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
        preallocation = CapabilitySupport.EMULATED,
        holePunching = CapabilitySupport.UNSUPPORTED,
        rangeLocks = CapabilitySupport.SUPPORTED,
        memoryMap = CapabilitySupport.SUPPORTED,
        directMappedViews = CapabilitySupport.SUPPORTED,
        creationTimestamp = CapabilitySupport.SUPPORTED,
    )

private inline fun <T> jvmFilesystem(
    path: Path,
    operation: String,
    block: () -> T,
): T =
    try {
        block()
    } catch (e: FilesystemException) {
        throw e
    } catch (e: Exception) {
        throw jvmFilesystemException(operation, path, e)
    }

private fun jvmFilesystemException(
    operation: String,
    path: Path,
    cause: Exception,
): FilesystemException {
    val code = jvmFilesystemErrorCode(cause)

    val detail = cause.message?.takeIf { it.isNotBlank() } ?: cause::class.simpleName ?: "unknown error"
    return FilesystemException(
        "$operation failed for $path: $detail",
        path = path,
        code = code,
        operation = operation,
        cause = cause,
    )
}

internal fun jvmFilesystemErrorCode(cause: Exception): FilesystemErrorCode =
    when (cause) {
        is NoSuchFileException -> FilesystemErrorCode.NOT_FOUND
        is FileAlreadyExistsException -> FilesystemErrorCode.ALREADY_EXISTS
        is DirectoryNotEmptyException -> FilesystemErrorCode.DIRECTORY_NOT_EMPTY
        is AccessDeniedException -> FilesystemErrorCode.ACCESS_DENIED
        is AtomicMoveNotSupportedException -> atomicMoveErrorCode(cause)
        is OverlappingFileLockException -> FilesystemErrorCode.WOULD_BLOCK
        is NonReadableChannelException,
        is NonWritableChannelException,
            -> FilesystemErrorCode.ACCESS_DENIED
        is IllegalArgumentException -> FilesystemErrorCode.INVALID_ARGUMENT
        is UnsupportedOperationException -> FilesystemErrorCode.UNSUPPORTED
        is ClosedChannelException -> FilesystemErrorCode.IO
        is IOException,
        is JvmPathException,
            -> filesystemCodeFromPathException(cause)
        else -> FilesystemErrorCode.UNKNOWN
    }

private fun filesystemCodeFromPathException(cause: Exception): FilesystemErrorCode =
    when (cause) {
        is NoSuchFileException -> FilesystemErrorCode.NOT_FOUND
        is FileAlreadyExistsException -> FilesystemErrorCode.ALREADY_EXISTS
        is DirectoryNotEmptyException -> FilesystemErrorCode.DIRECTORY_NOT_EMPTY
        is AccessDeniedException -> FilesystemErrorCode.ACCESS_DENIED
        is AtomicMoveNotSupportedException -> atomicMoveErrorCode(cause)
        is JvmPathException ->
            when {
                cause.reason?.contains("not a directory", ignoreCase = true) == true ->
                    FilesystemErrorCode.NOT_DIRECTORY
                cause.reason?.contains("is a directory", ignoreCase = true) == true ->
                    FilesystemErrorCode.IS_DIRECTORY
                else -> FilesystemErrorCode.IO
            }
        else -> FilesystemErrorCode.IO
    }

private fun isMissingStatException(cause: Exception): Boolean =
    when (cause) {
        is NoSuchFileException,
        is NotDirectoryException,
            -> true
        is JvmPathException ->
            cause.reason?.contains("not a directory", ignoreCase = true) == true
        else -> false
    }

private fun atomicMoveErrorCode(cause: AtomicMoveNotSupportedException): FilesystemErrorCode =
    if (isCrossDeviceAtomicMoveReason(cause.reason)) {
        FilesystemErrorCode.CROSS_DEVICE
    } else {
        FilesystemErrorCode.UNSUPPORTED
    }

private fun isCrossDeviceAtomicMoveReason(reason: String?): Boolean {
    val normalized = reason?.trim()?.lowercase() ?: return false
    return "cross-device" in normalized ||
        "cross device" in normalized ||
        "different file system" in normalized ||
        "different filesystem" in normalized ||
        "exdev" in normalized
}
