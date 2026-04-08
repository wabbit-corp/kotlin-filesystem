@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.ntdll.kotlin_filesystem_windows_nt_flush_data
import one.wabbit.filesystem.ntdll.kotlin_filesystem_windows_nt_flush_data_available
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.toKStringFromUtf16
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.io.files.Path
import kotlin.random.Random
import kotlin.time.Instant
import platform.posix.getenv
import platform.posix.memcpy
import platform.posix.memset
import platform.windows.BY_HANDLE_FILE_INFORMATION
import platform.windows.CloseHandle
import platform.windows.CreateDirectoryW
import platform.windows.CreateFileMappingW
import platform.windows.CreateFileW
import platform.windows.DeleteFileW
import platform.windows.DeviceIoControl
import platform.windows.DUPLICATE_SAME_ACCESS
import platform.windows.DuplicateHandle
import platform.windows.ERROR_ACCESS_DENIED
import platform.windows.ERROR_ALREADY_EXISTS
import platform.windows.ERROR_DIR_NOT_EMPTY
import platform.windows.ERROR_DIRECTORY
import platform.windows.ERROR_DISK_FULL
import platform.windows.ERROR_FILE_EXISTS
import platform.windows.ERROR_FILE_NOT_FOUND
import platform.windows.ERROR_HANDLE_DISK_FULL
import platform.windows.ERROR_HANDLE_EOF
import platform.windows.ERROR_INVALID_FUNCTION
import platform.windows.ERROR_INVALID_HANDLE
import platform.windows.ERROR_INVALID_PARAMETER
import platform.windows.ERROR_LOCK_VIOLATION
import platform.windows.ERROR_NOT_SAME_DEVICE
import platform.windows.ERROR_NOT_SUPPORTED
import platform.windows.ERROR_NO_MORE_FILES
import platform.windows.ERROR_PATH_NOT_FOUND
import platform.windows.ERROR_PROC_NOT_FOUND
import platform.windows.ERROR_PRIVILEGE_NOT_HELD
import platform.windows.ERROR_SHARING_VIOLATION
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILE_ATTRIBUTE_REPARSE_POINT
import platform.windows.FILE_BEGIN
import platform.windows.FILE_END_OF_FILE_INFO
import platform.windows.FILE_FLAG_BACKUP_SEMANTICS
import platform.windows.FILE_FLAG_OPEN_REPARSE_POINT
import platform.windows.FILE_MAP_COPY
import platform.windows.FILE_MAP_READ
import platform.windows.FILE_MAP_WRITE
import platform.windows.FILE_READ_ATTRIBUTES
import platform.windows.FILE_SHARE_DELETE
import platform.windows.FILE_SHARE_READ
import platform.windows.FILE_SHARE_WRITE
import platform.windows.FILE_INFO_BY_HANDLE_CLASS
import platform.windows.FILE_ZERO_DATA_INFORMATION
import platform.windows.FindClose
import platform.windows.FindFirstFileW
import platform.windows.FindNextFileW
import platform.windows.FlushFileBuffers
import platform.windows.FlushViewOfFile
import platform.windows.FSCTL_SET_SPARSE
import platform.windows.FSCTL_SET_ZERO_DATA
import platform.windows.GENERIC_READ
import platform.windows.GENERIC_WRITE
import platform.windows.GetCurrentProcess
import platform.windows.GetFileAttributesW
import platform.windows.GetFileInformationByHandle
import platform.windows.GetFileSizeEx
import platform.windows.GetLastError
import platform.windows.GetSystemInfo
import platform.windows.INVALID_FILE_ATTRIBUTES
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.LOCKFILE_EXCLUSIVE_LOCK
import platform.windows.LOCKFILE_FAIL_IMMEDIATELY
import platform.windows.LARGE_INTEGER
import platform.windows.LockFileEx
import platform.windows.MapViewOfFile
import platform.windows.MOVEFILE_REPLACE_EXISTING
import platform.windows.MOVEFILE_WRITE_THROUGH
import platform.windows.MoveFileExW
import platform.windows.OPEN_ALWAYS
import platform.windows.OPEN_EXISTING
import platform.windows.OVERLAPPED
import platform.windows.PAGE_READONLY
import platform.windows.PAGE_READWRITE
import platform.windows.PAGE_WRITECOPY
import platform.windows.ReadFile
import platform.windows.ReplaceFileW
import platform.windows.RemoveDirectoryW
import platform.windows.SetEndOfFile
import platform.windows.SetFileInformationByHandle
import platform.windows.SetFilePointerEx
import platform.windows.SYSTEM_INFO
import platform.windows.TRUNCATE_EXISTING
import platform.windows.UnlockFileEx
import platform.windows.UnmapViewOfFile
import platform.windows.WIN32_FIND_DATAW
import platform.windows.WriteFile
import platform.windows.CREATE_ALWAYS
import platform.windows.CREATE_NEW

private const val WINDOWS_EPOCH_OFFSET_100NS = 116444736000000000L

