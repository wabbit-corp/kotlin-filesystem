package one.wabbit.filesystem

import kotlinx.io.files.Path
import kotlin.time.Instant

enum class EntryType {
    FILE,
    DIRECTORY,
    SYMLINK,
    OTHER,
    MISSING,
}

enum class SyncMode {
    DATA,
    FULL,
}

enum class PreallocationResult {
    UNCHANGED,
    PREALLOCATED,
    RESIZED_ONLY,
    UNSUPPORTED,
}

enum class HolePunchResult {
    PUNCHED,
    ZEROED_ONLY,
    UNSUPPORTED,
}

enum class LockKind {
    SHARED,
    EXCLUSIVE,
}

enum class MemoryMapMode {
    READ_ONLY,
    READ_WRITE,
    PRIVATE,
}

enum class CapabilitySupport {
    SUPPORTED,
    EMULATED,
    UNSUPPORTED,
}

enum class ReplaceDurability {
    FULLY_DURABLE,
    NO_DIRECTORY_DURABILITY,
    UNSUPPORTED,
}

enum class FilesystemErrorCode {
    NOT_FOUND,
    ALREADY_EXISTS,
    NOT_DIRECTORY,
    IS_DIRECTORY,
    DIRECTORY_NOT_EMPTY,
    ACCESS_DENIED,
    WOULD_BLOCK,
    INVALID_ARGUMENT,
    UNSUPPORTED,
    CROSS_DEVICE,
    OUT_OF_SPACE,
    IO,
    UNKNOWN,
}

data class FilesystemCapabilities(
    val dataOnlySync: CapabilitySupport,
    val fullSync: CapabilitySupport,
    val directorySync: CapabilitySupport,
    val atomicReplace: CapabilitySupport,
    val replaceDurability: ReplaceDurability,
    val preallocation: CapabilitySupport,
    val holePunching: CapabilitySupport,
    val rangeLocks: CapabilitySupport,
    val memoryMap: CapabilitySupport,
    val directMappedViews: CapabilitySupport,
    val creationTimestamp: CapabilitySupport,
)

data class FileMetadata(
    val path: Path,
    val type: EntryType,
    val size: Long? = null,
    val createdAt: Instant? = null,
    val modifiedAt: Instant? = null,
    val accessedAt: Instant? = null,
) {
    val exists: Boolean
        get() = type != EntryType.MISSING

    val isRegularFile: Boolean
        get() = type == EntryType.FILE

    val isDirectory: Boolean
        get() = type == EntryType.DIRECTORY

    val isSymbolicLink: Boolean
        get() = type == EntryType.SYMLINK

    companion object {
        fun missing(path: Path): FileMetadata = FileMetadata(path = path, type = EntryType.MISSING)
    }
}

data class OpenOptions(
    val read: Boolean = true,
    val write: Boolean = false,
    val create: Boolean = false,
    val createNew: Boolean = false,
    val truncateExisting: Boolean = false,
) {
    init {
        require(read || write) {
            "At least one of read or write must be enabled."
        }
        require(!(create && createNew)) {
            "create and createNew are mutually exclusive."
        }
        require(!(create || createNew) || write) {
            "create and createNew require write access."
        }
        require(!truncateExisting || write) {
            "truncateExisting requires write access."
        }
    }

    companion object {
        fun readOnly(): OpenOptions = OpenOptions(read = true, write = false)

        fun readWrite(
            create: Boolean = false,
            createNew: Boolean = false,
            truncateExisting: Boolean = false,
        ): OpenOptions =
            OpenOptions(
                read = true,
                write = true,
                create = create,
                createNew = createNew,
                truncateExisting = truncateExisting,
            )

        fun writeOnly(
            create: Boolean = false,
            createNew: Boolean = false,
            truncateExisting: Boolean = false,
        ): OpenOptions =
            OpenOptions(
                read = false,
                write = true,
                create = create,
                createNew = createNew,
                truncateExisting = truncateExisting,
            )
    }
}

data class ReplaceOptions(
    val fileSyncMode: SyncMode = SyncMode.FULL,
    val syncFile: Boolean = true,
    val syncDirectory: Boolean = true,
    val createParentDirectories: Boolean = true,
    val tempPrefix: String? = null,
    val tempSuffix: String = ".tmp",
)

