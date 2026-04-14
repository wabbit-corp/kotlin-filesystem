@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.ntdll.kotlin_filesystem_windows_nt_flush_data
import one.wabbit.filesystem.ntdll.kotlin_filesystem_windows_nt_flush_data_available
import one.wabbit.filesystem.windows_file_id.kotlin_filesystem_windows_file_id_info_result
import one.wabbit.filesystem.windows_file_id.kotlin_filesystem_windows_query_file_id_info
import one.wabbit.filesystem.windows_random.kotlin_filesystem_windows_fill_random
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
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
import kotlin.time.Instant
import platform.posix.getenv
import platform.posix.memcpy
import platform.posix.memset
import platform.windows.BY_HANDLE_FILE_INFORMATION
import platform.windows.CloseHandle
import platform.windows.CreateDirectoryW
import platform.windows.CreateFileMappingW
import platform.windows.CreateFileW
import platform.windows.CreateHardLinkW
import platform.windows.CreateSymbolicLinkW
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
import platform.windows.ERROR_INSUFFICIENT_BUFFER
import platform.windows.ERROR_INVALID_PARAMETER
import platform.windows.ERROR_LOCK_VIOLATION
import platform.windows.ERROR_MORE_DATA
import platform.windows.ERROR_NOT_SAME_DEVICE
import platform.windows.ERROR_NOT_SUPPORTED
import platform.windows.ERROR_NO_MORE_FILES
import platform.windows.ERROR_PATH_NOT_FOUND
import platform.windows.ERROR_PROC_NOT_FOUND
import platform.windows.ERROR_PRIVILEGE_NOT_HELD
import platform.windows.ERROR_SHARING_VIOLATION
import platform.windows.FILE_BASIC_INFO
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILE_ATTRIBUTE_READONLY
import platform.windows.FILE_ATTRIBUTE_REPARSE_POINT
import platform.windows.FILE_APPEND_DATA
import platform.windows.FILE_BEGIN
import platform.windows.FILE_END_OF_FILE_INFO
import platform.windows.FILE_FLAG_BACKUP_SEMANTICS
import platform.windows.FILE_FLAG_OPEN_REPARSE_POINT
import platform.windows.FILE_MAP_COPY
import platform.windows.FILE_MAP_READ
import platform.windows.FILE_MAP_WRITE
import platform.windows.FILETIME
import platform.windows.FILE_READ_ATTRIBUTES
import platform.windows.FILE_WRITE_ATTRIBUTES
import platform.windows.GetKernelObjectSecurity
import platform.windows.FILE_SHARE_DELETE
import platform.windows.FILE_SHARE_READ
import platform.windows.FILE_SHARE_WRITE
import platform.windows.FILE_INFO_BY_HANDLE_CLASS
import platform.windows.FILE_ZERO_DATA_INFORMATION
import platform.windows.FindClose
import platform.windows.FindFirstFileW
import platform.windows.FindNextFileW
import platform.windows.FORMAT_MESSAGE_FROM_SYSTEM
import platform.windows.FORMAT_MESSAGE_IGNORE_INSERTS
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
import platform.windows.SECURITY_ATTRIBUTES
import platform.windows.SetEndOfFile
import platform.windows.SetFileInformationByHandle
import platform.windows.SetFilePointerEx
import platform.windows.SetFileTime
import platform.windows.SetKernelObjectSecurity
import platform.windows.SYSTEM_INFO
import platform.windows.TRUNCATE_EXISTING
import platform.windows.UnlockFileEx
import platform.windows.UnmapViewOfFile
import platform.windows.WIN32_FIND_DATAW
import platform.windows.WriteFile
import platform.windows.CREATE_ALWAYS
import platform.windows.CREATE_NEW
import platform.windows.DACL_SECURITY_INFORMATION
import platform.windows.GROUP_SECURITY_INFORMATION
import platform.windows.OWNER_SECURITY_INFORMATION
import platform.windows.READ_CONTROL
import platform.windows.WRITE_DAC
import platform.windows.WRITE_OWNER

fun FilesystemProvider.importReadableWindowsHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): ReadableFileHandle = importWindowsReadableHandle(path, handle, ownership)

fun FilesystemProvider.importWritableWindowsHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): WritableFileHandle = importWindowsWritableHandle(path, handle, ownership)

fun FilesystemProvider.importWindowsHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): FileHandle = importWindowsFileHandle(path, handle, ownership)

fun FilesystemProvider.importAtomicAppendWindowsHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
    unsafe: Boolean = false,
): AtomicAppendingFileHandle = importWindowsAtomicAppendHandle(path, handle, ownership, unsafe)

fun FilesystemProvider.importAssumedAtomicAppendWindowsHandleUnsafe(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): AtomicAppendingFileHandle = importWindowsAtomicAppendHandle(path, handle, ownership, unsafe = true)

fun Filesystem.importReadableWindowsHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): ReadableFileHandle = importWindowsReadableHandle(path, handle, ownership)

fun Filesystem.importWritableWindowsHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): WritableFileHandle = importWindowsWritableHandle(path, handle, ownership)

fun Filesystem.importWindowsHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): FileHandle = importWindowsFileHandle(path, handle, ownership)

fun Filesystem.importAtomicAppendWindowsHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
    unsafe: Boolean = false,
): AtomicAppendingFileHandle = importWindowsAtomicAppendHandle(path, handle, ownership, unsafe)

fun Filesystem.importAssumedAtomicAppendWindowsHandleUnsafe(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): AtomicAppendingFileHandle = importWindowsAtomicAppendHandle(path, handle, ownership, unsafe = true)

fun OpenFileHandle.borrowWindowsHandle(): platform.windows.HANDLE =
    windowsBorrowedHandleOf(this)
        ?: throw FilesystemException(
            "Open handle is not backed by a Windows HANDLE: $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "windows-handle",
        )

fun OpenFileHandle.duplicateWindowsHandle(): platform.windows.HANDLE =
    duplicateWindowsHandle(borrowWindowsHandle(), path)

private const val WINDOWS_EPOCH_OFFSET_100NS = 116444736000000000L
private const val WINDOWS_SYMBOLIC_LINK_FLAG_DIRECTORY: UInt = 0x1u
private const val WINDOWS_SYMBOLIC_LINK_FLAG_ALLOW_UNPRIVILEGED_CREATE: UInt = 0x2u
private const val WINDOWS_SYMLINK_REPARSE_FLAG_RELATIVE: UInt = 0x1u
private const val WINDOWS_FSCTL_SET_REPARSE_POINT: UInt = 0x000900A4u
private const val WINDOWS_FSCTL_GET_REPARSE_POINT: UInt = 0x000900A8u
private const val WINDOWS_FSCTL_QUERY_ALLOCATED_RANGES: UInt = 0x000940CFu
private const val WINDOWS_ALLOCATED_RANGE_BUFFER_SIZE = 16
private const val WINDOWS_QUERY_ALLOCATED_RANGES_BATCH = 256
private const val WINDOWS_IO_REPARSE_TAG_MOUNT_POINT: UInt = 0xA0000003u
private const val WINDOWS_IO_REPARSE_TAG_SYMLINK: UInt = 0xA000000Cu
private const val WINDOWS_MAXIMUM_REPARSE_DATA_BUFFER_SIZE: Int = 16 * 1024
private const val WINDOWS_FILE_ATTRIBUTE_HIDDEN: Int = 0x2
private const val WINDOWS_FILE_ATTRIBUTE_SYSTEM: Int = 0x4
private const val WINDOWS_FILE_ATTRIBUTE_ARCHIVE: Int = 0x20
private const val WINDOWS_FILE_ATTRIBUTE_SPARSE_FILE: Int = 0x200
private const val WINDOWS_FILE_ATTRIBUTE_COMPRESSED: Int = 0x800
private val WINDOWS_SETTABLE_DOS_ATTRIBUTE_MASK: UInt =
    FILE_ATTRIBUTE_READONLY.toUInt() or
        WINDOWS_FILE_ATTRIBUTE_HIDDEN.toUInt() or
        WINDOWS_FILE_ATTRIBUTE_SYSTEM.toUInt() or
        WINDOWS_FILE_ATTRIBUTE_ARCHIVE.toUInt()
@Suppress("DEPRECATION")
private val WINDOWS_FILE_BASIC_INFO_CLASS: FILE_INFO_BY_HANDLE_CLASS = platform.windows._FILE_INFO_BY_HANDLE_CLASS.byValue(0u)

private inline fun <T> withWindowsCreationSecurityAttributes(
    path: Path,
    creationAttributes: CreationAttributes,
    operation: String,
    block: (CPointer<SECURITY_ATTRIBUTES>?) -> T,
): T {
    if (creationAttributes.posixPermissions != null) {
        throw FilesystemException(
            "POSIX permissions are not supported on native Windows create-time attributes for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = operation,
        )
    }
    val descriptor = creationAttributes.windowsSecurityDescriptor ?: return block(null)
    return memScoped {
        val securityAttributes = alloc<SECURITY_ATTRIBUTES>()
        securityAttributes.nLength = sizeOf<SECURITY_ATTRIBUTES>().convert()
        securityAttributes.bInheritHandle = 0
        descriptor.toByteArray().usePinned { pinned ->
            securityAttributes.lpSecurityDescriptor = pinned.addressOf(0).reinterpret()
            block(securityAttributes.ptr)
        }
    }
}