internal actual object PlatformFilesystem {
    actual fun capabilities(): FilesystemCapabilities = WINDOWS_FILESYSTEM_CAPABILITIES

    actual fun open(
        path: Path,
        options: OpenOptions,
    ): FileHandle {
        val desiredAccess =
            (if (options.read) GENERIC_READ.toLong() else 0L) or
                (if (options.write) GENERIC_WRITE.toLong() else 0L)
        val creationDisposition =
            when {
                options.createNew -> CREATE_NEW
                options.truncateExisting && options.create -> CREATE_ALWAYS
                options.truncateExisting -> TRUNCATE_EXISTING
                options.create -> OPEN_ALWAYS
                else -> OPEN_EXISTING
            }
        val handle =
            CreateFileW(
                windowsPath(path),
                desiredAccess.toUInt(),
                WINDOWS_FILE_SHARE_MODE,
                null,
                creationDisposition.toUInt(),
                FILE_ATTRIBUTE_NORMAL.toUInt(),
                null,
            )
        if (isInvalidHandle(handle)) {
            throw windowsException("open", path)
        }
        return WindowsFileHandle(path, handle!!)
    }

    actual fun stat(
        path: Path,
        followSymlinks: Boolean,
    ): FileMetadata = windowsStat(path, followSymlinks)

    actual fun createDirectory(path: Path) {
        if (CreateDirectoryW(windowsPath(path), null) != 0) {
            return
        }

        val error = GetLastError()
        if (error == ERROR_ALREADY_EXISTS.toUInt() && stat(path, followSymlinks = true).isDirectory) {
            return
        }
        throw windowsException("mkdir", path, error)
    }

    actual fun list(path: Path): List<Path> {
        val metadata = stat(path, followSymlinks = true)
        when {
            !metadata.exists ->
                throw FilesystemException(
                    "Path does not exist: $path",
                    path = path,
                    code = FilesystemErrorCode.NOT_FOUND,
                    operation = "list",
                )
            !metadata.isDirectory ->
                throw FilesystemException(
                    "Path is not a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.NOT_DIRECTORY,
                    operation = "list",
                )
        }

        val pattern = directoryPattern(path)
        return memScoped {
            val data = alloc<WIN32_FIND_DATAW>()
            val handle = FindFirstFileW(pattern, data.ptr)
            if (isInvalidHandle(handle)) {
                val error = GetLastError()
                if (error == ERROR_FILE_NOT_FOUND.toUInt()) {
                    return@memScoped emptyList()
                }
                throw windowsException("list", path, error)
            }

            try {
                buildList {
                    while (true) {
                        val name = data.cFileName.toKStringFromUtf16()
                        if (name != "." && name != "..") {
                            add(childOf(path, name))
                        }
                        if (FindNextFileW(handle, data.ptr) == 0) {
                            val error = GetLastError()
                            if (error == ERROR_NO_MORE_FILES.toUInt()) {
                                break
                            }
                            throw windowsException("list", path, error)
                        }
                    }
                }.sortedBy { it.toString() }
            } finally {
                FindClose(handle)
            }
        }
    }

    actual fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
    ): Path {
        repeat(128) {
            val candidate = childOf(directory, "$prefix${randomHexToken()}$suffix")
            val handle =
                CreateFileW(
                    windowsPath(candidate),
                    (GENERIC_READ.toLong() or GENERIC_WRITE.toLong()).toUInt(),
                    WINDOWS_FILE_SHARE_MODE,
                    null,
                    CREATE_NEW.toUInt(),
                    FILE_ATTRIBUTE_NORMAL.toUInt(),
                    null,
                )
            if (!isInvalidHandle(handle)) {
                CloseHandle(handle)
                return candidate
            }

            if (GetLastError() != ERROR_FILE_EXISTS.toUInt()) {
                throw windowsException("create-temp", candidate)
            }
        }

        throw FilesystemException(
            "Failed to create a unique temp file in $directory after repeated attempts",
            path = directory,
            code = FilesystemErrorCode.IO,
            operation = "create-temp",
        )
    }

    actual fun move(
        source: Path,
        target: Path,
        replaceExisting: Boolean,
        atomic: Boolean,
    ) {
        if (replaceExisting && atomic && tryReplaceFile(source, target)) {
            return
        }
        val flags =
            (if (replaceExisting) MOVEFILE_REPLACE_EXISTING.toLong() else 0L) or
                (if (atomic) MOVEFILE_WRITE_THROUGH.toLong() else 0L)
        if (MoveFileExW(windowsPath(source), windowsPath(target), flags.toUInt()) == 0) {
            throw windowsException(if (atomic) "rename-atomic" else "rename", source)
        }
    }

    actual fun syncDirectory(path: Path) {
        throw FilesystemException(
            "Directory sync is not supported on native Windows for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "sync-directory",
        )
    }

    actual fun deleteLeaf(
        path: Path,
        ignoreMissing: Boolean,
    ) {
        val attributes = GetFileAttributesW(windowsPath(path))
        if (attributes == INVALID_FILE_ATTRIBUTES) {
            val error = GetLastError()
            if (ignoreMissing && (error == ERROR_FILE_NOT_FOUND.toUInt() || error == ERROR_PATH_NOT_FOUND.toUInt())) {
                return
            }
            throw windowsException("delete", path, error)
        }

        val removed =
            if (hasAttribute(attributes, FILE_ATTRIBUTE_DIRECTORY)) {
                RemoveDirectoryW(windowsPath(path))
            } else {
                DeleteFileW(windowsPath(path))
            }
        if (removed == 0) {
            throw windowsException("delete", path)
        }
    }
}

internal data class WindowsHandleInfo(
    val attributes: UInt,
    val size: Long?,
    val createdAt: Instant?,
    val modifiedAt: Instant?,
    val accessedAt: Instant?,
)