open class FilesystemException(
    message: String,
    val path: Path? = null,
    val code: FilesystemErrorCode = FilesystemErrorCode.IO,
    val operation: String? = null,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

interface FileRangeLock {
    val path: Path
    val kind: LockKind
    val offset: Long
    val length: Long

    fun release()

    fun close() {
        release()
    }
}

interface BinaryReadableView {
    val path: Path
    val length: Long

    fun getByte(offset: Long): Byte

    fun readInto(
        destination: ByteArray,
        destinationOffset: Int = 0,
        sourceOffset: Long = 0L,
        byteCount: Int = destination.size - destinationOffset,
    ): Int

    fun readBytes(
        sourceOffset: Long = 0L,
        byteCount: Int = remainingByteCount(length, sourceOffset),
    ): ByteArray {
        requireWindowSlice(length, sourceOffset, byteCount)
        val bytes = ByteArray(byteCount)
        val read = readInto(bytes, sourceOffset = sourceOffset, byteCount = byteCount)
        return if (read == byteCount) bytes else bytes.copyOf(read)
    }

    fun getU16Be(offset: Long): UShort =
        (((unsignedByte(getByte(offset)) shl 8) or unsignedByte(getByte(offset + 1L))).toInt()).toUShort()

    fun getU16Le(offset: Long): UShort =
        (((unsignedByte(getByte(offset + 1L)) shl 8) or unsignedByte(getByte(offset))).toInt()).toUShort()

    fun getU32Be(offset: Long): UInt =
        (
            (unsignedByte(getByte(offset)) shl 24) or
                (unsignedByte(getByte(offset + 1L)) shl 16) or
                (unsignedByte(getByte(offset + 2L)) shl 8) or
                unsignedByte(getByte(offset + 3L))
        ).toUInt()

    fun getU32Le(offset: Long): UInt =
        (
            (unsignedByte(getByte(offset + 3L)) shl 24) or
                (unsignedByte(getByte(offset + 2L)) shl 16) or
                (unsignedByte(getByte(offset + 1L)) shl 8) or
                unsignedByte(getByte(offset))
        ).toUInt()

    fun getU64Be(offset: Long): ULong =
        (
            (unsignedByteULong(getByte(offset)) shl 56) or
                (unsignedByteULong(getByte(offset + 1L)) shl 48) or
                (unsignedByteULong(getByte(offset + 2L)) shl 40) or
                (unsignedByteULong(getByte(offset + 3L)) shl 32) or
                (unsignedByteULong(getByte(offset + 4L)) shl 24) or
                (unsignedByteULong(getByte(offset + 5L)) shl 16) or
                (unsignedByteULong(getByte(offset + 6L)) shl 8) or
                unsignedByteULong(getByte(offset + 7L))
        )

    fun getU64Le(offset: Long): ULong =
        (
            (unsignedByteULong(getByte(offset + 7L)) shl 56) or
                (unsignedByteULong(getByte(offset + 6L)) shl 48) or
                (unsignedByteULong(getByte(offset + 5L)) shl 40) or
                (unsignedByteULong(getByte(offset + 4L)) shl 32) or
                (unsignedByteULong(getByte(offset + 3L)) shl 24) or
                (unsignedByteULong(getByte(offset + 2L)) shl 16) or
                (unsignedByteULong(getByte(offset + 1L)) shl 8) or
                unsignedByteULong(getByte(offset))
        )
}

interface BinaryWritableView : BinaryReadableView {
    fun setByte(
        offset: Long,
        value: Byte,
    )

    fun writeFrom(
        source: ByteArray,
        sourceOffset: Int = 0,
        destinationOffset: Long = 0L,
        byteCount: Int = source.size - sourceOffset,
    ): Int

    fun putU16Be(
        offset: Long,
        value: UShort,
    ) {
        setByte(offset, ((value.toInt() shr 8) and 0xff).toByte())
        setByte(offset + 1L, (value.toInt() and 0xff).toByte())
    }

    fun putU16Le(
        offset: Long,
        value: UShort,
    ) {
        setByte(offset, (value.toInt() and 0xff).toByte())
        setByte(offset + 1L, ((value.toInt() shr 8) and 0xff).toByte())
    }

    fun putU32Be(
        offset: Long,
        value: UInt,
    ) {
        setByte(offset, ((value shr 24) and 0xffu).toByte())
        setByte(offset + 1L, ((value shr 16) and 0xffu).toByte())
        setByte(offset + 2L, ((value shr 8) and 0xffu).toByte())
        setByte(offset + 3L, (value and 0xffu).toByte())
    }

    fun putU32Le(
        offset: Long,
        value: UInt,
    ) {
        setByte(offset, (value and 0xffu).toByte())
        setByte(offset + 1L, ((value shr 8) and 0xffu).toByte())
        setByte(offset + 2L, ((value shr 16) and 0xffu).toByte())
        setByte(offset + 3L, ((value shr 24) and 0xffu).toByte())
    }

    fun putU64Be(
        offset: Long,
        value: ULong,
    ) {
        setByte(offset, ((value shr 56) and 0xffu).toByte())
        setByte(offset + 1L, ((value shr 48) and 0xffu).toByte())
        setByte(offset + 2L, ((value shr 40) and 0xffu).toByte())
        setByte(offset + 3L, ((value shr 32) and 0xffu).toByte())
        setByte(offset + 4L, ((value shr 24) and 0xffu).toByte())
        setByte(offset + 5L, ((value shr 16) and 0xffu).toByte())
        setByte(offset + 6L, ((value shr 8) and 0xffu).toByte())
        setByte(offset + 7L, (value and 0xffu).toByte())
    }

    fun putU64Le(
        offset: Long,
        value: ULong,
    ) {
        setByte(offset, (value and 0xffu).toByte())
        setByte(offset + 1L, ((value shr 8) and 0xffu).toByte())
        setByte(offset + 2L, ((value shr 16) and 0xffu).toByte())
        setByte(offset + 3L, ((value shr 24) and 0xffu).toByte())
        setByte(offset + 4L, ((value shr 32) and 0xffu).toByte())
        setByte(offset + 5L, ((value shr 40) and 0xffu).toByte())
        setByte(offset + 6L, ((value shr 48) and 0xffu).toByte())
        setByte(offset + 7L, ((value shr 56) and 0xffu).toByte())
    }
}

interface MemoryMappedWindow : BinaryWritableView {
    override val path: Path
    val mode: MemoryMapMode
    val offset: Long
    override val length: Long

    override fun getByte(offset: Long): Byte

    operator fun get(index: Long): Byte = getByte(index)

    operator fun get(index: Int): Byte = getByte(index.toLong())

    override fun setByte(
        offset: Long,
        value: Byte,
    )

    operator fun set(
        index: Long,
        value: Byte,
    ) {
        setByte(index, value)
    }

    operator fun set(
        index: Int,
        value: Byte,
    ) {
        setByte(index.toLong(), value)
    }
}

interface MemoryMappedRegion : BinaryWritableView {
    override val path: Path
    val mode: MemoryMapMode
    val offset: Long
    override val length: Long

    fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int = 0,
        byteCount: Int = destination.size - destinationOffset,
    ): Int

    fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int = 0,
        byteCount: Int = source.size - sourceOffset,
    ): Int

    fun window(
        offset: Long = 0L,
        length: Long = this.length - offset,
    ): MemoryMappedWindow

    override fun getByte(offset: Long): Byte {
        requireWindowOffset(length, offset)
        val byte = ByteArray(1)
        val read = readAt(offset, byte, 0, 1)
        check(read == 1) {
            "Failed to read byte from mapped region for $path at offset $offset"
        }
        return byte[0]
    }

    override fun setByte(
        offset: Long,
        value: Byte,
    ) {
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapping for $path"
        }
        requireWindowOffset(length, offset)
        val written = writeAt(offset, byteArrayOf(value), 0, 1)
        check(written == 1) {
            "Failed to write byte to mapped region for $path at offset $offset"
        }
    }

    override fun readInto(
        destination: ByteArray,
        destinationOffset: Int,
        sourceOffset: Long,
        byteCount: Int,
    ): Int = readAt(sourceOffset, destination, destinationOffset, byteCount)

    override fun writeFrom(
        source: ByteArray,
        sourceOffset: Int,
        destinationOffset: Long,
        byteCount: Int,
    ): Int = writeAt(destinationOffset, source, sourceOffset, byteCount)

    fun sync()

    fun close()
}