internal actual object PlatformFilesystem {
    actual fun capabilities(): FilesystemCapabilities = WINDOWS_FILESYSTEM_CAPABILITIES

    actual fun metadataPreservationCapabilities(): MetadataPreservationCapabilities =
        WINDOWS_METADATA_PRESERVATION_CAPABILITIES

    actual fun tempDirectory(): Path = windowsTempDirectoryPath(getenv("TEMP")?.toKString(), getenv("TMP")?.toKString())

    actual fun openRejectingSymlinksInPathOrNull(
        path: Path,
        options: OpenOptions,
    ): FileHandle? = null

    actual fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle {
        val handle =
            openWindowsPathHandle(
                path = windowsPath(path),
                desiredAccess = FILE_READ_ATTRIBUTES.toUInt(),
                openFlags =
                    (
                        FILE_FLAG_BACKUP_SEMANTICS.toLong() or
                            (if (!followSymlinks) FILE_FLAG_OPEN_REPARSE_POINT.toLong() else 0L)
                    ).toUInt(),
            )
        if (isInvalidHandle(handle)) {
            val error = GetLastError()
            classifyWindowsDirectoryOpenFailure(path, followSymlinks, error)?.let { throw it }
            throw windowsException("open-directory", path, error)
        }

        val typedHandle = handle!!
        try {
            val info = readWindowsHandleInfo(typedHandle, path)
            if (shouldRejectWindowsNoFollowFinalReparse(followSymlinks, info.reparseTag)) {
                throw windowsNoFollowFinalLinkException(path, "open-directory")
            }
            if (!hasAttribute(info.attributes, FILE_ATTRIBUTE_DIRECTORY)) {
                throw FilesystemException(
                    "Path is not a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.NOT_DIRECTORY,
                    operation = "open-directory",
                )
            }
            return WindowsDirectoryHandle(
                path = path,
                handle = typedHandle,
                anchorFollowSymlinks = followSymlinks,
                anchorIdentity = info.identity,
            )
        } catch (t: Throwable) {
            CloseHandle(typedHandle)
            throw t
        }
    }

    actual fun openDirectoryRejectingSymlinksInPathOrNull(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle? = null

    actual fun open(
        path: Path,
        options: OpenOptions,
    ): FileHandle {
        val desiredAccess =
            when (options.accessMode) {
                AccessMode.READ_ONLY -> GENERIC_READ.toLong()
                AccessMode.WRITE_ONLY -> GENERIC_WRITE.toLong()
                AccessMode.READ_WRITE -> GENERIC_READ.toLong() or GENERIC_WRITE.toLong()
            }
        val creationDisposition =
            when (options.createDisposition) {
                CreateDisposition.OPEN_EXISTING -> OPEN_EXISTING
                CreateDisposition.OPEN_OR_CREATE -> OPEN_ALWAYS
                CreateDisposition.CREATE_NEW -> CREATE_NEW
                CreateDisposition.TRUNCATE_EXISTING -> TRUNCATE_EXISTING
                CreateDisposition.CREATE_OR_TRUNCATE -> CREATE_ALWAYS
            }
        val handle =
            withWindowsCreationSecurityAttributes(path, options.creationAttributes, "open") { securityAttributes ->
                CreateFileW(
                    windowsPath(path),
                    desiredAccess.toUInt(),
                    WINDOWS_FILE_SHARE_MODE,
                    securityAttributes,
                    creationDisposition.toUInt(),
                    (
                        FILE_ATTRIBUTE_NORMAL.toLong() or
                            (if (!options.followSymlinks) FILE_FLAG_OPEN_REPARSE_POINT.toLong() else 0L)
                    ).toUInt(),
                    null,
                )
            }
        if (isInvalidHandle(handle)) {
            val error = GetLastError()
            classifyWindowsOpenFailure(path, options, error, operation = "open")?.let { throw it }
            throw windowsException("open", path, error)
        }
        val typedHandle = handle!!
        try {
            val info = readWindowsHandleInfo(typedHandle, path)
            if (shouldRejectWindowsNoFollowFinalReparse(options.followSymlinks, info.reparseTag)) {
                throw windowsNoFollowFinalLinkException(path, "open")
            }
            if (hasAttribute(info.attributes, FILE_ATTRIBUTE_DIRECTORY)) {
                throw FilesystemException(
                    "Path is a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.IS_DIRECTORY,
                    operation = "open",
                )
            }
            return WindowsFileHandle(path, typedHandle)
        } catch (e: Throwable) {
            CloseHandle(typedHandle)
            throw e
        }
    }

    actual fun createAtomicReplaceTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): AtomicReplaceTempFile {
        repeat(128) {
            val candidate = childOf(directory, "$prefix${randomHexToken()}$suffix")
            val handle =
                withWindowsCreationSecurityAttributes(candidate, creationAttributes, "create-temp") { securityAttributes ->
                    CreateFileW(
                        windowsPath(candidate),
                        (GENERIC_READ.toLong() or GENERIC_WRITE.toLong()).toUInt(),
                        WINDOWS_FILE_SHARE_MODE,
                        securityAttributes,
                        CREATE_NEW.toUInt(),
                        FILE_ATTRIBUTE_NORMAL.toUInt(),
                        null,
                    )
                }
            if (!isInvalidHandle(handle)) {
                val typedHandle = handle!!
                try {
                    val identity = readWindowsHandleInfo(typedHandle, candidate).identity
                    return WindowsAtomicReplaceTempFile(
                        delegate = WindowsFileHandle(candidate, typedHandle),
                        initialIdentity = identity,
                    )
                } catch (t: Throwable) {
                    CloseHandle(typedHandle)
                    throw t
                }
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

    actual fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle {
        val creationDisposition = if (create) OPEN_ALWAYS else OPEN_EXISTING
        val handle =
            withWindowsCreationSecurityAttributes(path, creationAttributes, "open-atomic-append") { securityAttributes ->
                CreateFileW(
                    windowsPath(path),
                    FILE_APPEND_DATA.toUInt(),
                    WINDOWS_FILE_SHARE_MODE,
                    securityAttributes,
                    creationDisposition.toUInt(),
                    (
                        FILE_ATTRIBUTE_NORMAL.toLong() or
                            (if (!followSymlinks) FILE_FLAG_OPEN_REPARSE_POINT.toLong() else 0L)
                    ).toUInt(),
                    null,
                )
            }
        if (isInvalidHandle(handle)) {
            val error = GetLastError()
            classifyWindowsOpenFailure(
                path,
                OpenOptions.writeOnly(
                    createDisposition = if (create) CreateDisposition.OPEN_OR_CREATE else CreateDisposition.OPEN_EXISTING,
                    followSymlinks = followSymlinks,
                    creationAttributes = creationAttributes,
                ),
                error,
                operation = "open-atomic-append",
            )
                ?.let { throw it }
            throw windowsException("open-atomic-append", path, error)
        }
        val typedHandle = handle!!
        try {
            val info = readWindowsHandleInfo(typedHandle, path)
            if (shouldRejectWindowsNoFollowFinalReparse(followSymlinks, info.reparseTag)) {
                throw windowsNoFollowFinalLinkException(path, "open-atomic-append")
            }
            if (hasAttribute(info.attributes, FILE_ATTRIBUTE_DIRECTORY)) {
                throw FilesystemException(
                    "Path is a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.IS_DIRECTORY,
                    operation = "open-atomic-append",
                )
            }
            return WindowsAtomicAppendingFileHandle(path, typedHandle)
        } catch (e: Throwable) {
            CloseHandle(typedHandle)
            throw e
        }
    }

    actual fun openAtomicAppendRejectingSymlinksInPathOrNull(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle? = null

    actual fun stat(
        path: Path,
        followSymlinks: Boolean,
    ): FileMetadata = windowsStat(path, followSymlinks)

    actual fun sameFile(
        first: Path,
        second: Path,
        followSymlinks: Boolean,
    ): Boolean {
        val firstMetadata =
            try {
                stat(first, followSymlinks)
            } catch (e: FilesystemException) {
                if (e.code == FilesystemErrorCode.NOT_FOUND) {
                    return false
                }
                throw e
            }
        val secondMetadata =
            try {
                stat(second, followSymlinks)
            } catch (e: FilesystemException) {
                if (e.code == FilesystemErrorCode.NOT_FOUND) {
                    return false
                }
                throw e
            }
        val firstIdentity = firstMetadata.fileIdentity ?: return false
        val secondIdentity = secondMetadata.fileIdentity ?: return false
        return firstIdentity == secondIdentity
    }

    actual fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        followSymlinks: Boolean,
    ) {
        if (update.isEmpty) {
            return
        }
        withWindowsMetadataHandle(
            path = path,
            followSymlinks = followSymlinks,
            desiredAccess = FILE_WRITE_ATTRIBUTES.toUInt(),
            operation = "set-timestamps",
        ) { typedHandle ->
            memScoped {
                val creationTime = allocWindowsFileTime(update.createdAt)
                val accessTime = allocWindowsFileTime(update.accessedAt)
                val writeTime = allocWindowsFileTime(update.modifiedAt)
                if (SetFileTime(typedHandle, creationTime, accessTime, writeTime) == 0) {
                    throw windowsException("set-timestamps", path, GetLastError())
                }
            }
        }
    }

    actual fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "POSIX permissions are not supported on native Windows for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-posix-permissions",
        )
    }

    actual fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        followSymlinks: Boolean,
    ) {
        withWindowsMetadataHandle(
            path = path,
            followSymlinks = followSymlinks,
            desiredAccess = FILE_READ_ATTRIBUTES.toUInt() or FILE_WRITE_ATTRIBUTES.toUInt(),
            operation = "set-dos-attributes",
        ) { handle ->
            val current = readWindowsHandleInfo(handle, path).attributes
            val updated = applyWindowsDosAttributes(current, attributes)
            writeWindowsHandleBasicAttributes(handle, path, updated, operation = "set-dos-attributes")
        }
    }

    actual fun setOwner(
        path: Path,
        owner: FileOwner,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "Direct owner updates are not yet supported on native Windows for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-owner",
        )
    }

    actual fun setGroup(
        path: Path,
        group: FileGroup,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "Direct group updates are not yet supported on native Windows for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-group",
        )
    }

    actual fun readAcl(
        path: Path,
        followSymlinks: Boolean,
    ): FileAcl =
        throw FilesystemException(
            "ACL queries are not yet supported on native Windows for $path",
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
            "ACL updates are not yet supported on native Windows for $path",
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
            "Extended attributes are not supported on native Windows for $path",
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
            "Extended attributes are not supported on native Windows for $path",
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
            "Extended attributes are not supported on native Windows for $path",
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
            "Extended attributes are not supported on native Windows for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "remove-extended-attribute",
        )
    }

    actual fun readWindowsSecurityDescriptor(
        path: Path,
        followSymlinks: Boolean,
    ): WindowsSecurityDescriptor =
        withWindowsMetadataHandle(
            path = path,
            followSymlinks = followSymlinks,
            desiredAccess = READ_CONTROL.toUInt(),
            operation = "read-windows-security-descriptor",
        ) { handle ->
            readWindowsSecurityDescriptor(handle, path)
        }

    actual fun setWindowsSecurityDescriptor(
        path: Path,
        descriptor: WindowsSecurityDescriptor,
        followSymlinks: Boolean,
    ) {
        withWindowsMetadataHandle(
            path = path,
            followSymlinks = followSymlinks,
            desiredAccess = (WRITE_DAC.toLong() or WRITE_OWNER.toLong()).toUInt(),
            operation = "set-windows-security-descriptor",
        ) { handle ->
            writeWindowsSecurityDescriptor(handle, path, descriptor)
        }
    }

    actual fun setPosixFileFlags(
        path: Path,
        flags: PosixFileFlags,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "POSIX file flags are not supported on native Windows for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-posix-file-flags",
        )
    }

    actual fun createDirectory(
        path: Path,
        creationAttributes: CreationAttributes,
    ) {
        if (withWindowsCreationSecurityAttributes(path, creationAttributes, "mkdir") { securityAttributes ->
                CreateDirectoryW(windowsPath(path), securityAttributes)
            } != 0
        ) {
            return
        }
        throw windowsException("mkdir", path, GetLastError())
    }

    actual fun listEach(
        path: Path,
        emit: (Path) -> Unit,
    ) {
        val pattern = directoryPattern(path)
        memScoped {
            val data = alloc<WIN32_FIND_DATAW>()
            val handle = FindFirstFileW(pattern, data.ptr)
            if (isInvalidHandle(handle)) {
                val error = GetLastError()
                if (error == ERROR_FILE_NOT_FOUND.toUInt()) {
                    return@memScoped
                }
                throw windowsException("list", path, error)
            }

            try {
                while (true) {
                    val name = data.cFileName.toKStringFromUtf16()
                    if (name != "." && name != "..") {
                        emit(childOf(path, name))
                    }
                    if (FindNextFileW(handle, data.ptr) == 0) {
                        val error = GetLastError()
                        if (error == ERROR_NO_MORE_FILES.toUInt()) {
                            break
                        }
                        throw windowsException("list", path, error)
                    }
                }
            } finally {
                FindClose(handle)
            }
        }
    }

    actual fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path {
        repeat(128) {
            val candidate = childOf(directory, "$prefix${randomHexToken()}$suffix")
            val handle =
                withWindowsCreationSecurityAttributes(candidate, creationAttributes, "create-temp") { securityAttributes ->
                    CreateFileW(
                        windowsPath(candidate),
                        (GENERIC_READ.toLong() or GENERIC_WRITE.toLong()).toUInt(),
                        WINDOWS_FILE_SHARE_MODE,
                        securityAttributes,
                        CREATE_NEW.toUInt(),
                        FILE_ATTRIBUTE_NORMAL.toUInt(),
                        null,
                    )
                }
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

    actual fun createTempDirectory(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path {
        repeat(128) {
            val candidate = childOf(directory, "$prefix${randomHexToken()}$suffix")
            if (
                withWindowsCreationSecurityAttributes(candidate, creationAttributes, "create-temp-directory") { securityAttributes ->
                    CreateDirectoryW(windowsPath(candidate), securityAttributes)
                } != 0
            ) {
                return candidate
            }
            val error = GetLastError()
            if (error != ERROR_ALREADY_EXISTS.toUInt() && error != ERROR_FILE_EXISTS.toUInt()) {
                throw windowsException("create-temp-directory", candidate, error)
            }
        }

        throw FilesystemException(
            "Failed to create a unique temp directory in $directory after repeated attempts",
            path = directory,
            code = FilesystemErrorCode.IO,
            operation = "create-temp-directory",
        )
    }

    actual fun createSymbolicLink(
        link: Path,
        target: Path,
        targetIsDirectory: Boolean?,
    ) {
        val directoryTarget = inferWindowsSymbolicLinkDirectoryTarget(link, target, targetIsDirectory)
        val preferredFlags =
            WINDOWS_SYMBOLIC_LINK_FLAG_ALLOW_UNPRIVILEGED_CREATE or
                (if (directoryTarget) WINDOWS_SYMBOLIC_LINK_FLAG_DIRECTORY else 0u)
        val fallbackFlags = if (directoryTarget) WINDOWS_SYMBOLIC_LINK_FLAG_DIRECTORY else 0u
        val error =
            retryWindowsSymbolicLinkCreateWithoutUnprivilegedFlag(
                preferredFlags = preferredFlags,
                fallbackFlags = fallbackFlags,
                create = { flags ->
                    if (CreateSymbolicLinkW(windowsPath(link), windowsPath(target), flags) != 0.toUByte()) {
                        null
                    } else {
                        GetLastError()
                    }
                },
                shouldRetryWithoutUnprivilegedFlag = ::windowsSymlinkAllowUnprivilegedUnsupported,
            )
        if (error != null) {
            throw windowsException("symlink", target, error, link)
        }
    }

    actual fun readLinkInfo(path: Path): LinkInfo {
        val metadata = stat(path, followSymlinks = false)
        when {
            !metadata.isSymbolicLink ->
                throw FilesystemException(
                    "Path is not a symbolic link: $path",
                    path = path,
                    code = FilesystemErrorCode.INVALID_ARGUMENT,
                    operation = "readlink",
                )
        }

        val entryAttributes = findPathAttributes(windowsPath(path))
        val handle =
            CreateFileW(
                windowsPath(path),
                FILE_READ_ATTRIBUTES.toUInt(),
                WINDOWS_FILE_SHARE_MODE,
                null,
                OPEN_EXISTING.toUInt(),
                (FILE_FLAG_OPEN_REPARSE_POINT.toLong() or FILE_FLAG_BACKUP_SEMANTICS.toLong()).toUInt(),
                null,
            )
        if (isInvalidHandle(handle)) {
            throw windowsException("readlink", path, GetLastError())
        }

        val typedHandle = handle!!
        var failure: Throwable? = null
        try {
            return readWindowsReparseInfo(path, typedHandle, entryAttributes)
        } catch (t: Throwable) {
            failure = t
            throw t
        } finally {
            if (CloseHandle(typedHandle) == 0) {
                val closeFailure = windowsException("CloseHandle", path)
                val primary = failure
                if (primary == null) {
                    throw closeFailure
                }
                primary.addSuppressed(closeFailure)
            }
        }
    }

    actual fun readLink(path: Path): Path = readLinkInfo(path).target

    actual fun createHardLink(
        link: Path,
        existing: Path,
    ) {
        if (CreateHardLinkW(windowsPath(link), windowsPath(existing), null) == 0) {
            throw windowsException("hardlink", existing, GetLastError(), link)
        }
    }

    actual fun createLinkFromInfo(
        link: Path,
        info: LinkInfo,
    ) {
        when (info.kind) {
            LinkKind.SYMBOLIC_LINK ->
                createSymbolicLink(link, info.target, info.targetIsDirectoryHint)
            LinkKind.JUNCTION ->
                createWindowsJunctionFromLinkInfo(link, info)
        }
    }

    actual fun copyFileMetadata(
        source: Path,
        target: Path,
        followSourceSymlinks: Boolean,
        followTargetSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile {
        if (preservation.isEmpty) {
            return MetadataPreservationProfile.NONE
        }

        val sourceInfo = readWindowsCopySourceHandleInfo(source, null, followSourceSymlinks, preservation)
            ?: return MetadataPreservationProfile.NONE

        return withWindowsMetadataHandle(
            path = target,
            followSymlinks = followTargetSymlinks,
            desiredAccess = FILE_READ_ATTRIBUTES.toUInt() or FILE_WRITE_ATTRIBUTES.toUInt(),
            operation = "copy-metadata",
        ) { typedHandle ->
            copyWindowsMetadataFromInfoToHandle(source, target, sourceInfo, typedHandle, preservation, sourceMetadataSnapshot)
        }
    }

    actual fun copyFileMetadataToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle?,
        target: Path,
        targetHandle: WritableFileHandle,
        followSourceSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile? {
        if (preservation.isEmpty) {
            return MetadataPreservationProfile.NONE
        }
        val typedTargetHandle = windowsFileHandleOf(targetHandle) ?: return null
        val sourceInfo = readWindowsCopySourceHandleInfo(source, sourceHandle, followSourceSymlinks, preservation)
            ?: return MetadataPreservationProfile.NONE
        return copyWindowsMetadataFromInfoToHandle(source, target, sourceInfo, typedTargetHandle, preservation, sourceMetadataSnapshot)
    }

    actual fun cloneFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): Boolean = false

    actual fun fastCopyFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): CopyResult? = null

    actual fun sparseCopyFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
        bufferSize: Int,
    ): CopyResult? = windowsSparseCopyFileToOpenHandle(source, sourceHandle, target, targetHandle, bufferSize)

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
            throw windowsException(if (atomic) "rename-atomic" else "rename", source, targetPath = target)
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

internal fun windowsTempDirectoryPath(
    temp: String?,
    tmp: String?,
): Path =
    Path(
        temp?.takeUnless { it.isEmpty() } ?:
            tmp?.takeUnless { it.isEmpty() } ?:
            "C:\\Windows\\Temp",
    )

internal data class WindowsHandleInfo(
    val attributes: UInt,
    val size: Long?,
    val identity: FileIdentity?,
    val createdAt: Instant?,
    val modifiedAt: Instant?,
    val accessedAt: Instant?,
    val linkCount: Long?,
    val reparseTag: UInt?,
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
            throw FilesystemException(
                "Path does not exist: $path",
                path = path,
                code = FilesystemErrorCode.NOT_FOUND,
                operation = FilesystemOperation.STAT.tag(),
            )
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
                    throw FilesystemException(
                        "Path does not exist: $path",
                        path = path,
                        code = FilesystemErrorCode.NOT_FOUND,
                        operation = FilesystemOperation.STAT.tag(),
                    )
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
            throw FilesystemException(
                "Path does not exist: $path",
                path = path,
                code = FilesystemErrorCode.NOT_FOUND,
                operation = FilesystemOperation.STAT.tag(),
            )
        }
        throw windowsException("stat", path, error)
    }

    try {
        val info = handleInfoProvider(handle!!, path)
        val type =
            when {
                !followSymlinks && hasAttribute(entryAttributes, FILE_ATTRIBUTE_REPARSE_POINT) ->
                    if (isWindowsLinkLikeReparseTag(info.reparseTag)) {
                        EntryType.SYMLINK
                    } else {
                        EntryType.OTHER
                    }
                hasAttribute(info.attributes, FILE_ATTRIBUTE_DIRECTORY) -> EntryType.DIRECTORY
                else -> EntryType.FILE
            }

        return FileMetadata(
            path = path,
            type = type,
            size = logicalMetadataSize(type, info.size),
            fileIdentity = info.identity,
            allocation = windowsAllocationInfo(info.attributes),
            createdAt = info.createdAt,
            modifiedAt = info.modifiedAt,
            accessedAt = info.accessedAt,
            dosAttributes = windowsDosAttributes(info.attributes),
            linkCount = info.linkCount,
            windowsReparseMetadata =
                info.reparseTag?.let { tag ->
                    WindowsReparseMetadata(
                        tag = tag.toLong(),
                        isLinkLike = isWindowsLinkLikeReparseTag(tag),
                    )
                },
            windowsReparseTag = info.reparseTag?.toLong(),
        )
    } finally {
        CloseHandle(handle)
    }
}