internal fun windowsStat(
    path: Path,
    followSymlinks: Boolean,
    entryAttributesProvider: (String) -> UInt = ::findPathAttributes,
    followedAttributesProvider: (String) -> UInt = { GetFileAttributesW(it) },
    openHandleProvider: (String, UInt) -> platform.windows.HANDLE? = ::openWindowsStatHandle,
    handleInfoProvider: (platform.windows.HANDLE, Path) -> WindowsHandleInfo = ::readWindowsHandleInfo,
    lastErrorProvider: () -> UInt = { GetLastError() },
): FileMetadata {
    val pathString = windowsPath(path)
    val entryAttributes = entryAttributesProvider(pathString)
    if (entryAttributes == INVALID_FILE_ATTRIBUTES) {
        val error = lastErrorProvider()
        if (error == ERROR_FILE_NOT_FOUND.toUInt() || error == ERROR_PATH_NOT_FOUND.toUInt()) {
            return FileMetadata.missing(path)
        }
        throw windowsException("stat", path, error)
    }

    val followedAttributes =
        if (followSymlinks) {
            val followed = followedAttributesProvider(pathString)
            if (followed == INVALID_FILE_ATTRIBUTES) {
                val error = lastErrorProvider()
                if (hasAttribute(entryAttributes, FILE_ATTRIBUTE_REPARSE_POINT) &&
                    (error == ERROR_FILE_NOT_FOUND.toUInt() || error == ERROR_PATH_NOT_FOUND.toUInt())
                ) {
                    return FileMetadata.missing(path)
                }
                throw windowsException("stat", path, error)
            }
            followed
        } else {
            entryAttributes
        }

    val openFlags =
        (if (hasAttribute(entryAttributes, FILE_ATTRIBUTE_DIRECTORY) || hasAttribute(followedAttributes, FILE_ATTRIBUTE_DIRECTORY)) {
            FILE_FLAG_BACKUP_SEMANTICS.toLong()
        } else {
            0L
        }) or
            (if (!followSymlinks) FILE_FLAG_OPEN_REPARSE_POINT.toLong() else 0L)
    val handle = openHandleProvider(pathString, openFlags.toUInt())
    if (isInvalidHandle(handle)) {
        val error = lastErrorProvider()
        if (followSymlinks &&
            hasAttribute(entryAttributes, FILE_ATTRIBUTE_REPARSE_POINT) &&
            (error == ERROR_FILE_NOT_FOUND.toUInt() || error == ERROR_PATH_NOT_FOUND.toUInt())
        ) {
            return FileMetadata.missing(path)
        }
        throw windowsException("stat", path, error)
    }

    try {
        val info = handleInfoProvider(handle!!, path)
        val type =
            when {
                !followSymlinks && hasAttribute(entryAttributes, FILE_ATTRIBUTE_REPARSE_POINT) -> EntryType.SYMLINK
                hasAttribute(info.attributes, FILE_ATTRIBUTE_DIRECTORY) -> EntryType.DIRECTORY
                else -> EntryType.FILE
            }

        return FileMetadata(
            path = path,
            type = type,
            size = if (type == EntryType.DIRECTORY) null else info.size,
            createdAt = info.createdAt,
            modifiedAt = info.modifiedAt,
            accessedAt = info.accessedAt,
        )
    } finally {
        CloseHandle(handle)
    }
}