interface FileHandle {
    val path: Path

    /**
     * Reads up to [byteCount] bytes from [offset] into [destination]. Returns `0` on EOF.
     */
    fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int = 0,
        byteCount: Int = destination.size - destinationOffset,
    ): Int

    /**
     * Writes up to [byteCount] bytes to [offset].
     */
    fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int = 0,
        byteCount: Int = source.size - sourceOffset,
    ): Int

    fun size(): Long

    fun truncate(size: Long)

    fun sync(mode: SyncMode = SyncMode.FULL)

    fun preallocate(size: Long): PreallocationResult

    fun punchHole(
        offset: Long,
        length: Long,
    ): HolePunchResult

    fun tryLock(
        kind: LockKind = LockKind.EXCLUSIVE,
        offset: Long = 0L,
        length: Long = 0L,
    ): FileRangeLock?

    fun lock(
        kind: LockKind = LockKind.EXCLUSIVE,
        offset: Long = 0L,
        length: Long = 0L,
    ): FileRangeLock

    fun map(
        offset: Long,
        length: Long,
        mode: MemoryMapMode = MemoryMapMode.READ_ONLY,
    ): MemoryMappedRegion

    fun close()
}

object Filesystem {
    fun capabilities(): FilesystemCapabilities = PlatformFilesystem.capabilities()