private class WindowsDirectoryHandle(
    override val path: Path,
    private val handle: platform.windows.HANDLE,
    private val anchorFollowSymlinks: Boolean,
    private val anchorIdentity: FileIdentity?,
    private val lifecycle: HandleLifecycleState = HandleLifecycleState(),
) : DirectoryHandle, SelfStatDirectoryHandle {
    override val semantics: DirectoryHandleSemantics
        get() = DirectoryHandleSemantics.VERIFIED_PATH_FALLBACK

    override fun statSelf(): FileMetadata {
        checkOpen()
        ensurePathFallbackStillMatches("stat")
        val info = readWindowsHandleInfo(handle, path)
        return FileMetadata(
            path = path,
            type = EntryType.DIRECTORY,
            size = null,
            fileIdentity = info.identity,
            allocation = windowsAllocationInfo(info.attributes),
            createdAt = info.createdAt,
            modifiedAt = info.modifiedAt,
            accessedAt = info.accessedAt,
            dosAttributes = windowsDosAttributes(info.attributes),
            linkCount = info.linkCount,
            windowsReparseMetadata =
                info.reparseTag?.let { tag ->
                    WindowsReparseMetadata(
                        tag = tag.toLong(),
                        isLinkLike = isWindowsLinkLikeReparseTag(tag),
                    )
                },
            windowsReparseTag = info.reparseTag?.toLong(),
        )
    }

    override fun listEntriesEach(visitor: (DirectoryEntry) -> Unit) {
        checkOpen()
        ensurePathFallbackStillMatches("list")
        val pattern = directoryPattern(path)
        memScoped {
            val data = alloc<WIN32_FIND_DATAW>()
            val findHandle = FindFirstFileW(pattern, data.ptr)
            if (isInvalidHandle(findHandle)) {
                val error = GetLastError()
                if (error == ERROR_FILE_NOT_FOUND.toUInt()) {
                    return@memScoped
                }
                throw windowsException("list", path, error)
            }
            try {
                while (true) {
                    val entry = windowsDirectoryEntry(path, data)
                    if (entry != null) {
                        visitor(entry)
                    }
                    if (FindNextFileW(findHandle, data.ptr) == 0) {
                        val error = GetLastError()
                        if (error == ERROR_NO_MORE_FILES.toUInt()) {
                            break
                        }
                        throw windowsException("list", path, error)
                    }
                }
            } finally {
                FindClose(findHandle)
            }
        }
    }

    override fun listEach(visitor: (EntryName) -> Unit) {
        checkOpen()
        ensurePathFallbackStillMatches("list")
        val pattern = directoryPattern(path)
        memScoped {
            val data = alloc<WIN32_FIND_DATAW>()
            val findHandle = FindFirstFileW(pattern, data.ptr)
            if (isInvalidHandle(findHandle)) {
                val error = GetLastError()
                if (error == ERROR_FILE_NOT_FOUND.toUInt()) {
                    return@memScoped
                }
                throw windowsException("list", path, error)
            }
            try {
                while (true) {
                    val name = data.cFileName.toKStringFromUtf16()
                    if (name != "." && name != "..") {
                        visitor(EntryName.parse(name))
                    }
                    if (FindNextFileW(findHandle, data.ptr) == 0) {
                        val error = GetLastError()
                        if (error == ERROR_NO_MORE_FILES.toUInt()) {
                            break
                        }
                        throw windowsException("list", path, error)
                    }
                }
            } finally {
                FindClose(findHandle)
            }
        }
    }

    override fun stat(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): FileMetadata {
        checkOpen()
        ensurePathFallbackStillMatches("stat")
        return windowsStat(directoryEntryPath(path, name), symlinkPolicy.followsFinalComponent)
    }

    override fun openReadOnly(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): ReadableFileHandle {
        checkOpen()
        ensurePathFallbackStillMatches("open")
        return PlatformFilesystem.open(directoryEntryPath(path, name), OpenOptions.readOnly(symlinkPolicy = symlinkPolicy))
    }

    override fun open(
        name: EntryName,
        request: OpenRequest,
    ): OpenFileHandle {
        checkOpen()
        ensurePathFallbackStillMatches("open")
        val childPath = directoryEntryPath(path, name)
        val options =
            request.toOpenOptionsOrNull()
                ?: throw FilesystemException(
                    "DirectoryHandle.open does not support ${request.intent::class.simpleName}: $childPath",
                    path = childPath,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operation = "open",
                )
        return PlatformFilesystem.open(childPath, options)
    }

    override fun openReadWrite(
        name: EntryName,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): FileHandle {
        checkOpen()
        ensurePathFallbackStillMatches("open")
        return PlatformFilesystem.open(
            directoryEntryPath(path, name),
            OpenOptions.readWrite(
                createDisposition = createDisposition(create, createNew, truncateExisting),
                symlinkPolicy = symlinkPolicy,
            ),
        )
    }

    override fun openWriteOnly(
        name: EntryName,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): WritableFileHandle {
        checkOpen()
        ensurePathFallbackStillMatches("open")
        return PlatformFilesystem.open(
            directoryEntryPath(path, name),
            OpenOptions.writeOnly(
                createDisposition = createDisposition(create, createNew, truncateExisting),
                symlinkPolicy = symlinkPolicy,
            ),
        )
    }

    override fun openDirectory(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): DirectoryHandle {
        checkOpen()
        ensurePathFallbackStillMatches("open-directory")
        return PlatformFilesystem.openDirectory(
            directoryEntryPath(path, name),
            symlinkPolicy.followsFinalComponent,
        )
    }

    override fun createDirectory(name: EntryName) {
        checkOpen()
        ensurePathFallbackStillMatches("mkdir")
        PlatformFilesystem.createDirectory(directoryEntryPath(path, name), CreationAttributes.NONE)
    }

    override fun delete(
        name: EntryName,
        ignoreMissing: Boolean,
    ) {
        checkOpen()
        ensurePathFallbackStillMatches("delete")
        PlatformFilesystem.deleteLeaf(directoryEntryPath(path, name), ignoreMissing)
    }

    override fun move(
        name: EntryName,
        targetDirectory: DirectoryHandle,
        targetName: EntryName,
        replaceExisting: Boolean,
        atomic: Boolean,
    ) {
        checkOpen()
        val targetHandle = requireWindowsDirectoryHandle(targetDirectory, path, if (atomic) "rename-atomic" else "rename")
        targetHandle.checkOpen()
        val operation = if (atomic) "rename-atomic" else "rename"
        ensurePathFallbackStillMatches(operation)
        targetHandle.ensurePathFallbackStillMatches(operation)
        PlatformFilesystem.move(
            directoryEntryPath(path, name),
            directoryEntryPath(targetHandle.path, targetName),
            replaceExisting,
            atomic,
        )
    }

    override fun createHardLink(
        name: EntryName,
        existingDirectory: DirectoryHandle,
        existingName: EntryName,
    ) {
        checkOpen()
        ensurePathFallbackStillMatches("hardlink")
        val existingHandle = requireWindowsDirectoryHandle(existingDirectory, path, "hardlink")
        existingHandle.checkOpen()
        existingHandle.ensurePathFallbackStillMatches("hardlink")
        PlatformFilesystem.createHardLink(
            directoryEntryPath(path, name),
            directoryEntryPath(existingHandle.path, existingName),
        )
    }

    override fun createSymbolicLink(
        name: EntryName,
        target: Path,
        targetIsDirectory: Boolean?,
    ) {
        checkOpen()
        ensurePathFallbackStillMatches("symlink")
        PlatformFilesystem.createSymbolicLink(directoryEntryPath(path, name), target, targetIsDirectory)
    }

    override fun readLink(name: EntryName): Path {
        checkOpen()
        ensurePathFallbackStillMatches("readlink")
        return PlatformFilesystem.readLink(directoryEntryPath(path, name))
    }

    override fun sync() {
        checkOpen()
        ensurePathFallbackStillMatches("fsync-directory")
        PlatformFilesystem.syncDirectory(path)
    }

    override fun close() {
        closeHandleFailClosed(lifecycle) {
            if (CloseHandle(handle) == 0) {
                throw windowsException("close", path)
            }
        }
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path, "Directory handle")
    }

    private fun ensurePathFallbackStillMatches(operation: String) {
        val current =
            try {
                windowsStat(path, anchorFollowSymlinks)
            } catch (e: FilesystemException) {
                if (e.code == FilesystemErrorCode.NOT_FOUND) {
                    null
                } else {
                    throw e
                }
            }
        if (current == null || !current.isDirectory || (anchorIdentity != null && current.fileIdentity != anchorIdentity)) {
            throw FilesystemException(
                "Directory handle for $path is stale; verified path fallback refused to operate on a different directory",
                path = path,
                code = FilesystemErrorCode.IO,
                operation = operation,
            )
        }
    }
}