private class WindowsFileHandle(
    override val path: Path,
    internal val handle: platform.windows.HANDLE,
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

        return memScoped {
            val bytesRead = UIntArray(1)
            val overlapped = allocOverlapped(offset)
            bytesRead.usePinned { count ->
                destination.usePinned { pinned ->
                    val ok =
                        ReadFile(
                            handle,
                            pinned.addressOf(destinationOffset),
                            byteCount.toUInt(),
                            count.addressOf(0).reinterpret(),
                            overlapped.ptr,
                        )
                    if (ok == 0) {
                        val error = GetLastError()
                        if (error == ERROR_HANDLE_EOF.toUInt()) {
                            return@memScoped 0
                        }
                        throw windowsException("pread", path, error)
                    }
                }
            }
            bytesRead[0].toInt()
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

        return memScoped {
            val bytesWritten = UIntArray(1)
            val overlapped = allocOverlapped(offset)
            bytesWritten.usePinned { count ->
                source.usePinned { pinned ->
                    if (
                        WriteFile(
                            handle,
                            pinned.addressOf(sourceOffset),
                            byteCount.toUInt(),
                            count.addressOf(0).reinterpret(),
                            overlapped.ptr,
                        ) == 0
                    ) {
                        throw windowsException("pwrite", path)
                    }
                }
            }
            bytesWritten[0].toInt()
        }
    }

    override fun size(): Long {
        checkOpen()
        return memScoped {
            val size = alloc<LARGE_INTEGER>()
            if (GetFileSizeEx(handle, size.ptr) == 0) {
                throw windowsException("size", path)
            }
            size.QuadPart
        }
    }

    override fun truncate(size: Long) {
        checkOpen()
        requireOffset(size)
        memScoped {
            val target = alloc<LARGE_INTEGER>()
            target.QuadPart = size
            if (SetFilePointerEx(handle, target.readValue(), null, FILE_BEGIN.toUInt()) == 0) {
                throw windowsException("truncate", path)
            }
            if (SetEndOfFile(handle) == 0) {
                throw windowsException("truncate", path)
            }
        }
    }

    override fun sync(mode: SyncMode) {
        checkOpen()
        if (mode == SyncMode.DATA && WINDOWS_NT_DATA_SYNC_ENABLED && WINDOWS_NT_DATA_SYNC_AVAILABLE) {
            val error = kotlin_filesystem_windows_nt_flush_data(handle)
            if (error == 0u) {
                return
            }
            if (!windowsNtDataSyncFallbackError(error)) {
                throw windowsException("fdatasync", path, error)
            }
        }
        if (FlushFileBuffers(handle) == 0) {
            throw windowsException(if (mode == SyncMode.DATA) "fdatasync" else "fsync", path)
        }
    }

    override fun preallocate(size: Long): PreallocationResult {
        checkOpen()
        requireOffset(size)
        if (size <= this.size()) {
            return PreallocationResult.UNCHANGED
        }

        truncate(size)
        return PreallocationResult.RESIZED_ONLY
    }

    override fun punchHole(
        offset: Long,
        length: Long,
    ): HolePunchResult {
        checkOpen()
        requireOffset(offset)
        requirePositiveLength(length)

        return memScoped {
            val bytesReturned = UIntArray(1)
            bytesReturned.usePinned { count ->
                if (
                    DeviceIoControl(
                        handle,
                        FSCTL_SET_SPARSE.toUInt(),
                        null,
                        0u,
                        null,
                        0u,
                        count.addressOf(0).reinterpret(),
                        null,
                    ) == 0
                ) {
                    val error = GetLastError()
                    if (windowsHolePunchUnsupported(error)) {
                        return@memScoped HolePunchResult.UNSUPPORTED
                    }
                    throw windowsException("FSCTL_SET_SPARSE", path, error)
                }

                val zero = alloc<FILE_ZERO_DATA_INFORMATION>()
                zero.FileOffset.QuadPart = offset
                zero.BeyondFinalZero.QuadPart = offset + length
                if (
                    DeviceIoControl(
                        handle,
                        FSCTL_SET_ZERO_DATA.toUInt(),
                        zero.ptr,
                        sizeOf<FILE_ZERO_DATA_INFORMATION>().toUInt(),
                        null,
                        0u,
                        count.addressOf(0).reinterpret(),
                        null,
                    ) == 0
                ) {
                    val error = GetLastError()
                    if (windowsHolePunchUnsupported(error)) {
                        return@memScoped HolePunchResult.UNSUPPORTED
                    }
                    throw windowsException("FSCTL_SET_ZERO_DATA", path, error)
                }

                HolePunchResult.PUNCHED
            }
        }
    }

    override fun tryLock(
        kind: LockKind,
        offset: Long,
        length: Long,
    ): FileRangeLock? {
        checkOpen()
        requireOffset(offset)
        requireLength(length)
        return lockImpl(kind, offset, length, failImmediately = true)
    }

    override fun lock(
        kind: LockKind,
        offset: Long,
        length: Long,
    ): FileRangeLock {
        checkOpen()
        requireOffset(offset)
        requireLength(length)
        return lockImpl(kind, offset, length, failImmediately = false)
            ?: throw FilesystemException(
                "Failed to acquire advisory lock for $path",
                path = path,
                code = FilesystemErrorCode.WOULD_BLOCK,
                operation = "lock",
            )
    }

    override fun mapReadOnly(
        offset: Long,
        length: Long,
    ): ReadableMemoryMappedRegion = mapWindows(offset, length, MemoryMapMode.READ_ONLY)

    override fun mapReadWrite(
        offset: Long,
        length: Long,
    ): MemoryMappedRegion = mapWindows(offset, length, MemoryMapMode.READ_WRITE)

    override fun mapPrivate(
        offset: Long,
        length: Long,
    ): MemoryMappedRegion = mapWindows(offset, length, MemoryMapMode.PRIVATE)

    override fun close() {
        if (lifecycle.isClosed) {
            return
        }
        if (CloseHandle(handle) == 0) {
            throw windowsException("close", path)
        }
        lifecycle.close()
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path)
    }

    private fun mapWindows(
        offset: Long,
        length: Long,
        mode: MemoryMapMode,
    ): MemoryMappedRegion {
        checkOpen()
        prepareFileMapping(this, offset, length, mode)
        return buildWindowsMemoryMappedRegion(path, handle, offset, length, mode)
    }

    private fun lockImpl(
        kind: LockKind,
        offset: Long,
        length: Long,
        failImmediately: Boolean,
    ): FileRangeLock? =
        memScoped {
            val overlapped = allocOverlapped(offset)
            val byteCount = windowsLockLength(offset, length)
            val flags =
                (if (kind == LockKind.EXCLUSIVE) LOCKFILE_EXCLUSIVE_LOCK.toLong() else 0L) or
                    (if (failImmediately) LOCKFILE_FAIL_IMMEDIATELY.toLong() else 0L)
            if (LockFileEx(handle, flags.toUInt(), 0u, lowDword(byteCount), highDword(byteCount), overlapped.ptr) != 0) {
                return@memScoped WindowsFileRangeLock(path, kind, offset, length, byteCount, handle, lifecycle)
            }

            val error = GetLastError()
            if (failImmediately && (error == ERROR_LOCK_VIOLATION.toUInt() || error == ERROR_SHARING_VIOLATION.toUInt())) {
                return@memScoped null
            }
            throw windowsException(if (failImmediately) "tryLock" else "lock", path, error)
        }
}

private const val MAX_WINDOWS_MAPPED_SEGMENT_LENGTH: Long = Int.MAX_VALUE.toLong()

private data class WindowsMappedSegment(
    val regionOffset: Long,
    val region: WindowsMemoryMappedRegion,
)

private class WindowsFileRangeLock(
    override val path: Path,
    override val kind: LockKind,
    override val offset: Long,
    override val length: Long,
    private val byteCount: Long,
    private val handle: platform.windows.HANDLE,
    private val handleLifecycle: HandleLifecycleState,
) : FileRangeLock {
    private var released = false

    override fun release() {
        if (released || handleLifecycle.isClosed) {
            released = true
            return
        }
        memScoped {
            val overlapped = allocOverlapped(offset)
            if (UnlockFileEx(handle, 0u, lowDword(byteCount), highDword(byteCount), overlapped.ptr) == 0) {
                throw windowsException("unlock", path)
            }
        }
        released = true
    }
}