    fun open(
        path: Path,
        options: OpenOptions = OpenOptions(),
    ): FileHandle = PlatformFilesystem.open(path, options)

    fun stat(
        path: Path,
        followSymlinks: Boolean = true,
    ): FileMetadata = PlatformFilesystem.stat(path, followSymlinks)

    fun exists(path: Path): Boolean = stat(path, followSymlinks = false).exists

    fun createDirectory(path: Path) {
        PlatformFilesystem.createDirectory(path)
    }

    fun createDirectories(path: Path) {
        createDirectoriesImpl(path)
    }

    fun list(path: Path): List<Path> = PlatformFilesystem.list(path)

    fun walkSequence(path: Path): Sequence<Path> = walkSequenceImpl(path)

    fun walk(path: Path): List<Path> {
        return walkSequence(path).toList()
    }

    fun delete(
        path: Path,
        recursive: Boolean = false,
        ignoreMissing: Boolean = true,
    ) {
        deleteImpl(path, recursive, ignoreMissing)
    }

    fun createTempFile(
        directory: Path,
        prefix: String = ".tmp-",
        suffix: String = ".tmp",
    ): Path = PlatformFilesystem.createTempFile(directory, prefix, suffix)

    fun move(
        source: Path,
        target: Path,
        replaceExisting: Boolean = false,
        atomic: Boolean = false,
    ) {
        PlatformFilesystem.move(
            source = source,
            target = target,
            replaceExisting = replaceExisting,
            atomic = atomic,
        )
    }

    fun syncDirectory(path: Path) {
        PlatformFilesystem.syncDirectory(path)
    }

    fun atomicReplace(
        target: Path,
        options: ReplaceOptions = ReplaceOptions(),
        writer: (FileHandle, Path) -> Unit,
    ) {
        atomicReplaceImpl(
            target = target,
            options = options,
            capabilities = ::capabilities,
            createDirectories = ::createDirectories,
            createTempFile = ::createTempFile,
            open = ::open,
            move = ::move,
            syncDirectory = ::syncDirectory,
            delete = ::delete,
            writer = writer,
        )
    }

    fun atomicReplaceBytes(
        target: Path,
        bytes: ByteArray,
        options: ReplaceOptions = ReplaceOptions(),
    ) {
        atomicReplace(target, options) { handle, _ ->
            handle.writeFullyAt(0L, bytes)
            handle.truncate(bytes.size.toLong())
        }
    }
}

inline fun <T : FileHandle, R> T.use(block: (T) -> R): R {
    return useAndClose(close = ::close) {
        block(this)
    }
}

inline fun <T : FileRangeLock, R> T.use(block: (T) -> R): R {
    return useAndClose(close = ::close) {
        block(this)
    }
}

inline fun <T : MemoryMappedRegion, R> T.use(block: (T) -> R): R {
    return useAndClose(close = ::close) {
        block(this)
    }
}