private fun requireWindowsDirectoryHandle(
    handle: DirectoryHandle,
    path: Path,
    operation: String,
): WindowsDirectoryHandle =
    handle as? WindowsDirectoryHandle
        ?: throw FilesystemException(
            "Directory handle is not backed by the native Windows filesystem implementation: ${handle.path}",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = operation,
        )

private fun importWindowsReadableHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership,
): ReadableFileHandle = importWindowsFileHandle(path, handle, ownership)

private fun importWindowsWritableHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership,
): WritableFileHandle = importWindowsFileHandle(path, handle, ownership)

private fun importWindowsFileHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership,
): FileHandle =
    WindowsFileHandle(
        path = path,
        handle = handle,
        closeAction = windowsImportedCloseAction(path, ownership),
    )

private fun importWindowsAtomicAppendHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    ownership: HandleImportOwnership,
    unsafe: Boolean,
): AtomicAppendingFileHandle =
    validatedWindowsAtomicAppendHandle(path, handle, unsafe).let { validatedHandle ->
    WindowsAtomicAppendingFileHandle(
        path = path,
        handle = validatedHandle,
        closeAction = windowsImportedCloseAction(path, ownership),
    )
    }

private fun validatedWindowsAtomicAppendHandle(
    path: Path,
    handle: platform.windows.HANDLE,
    unsafe: Boolean,
): platform.windows.HANDLE {
    if (unsafe) {
        return handle
    }
    throw FilesystemException(
        "Windows cannot verify whether imported HANDLE append semantics for $path were opened with FILE_APPEND_DATA behavior; pass unsafe = true only for a trusted append-configured handle.",
        path = path,
        code = FilesystemErrorCode.UNSUPPORTED,
        operation = "windows-handle",
    )
}

private fun windowsImportedCloseAction(
    path: Path,
    ownership: HandleImportOwnership,
): (platform.windows.HANDLE) -> Unit =
    when (ownership) {
        HandleImportOwnership.TAKE_OWNERSHIP ->
            { importedHandle ->
                if (CloseHandle(importedHandle) == 0) {
                    throw windowsException("close", path)
                }
            }
        HandleImportOwnership.BORROW -> { _ -> }
    }