private class WindowsMemoryMappedRegion(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val fileHandle: platform.windows.HANDLE,
    private val rawAddress: COpaquePointer,
    private val mappedLength: Long,
    private val windowOffset: Int,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedRegion, WindowsDirectMemoryMappedRegion {
    private var unmapped = false
    private val base: CPointer<ByteVar> = rawAddress.reinterpret()

    override fun getByte(offset: Long): Byte {
        checkOpen()
        requireWindowOffset(length, offset)
        return pointer(offset).pointed.value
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
        pointer(offset).pointed.value = value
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
        return WindowsMemoryMappedWindow(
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
        if (FlushViewOfFile(rawAddress, mappedLength.convert()) == 0) {
            throw windowsException("FlushViewOfFile", path)
        }
        if (FlushFileBuffers(fileHandle) == 0) {
            throw windowsException("FlushFileBuffers", path)
        }
    }

    override fun close() {
        if (!lifecycle.close() || unmapped) {
            return
        }
        unmapped = true
        var failure: Throwable? = null
        if (UnmapViewOfFile(rawAddress) == 0) {
            failure = windowsException("UnmapViewOfFile", path)
        }
        if (CloseHandle(fileHandle) == 0 && failure == null) {
            failure = windowsException("CloseHandle", path)
        }
        failure?.let { throw it }
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path)
    }

    override fun pointer(offset: Long): CPointer<ByteVar> {
        lifecycle.checkOpen(path)
        requireOffset(offset)
        require(offset <= length) {
            "offset $offset is past the end of mapped region with length $length"
        }
        val shifted = base + windowOffset + offset.toInt()
        return shifted ?: throw FilesystemException(
            "Failed to compute mapped pointer for $path at offset $offset",
            path = path,
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = "mmap-direct-view",
        )
    }
}

private class WindowsCompositeMemoryMappedRegion(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val mappingHandle: platform.windows.HANDLE,
    private val segments: List<WindowsMappedSegment>,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedRegion, WindowsDirectMemoryMappedRegion {
    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path)
        requireWindowOffset(length, offset)
        val segment = windowsSegmentAt(segments, offset)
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
        val segment = windowsSegmentAt(segments, offset)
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
            val segment = windowsSegmentAt(segments, currentOffset)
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
            val segment = windowsSegmentAt(segments, currentOffset)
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
            return WindowsCompositeMemoryMappedWindow(
                region = this,
                regionOffset = offset,
                length = 0L,
                lifecycle = lifecycle,
            )
        }
        val directSegment = windowsSegmentForRange(segments, offset, windowLength)
        if (directSegment != null) {
            return directSegment.region.window(offset - directSegment.regionOffset, windowLength)
        }
        return WindowsCompositeMemoryMappedWindow(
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
        var failure: Throwable? = null
        segments.forEach { segment ->
            try {
                segment.region.close()
            } catch (t: Throwable) {
                if (failure == null) {
                    failure = t
                }
            }
        }
        if (CloseHandle(mappingHandle) == 0 && failure == null) {
            failure = windowsException("CloseHandle", path)
        }
        failure?.let { throw it }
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
        val segment = windowsSegmentAt(segments, offset)
        return segment.region.pointer(offset - segment.regionOffset)
    }
}