internal fun atomicReplaceImpl(
    target: Path,
    options: ReplaceOptions,
    capabilities: () -> FilesystemCapabilities,
    createDirectories: (Path) -> Unit,
    createTempFile: (Path, String, String) -> Path,
    open: (Path, OpenOptions) -> FileHandle,
    move: (Path, Path, Boolean, Boolean) -> Unit,
    syncDirectory: (Path) -> Unit,
    delete: (Path, Boolean, Boolean) -> Unit,
    writer: (FileHandle, Path) -> Unit,
) {
    val parent = parentOf(target) ?: Path(".")
    if (options.createParentDirectories) {
        createDirectories(parent)
    }

    val tempPrefix = options.tempPrefix ?: ".${fileNameOf(target).ifEmpty { "replace" }}."
    val tempPath = createTempFile(parent, tempPrefix, options.tempSuffix)
    var failure: Throwable? = null
    try {
        val handle = open(tempPath, OpenOptions.readWrite())
        try {
            try {
                writer(handle, tempPath)
                if (options.syncFile) {
                    handle.sync(options.fileSyncMode)
                }
            } catch (t: Throwable) {
                failure = t
                throw t
            } finally {
                try {
                    handle.close()
                } catch (closeFailure: Throwable) {
                    val primary = failure
                    if (primary == null) {
                        failure = closeFailure
                        throw closeFailure
                    }
                    primary.addSuppressed(closeFailure)
                }
            }
        } catch (t: Throwable) {
            if (failure == null) {
                failure = t
            }
            throw t
        }

        move(
            tempPath,
            target,
            true,
            true,
        )
        if (options.syncDirectory && capabilities().directorySync != CapabilitySupport.UNSUPPORTED) {
            syncDirectory(parent)
        }
    } catch (t: Throwable) {
        if (failure == null) {
            failure = t
        }
        throw t
    } finally {
        try {
            delete(tempPath, false, true)
        } catch (deleteFailure: Throwable) {
            val primary = failure
            if (primary == null) {
                throw deleteFailure
            }
            primary.addSuppressed(deleteFailure)
        }
    }
}

@PublishedApi
internal inline fun <R> useAndClose(
    close: () -> Unit,
    noinline onCloseFailure: ((Throwable) -> Unit)? = null,
    block: () -> R,
): R {
    var failure: Throwable? = null
    try {
        return block()
    } catch (t: Throwable) {
        failure = t
        throw t
    } finally {
        try {
            close()
        } catch (closeFailure: Throwable) {
            onCloseFailure?.invoke(closeFailure)
            val primary = failure
            if (primary == null) {
                throw closeFailure
            }
            primary.addSuppressed(closeFailure)
        }
    }
}

fun FileHandle.readFullyAt(
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int = 0,
    byteCount: Int = destination.size - destinationOffset,
): Int {
    requireOffset(offset)
    requireSlice(
        arraySize = destination.size,
        sliceOffset = destinationOffset,
        byteCount = byteCount,
    )

    return readFullyAtImpl(
        handle = this,
        offset = offset,
        destination = destination,
        destinationOffset = destinationOffset,
        remaining = byteCount,
        total = 0,
    )
}

fun FileHandle.readBytesAt(
    offset: Long,
    byteCount: Int,
): ByteArray {
    require(byteCount >= 0) {
        "byteCount must be >= 0, got $byteCount"
    }
    val bytes = ByteArray(byteCount)
    val read = readFullyAt(offset, bytes, 0, byteCount)
    return if (read == byteCount) bytes else bytes.copyOf(read)
}

fun FileHandle.mapEntire(
    mode: MemoryMapMode = MemoryMapMode.READ_ONLY,
    offset: Long = 0L,
): MemoryMappedRegion {
    requireOffset(offset)
    val length = size() - offset
    require(length >= 0L) {
        "offset $offset is past the end of file $path"
    }
    return map(offset = offset, length = length, mode = mode)
}

fun FileHandle.writeFullyAt(
    offset: Long,
    source: ByteArray,
    sourceOffset: Int = 0,
    byteCount: Int = source.size - sourceOffset,
): Int {
    requireOffset(offset)
    requireSlice(
        arraySize = source.size,
        sliceOffset = sourceOffset,
        byteCount = byteCount,
    )

    return writeFullyAtImpl(
        handle = this,
        offset = offset,
        source = source,
        sourceOffset = sourceOffset,
        remaining = byteCount,
        total = 0,
    )
}

fun MemoryMappedRegion.readFullyAt(
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int = 0,
    byteCount: Int = destination.size - destinationOffset,
): Int {
    requireOffset(offset)
    requireSlice(
        arraySize = destination.size,
        sliceOffset = destinationOffset,
        byteCount = byteCount,
    )

    return readMappedFullyAtImpl(
        region = this,
        offset = offset,
        destination = destination,
        destinationOffset = destinationOffset,
        remaining = byteCount,
        total = 0,
    )
}