private class WindowsFileHandle(
    override val path: Path,
    internal val handle: platform.windows.HANDLE,
    private val closeAction: (platform.windows.HANDLE) -> Unit = { importedHandle ->
        if (CloseHandle(importedHandle) == 0) {
            throw windowsException("close", path)
        }
    },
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
                    throw windowsException(
                        "FSCTL_SET_SPARSE",
                        path,
                        error,
                        operationKind = FilesystemOperation.FSCTL_SET_SPARSE,
                    )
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
                    throw windowsException(
                        "FSCTL_SET_ZERO_DATA",
                        path,
                        error,
                        operationKind = FilesystemOperation.FSCTL_SET_ZERO_DATA,
                    )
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
        closeHandleFailClosed(lifecycle) {
            closeAction(handle)
        }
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
        emptyFileMappingOrNull(this, offset, length, mode)?.let { return it }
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

private class WindowsAtomicAppendingFileHandle(
    override val path: Path,
    internal val handle: platform.windows.HANDLE,
    private val closeAction: (platform.windows.HANDLE) -> Unit = { importedHandle ->
        if (CloseHandle(importedHandle) == 0) {
            throw windowsException("close", path)
        }
    },
) : AtomicAppendingFileHandle {
    private val lifecycle = HandleLifecycleState()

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

    override fun append(
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        checkOpen()
        requireSlice(source.size, sourceOffset, byteCount)
        if (byteCount == 0) return 0

        return memScoped {
            val bytesWritten = UIntArray(1)
            bytesWritten.usePinned { count ->
                source.usePinned { pinned ->
                    if (
                        WriteFile(
                            handle,
                            pinned.addressOf(sourceOffset),
                            byteCount.toUInt(),
                            count.addressOf(0).reinterpret(),
                            null,
                        ) == 0
                    ) {
                        throw windowsException("append", path)
                    }
                }
            }
            bytesWritten[0].toInt()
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

    override fun close() {
        closeHandleFailClosed(lifecycle) {
            closeAction(handle)
        }
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path)
    }
}

private class WindowsAtomicReplaceTempFile(
    internal val delegate: WindowsFileHandle,
    private val initialIdentity: FileIdentity?,
) : AtomicReplaceTempFile, FileHandle by delegate {
    override fun verifyPathStillMatches() {
        val current =
            try {
                PlatformFilesystem.stat(path, followSymlinks = false)
            } catch (e: FilesystemException) {
                if (e.code == FilesystemErrorCode.NOT_FOUND) {
                    throw FilesystemException(
                        "Atomic replace temp file no longer exists at $path",
                        path = path,
                        code = FilesystemErrorCode.IO,
                        operation = "atomic-replace-temp-verify",
                    )
                }
                throw e
            }
        if (initialIdentity != null && current.fileIdentity != initialIdentity) {
            throw FilesystemException(
                "Atomic replace temp path no longer refers to the opened file: $path",
                path = path,
                code = FilesystemErrorCode.IO,
                operation = "atomic-replace-temp-verify",
            )
        }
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
        if (unmapped) {
            return
        }
        unmapped = true
        var failure: Throwable? = null
        if (UnmapViewOfFile(rawAddress) == 0) {
            failure =
                windowsException(
                    "UnmapViewOfFile",
                    path,
                    operationKind = FilesystemOperation.UNMAP_VIEW_OF_FILE,
                )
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
                if (closed || !lifecycle.close()) {
                    return
                }
                closed = true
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

private val WINDOWS_DATA_ONLY_SYNC_GUARANTEE: CapabilityGuarantee = CapabilityGuarantee.BEST_EFFORT

private val WINDOWS_FILESYSTEM_CAPABILITIES =
    FilesystemCapabilities(
        dataOnlySync = WINDOWS_DATA_ONLY_SYNC_GUARANTEE,
        fullSync = CapabilityGuarantee.GUARANTEED,
        directorySync = CapabilityGuarantee.UNAVAILABLE,
        atomicReplace = CapabilityGuarantee.GUARANTEED,
        noReplaceMove = CapabilityGuarantee.GUARANTEED,
        atomicAppend = CapabilityGuarantee.GUARANTEED,
        noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
        replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
        preallocation = CapabilityGuarantee.BEST_EFFORT,
        holePunching = CapabilityGuarantee.BEST_EFFORT,
        rangeLocks = CapabilityGuarantee.GUARANTEED,
        memoryMap = CapabilityGuarantee.GUARANTEED,
        directMappedViews = CapabilityGuarantee.GUARANTEED,
        creationTimestamp = CapabilityGuarantee.BEST_EFFORT,
    )

private val WINDOWS_METADATA_PRESERVATION_CAPABILITIES =
    metadataPreservationCapabilitiesOf(
        MetadataPreservationAspect.DOS_ATTRIBUTES to CapabilityGuarantee.GUARANTEED,
        MetadataPreservationAspect.LAST_MODIFIED_TIME to CapabilityGuarantee.GUARANTEED,
        MetadataPreservationAspect.LAST_ACCESSED_TIME to CapabilityGuarantee.GUARANTEED,
        MetadataPreservationAspect.CREATION_TIME to CapabilityGuarantee.GUARANTEED,
    )

private val WINDOWS_FILE_SHARE_MODE: UInt =
    (FILE_SHARE_READ.toLong() or FILE_SHARE_WRITE.toLong() or FILE_SHARE_DELETE.toLong()).toUInt()

internal fun windowsNtDataSyncAvailableForTesting(): Boolean = WINDOWS_NT_DATA_SYNC_AVAILABLE

internal fun windowsEnvDisabledValueForTesting(raw: String?): Boolean = windowsEnvDisabledValue(raw)

private fun randomHexToken(): String {
    val randomBytes = ByteArray(16)
    randomBytes.usePinned { pinned ->
        val status = kotlin_filesystem_windows_fill_random(pinned.addressOf(0).reinterpret(), randomBytes.size.toUInt())
        if (status != 0) {
            throw FilesystemException(
                "Failed to generate secure random bytes for a temp name",
                code = FilesystemErrorCode.IO,
                operation = "create-temp",
            )
        }
    }
    return randomBytes.toHexLowercase()
}

private fun ByteArray.toHexLowercase(): String {
    val result = CharArray(size * 2)
    var index = 0
    for (byte in this) {
        val value = byte.toInt() and 0xff
        result[index++] = HEX_DIGITS[value ushr 4]
        result[index++] = HEX_DIGITS[value and 0x0f]
    }
    return result.concatToString()
}

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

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
): platform.windows.HANDLE? = openWindowsPathHandle(path, FILE_READ_ATTRIBUTES.toUInt(), openFlags)

private fun openWindowsPathHandle(
    path: String,
    desiredAccess: UInt,
    openFlags: UInt,
): platform.windows.HANDLE? =
    CreateFileW(
        path,
        desiredAccess,
        WINDOWS_FILE_SHARE_MODE,
        null,
        OPEN_EXISTING.toUInt(),
        openFlags,
        null,
    )

private inline fun <T> withWindowsMetadataHandle(
    path: Path,
    followSymlinks: Boolean,
    desiredAccess: UInt,
    operation: String,
    block: (platform.windows.HANDLE) -> T,
): T {
    val handle = openWindowsMetadataHandle(path, followSymlinks, desiredAccess, operation)
    var failure: Throwable? = null
    try {
        return block(handle)
    } catch (t: Throwable) {
        failure = t
        throw t
    } finally {
        if (CloseHandle(handle) == 0) {
            val closeFailure = windowsException("CloseHandle", path)
            val primary = failure
            if (primary == null) {
                throw closeFailure
            }
            primary.addSuppressed(closeFailure)
        }
    }
}

private fun openWindowsMetadataHandle(
    path: Path,
    followSymlinks: Boolean,
    desiredAccess: UInt,
    operation: String,
): platform.windows.HANDLE {
    val pathString = windowsPath(path)
    windowsStat(path, followSymlinks)

    val openFlags =
        FILE_FLAG_BACKUP_SEMANTICS.toLong() or
            (if (!followSymlinks) FILE_FLAG_OPEN_REPARSE_POINT.toLong() else 0L)
    val handle = openWindowsPathHandle(pathString, desiredAccess, openFlags.toUInt())
    if (isInvalidHandle(handle)) {
        throw windowsException(operation, path, GetLastError())
    }
    return handle!!
}

private val WINDOWS_BASIC_SECURITY_INFORMATION: UInt =
    OWNER_SECURITY_INFORMATION.toUInt() or
        GROUP_SECURITY_INFORMATION.toUInt() or
        DACL_SECURITY_INFORMATION.toUInt()

private fun readWindowsSecurityDescriptor(
    handle: platform.windows.HANDLE,
    path: Path,
): WindowsSecurityDescriptor =
    memScoped {
        val requiredSize = alloc<platform.windows.DWORDVar>()
        if (
            GetKernelObjectSecurity(
                handle,
                WINDOWS_BASIC_SECURITY_INFORMATION,
                null,
                0u,
                requiredSize.ptr,
            ) == 0
        ) {
            val error = GetLastError()
            if (error != ERROR_INSUFFICIENT_BUFFER.toUInt()) {
                throw windowsException("read-windows-security-descriptor", path, error)
            }
        }
        val byteCount = requiredSize.value.toInt()
        if (byteCount <= 0) {
            throw windowsException("read-windows-security-descriptor", path, ERROR_INSUFFICIENT_BUFFER.toUInt())
        }
        val buffer = ByteArray(byteCount)
        val success =
            buffer.usePinned { pinned ->
                GetKernelObjectSecurity(
                    handle,
                    WINDOWS_BASIC_SECURITY_INFORMATION,
                    pinned.addressOf(0).reinterpret(),
                    byteCount.toUInt(),
                    requiredSize.ptr,
                )
            }
        if (success == 0) {
            throw windowsException("read-windows-security-descriptor", path, GetLastError())
        }
        WindowsSecurityDescriptor(buffer.copyOf(requiredSize.value.toInt()))
    }

private fun writeWindowsSecurityDescriptor(
    handle: platform.windows.HANDLE,
    path: Path,
    descriptor: WindowsSecurityDescriptor,
) {
    val bytes = descriptor.toByteArray()
    val success =
        bytes.usePinned { pinned ->
            SetKernelObjectSecurity(
                handle,
                WINDOWS_BASIC_SECURITY_INFORMATION,
                pinned.addressOf(0).reinterpret(),
            )
        }
    if (success == 0) {
        throw windowsException("set-windows-security-descriptor", path, GetLastError())
    }
}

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
            identity = readWindowsFileIdentity(handle, info),
            createdAt = fileTimeToInstant(info.ftCreationTime.dwLowDateTime, info.ftCreationTime.dwHighDateTime),
            modifiedAt = fileTimeToInstant(info.ftLastWriteTime.dwLowDateTime, info.ftLastWriteTime.dwHighDateTime),
            accessedAt = fileTimeToInstant(info.ftLastAccessTime.dwLowDateTime, info.ftLastAccessTime.dwHighDateTime),
            linkCount = info.nNumberOfLinks.toLong(),
            reparseTag = readWindowsHandleReparseTag(handle, path, info.dwFileAttributes),
        )
    }

private fun readWindowsCopySourceHandleInfo(
    source: Path,
    sourceHandle: ReadableFileHandle?,
    followSourceSymlinks: Boolean,
    preservation: MetadataPreservationProfile,
): WindowsHandleInfo? {
    if (!(MetadataPreservationAspect.DOS_ATTRIBUTES in preservation) && !preservation.preservesAnyTimestamp) {
        return null
    }

    val typedSourceHandle = windowsFileHandleOf(sourceHandle)
    if (typedSourceHandle != null) {
        return readWindowsHandleInfo(typedSourceHandle, source)
    }

    val sourceMetadata =
        try {
            windowsStat(source, followSourceSymlinks)
        } catch (e: FilesystemException) {
            if (e.code == FilesystemErrorCode.NOT_FOUND) {
                return null
            }
            throw e
        }
    if (!sourceMetadata.isRegularFile && !sourceMetadata.isDirectory) {
        return null
    }

    return withWindowsMetadataHandle(
        path = source,
        followSymlinks = followSourceSymlinks,
        desiredAccess = FILE_READ_ATTRIBUTES.toUInt(),
        operation = "copy-metadata",
    ) { handle ->
        readWindowsHandleInfo(handle, source)
    }
}

private fun copyWindowsMetadataFromInfoToHandle(
    source: Path,
    target: Path,
    sourceInfo: WindowsHandleInfo,
    targetHandle: platform.windows.HANDLE,
    preservation: MetadataPreservationProfile,
    sourceMetadataSnapshot: FileMetadata?,
): MetadataPreservationProfile {
    var applied = MetadataPreservationProfile.NONE
    if (MetadataPreservationAspect.DOS_ATTRIBUTES in preservation) {
        val currentAttributes = readWindowsHandleInfo(targetHandle, target).attributes
        val updatedAttributes =
            applyWindowsDosAttributes(
                currentAttributes = currentAttributes,
                attributes = windowsDosAttributes(sourceInfo.attributes),
            )
        writeWindowsHandleBasicAttributes(targetHandle, target, updatedAttributes, operation = "copy-metadata")
        applied += MetadataPreservationAspect.DOS_ATTRIBUTES
    }

    if (!preservation.preservesAnyTimestamp) {
        return applied
    }

    val creationInstant =
        when {
            MetadataPreservationAspect.CREATION_TIME !in preservation -> null
            sourceMetadataSnapshot != null -> sourceMetadataSnapshot.createdAt
            else -> sourceInfo.createdAt
        }
    val accessInstant =
        when {
            MetadataPreservationAspect.LAST_ACCESSED_TIME !in preservation -> null
            sourceMetadataSnapshot != null -> sourceMetadataSnapshot.accessedAt
            else -> sourceInfo.accessedAt
        }
    val writeInstant =
        when {
            MetadataPreservationAspect.LAST_MODIFIED_TIME !in preservation -> null
            sourceMetadataSnapshot != null -> sourceMetadataSnapshot.modifiedAt
            else -> sourceInfo.modifiedAt
        }
    memScoped {
        val creationTime = allocWindowsFileTime(creationInstant)
        val accessTime = allocWindowsFileTime(accessInstant)
        val writeTime = allocWindowsFileTime(writeInstant)
        if (SetFileTime(targetHandle, creationTime, accessTime, writeTime) == 0) {
            throw windowsException("copy-metadata", source, GetLastError(), target)
        }
    }
    if (creationInstant != null) {
        applied += MetadataPreservationAspect.CREATION_TIME
    }
    if (accessInstant != null) {
        applied += MetadataPreservationAspect.LAST_ACCESSED_TIME
    }
    if (writeInstant != null) {
        applied += MetadataPreservationAspect.LAST_MODIFIED_TIME
    }
    return applied
}

private fun windowsBorrowedHandleOf(handle: OpenFileHandle?): platform.windows.HANDLE? =
    when (handle) {
        is WindowsFileHandle -> handle.handle
        is WindowsAtomicAppendingFileHandle -> handle.handle
        is WindowsAtomicReplaceTempFile -> handle.delegate.handle
        else -> null
    }

private fun windowsFileHandleOf(handle: OpenFileHandle?): platform.windows.HANDLE? = windowsBorrowedHandleOf(handle)

private fun writeWindowsHandleBasicAttributes(
    handle: platform.windows.HANDLE,
    path: Path,
    attributes: UInt,
    operation: String,
) = memScoped {
    val info = alloc<FILE_BASIC_INFO>()
    memset(info.ptr, 0, sizeOf<FILE_BASIC_INFO>().convert())
    info.FileAttributes = normalizeWindowsBasicAttributesForWrite(attributes)
    if (
        SetFileInformationByHandle(
            handle,
            WINDOWS_FILE_BASIC_INFO_CLASS,
            info.ptr,
            sizeOf<FILE_BASIC_INFO>().convert(),
        ) == 0
    ) {
        throw windowsException(operation, path, GetLastError())
    }
}

private fun MemScope.readWindowsFileIdentity(
    handle: platform.windows.HANDLE,
    fallbackInfo: BY_HANDLE_FILE_INFORMATION,
): FileIdentity {
    val fileIdInfo = alloc<kotlin_filesystem_windows_file_id_info_result>()
    if (kotlin_filesystem_windows_query_file_id_info(handle, fileIdInfo.ptr) != 0) {
        val fileId = WindowsFileId.fromHex(windowsFileIdHex(fileIdInfo))
        return FileIdentity.fromUtf8(
            "windows:${fileIdInfo.volume_serial_number}:${fileId.toHexString()}",
            objectId =
                WindowsFileObjectId(
                    volumeSerialNumber = fileIdInfo.volume_serial_number.toULong(),
                    fileId = fileId,
                ),
        )
    }

    val fallbackFileId =
        WindowsFileId.fromULong(
            combineDwords(fallbackInfo.nFileIndexHigh, fallbackInfo.nFileIndexLow).toULong(),
        )
    return FileIdentity.fromUtf8(
        "windows:${fallbackInfo.dwVolumeSerialNumber.toULong()}:${fallbackFileId.toHexString()}",
        objectId =
            WindowsFileObjectId(
                volumeSerialNumber = fallbackInfo.dwVolumeSerialNumber.toULong(),
                fileId = fallbackFileId,
            ),
    )
}

private fun windowsFileIdHex(info: kotlin_filesystem_windows_file_id_info_result): String =
    info.file_id_hex.toKString()

private fun windowsAllocationInfo(attributes: UInt): FileAllocationInfo =
    FileAllocationInfo(
        isSparse = hasAttribute(attributes, WINDOWS_FILE_ATTRIBUTE_SPARSE_FILE),
        isCompressed = hasAttribute(attributes, WINDOWS_FILE_ATTRIBUTE_COMPRESSED),
    )

private fun windowsSparseCopyFileToOpenHandle(
    source: Path,
    sourceHandle: ReadableFileHandle,
    target: Path,
    targetHandle: WritableFileHandle,
    bufferSize: Int,
): CopyResult? {
    val typedSourceHandle = windowsFileHandleOf(sourceHandle) ?: return null
    val typedTargetHandle = windowsFileHandleOf(targetHandle) ?: return null
    val logicalSize = sourceHandle.size()
    if (logicalSize == 0L) {
        targetHandle.truncate(0L)
        return CopyResult(bytesCopied = 0L, method = CopyMethod.BUFFERED)
    }

    val initialBatch = windowsQueryAllocatedRanges(typedSourceHandle, source, 0L, logicalSize) ?: return null
    if (
        !initialBatch.hasMore &&
        initialBatch.ranges.size == 1 &&
        initialBatch.ranges[0].offset == 0L &&
        initialBatch.ranges[0].length >= logicalSize
    ) {
        return null
    }
    if (!windowsMarkHandleSparse(typedTargetHandle, target)) {
        return null
    }

    targetHandle.truncate(0L)
    targetHandle.truncate(logicalSize)

    var observedHole = false
    var nextExpectedOffset = 0L
    var queryOffset = 0L
    var batch = initialBatch

    while (true) {
        if (batch.ranges.isEmpty()) {
            observedHole = observedHole || nextExpectedOffset < logicalSize
            break
        }

        batch.ranges.forEach { extent ->
            if (extent.offset > nextExpectedOffset) {
                observedHole = true
            }
            copyExtentRange(sourceHandle, targetHandle, extent.offset, extent.length, bufferSize)
            nextExpectedOffset = extent.offset + extent.length
            queryOffset = nextExpectedOffset
        }

        if (!batch.hasMore || queryOffset >= logicalSize) {
            if (nextExpectedOffset < logicalSize) {
                observedHole = true
            }
            break
        }

        batch = windowsQueryAllocatedRanges(typedSourceHandle, source, queryOffset, logicalSize - queryOffset)
            ?: throw FilesystemException(
                "copy-sparse query unexpectedly became unsupported for $source",
                path = source,
                targetPath = target,
                code = FilesystemErrorCode.IO,
                operation = "copy-sparse",
            )
    }

    return CopyResult(
        bytesCopied = logicalSize,
        method = if (observedHole) CopyMethod.SPARSE_AWARE else CopyMethod.BUFFERED,
    )
}

private data class WindowsAllocatedRangeBatch(
    val ranges: List<CopyExtent>,
    val hasMore: Boolean,
)

private fun windowsQueryAllocatedRanges(
    handle: platform.windows.HANDLE,
    path: Path,
    offset: Long,
    length: Long,
): WindowsAllocatedRangeBatch? {
    requireOffset(offset)
    require(length >= 0L) {
        "length must be >= 0, got $length"
    }
    if (length == 0L) {
        return WindowsAllocatedRangeBatch(emptyList(), hasMore = false)
    }

    val input = ByteArray(WINDOWS_ALLOCATED_RANGE_BUFFER_SIZE)
    writeWindowsLongLe(input, 0, offset)
    writeWindowsLongLe(input, 8, length)
    val output = ByteArray(WINDOWS_ALLOCATED_RANGE_BUFFER_SIZE * WINDOWS_QUERY_ALLOCATED_RANGES_BATCH)
    val bytesReturned = UIntArray(1)

    val (ok, error) =
        bytesReturned.usePinned { count ->
            input.usePinned { inputPinned ->
                output.usePinned { outputPinned ->
                    val result =
                        DeviceIoControl(
                            handle,
                            WINDOWS_FSCTL_QUERY_ALLOCATED_RANGES,
                            inputPinned.addressOf(0),
                            input.size.toUInt(),
                            outputPinned.addressOf(0),
                            output.size.toUInt(),
                            count.addressOf(0).reinterpret(),
                            null,
                        )
                    (result != 0) to if (result != 0) 0u else GetLastError()
                }
            }
        }

    if (!ok && windowsAllocatedRangesUnsupported(error)) {
        return null
    }

    val returned = bytesReturned[0].toInt()
    if (!ok && error != ERROR_MORE_DATA.toUInt()) {
        throw windowsException(
            "copy-sparse",
            path,
            error,
            operationKind = FilesystemOperation.COPY,
        )
    }
    require(returned % WINDOWS_ALLOCATED_RANGE_BUFFER_SIZE == 0) {
        "FSCTL_QUERY_ALLOCATED_RANGES returned $returned bytes, not a whole number of range records"
    }

    val count = returned / WINDOWS_ALLOCATED_RANGE_BUFFER_SIZE
    val ranges = ArrayList<CopyExtent>(count)
    repeat(count) { index ->
        val base = index * WINDOWS_ALLOCATED_RANGE_BUFFER_SIZE
        val rangeOffset = readWindowsLongLe(output, base)
        val rangeLength = readWindowsLongLe(output, base + 8)
        if (rangeLength > 0L) {
            ranges += CopyExtent(offset = rangeOffset, length = rangeLength)
        }
    }
    return WindowsAllocatedRangeBatch(
        ranges = ranges,
        hasMore = !ok && error == ERROR_MORE_DATA.toUInt(),
    )
}

private fun windowsMarkHandleSparse(
    handle: platform.windows.HANDLE,
    path: Path,
): Boolean {
    val bytesReturned = UIntArray(1)
    val ok =
        bytesReturned.usePinned { count ->
            DeviceIoControl(
                handle,
                FSCTL_SET_SPARSE.toUInt(),
                null,
                0u,
                null,
                0u,
                count.addressOf(0).reinterpret(),
                null,
            )
        }
    if (ok != 0) {
        return true
    }
    val error = GetLastError()
    if (windowsAllocatedRangesUnsupported(error)) {
        return false
    }
    throw windowsException(
        "copy-sparse",
        path,
        error,
        operationKind = FilesystemOperation.FSCTL_SET_SPARSE,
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

private fun windowsDirectoryEntry(
    directory: Path,
    data: WIN32_FIND_DATAW,
): DirectoryEntry? {
    val name = data.cFileName.toKStringFromUtf16()
    if (name == "." || name == "..") {
        return null
    }
    val entryName = EntryName.parse(name)
    return DirectoryEntry(
        name = entryName,
        typeHint = windowsDirectoryEntryTypeHint(data.dwFileAttributes, data.dwReserved0),
        path = directoryEntryPath(directory, entryName),
    )
}

private fun windowsDirectoryEntryTypeHint(
    attributes: UInt,
    reparseTag: UInt,
): EntryType =
    when {
        hasAttribute(attributes, FILE_ATTRIBUTE_REPARSE_POINT) ->
            if (isWindowsLinkLikeReparseTag(reparseTag)) {
                EntryType.SYMLINK
            } else {
                EntryType.OTHER
            }
        hasAttribute(attributes, FILE_ATTRIBUTE_DIRECTORY) -> EntryType.DIRECTORY
        else -> EntryType.FILE
    }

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

private data class WindowsReparseData(
    val buffer: ByteArray,
    val byteCount: Int,
)

private fun readWindowsHandleReparseTag(
    handle: platform.windows.HANDLE,
    path: Path,
    attributes: UInt,
): UInt? {
    if (!hasAttribute(attributes, FILE_ATTRIBUTE_REPARSE_POINT)) {
        return null
    }
    val data = readWindowsReparseData(handle, path, operation = "stat")
    require(data.byteCount >= 8) {
        "Invalid reparse buffer length ${data.byteCount}"
    }
    return readWindowsUIntLe(data.buffer, 0)
}

private fun readWindowsReparseTarget(
    path: Path,
    handle: platform.windows.HANDLE,
): Path {
    val entryAttributes = findPathAttributes(windowsPath(path))
    return readWindowsReparseInfo(path, handle, entryAttributes).target
}

private fun readWindowsReparseInfo(
    path: Path,
    handle: platform.windows.HANDLE,
    entryAttributes: UInt,
): LinkInfo {
    val data = readWindowsReparseData(handle, path, operation = "readlink")
    return parseWindowsReparseInfo(data.buffer, data.byteCount, path, entryAttributes)
}

private fun readWindowsReparseData(
    handle: platform.windows.HANDLE,
    path: Path,
    operation: String,
): WindowsReparseData {
    val buffer = ByteArray(WINDOWS_MAXIMUM_REPARSE_DATA_BUFFER_SIZE)
    val bytesReturned = UIntArray(1)
    bytesReturned.usePinned { count ->
        buffer.usePinned { pinned ->
            if (
                DeviceIoControl(
                    handle,
                    WINDOWS_FSCTL_GET_REPARSE_POINT,
                    null,
                    0u,
                    pinned.addressOf(0),
                    buffer.size.toUInt(),
                    count.addressOf(0).reinterpret(),
                    null,
                ) == 0
            ) {
                throw windowsException(operation, path, GetLastError())
            }
        }
    }
    return WindowsReparseData(buffer, bytesReturned[0].toInt())
}

private fun isWindowsLinkLikeReparseTag(tag: UInt?): Boolean =
    tag == WINDOWS_IO_REPARSE_TAG_SYMLINK || tag == WINDOWS_IO_REPARSE_TAG_MOUNT_POINT

internal fun parseWindowsReparseTargetForTesting(
    buffer: ByteArray,
    byteCount: Int,
): Path = parseWindowsReparseTarget(buffer, byteCount, Path("C:\\test-link"))

internal fun parseWindowsReparseInfoForTesting(
    buffer: ByteArray,
    byteCount: Int,
    entryAttributes: UInt = 0u,
): LinkInfo = parseWindowsReparseInfo(buffer, byteCount, Path("C:\\test-link"), entryAttributes)

private fun parseWindowsReparseTarget(
    buffer: ByteArray,
    byteCount: Int,
    path: Path,
): Path = parseWindowsReparseInfo(buffer, byteCount, path, entryAttributes = 0u).target

private fun parseWindowsReparseInfo(
    buffer: ByteArray,
    byteCount: Int,
    path: Path,
    entryAttributes: UInt,
): LinkInfo {
    require(byteCount >= 8) {
        "Invalid reparse buffer length $byteCount"
    }

    val tag = readWindowsUIntLe(buffer, 0)
    return when (tag) {
        WINDOWS_IO_REPARSE_TAG_SYMLINK -> {
            require(byteCount >= 20) {
                "Invalid symbolic-link reparse buffer length $byteCount"
            }
            val substituteOffset = readWindowsUShortLe(buffer, 8).toInt()
            val substituteLength = readWindowsUShortLe(buffer, 10).toInt()
            val printOffset = readWindowsUShortLe(buffer, 12).toInt()
            val printLength = readWindowsUShortLe(buffer, 14).toInt()
            val flags = readWindowsUIntLe(buffer, 16)
            val target =
                decodeWindowsStoredReparseTarget(
                    buffer = buffer,
                    pathBufferOffset = 20,
                    substituteOffset = substituteOffset,
                    substituteLength = substituteLength,
                    printOffset = printOffset,
                    printLength = printLength,
                )
            LinkInfo(
                kind = LinkKind.SYMBOLIC_LINK,
                target = Path(target),
                isRelative = (flags and WINDOWS_SYMLINK_REPARSE_FLAG_RELATIVE) != 0u,
                targetIsDirectoryHint = hasAttribute(entryAttributes, FILE_ATTRIBUTE_DIRECTORY),
                windowsReparseTag = tag.toLong(),
            )
        }
        WINDOWS_IO_REPARSE_TAG_MOUNT_POINT -> {
            require(byteCount >= 16) {
                "Invalid mount-point reparse buffer length $byteCount"
            }
            val substituteOffset = readWindowsUShortLe(buffer, 8).toInt()
            val substituteLength = readWindowsUShortLe(buffer, 10).toInt()
            val printOffset = readWindowsUShortLe(buffer, 12).toInt()
            val printLength = readWindowsUShortLe(buffer, 14).toInt()
            val target =
                decodeWindowsStoredReparseTarget(
                    buffer = buffer,
                    pathBufferOffset = 16,
                    substituteOffset = substituteOffset,
                    substituteLength = substituteLength,
                    printOffset = printOffset,
                    printLength = printLength,
                )
            LinkInfo(
                kind = LinkKind.JUNCTION,
                target = Path(target),
                isRelative = false,
                targetIsDirectoryHint = true,
                windowsReparseTag = tag.toLong(),
            )
        }
        else ->
            throw FilesystemException(
                "readLink does not support reparse tag 0x${tag.toString(16)} for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = "readlink",
            )
    }
}

private fun decodeWindowsStoredReparseTarget(
    buffer: ByteArray,
    pathBufferOffset: Int,
    substituteOffset: Int,
    substituteLength: Int,
    printOffset: Int,
    printLength: Int,
): String =
    decodeWindowsReparseTargetPath(buffer, pathBufferOffset, printOffset, printLength)
        .takeIf { it.isNotEmpty() }
        ?: normalizeWindowsSubstituteTarget(
            decodeWindowsReparseTargetPath(buffer, pathBufferOffset, substituteOffset, substituteLength),
        )

private fun decodeWindowsReparseTargetPath(
    buffer: ByteArray,
    pathBufferOffset: Int,
    stringOffset: Int,
    stringLength: Int,
): String {
    if (stringLength == 0) {
        return ""
    }
    require(stringOffset >= 0) {
        "stringOffset must be >= 0, got $stringOffset"
    }
    require(stringLength >= 0 && stringLength % 2 == 0) {
        "stringLength must be a non-negative UTF-16 byte count, got $stringLength"
    }
    val start = pathBufferOffset + stringOffset
    val end = start + stringLength
    require(end <= buffer.size) {
        "Reparse target slice start=$start end=$end exceeds buffer size ${buffer.size}"
    }
    return buildString(stringLength / 2) {
        var index = start
        while (index < end) {
            append(readWindowsUShortLe(buffer, index).toInt().toChar())
            index += 2
        }
    }
}

private fun normalizeWindowsSubstituteTarget(target: String): String =
    when {
        target.startsWith("\\??\\UNC\\", ignoreCase = true) -> "\\\\${target.removePrefix("\\??\\UNC\\")}"
        target.startsWith("\\??\\", ignoreCase = true) -> target.removePrefix("\\??\\")
        else -> target
    }

private fun readWindowsUShortLe(
    buffer: ByteArray,
    offset: Int,
): UShort {
    require(offset >= 0 && offset + 1 < buffer.size) {
        "offset $offset is outside buffer size ${buffer.size}"
    }
    val low = buffer[offset].toInt() and 0xff
    val high = buffer[offset + 1].toInt() and 0xff
    return ((high shl 8) or low).toUShort()
}

private fun readWindowsUIntLe(
    buffer: ByteArray,
    offset: Int,
): UInt {
    require(offset >= 0 && offset + 3 < buffer.size) {
        "offset $offset is outside buffer size ${buffer.size}"
    }
    val b0 = buffer[offset].toLong() and 0xff
    val b1 = buffer[offset + 1].toLong() and 0xff
    val b2 = buffer[offset + 2].toLong() and 0xff
    val b3 = buffer[offset + 3].toLong() and 0xff
    return (b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)).toUInt()
}

private fun readWindowsLongLe(
    buffer: ByteArray,
    offset: Int,
): Long {
    require(offset >= 0 && offset + 7 < buffer.size) {
        "offset $offset is outside buffer size ${buffer.size}"
    }
    var value = 0L
    for (index in 0 until 8) {
        value = value or ((buffer[offset + index].toLong() and 0xffL) shl (index * 8))
    }
    return value
}

private fun createWindowsJunctionFromLinkInfo(
    link: Path,
    info: LinkInfo,
) {
    if (info.isRelative) {
        throw FilesystemException(
            "Junction targets must be absolute: ${info.target}",
            path = info.target,
            targetPath = link,
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = "symlink",
        )
    }
    if (info.targetIsDirectoryHint == false) {
        throw FilesystemException(
            "Junction targets must be directories: ${info.target}",
            path = info.target,
            targetPath = link,
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = "symlink",
        )
    }

    if (CreateDirectoryW(windowsPath(link), null) == 0) {
        throw windowsException("symlink", link, GetLastError(), info.target)
    }

    var cleanupNeeded = true
    val handle =
        CreateFileW(
            windowsPath(link),
            GENERIC_WRITE.toUInt(),
            WINDOWS_FILE_SHARE_MODE,
            null,
            OPEN_EXISTING.toUInt(),
            (FILE_FLAG_OPEN_REPARSE_POINT.toLong() or FILE_FLAG_BACKUP_SEMANTICS.toLong()).toUInt(),
            null,
        )
    if (isInvalidHandle(handle)) {
        bestEffortDeleteWindowsPathNoFollow(link)
        throw windowsException("symlink", link, GetLastError(), info.target)
    }

    val typedHandle = handle!!
    var failure: Throwable? = null
    try {
        val buffer = windowsMountPointReparseBuffer(info.target)
        val bytesReturned = UIntArray(1)
        bytesReturned.usePinned { count ->
            buffer.usePinned { pinned ->
                if (
                    DeviceIoControl(
                        typedHandle,
                        WINDOWS_FSCTL_SET_REPARSE_POINT,
                        pinned.addressOf(0),
                        buffer.size.toUInt(),
                        null,
                        0u,
                        count.addressOf(0).reinterpret(),
                        null,
                    ) == 0
                ) {
                    throw windowsException("symlink", link, GetLastError(), info.target)
                }
            }
        }
        cleanupNeeded = false
    } catch (t: Throwable) {
        failure = t
        throw t
    } finally {
        if (CloseHandle(typedHandle) == 0) {
            val closeFailure = windowsException("CloseHandle", link)
            val primary = failure
            if (primary == null) {
                throw closeFailure
            }
            primary.addSuppressed(closeFailure)
        }
        if (cleanupNeeded) {
            bestEffortDeleteWindowsPathNoFollow(link)
        }
    }
}

private fun windowsMountPointReparseBuffer(target: Path): ByteArray {
    val substituteTarget = windowsMountPointSubstituteTarget(target.toString())
    val printTarget = normalizeWindowsSubstituteTarget(substituteTarget)
    val substituteBytes = windowsUtf16LeBytes(substituteTarget)
    val printBytes = windowsUtf16LeBytes(printTarget)
    val nullTerminator = byteArrayOf(0, 0)
    val pathBufferOffset = 16
    val pathBufferSize = substituteBytes.size + nullTerminator.size + printBytes.size + nullTerminator.size
    val buffer = ByteArray(pathBufferOffset + pathBufferSize)
    writeWindowsUIntLe(buffer, 0, WINDOWS_IO_REPARSE_TAG_MOUNT_POINT)
    writeWindowsUShortLe(buffer, 4, (buffer.size - 8).toUShort())
    writeWindowsUShortLe(buffer, 8, 0u.toUShort())
    writeWindowsUShortLe(buffer, 10, substituteBytes.size.toUShort())
    writeWindowsUShortLe(buffer, 12, (substituteBytes.size + nullTerminator.size).toUShort())
    writeWindowsUShortLe(buffer, 14, printBytes.size.toUShort())
    substituteBytes.copyInto(buffer, destinationOffset = pathBufferOffset)
    printBytes.copyInto(
        buffer,
        destinationOffset = pathBufferOffset + substituteBytes.size + nullTerminator.size,
    )
    return buffer
}

private fun windowsMountPointSubstituteTarget(target: String): String {
    val normalized = target.replace('/', '\\')
    return when {
        normalized.startsWith("\\??\\UNC\\", ignoreCase = true) -> normalized
        normalized.startsWith("\\??\\", ignoreCase = true) -> normalized
        normalized.startsWith("\\\\?\\UNC\\", ignoreCase = true) -> "\\??\\UNC\\${normalized.removePrefix("\\\\?\\UNC\\")}"
        normalized.startsWith("\\\\?\\", ignoreCase = true) -> "\\??\\${normalized.removePrefix("\\\\?\\")}"
        normalized.startsWith("\\\\") -> "\\??\\UNC\\${normalized.removePrefix("\\\\")}"
        else -> "\\??\\${normalizeWindowsAbsolutePath(normalized)}"
    }
}

private fun windowsUtf16LeBytes(value: String): ByteArray {
    val bytes = ByteArray(value.length * 2)
    value.forEachIndexed { index, ch ->
        val code = ch.code
        bytes[index * 2] = (code and 0xff).toByte()
        bytes[(index * 2) + 1] = ((code ushr 8) and 0xff).toByte()
    }
    return bytes
}

private fun writeWindowsUShortLe(
    buffer: ByteArray,
    offset: Int,
    value: UShort,
) {
    val code = value.toInt()
    buffer[offset] = (code and 0xff).toByte()
    buffer[offset + 1] = ((code ushr 8) and 0xff).toByte()
}

private fun writeWindowsUIntLe(
    buffer: ByteArray,
    offset: Int,
    value: UInt,
) {
    val code = value.toLong()
    buffer[offset] = (code and 0xff).toByte()
    buffer[offset + 1] = ((code ushr 8) and 0xff).toByte()
    buffer[offset + 2] = ((code ushr 16) and 0xff).toByte()
    buffer[offset + 3] = ((code ushr 24) and 0xff).toByte()
}

private fun writeWindowsLongLe(
    buffer: ByteArray,
    offset: Int,
    value: Long,
) {
    require(offset >= 0 && offset + 7 < buffer.size) {
        "offset $offset is outside buffer size ${buffer.size}"
    }
    require(value >= 0L) {
        "value must be >= 0, got $value"
    }
    for (index in 0 until 8) {
        buffer[offset + index] = ((value ushr (index * 8)) and 0xffL).toByte()
    }
}

private fun bestEffortDeleteWindowsPathNoFollow(path: Path) {
    val attributes = GetFileAttributesW(windowsPath(path))
    if (attributes == INVALID_FILE_ATTRIBUTES) {
        return
    }
    if (hasAttribute(attributes, FILE_ATTRIBUTE_DIRECTORY)) {
        RemoveDirectoryW(windowsPath(path))
    } else {
        DeleteFileW(windowsPath(path))
    }
}

internal fun inferWindowsSymbolicLinkDirectoryTarget(
    link: Path,
    target: Path,
    targetIsDirectory: Boolean?,
    statProvider: (Path, Boolean) -> FileMetadata = ::windowsStat,
): Boolean {
    targetIsDirectory?.let { return it }

    val inferredTargetPath = resolveWindowsSymlinkInferenceTarget(link, target)
    val metadata =
        try {
            statProvider(inferredTargetPath, true)
        } catch (e: FilesystemException) {
            if (e.code == FilesystemErrorCode.NOT_FOUND) {
                throw FilesystemException(
                    "Cannot infer symbolic-link target type for missing target $target resolved from $link; specify targetIsDirectory explicitly",
                    path = inferredTargetPath,
                    targetPath = link,
                    code = FilesystemErrorCode.INVALID_ARGUMENT,
                    operation = "symlink",
                )
            }
            throw e
        }
    return metadata.isDirectory
}

private fun resolveWindowsSymlinkInferenceTarget(
    link: Path,
    target: Path,
): Path {
    val rawTarget = target.toString()
    return if (isRelativeWindowsSymlinkTarget(rawTarget)) {
        childOf(parentOf(link) ?: Path("."), rawTarget)
    } else {
        target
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

private fun isRelativeWindowsSymlinkTarget(path: String): Boolean =
    path.isNotEmpty() &&
        !hasWindowsDevicePrefix(path) &&
        !path.startsWith("\\") &&
        !path.startsWith("/") &&
        !(path.length >= 2 && path[1] == ':')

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
        else -> throw windowsException("replace-file", source, error, target)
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
    val unixTicks = fileTime - WINDOWS_EPOCH_OFFSET_100NS
    val seconds = floorDivLong(unixTicks, 10_000_000L)
    val tickRemainder = floorModLong(unixTicks, 10_000_000L)
    return runCatching { Instant.fromEpochSeconds(seconds, tickRemainder * 100L) }.getOrNull()
}

private fun instantToWindowsFileTime(instant: Instant): Long =
    WINDOWS_EPOCH_OFFSET_100NS +
        (instant.epochSeconds * 10_000_000L) +
        (instant.nanosecondsOfSecond.toLong() / 100L)

private fun windowsDosAttributes(attributes: UInt): DosFileAttributes =
    DosFileAttributes(
        readOnly = hasAttribute(attributes, FILE_ATTRIBUTE_READONLY),
        hidden = hasAttribute(attributes, WINDOWS_FILE_ATTRIBUTE_HIDDEN),
        system = hasAttribute(attributes, WINDOWS_FILE_ATTRIBUTE_SYSTEM),
        archive = hasAttribute(attributes, WINDOWS_FILE_ATTRIBUTE_ARCHIVE),
    )

private fun withWindowsAttribute(
    attributes: UInt,
    flag: Int,
    enabled: Boolean,
): UInt {
    val mask = flag.toUInt()
    return if (enabled) {
        attributes or mask
    } else {
        attributes and mask.inv()
    }
}

private fun applyWindowsDosAttributes(
    currentAttributes: UInt,
    attributes: DosFileAttributes,
): UInt {
    var updated = currentAttributes and WINDOWS_SETTABLE_DOS_ATTRIBUTE_MASK.inv()
    updated = withWindowsAttribute(updated, FILE_ATTRIBUTE_READONLY, attributes.readOnly)
    updated = withWindowsAttribute(updated, WINDOWS_FILE_ATTRIBUTE_HIDDEN, attributes.hidden)
    updated = withWindowsAttribute(updated, WINDOWS_FILE_ATTRIBUTE_SYSTEM, attributes.system)
    updated = withWindowsAttribute(updated, WINDOWS_FILE_ATTRIBUTE_ARCHIVE, attributes.archive)
    return normalizeWindowsBasicAttributesForWrite(updated)
}

private fun normalizeWindowsBasicAttributesForWrite(attributes: UInt): UInt {
    val normal = FILE_ATTRIBUTE_NORMAL.toUInt()
    return when {
        attributes == 0u -> normal
        attributes == normal -> normal
        (attributes and normal) != 0u -> attributes and normal.inv()
        else -> attributes
    }
}

private fun MemScope.allocWindowsFileTime(instant: Instant?): CPointer<FILETIME>? {
    instant ?: return null
    val raw = instantToWindowsFileTime(instant)
    val fileTime = alloc<FILETIME>()
    fileTime.dwLowDateTime = (raw and 0xffff_ffffL).toUInt()
    fileTime.dwHighDateTime = ((raw ushr 32) and 0xffff_ffffL).toUInt()
    return fileTime.ptr
}

private fun windowsException(
    operation: String,
    path: Path,
    explicitError: UInt = GetLastError(),
    targetPath: Path? = null,
    operationKind: FilesystemOperation = FilesystemOperation.fromLegacyLabel(operation),
): FilesystemException =
    FilesystemException(
        "$operation failed for " +
            if (targetPath != null) {
                "$path -> $targetPath"
            } else {
                path.toString()
            } +
            ": ${windowsErrorMessage(explicitError)}",
        path = path,
        targetPath = targetPath,
        code = windowsErrorCode(explicitError),
        operationKind = operationKind,
        operationDetail = operation,
        platformError = FilesystemPlatformError.WindowsWin32(explicitError.toLong()),
    )

internal fun windowsErrorMessageForTesting(error: UInt): String = windowsErrorMessage(error)

internal fun windowsErrorCodeForTesting(error: UInt): FilesystemErrorCode = windowsErrorCode(error)

internal fun windowsNoFollowRejectsReparseTagForTesting(tag: UInt?): Boolean =
    shouldRejectWindowsNoFollowFinalReparse(followSymlinks = false, reparseTag = tag)

private fun classifyWindowsDirectoryOpenFailure(
    path: Path,
    followSymlinks: Boolean,
    error: UInt,
): FilesystemException? {
    val metadata =
        runCatching { windowsStat(path, followSymlinks) }
            .getOrNull()
            ?: return null
    return when {
        !followSymlinks && metadata.isSymbolicLink ->
            FilesystemException(
                "Path is a symbolic link and followSymlinks=false: $path",
                path = path,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = "open-directory",
            )
        !metadata.isDirectory ->
            FilesystemException(
                "Path is not a directory: $path",
                path = path,
                code = FilesystemErrorCode.NOT_DIRECTORY,
                operation = "open-directory",
            )
        else -> null
    }
}

private fun classifyWindowsOpenFailure(
    path: Path,
    options: OpenOptions,
    error: UInt,
    operation: String,
): FilesystemException? {
    val metadata =
        runCatching { windowsStat(path, followSymlinks = false) }
            .getOrNull()
    if (metadata != null) {
        if (shouldRejectWindowsNoFollowFinalReparse(options.followSymlinks, metadata.windowsReparseTag?.toUInt())) {
            return windowsNoFollowFinalLinkException(path, operation)
        }
        if (metadata.isDirectory) {
            return FilesystemException(
                "Path is a directory: $path",
                path = path,
                code = FilesystemErrorCode.IS_DIRECTORY,
                operation = operation,
            )
        }
    }
    return if (windowsErrorCode(error) == FilesystemErrorCode.INVALID_ARGUMENT &&
        metadata != null &&
        shouldRejectWindowsNoFollowFinalReparse(options.followSymlinks, metadata.windowsReparseTag?.toUInt())
    ) {
        windowsNoFollowFinalLinkException(path, operation)
    } else {
        null
    }
}

private fun shouldRejectWindowsNoFollowFinalReparse(
    followSymlinks: Boolean,
    reparseTag: UInt?,
): Boolean = !followSymlinks && isWindowsLinkLikeReparseTag(reparseTag)

private fun windowsNoFollowFinalLinkException(
    path: Path,
    operation: String,
): FilesystemException =
    FilesystemException(
        "Path is a symbolic link and followSymlinks=false: $path",
        path = path,
        code = FilesystemErrorCode.INVALID_ARGUMENT,
        operation = operation,
    )

private fun windowsErrorMessage(error: UInt): String {
    val formatted = windowsFormatMessage(error)
    return if (formatted == null) {
        "win32=$error"
    } else {
        "$formatted (win32=$error)"
    }
}

private fun windowsFormatMessage(error: UInt): String? =
    memScoped {
        val buffer = allocArray<UShortVar>(512)
        val flags = (FORMAT_MESSAGE_FROM_SYSTEM.toLong() or FORMAT_MESSAGE_IGNORE_INSERTS.toLong()).toUInt()
        val length =
            platform.windows.FormatMessageW(
                flags,
                null,
                error,
                0u,
                buffer,
                512u,
                null,
            )
        if (length == 0u) {
            return@memScoped null
        }
        buffer.toKStringFromUtf16().trim().trimEnd('.').takeIf { it.isNotBlank() }
    }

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
            -> FilesystemErrorCode.UNSUPPORTED
        ERROR_INVALID_HANDLE.toUInt() -> FilesystemErrorCode.IO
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

private fun windowsAllocatedRangesUnsupported(error: UInt): Boolean =
    error == ERROR_INVALID_FUNCTION.toUInt() ||
        error == ERROR_NOT_SUPPORTED.toUInt() ||
        error == ERROR_INVALID_PARAMETER.toUInt()

private fun windowsSymlinkAllowUnprivilegedUnsupported(error: UInt): Boolean =
    error == ERROR_INVALID_PARAMETER.toUInt() ||
        error == ERROR_INVALID_FUNCTION.toUInt() ||
        error == ERROR_NOT_SUPPORTED.toUInt()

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