private class WindowsMemoryMappedWindow(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val pointer: CPointer<ByteVar>,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedWindow, WindowsDirectMemoryMappedWindow {
    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path, "Mapped window")
        requireWindowOffset(length, offset)
        return ((pointer + requireIntMappedLength(offset, "mapped window offset")) ?: throw FilesystemException(
            "Failed to compute mapped pointer for $path at offset $offset",
            path = path,
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = "mmap-window-get",
        )).pointed.value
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
        ((pointer + requireIntMappedLength(offset, "mapped window offset")) ?: throw FilesystemException(
            "Failed to compute mapped pointer for $path at offset $offset",
            path = path,
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = "mmap-window-set",
        )).pointed.value = value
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

private class WindowsCompositeMemoryMappedWindow(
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

private interface WindowsDirectMemoryMappedRegion {
    fun pointer(offset: Long = 0L): CPointer<ByteVar>
}

private interface WindowsDirectMemoryMappedWindow {
    fun pointer(offset: Long = 0L): CPointer<ByteVar>
}

fun ReadableMemoryMappedRegion.pointer(offset: Long = 0L): CPointer<ByteVar> =
    (this as? WindowsDirectMemoryMappedRegion)?.pointer(offset)
        ?: window(offset, 1L).pointer()

fun ReadableMemoryMappedWindow.pointer(offset: Long = 0L): CPointer<ByteVar> =
    (this as? WindowsDirectMemoryMappedWindow)?.pointer(offset)
        ?: throw FilesystemException(
            "Mapped window does not expose a direct pointer for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "mmap-direct-view",
        )

private fun buildWindowsMemoryMappedRegion(
    path: Path,
    handle: platform.windows.HANDLE,
    offset: Long,
    length: Long,
    mode: MemoryMapMode,
    maxSegmentLength: Long = MAX_WINDOWS_MAPPED_SEGMENT_LENGTH,
): MemoryMappedRegion {
    requirePositiveLength(maxSegmentLength)
    val lifecycle = MemoryMapLifecycleState()
    val protect =
        when (mode) {
            MemoryMapMode.READ_ONLY -> PAGE_READONLY
            MemoryMapMode.READ_WRITE -> PAGE_READWRITE
            MemoryMapMode.PRIVATE -> PAGE_WRITECOPY
        }
    val access =
        when (mode) {
            MemoryMapMode.READ_ONLY -> FILE_MAP_READ.toUInt()
            MemoryMapMode.READ_WRITE -> FILE_MAP_WRITE.toUInt()
            MemoryMapMode.PRIVATE -> FILE_MAP_COPY.toUInt()
        }
    val mapping =
        CreateFileMappingW(
            handle,
            null,
            protect.toUInt(),
            0u,
            0u,
            null,
        )
    if (isInvalidHandle(mapping)) {
        throw windowsException("CreateFileMappingW", path)
    }
    val mappingHandle = mapping ?: throw windowsException("CreateFileMappingW", path)

    val allocationGranularity = windowsAllocationGranularity()
    val segments = ArrayList<WindowsMappedSegment>()
    var regionOffset = 0L
    var nextFileOffset = offset
    var remaining = length

    try {
        while (remaining > 0L) {
            val alignedOffset = (nextFileOffset / allocationGranularity) * allocationGranularity
            val windowOffset = requireIntMappedLength(nextFileOffset - alignedOffset, "mapped window offset")
            val segmentCapacity = maxSegmentLength - windowOffset.toLong()
            require(segmentCapacity > 0L) {
                "maxSegmentLength $maxSegmentLength is too small for aligned mapped window offset $windowOffset"
            }
            val segmentLength = minOf(remaining, segmentCapacity)
            val mappedLength = segmentLength + windowOffset.toLong()
            val view =
                MapViewOfFile(
                    mappingHandle,
                    access,
                    highDword(alignedOffset),
                    lowDword(alignedOffset),
                    mappedLength.convert(),
                )
            if (view == null) {
                throw windowsException("MapViewOfFile", path)
            }
            val syncHandle = duplicateWindowsHandle(handle, path)
            segments +=
                WindowsMappedSegment(
                    regionOffset = regionOffset,
                    region =
                        WindowsMemoryMappedRegion(
                            path = path,
                            mode = mode,
                            offset = nextFileOffset,
                            length = segmentLength,
                            fileHandle = syncHandle,
                            rawAddress = view,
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
        CloseHandle(mappingHandle)
        throw e
    }

    return if (segments.size == 1) {
        object : MemoryMappedRegion by segments.single().region, WindowsDirectMemoryMappedRegion {
            private val region = segments.single().region
            private var closed = false

            override fun pointer(offset: Long): CPointer<ByteVar> = region.pointer(offset)

            override fun close() {
                if (closed) {
                    return
                }
                closed = true
                lifecycle.close()
                var failure: Throwable? = null
                try {
                    region.close()
                } catch (t: Throwable) {
                    failure = t
                }
                if (CloseHandle(mappingHandle) == 0 && failure == null) {
                    failure = windowsException("CloseHandle", path)
                }
                failure?.let { throw it }
            }
        }
    } else {
        WindowsCompositeMemoryMappedRegion(
            path = path,
            mode = mode,
            offset = offset,
            length = length,
            mappingHandle = mappingHandle,
            segments = segments,
            lifecycle = lifecycle,
        )
    }
}

internal fun mapWindowsForTesting(
    handle: FileHandle,
    offset: Long,
    length: Long,
    mode: MemoryMapMode,
    maxSegmentLength: Long,
): MemoryMappedRegion {
    requireOffset(offset)
    requirePositiveLength(length)
    requirePositiveLength(maxSegmentLength)
    val windowsHandle =
        handle as? WindowsFileHandle
            ?: throw IllegalArgumentException("Expected Windows file handle, got ${handle::class.qualifiedName}")
    return buildWindowsMemoryMappedRegion(windowsHandle.path, windowsHandle.handle, offset, length, mode, maxSegmentLength)
}

internal fun windowsCompositeSegmentLengthForTesting(): Long = windowsAllocationGranularity() + 4_096L

private fun windowsSegmentAt(
    segments: List<WindowsMappedSegment>,
    offset: Long,
): WindowsMappedSegment {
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

private fun windowsSegmentForRange(
    segments: List<WindowsMappedSegment>,
    offset: Long,
    length: Long,
): WindowsMappedSegment? {
    val segment = windowsSegmentAt(segments, offset)
    return if (offset + length <= segment.regionOffset + segment.region.length) {
        segment
    } else {
        null
    }
}

private const val WINDOWS_NT_DATA_SYNC_DISABLE_ENV = "KOTLIN_FILESYSTEM_WINDOWS_DISABLE_NT_DATA_SYNC"

private val WINDOWS_NT_DATA_SYNC_ENABLED: Boolean by lazy { !windowsEnvDisabled(WINDOWS_NT_DATA_SYNC_DISABLE_ENV) }

private val WINDOWS_NT_DATA_SYNC_AVAILABLE: Boolean by lazy {
    kotlin_filesystem_windows_nt_flush_data_available() != 0
}

private val WINDOWS_DATA_ONLY_SYNC_SUPPORT: CapabilitySupport = CapabilitySupport.EMULATED

private val WINDOWS_FILESYSTEM_CAPABILITIES =
    FilesystemCapabilities(
        dataOnlySync = WINDOWS_DATA_ONLY_SYNC_SUPPORT,
        fullSync = CapabilitySupport.SUPPORTED,
        directorySync = CapabilitySupport.UNSUPPORTED,
        atomicReplace = CapabilitySupport.SUPPORTED,
        replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
        preallocation = CapabilitySupport.EMULATED,
        holePunching = CapabilitySupport.SUPPORTED,
        rangeLocks = CapabilitySupport.SUPPORTED,
        memoryMap = CapabilitySupport.SUPPORTED,
        directMappedViews = CapabilitySupport.SUPPORTED,
        creationTimestamp = CapabilitySupport.SUPPORTED,
    )

private val WINDOWS_FILE_SHARE_MODE: UInt =
    (FILE_SHARE_READ.toLong() or FILE_SHARE_WRITE.toLong() or FILE_SHARE_DELETE.toLong()).toUInt()

internal fun windowsNtDataSyncAvailableForTesting(): Boolean = WINDOWS_NT_DATA_SYNC_AVAILABLE

internal fun windowsEnvDisabledValueForTesting(raw: String?): Boolean = windowsEnvDisabledValue(raw)

private fun randomHexToken(): String = Random.nextLong().toULong().toString(16).padStart(16, '0')

private fun windowsEnvDisabled(name: String): Boolean {
    return windowsEnvDisabledValue(getenv(name)?.toKString())
}

private fun windowsEnvDisabledValue(raw: String?): Boolean {
    val normalized = raw?.trim()?.lowercase() ?: return false
    return when (normalized) {
        "" -> false
        "1",
        "true",
        "yes",
        "on",
        "enabled",
            -> true
        "0",
        "false",
        "no",
        "off",
        "disabled",
            -> false
        else -> false
    }
}

private fun isInvalidHandle(handle: platform.windows.HANDLE?): Boolean = handle == null || handle == INVALID_HANDLE_VALUE

private fun duplicateWindowsHandle(
    handle: platform.windows.HANDLE,
    path: Path,
): platform.windows.HANDLE =
    memScoped {
        val duplicated = alloc<platform.windows.HANDLEVar>()
        val currentProcess = GetCurrentProcess()
        if (
            DuplicateHandle(
                currentProcess,
                handle,
                currentProcess,
                duplicated.ptr,
                0u,
                0,
                DUPLICATE_SAME_ACCESS.toUInt(),
            ) == 0
        ) {
            throw windowsException("DuplicateHandle", path)
        }
        duplicated.value ?: throw windowsException("DuplicateHandle", path)
    }

private fun openWindowsStatHandle(
    path: String,
    openFlags: UInt,
): platform.windows.HANDLE? =
    CreateFileW(
        path,
        FILE_READ_ATTRIBUTES.toUInt(),
        WINDOWS_FILE_SHARE_MODE,
        null,
        OPEN_EXISTING.toUInt(),
        openFlags,
        null,
    )

private fun readWindowsHandleInfo(
    handle: platform.windows.HANDLE,
    path: Path,
): WindowsHandleInfo =
    memScoped {
        val info = alloc<BY_HANDLE_FILE_INFORMATION>()
        if (GetFileInformationByHandle(handle, info.ptr) == 0) {
            throw windowsException("stat", path)
        }

        val size = alloc<LARGE_INTEGER>()
        if (GetFileSizeEx(handle, size.ptr) == 0) {
            throw windowsException("stat", path)
        }

        WindowsHandleInfo(
            attributes = info.dwFileAttributes,
            size = size.QuadPart,
            createdAt = fileTimeToInstant(info.ftCreationTime.dwLowDateTime, info.ftCreationTime.dwHighDateTime),
            modifiedAt = fileTimeToInstant(info.ftLastWriteTime.dwLowDateTime, info.ftLastWriteTime.dwHighDateTime),
            accessedAt = fileTimeToInstant(info.ftLastAccessTime.dwLowDateTime, info.ftLastAccessTime.dwHighDateTime),
        )
    }

private fun findPathAttributes(path: String): UInt =
    memScoped {
        val normalizedPath =
            if (isWindowsRootPath(path)) {
                path
            } else {
                trimTrailingWindowsSeparators(path)
            }
        val data = alloc<WIN32_FIND_DATAW>()
        val handle = FindFirstFileW(normalizedPath, data.ptr)
        if (isInvalidHandle(handle)) {
            return@memScoped if (isWindowsRootPath(normalizedPath)) {
                GetFileAttributesW(normalizedPath)
            } else {
                INVALID_FILE_ATTRIBUTES
            }
        }
        try {
            data.dwFileAttributes
        } finally {
            FindClose(handle)
        }
    }

private fun hasAttribute(
    attributes: UInt,
    flag: Int,
): Boolean = (attributes.toLong() and flag.toLong()) != 0L

private fun windowsPath(path: Path): String {
    val raw = path.toString().replace('/', '\\')
    if (hasWindowsDevicePrefix(raw)) {
        return raw
    }
    val normalized =
        if (isAbsoluteWindowsPath(raw)) {
            normalizeWindowsAbsolutePath(raw)
        } else {
            raw
        }
    if (!isAbsoluteWindowsPath(normalized)) {
        return normalized
    }
    return when {
        normalized.startsWith("\\\\") -> "\\\\?\\UNC\\${normalized.removePrefix("\\\\")}"
        else -> "\\\\?\\$normalized"
    }
}

private fun directoryPattern(path: Path): String {
    val directory = windowsPath(path)
    return if (directory.endsWith('\\')) {
        "$directory*"
    } else {
        "$directory\\*"
    }
}

private fun isAbsoluteWindowsPath(path: String): Boolean =
    path.startsWith("\\\\") || (path.length >= 3 && path[1] == ':' && (path[2] == '\\' || path[2] == '/'))

private fun hasWindowsDevicePrefix(path: String): Boolean =
    path.startsWith("\\\\?\\") || path.startsWith("\\\\.\\")

private fun normalizeWindowsAbsolutePath(path: String): String {
    val normalized = path.replace('/', '\\')
    val rootLength = windowsPathRootLength(normalized)
    if (rootLength == 0 || rootLength >= normalized.length) {
        return normalized
    }

    val root = normalized.substring(0, rootLength)
    val parts = ArrayList<String>()
    var index = rootLength
    while (index < normalized.length) {
        while (index < normalized.length && isWindowsPathSeparator(normalized[index])) {
            index++
        }
        val start = index
        while (index < normalized.length && !isWindowsPathSeparator(normalized[index])) {
            index++
        }
        if (start == index) {
            continue
        }

        when (val part = normalized.substring(start, index)) {
            "." -> Unit
            ".." ->
                if (parts.isNotEmpty()) {
                    parts.removeAt(parts.lastIndex)
                }
            else -> parts += part
        }
    }

    if (parts.isEmpty()) {
        return root
    }
    return if (root.endsWith('\\')) {
        root + parts.joinToString("\\")
    } else {
        "$root\\${parts.joinToString("\\")}"
    }
}

private fun isWindowsRootPath(path: String): Boolean {
    val normalized = trimTrailingWindowsSeparators(path)
    if (normalized.isEmpty()) {
        return false
    }
    val rootLength = windowsPathRootLength(normalized)
    return rootLength != 0 && rootLength == normalized.length
}

private fun trimTrailingWindowsSeparators(path: String): String {
    if (path.isEmpty()) {
        return path
    }
    val rootLength = windowsPathRootLength(path)
    var end = path.length
    while (end > rootLength && isWindowsPathSeparator(path[end - 1])) {
        end--
    }
    return path.substring(0, end)
}

private fun windowsPathRootLength(path: String): Int {
    if (path.isEmpty()) return 0

    if (path.length >= 4 &&
        (path.startsWith("\\\\?\\") || path.startsWith("//?/") || path.startsWith("\\\\.\\") || path.startsWith("//./"))
    ) {
        val prefixLength = 4
        if (path.length >= prefixLength + 4 &&
            path.regionMatches(prefixLength, "UNC", 0, 3, ignoreCase = true) &&
            isWindowsPathSeparator(path[prefixLength + 3])
        ) {
            return windowsUncRootLength(path, prefixLength + 4)
        }
        if (path.length >= prefixLength + 3 && path[prefixLength + 1] == ':' && isWindowsPathSeparator(path[prefixLength + 2])) {
            return prefixLength + 3
        }
    }

    if (path.length >= 3 && path[1] == ':' && isWindowsPathSeparator(path[2])) {
        return 3
    }
    if (path.length >= 2 && isWindowsPathSeparator(path[0]) && isWindowsPathSeparator(path[1])) {
        return windowsUncRootLength(path, 2)
    }
    return if (isWindowsPathSeparator(path[0])) 1 else 0
}

private fun windowsUncRootLength(
    path: String,
    start: Int,
): Int {
    var index = start
    while (index < path.length && isWindowsPathSeparator(path[index])) {
        index++
    }
    while (index < path.length && !isWindowsPathSeparator(path[index])) {
        index++
    }
    if (index >= path.length) {
        return path.length
    }
    while (index < path.length && isWindowsPathSeparator(path[index])) {
        index++
    }
    while (index < path.length && !isWindowsPathSeparator(path[index])) {
        index++
    }
    return index
}

private fun isWindowsPathSeparator(value: Char): Boolean = value == '\\' || value == '/'

private fun tryReplaceFile(
    source: Path,
    target: Path,
): Boolean {
    if (ReplaceFileW(windowsPath(target), windowsPath(source), null, 0u, null, null) != 0) {
        return true
    }

    return when (val error = GetLastError()) {
        ERROR_FILE_NOT_FOUND.toUInt(),
        ERROR_PATH_NOT_FOUND.toUInt(),
        ERROR_INVALID_FUNCTION.toUInt(),
        ERROR_NOT_SUPPORTED.toUInt(),
        ERROR_PROC_NOT_FOUND.toUInt(),
        -> false
        else -> throw windowsException("replace-file", target, error)
    }
}

private fun windowsNtDataSyncFallbackError(error: UInt): Boolean =
    error == ERROR_INVALID_FUNCTION.toUInt() ||
        error == ERROR_NOT_SUPPORTED.toUInt() ||
        error == ERROR_PROC_NOT_FOUND.toUInt()

private fun combineDwords(
    high: UInt,
    low: UInt,
): Long = ((high.toLong() and 0xffff_ffffL) shl 32) or (low.toLong() and 0xffff_ffffL)

private fun fileTimeToInstant(
    low: UInt,
    high: UInt,
): Instant? {
    val fileTime = combineDwords(high, low)
    if (fileTime == 0L) {
        return null
    }
    val millis = (fileTime - WINDOWS_EPOCH_OFFSET_100NS) / 10_000L
    return runCatching { Instant.fromEpochMilliseconds(millis) }.getOrNull()
}

private fun windowsException(
    operation: String,
    path: Path,
    explicitError: UInt = GetLastError(),
): FilesystemException =
    FilesystemException(
        "$operation failed for $path: win32=$explicitError",
        path = path,
        code = windowsErrorCode(explicitError),
        operation = operation,
    )

private fun windowsErrorCode(error: UInt): FilesystemErrorCode =
    when (error) {
        ERROR_FILE_NOT_FOUND.toUInt(),
        ERROR_PATH_NOT_FOUND.toUInt(),
            -> FilesystemErrorCode.NOT_FOUND
        ERROR_ALREADY_EXISTS.toUInt(),
        ERROR_FILE_EXISTS.toUInt(),
            -> FilesystemErrorCode.ALREADY_EXISTS
        ERROR_DIR_NOT_EMPTY.toUInt() -> FilesystemErrorCode.DIRECTORY_NOT_EMPTY
        ERROR_ACCESS_DENIED.toUInt(),
        ERROR_PRIVILEGE_NOT_HELD.toUInt(),
            -> FilesystemErrorCode.ACCESS_DENIED
        ERROR_LOCK_VIOLATION.toUInt(),
        ERROR_SHARING_VIOLATION.toUInt(),
            -> FilesystemErrorCode.WOULD_BLOCK
        ERROR_INVALID_PARAMETER.toUInt(),
        ERROR_DIRECTORY.toUInt(),
            -> FilesystemErrorCode.INVALID_ARGUMENT
        ERROR_NOT_SUPPORTED.toUInt(),
        ERROR_INVALID_FUNCTION.toUInt(),
        ERROR_INVALID_HANDLE.toUInt(),
            -> FilesystemErrorCode.UNSUPPORTED
        ERROR_NOT_SAME_DEVICE.toUInt() -> FilesystemErrorCode.CROSS_DEVICE
        ERROR_DISK_FULL.toUInt(),
        ERROR_HANDLE_DISK_FULL.toUInt(),
            -> FilesystemErrorCode.OUT_OF_SPACE
        else -> FilesystemErrorCode.IO
    }

private fun windowsHolePunchUnsupported(error: UInt): Boolean =
    error == ERROR_INVALID_FUNCTION.toUInt() ||
        error == ERROR_NOT_SUPPORTED.toUInt() ||
        error == ERROR_INVALID_PARAMETER.toUInt()

private fun windowsLockLength(
    offset: Long,
    length: Long,
): Long =
    if (length == 0L) {
        Long.MAX_VALUE - offset
    } else {
        length
    }

private fun lowDword(value: Long): UInt = (value and 0xffff_ffffL).toUInt()

private fun highDword(value: Long): UInt = ((value ushr 32) and 0xffff_ffffL).toUInt()

private fun MemScope.allocOverlapped(offset: Long): OVERLAPPED {
    val overlapped = alloc<OVERLAPPED>()
    memset(overlapped.ptr, 0, sizeOf<OVERLAPPED>().convert())
    overlapped.Offset = lowDword(offset)
    overlapped.OffsetHigh = highDword(offset)
    return overlapped
}

private fun windowsAllocationGranularity(): Long =
    memScoped {
        val info = alloc<SYSTEM_INFO>()
        GetSystemInfo(info.ptr)
        info.dwAllocationGranularity.toLong().coerceAtLeast(4_096L)
    }