fun MemoryMappedRegion.readBytesAt(
    offset: Long,
    byteCount: Int,
): ByteArray {
    require(byteCount >= 0) {
        "byteCount must be >= 0, got $byteCount"
    }
    val bytes = ByteArray(byteCount)
    val read = readFullyAt(offset, bytes, 0, byteCount)
    return if (read == byteCount) bytes else bytes.copyOf(read)
}

fun MemoryMappedRegion.writeFullyAt(
    offset: Long,
    source: ByteArray,
    sourceOffset: Int = 0,
    byteCount: Int = source.size - sourceOffset,
): Int {
    requireOffset(offset)
    requireSlice(
        arraySize = source.size,
        sliceOffset = sourceOffset,
        byteCount = byteCount,
    )

    return writeMappedFullyAtImpl(
        region = this,
        offset = offset,
        source = source,
        sourceOffset = sourceOffset,
        remaining = byteCount,
        total = 0,
    )
}

fun MemoryMappedWindow.readInto(
    destination: ByteArray,
    destinationOffset: Int = 0,
    sourceOffset: Int = 0,
    byteCount: Int = destination.size - destinationOffset,
): Int = readInto(destination, destinationOffset, sourceOffset.toLong(), byteCount)

fun MemoryMappedWindow.writeFrom(
    source: ByteArray,
    sourceOffset: Int = 0,
    destinationOffset: Int = 0,
    byteCount: Int = source.size - sourceOffset,
): Int = writeFrom(source, sourceOffset, destinationOffset.toLong(), byteCount)

fun MemoryMappedWindow.readBytes(
    sourceOffset: Int = 0,
    byteCount: Int = remainingByteCount(length, sourceOffset.toLong()),
): ByteArray = readBytes(sourceOffset.toLong(), byteCount)

internal expect object PlatformFilesystem {
    fun capabilities(): FilesystemCapabilities

    fun open(path: Path, options: OpenOptions): FileHandle

    fun stat(path: Path, followSymlinks: Boolean): FileMetadata

    fun createDirectory(path: Path)

    fun list(path: Path): List<Path>

    fun createTempFile(directory: Path, prefix: String, suffix: String): Path

    fun move(source: Path, target: Path, replaceExisting: Boolean, atomic: Boolean)

    fun syncDirectory(path: Path)

    fun deleteLeaf(path: Path, ignoreMissing: Boolean)
}

internal fun requireOffset(offset: Long) {
    require(offset >= 0L) {
        "offset must be >= 0, got $offset"
    }
}

internal fun requireSlice(
    arraySize: Int,
    sliceOffset: Int,
    byteCount: Int,
) {
    require(sliceOffset >= 0) {
        "sliceOffset must be >= 0, got $sliceOffset"
    }
    require(byteCount >= 0) {
        "byteCount must be >= 0, got $byteCount"
    }
    require(sliceOffset <= arraySize && byteCount <= arraySize - sliceOffset) {
        "Invalid slice offset=$sliceOffset byteCount=$byteCount for arraySize=$arraySize"
    }
}

internal fun requireLength(length: Long) {
    require(length >= 0L) {
        "length must be >= 0, got $length"
    }
}

internal fun requirePositiveLength(length: Long) {
    require(length > 0L) {
        "length must be > 0, got $length"
    }
}

internal fun mappedWindowLength(
    totalLength: Long,
    offset: Long,
    requestedLength: Long = totalLength - offset,
): Long {
    requireOffset(offset)
    require(offset <= totalLength) {
        "offset $offset is past the end of mapped region with length $totalLength"
    }
    require(requestedLength >= 0L) {
        "requestedLength must be >= 0, got $requestedLength"
    }
    require(requestedLength <= totalLength - offset) {
        "requestedLength $requestedLength extends past the end of mapped region with length $totalLength"
    }
    return requestedLength
}

internal fun requireIntMappedLength(
    length: Long,
    label: String = "length",
): Int {
    require(length <= Int.MAX_VALUE.toLong()) {
        "$label must be <= Int.MAX_VALUE, got $length"
    }
    return length.toInt()
}

internal fun requireWindowIndex(
    length: Long,
    index: Int,
) {
    requireWindowOffset(length, index.toLong(), "index")
}

internal fun requireWindowOffset(
    length: Long,
    offset: Long,
    label: String = "offset",
) {
    require(offset >= 0L) {
        "$label must be >= 0, got $offset"
    }
    require(offset < length) {
        "$label $offset is past the end of mapped window with length $length"
    }
}

internal fun requireWindowSlice(
    windowLength: Long,
    offset: Long,
    byteCount: Int,
) {
    require(offset >= 0L) {
        "offset must be >= 0, got $offset"
    }
    require(byteCount >= 0) {
        "byteCount must be >= 0, got $byteCount"
    }
    require(offset <= windowLength && byteCount.toLong() <= windowLength - offset) {
        "Invalid mapped window slice offset=$offset byteCount=$byteCount for length=$windowLength"
    }
}

internal fun remainingByteCount(
    length: Long,
    offset: Long,
): Int {
    require(offset >= 0L) {
        "offset must be >= 0, got $offset"
    }
    require(offset <= length) {
        "offset $offset is past the end of mapped window with length $length"
    }
    return requireIntMappedLength(length - offset, "remaining mapped length")
}

private fun unsignedByte(value: Byte): Long = value.toLong() and 0xffL

private fun unsignedByteULong(value: Byte): ULong = (value.toLong() and 0xffL).toULong()

internal fun fileNameOf(path: Path): String {
    val normalized = trimTrailingSeparators(path.toString())
    if (normalized.isEmpty()) return ""
    val rootLength = pathRootLength(normalized)
    if (normalized.length == rootLength) return ""
    val separatorIndex = maxOf(normalized.lastIndexOf('/'), normalized.lastIndexOf('\\'))
    return if (separatorIndex < rootLength) normalized.substring(rootLength) else normalized.substring(separatorIndex + 1)
}

internal fun parentOf(path: Path): Path? {
    val normalized = trimTrailingSeparators(path.toString())
    if (normalized.isEmpty()) return null
    val rootLength = pathRootLength(normalized)
    if (normalized.length == rootLength) return null

    val separatorIndex = maxOf(normalized.lastIndexOf('/'), normalized.lastIndexOf('\\'))
    if (separatorIndex < rootLength) {
        return if (rootLength == 0) null else Path(normalized.substring(0, rootLength))
    }
    return Path(normalized.substring(0, separatorIndex))
}

internal fun childOf(
    parent: Path,
    child: String,
): Path {
    val base = parent.toString()
    if (base.isEmpty() || base.endsWith('/') || base.endsWith('\\')) {
        return Path(base + child)
    }
    return Path("$base/$child")
}

private fun trimTrailingSeparators(path: String): String {
    if (path.isEmpty()) {
        return path
    }
    val rootLength = pathRootLength(path)
    var end = path.length
    while (end > rootLength && isPathSeparator(path[end - 1])) {
        end--
    }
    return path.substring(0, end)
}

private fun pathRootLength(path: String): Int {
    if (path.isEmpty()) return 0
    if (path.length >= 4 && isWindowsDevicePrefix(path)) {
        val prefixLength = 4
        if (path.length >= prefixLength + 4 &&
            path.regionMatches(prefixLength, "UNC", 0, 3, ignoreCase = true) &&
            isPathSeparator(path[prefixLength + 3])
        ) {
            return uncRootLength(path, prefixLength + 4)
        }
        if (path.length >= prefixLength + 3 && path[prefixLength + 1] == ':' && isPathSeparator(path[prefixLength + 2])) {
            return prefixLength + 3
        }
    }
    if (path.length >= 3 && path[1] == ':' && isPathSeparator(path[2])) {
        return 3
    }
    if (path.length >= 2 && isPathSeparator(path[0]) && isPathSeparator(path[1])) {
        return uncRootLength(path, 2)
    }
    return if (isPathSeparator(path[0])) 1 else 0
}

private fun uncRootLength(
    path: String,
    start: Int,
): Int {
    var index = start
    while (index < path.length && isPathSeparator(path[index])) {
        index++
    }
    while (index < path.length && !isPathSeparator(path[index])) {
        index++
    }
    if (index >= path.length) {
        return path.length
    }
    while (index < path.length && isPathSeparator(path[index])) {
        index++
    }
    while (index < path.length && !isPathSeparator(path[index])) {
        index++
    }
    return index
}

private fun isWindowsDevicePrefix(path: String): Boolean =
    (path.startsWith("\\\\?\\") || path.startsWith("//?/") || path.startsWith("\\\\.\\") || path.startsWith("//./"))

private fun isPathSeparator(value: Char): Boolean = value == '/' || value == '\\'

private fun createDirectoriesImpl(path: Path) {
    pathWithParents(path)
        .forEach { current ->
            val metadata = Filesystem.stat(current, followSymlinks = true)
            when {
                metadata.isDirectory -> Unit
                metadata.exists ->
                    throw FilesystemException(
                        "Path already exists and is not a directory: $current",
                        path = current,
                        code = FilesystemErrorCode.ALREADY_EXISTS,
                    )
                else -> Filesystem.createDirectory(current)
            }
        }
}

private fun deleteImpl(
    path: Path,
    recursive: Boolean,
    ignoreMissing: Boolean,
) {
    val metadata = Filesystem.stat(path, followSymlinks = false)
    if (!metadata.exists) {
        if (ignoreMissing) {
            return
        }
        throw FilesystemException(
            "Path does not exist: $path",
            path = path,
            code = FilesystemErrorCode.NOT_FOUND,
        )
    }

    if (recursive && metadata.isDirectory) {
        Filesystem.walkSequence(path)
            .toList()
            .asReversed()
            .forEach { current ->
                PlatformFilesystem.deleteLeaf(current, ignoreMissing = false)
            }
        return
    }

    PlatformFilesystem.deleteLeaf(path, ignoreMissing = false)
}

private fun readFullyAtImpl(
    handle: FileHandle,
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int,
    remaining: Int,
    total: Int,
): Int {
    var currentTotal = total
    var currentRemaining = remaining
    while (currentRemaining > 0) {
        val read =
            handle.readAt(
                offset = offset + currentTotal,
                destination = destination,
                destinationOffset = destinationOffset + currentTotal,
                byteCount = currentRemaining,
            )
        if (read == 0) {
            break
        }
        currentTotal += read
        currentRemaining -= read
    }
    return currentTotal
}

private fun writeFullyAtImpl(
    handle: FileHandle,
    offset: Long,
    source: ByteArray,
    sourceOffset: Int,
    remaining: Int,
    total: Int,
): Int {
    var currentTotal = total
    var currentRemaining = remaining
    while (currentRemaining > 0) {
        val written =
            handle.writeAt(
                offset = offset + currentTotal,
                source = source,
                sourceOffset = sourceOffset + currentTotal,
                byteCount = currentRemaining,
            )
        check(written > 0) {
            "writeAt returned $written while writing to ${handle.path}"
        }
        currentTotal += written
        currentRemaining -= written
    }
    return currentTotal
}

private fun readMappedFullyAtImpl(
    region: MemoryMappedRegion,
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int,
    remaining: Int,
    total: Int,
): Int {
    var currentTotal = total
    var currentRemaining = remaining
    while (currentRemaining > 0) {
        val read =
            region.readAt(
                offset = offset + currentTotal,
                destination = destination,
                destinationOffset = destinationOffset + currentTotal,
                byteCount = currentRemaining,
            )
        if (read == 0) {
            break
        }
        currentTotal += read
        currentRemaining -= read
    }
    return currentTotal
}

private fun writeMappedFullyAtImpl(
    region: MemoryMappedRegion,
    offset: Long,
    source: ByteArray,
    sourceOffset: Int,
    remaining: Int,
    total: Int,
): Int {
    var currentTotal = total
    var currentRemaining = remaining
    while (currentRemaining > 0) {
        val written =
            region.writeAt(
                offset = offset + currentTotal,
                source = source,
                sourceOffset = sourceOffset + currentTotal,
                byteCount = currentRemaining,
            )
        check(written > 0) {
            "writeAt returned $written while writing to mapped region ${region.path}"
        }
        currentTotal += written
        currentRemaining -= written
    }
    return currentTotal
}

private fun pathWithParents(path: Path): List<Path> =
    generateSequence(path) { current -> parentOf(current) }
        .toList()
        .asReversed()

private fun walkSequenceImpl(path: Path): Sequence<Path> =
    sequence {
        val root = Filesystem.stat(path, followSymlinks = false)
        if (!root.exists) {
            return@sequence
        }

        val pending = ArrayDeque<Path>()
        pending.addLast(path)

        while (pending.isNotEmpty()) {
            val current = pending.removeLast()
            yield(current)

            if (Filesystem.stat(current, followSymlinks = false).isDirectory) {
                Filesystem.list(current)
                    .asReversed()
                    .forEach { child -> pending.addLast(child) }
            }
        }
    }
