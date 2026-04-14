@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_at_fdcwd
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_at_symlink_nofollow
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_chmod
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_fchmod
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_fstatat
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_futimens_set
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_linkat
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_mkdtemp
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_mkdir
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_mkdirat
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_mkstemp
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_mkstemps
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_openat
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_readlinkat
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_renameat
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_symlinkat
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_unlinkat
import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_unlinkat_removedir
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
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
import kotlin.time.Instant
import platform.posix.EACCES
import platform.posix.EAGAIN
import platform.posix.EEXIST
import platform.posix.EINVAL
import platform.posix.EINTR
import platform.posix.ELOOP
import platform.posix.EISDIR
import platform.posix.ENOSPC
import platform.posix.ENOSYS
import platform.posix.ENOENT
import platform.posix.ENOTDIR
import platform.posix.ENOTEMPTY
import platform.posix.ENOTSUP
import platform.posix.ENXIO
import platform.posix.EOPNOTSUPP
import platform.posix.EPERM
import platform.posix.EXDEV
import platform.posix.FD_CLOEXEC
import platform.posix.F_GETFD
import platform.posix.F_GETFL
import platform.posix.F_RDLCK
import platform.posix.F_SETLK
import platform.posix.F_SETLKW
import platform.posix.F_SETFD
import platform.posix.F_UNLCK
import platform.posix.F_WRLCK
import platform.posix.MAP_FAILED
import platform.posix.MAP_PRIVATE
import platform.posix.MAP_SHARED
import platform.posix.MS_SYNC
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
import platform.posix.PROT_READ
import platform.posix.PROT_WRITE
import platform.posix.SEEK_SET
import platform.posix.S_IFDIR
import platform.posix.S_IFLNK
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.chown
import platform.posix.close as posixClose
import platform.posix.chmod
import platform.posix.closedir
import platform.posix.dup
import platform.posix.errno
import platform.posix.fdopendir
import platform.posix.fcntl
import platform.posix.fchown
import platform.posix.fstat
import platform.posix.fsync
import platform.posix.ftruncate
import platform.posix.getenv
import platform.posix.getpagesize
import platform.posix.lchown
import platform.posix.link
import platform.posix.lseek
import platform.posix.memcpy
import platform.posix.mmap
import platform.posix.msync
import platform.posix.munmap
import platform.posix.pread
import platform.posix.pwrite
import platform.posix.readdir
import platform.posix.remove
import platform.posix.rename
import platform.posix.strerror
import platform.posix.write
import platform.posix.lstat as posixLstat
import platform.posix.mkdir as posixMkdir
import platform.posix.open as posixOpen
import platform.posix.readlink as posixReadlink
import platform.posix.stat as PosixStat
import platform.posix.stat as posixStat
import platform.posix.symlink as posixSymlink

internal const val DEFAULT_FILE_MODE = 438
private const val DEFAULT_DIRECTORY_MODE = 511

internal expect val POSIX_SEEK_DATA_WHENCE: Int

internal expect val POSIX_SEEK_HOLE_WHENCE: Int

private val POSIX_DOT_BYTES = byteArrayOf('.'.code.toByte())
private val POSIX_DOT_DOT_BYTES = byteArrayOf('.'.code.toByte(), '.'.code.toByte())
private const val POSIX_PATH_SEPARATOR_BYTE: Byte = '/'.code.toByte()
private const val POSIX_NUL_BYTE: Byte = 0
private const val POSIX_TEMP_PLACEHOLDER = "XXXXXX"

class PosixRawName private constructor(
    private val bytesBacking: ByteArray,
) {
    init {
        require(bytesBacking.isNotEmpty()) {
            "POSIX raw entry names must not be empty"
        }
        require(bytesBacking.none { it == POSIX_NUL_BYTE }) {
            "POSIX raw entry names must not contain NUL"
        }
        require(bytesBacking.none { it == POSIX_PATH_SEPARATOR_BYTE }) {
            "POSIX raw entry names must not contain '/'"
        }
        require(!bytesBacking.contentEquals(POSIX_DOT_BYTES) && !bytesBacking.contentEquals(POSIX_DOT_DOT_BYTES)) {
            "POSIX raw entry names must not be . or .."
        }
    }

    val bytes: ByteArray
        get() = bytesBacking.copyOf()

    fun utf8OrNull(): String? =
        runCatching {
            bytesBacking.decodeToString(throwOnInvalidSequence = true)
        }.getOrNull()

    override fun equals(other: Any?): Boolean = other is PosixRawName && bytesBacking.contentEquals(other.bytesBacking)

    override fun hashCode(): Int = bytesBacking.contentHashCode()

    override fun toString(): String = utf8OrNull() ?: escapePosixBytes(bytesBacking, allowSlash = false)

    internal fun rawBytes(): ByteArray = bytesBacking

    companion object {
        fun of(bytes: ByteArray): PosixRawName = PosixRawName(bytes.copyOf())

        fun utf8(value: String): PosixRawName = of(value.encodeToByteArray())
    }
}

class PosixRawPath private constructor(
    private val bytesBacking: ByteArray,
) {
    init {
        require(bytesBacking.none { it == POSIX_NUL_BYTE }) {
            "POSIX raw paths must not contain NUL"
        }
    }

    val bytes: ByteArray
        get() = bytesBacking.copyOf()

    fun utf8OrNull(): String? =
        runCatching {
            bytesBacking.decodeToString(throwOnInvalidSequence = true)
        }.getOrNull()

    fun resolve(name: PosixRawName): PosixRawPath {
        val child = name.rawBytes()
        if (bytesBacking.isEmpty()) {
            return of(child)
        }
        if (bytesBacking.last() == POSIX_PATH_SEPARATOR_BYTE) {
            return of(bytesBacking + child)
        }
        return of(bytesBacking + byteArrayOf(POSIX_PATH_SEPARATOR_BYTE) + child)
    }

    override fun equals(other: Any?): Boolean = other is PosixRawPath && bytesBacking.contentEquals(other.bytesBacking)

    override fun hashCode(): Int = bytesBacking.contentHashCode()

    override fun toString(): String = utf8OrNull() ?: escapePosixBytes(bytesBacking, allowSlash = true)

    internal fun rawBytes(): ByteArray = bytesBacking

    companion object {
        fun of(bytes: ByteArray): PosixRawPath = PosixRawPath(bytes.copyOf())

        fun utf8(value: String): PosixRawPath = of(value.encodeToByteArray())
    }
}

interface PosixRawOpenFileHandle : OpenFileHandle {
    val rawPath: PosixRawPath
}

interface PosixRawReadableFileHandle : PosixRawOpenFileHandle, ReadableFileHandle

interface PosixRawWritableFileHandle : PosixRawOpenFileHandle, WritableFileHandle

interface PosixRawFileHandle : PosixRawReadableFileHandle, PosixRawWritableFileHandle, FileHandle

internal interface PosixDescriptorHandle : OpenFileHandle {
    val fd: Int
}

data class PosixRawFileMetadata(
    val rawPath: PosixRawPath,
    val type: EntryType,
    val size: Long? = null,
    val fileIdentity: FileIdentity? = null,
    val allocation: FileAllocationInfo? = null,
    val createdAt: Instant? = null,
    val modifiedAt: Instant? = null,
    val accessedAt: Instant? = null,
    val changedAt: Instant? = null,
    val permissions: PosixPermissions? = null,
    val dosAttributes: DosFileAttributes? = null,
    val owner: FileOwner? = null,
    val group: FileGroup? = null,
    val linkCount: Long? = null,
    val posixFileFlags: PosixFileFlags? = null,
    val windowsReparseMetadata: WindowsReparseMetadata? = null,
    val windowsReparseTag: Long? = null,
) {
    val utf8PathOrNull: String?
        get() = rawPath.utf8OrNull()

    val displayPath: String
        get() = rawPath.toString()

    val isRegularFile: Boolean
        get() = type == EntryType.FILE

    val isDirectory: Boolean
        get() = type == EntryType.DIRECTORY

    val isSymbolicLink: Boolean
        get() = type == EntryType.SYMLINK

    val isFifo: Boolean
        get() = type == EntryType.FIFO

    val isSocket: Boolean
        get() = type == EntryType.SOCKET

    val isBlockDevice: Boolean
        get() = type == EntryType.BLOCK_DEVICE

    val isCharacterDevice: Boolean
        get() = type == EntryType.CHARACTER_DEVICE

    val isSpecialFile: Boolean
        get() = type.isSpecialFile

    val timestamps: FileTimestamps
        get() =
            FileTimestamps(
                createdAt = createdAt,
                modifiedAt = modifiedAt,
                accessedAt = accessedAt,
                changedAt = changedAt,
            )

    fun toDisplayMetadata(): FileMetadata =
        FileMetadata(
            path = Path(displayPath),
            type = type,
            size = size,
            fileIdentity = fileIdentity,
            allocation = allocation,
            createdAt = createdAt,
            modifiedAt = modifiedAt,
            accessedAt = accessedAt,
            changedAt = changedAt,
            permissions = permissions,
            dosAttributes = dosAttributes,
            owner = owner,
            group = group,
            linkCount = linkCount,
            posixFileFlags = posixFileFlags,
            windowsReparseMetadata = windowsReparseMetadata,
            windowsReparseTag = windowsReparseTag,
        )

}

sealed interface PosixRawStatResult {
    val rawPath: PosixRawPath

    val exists: Boolean
        get() = this is PosixRawFound

    val metadataOrNull: PosixRawFileMetadata?
        get() =
            when (this) {
                is PosixRawFound -> metadata
                is PosixRawMissing -> null
            }
}

data class PosixRawFound(
    val metadata: PosixRawFileMetadata,
) : PosixRawStatResult {
    override val rawPath: PosixRawPath
        get() = metadata.rawPath
}

data class PosixRawMissing(
    override val rawPath: PosixRawPath,
) : PosixRawStatResult

fun PosixRawFileMetadata.toStatResult(): PosixRawStatResult = PosixRawFound(this)

data class PosixRawDirectoryEntry(
    val rawName: PosixRawName,
    val rawPath: PosixRawPath,
    val typeHint: EntryType? = null,
    val fileIdentity: FileIdentity? = null,
    val metadata: PosixRawFileMetadata? = null,
) {
    val utf8NameOrNull: String?
        get() = rawName.utf8OrNull()

    val utf8PathOrNull: String?
        get() = rawPath.utf8OrNull()

    val displayName: String
        get() = rawName.toString()

    val displayPath: String
        get() = rawPath.toString()

    val bestEffortType: EntryType?
        get() = metadata?.type ?: typeHint

    val bestEffortFileIdentity: FileIdentity?
        get() = metadata?.fileIdentity ?: fileIdentity

    val entry: DirectoryEntry
        get() = toDisplayDirectoryEntry()

    val name: EntryName
        get() = entry.name

    val path: Path?
        get() = entry.path

    fun toUtf8DirectoryEntryOrNull(): DirectoryEntry? {
        val utf8Name = utf8NameOrNull ?: return null
        val directoryName = runCatching { EntryName.parse(utf8Name) }.getOrNull() ?: return null
        val utf8Path = utf8PathOrNull
        return DirectoryEntry(
            name = directoryName,
            typeHint = bestEffortType,
            fileIdentity = bestEffortFileIdentity,
            path = utf8Path?.let(::Path),
            metadata = metadata?.takeIf { utf8Path != null }?.toDisplayMetadata(),
        )
    }

    fun toDisplayDirectoryEntry(): DirectoryEntry =
        DirectoryEntry(
            name = EntryName.parse(displayName),
            typeHint = bestEffortType,
            fileIdentity = bestEffortFileIdentity,
            path = Path(displayPath),
            metadata = metadata?.toDisplayMetadata(),
        )
}

interface PosixRawDirectoryHandle {
    val rawPath: PosixRawPath

    val utf8PathOrNull: String?
        get() = rawPath.utf8OrNull()

    val displayPath: String
        get() = rawPath.toString()

    @Throws(FilesystemException::class)
    fun close()

    fun listRawEntriesEach(visitor: (PosixRawDirectoryEntry) -> Unit)

    fun listRawEntries(): List<PosixRawDirectoryEntry> =
        buildList {
            listRawEntriesEach(::add)
        }

    fun listRawEntriesSorted(): List<PosixRawDirectoryEntry> =
        listRawEntries().sortedWith(
            Comparator { first, second -> comparePosixRawNames(first.rawName, second.rawName) },
        )

    fun listRawEach(visitor: (PosixRawName) -> Unit) {
        listRawEntriesEach { visitor(it.rawName) }
    }

    fun listRaw(): List<PosixRawName> =
        buildList {
            listRawEach(::add)
        }

    fun listRawSorted(): List<PosixRawName> = listRaw().sortedWith(Comparator(::comparePosixRawNames))

    fun stat(
        name: PosixRawName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): PosixRawFileMetadata

    fun statResult(
        name: PosixRawName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): PosixRawStatResult =
        try {
            stat(name, symlinkPolicy).toStatResult()
        } catch (e: FilesystemException) {
            if (e.code == FilesystemErrorCode.NOT_FOUND) {
                PosixRawMissing(rawPath.resolve(name))
            } else {
                throw e
            }
        }

    fun exists(
        name: PosixRawName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): Boolean = statResult(name, symlinkPolicy).exists

    fun openReadOnly(
        name: PosixRawName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): PosixRawReadableFileHandle

    fun openReadWrite(
        name: PosixRawName,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): PosixRawFileHandle

    fun openWriteOnly(
        name: PosixRawName,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): PosixRawWritableFileHandle

    fun openDirectory(
        name: PosixRawName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): PosixRawDirectoryHandle

    fun createDirectory(name: PosixRawName)

    fun delete(
        name: PosixRawName,
        ignoreMissing: Boolean = false,
    )

    fun move(
        name: PosixRawName,
        targetDirectory: PosixRawDirectoryHandle,
        targetName: PosixRawName,
        replaceExisting: Boolean = false,
        atomic: Boolean = false,
    )

    fun createHardLink(
        name: PosixRawName,
        existingDirectory: PosixRawDirectoryHandle,
        existingName: PosixRawName,
    )

    fun createSymbolicLink(
        name: PosixRawName,
        target: PosixRawPath,
    )

    fun readRawLink(name: PosixRawName): PosixRawPath

}

fun DirectoryHandle.asPosixRawDirectoryHandle(): PosixRawDirectoryHandle? = this as? PosixRawDirectoryHandle

fun DirectoryHandle.requirePosixRawDirectoryHandle(): PosixRawDirectoryHandle =
    asPosixRawDirectoryHandle()
        ?: throw FilesystemException(
            "Directory handle is not backed by a POSIX raw-name implementation: $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operationKind = FilesystemOperation.OPEN_POSIX_RAW_DIRECTORY,
            operationDetail = "open-posix-raw-directory",
        )

private fun PosixRawDirectoryHandle.requirePosixDirectoryHandle(): PosixDirectoryHandle =
    this as? PosixDirectoryHandle
        ?: throw FilesystemException(
            "Directory handle is not backed by a POSIX directory descriptor: $displayPath",
            path = Path(displayPath),
            code = FilesystemErrorCode.UNSUPPORTED,
            operationKind = FilesystemOperation.OPEN_POSIX_DIRECTORY,
            operationDetail = "open-posix-directory",
        )

inline fun <T : PosixRawDirectoryHandle, R> T.use(block: (T) -> R): R =
    try {
        block(this)
    } finally {
        close()
    }

fun FilesystemProvider.importPosixReadableFileDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): ReadableFileHandle = importPosixReadableDescriptor(path, fd, ownership)

fun FilesystemProvider.importPosixWritableFileDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): WritableFileHandle = importPosixWritableDescriptor(path, fd, ownership)

fun FilesystemProvider.importPosixFileDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): FileHandle = importPosixFileDescriptorHandle(path, fd, ownership)

fun FilesystemProvider.importPosixAtomicAppendFileDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
    unsafe: Boolean = false,
): AtomicAppendingFileHandle = importPosixAtomicAppendDescriptor(path, fd, ownership, unsafe)

fun FilesystemProvider.importAssumedAtomicAppendFileDescriptorUnsafe(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): AtomicAppendingFileHandle = importPosixAtomicAppendDescriptor(path, fd, ownership, unsafe = true)

fun Filesystem.importPosixReadableFileDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): ReadableFileHandle = importPosixReadableDescriptor(path, fd, ownership)

fun Filesystem.importPosixWritableFileDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): WritableFileHandle = importPosixWritableDescriptor(path, fd, ownership)

fun Filesystem.importPosixFileDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): FileHandle = importPosixFileDescriptorHandle(path, fd, ownership)

fun Filesystem.importPosixAtomicAppendFileDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
    unsafe: Boolean = false,
): AtomicAppendingFileHandle = importPosixAtomicAppendDescriptor(path, fd, ownership, unsafe)

fun Filesystem.importAssumedAtomicAppendFileDescriptorUnsafe(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): AtomicAppendingFileHandle = importPosixAtomicAppendDescriptor(path, fd, ownership, unsafe = true)

fun OpenFileHandle.borrowPosixFileDescriptor(): Int = requirePosixFileDescriptor()

fun OpenFileHandle.requirePosixFileDescriptor(): Int =
    posixFileDescriptorOf(this)
        ?: throw FilesystemException(
            "Open handle is not backed by a POSIX file descriptor: $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "posix-file-descriptor",
        )

fun OpenFileHandle.duplicatePosixFileDescriptor(): Int {
    val descriptor = requirePosixFileDescriptor()
    val duplicated = retryPosixIntCall { dup(descriptor) }
    if (duplicated < 0) {
        throw errnoException("posix-file-descriptor", path)
    }
    try {
        ensurePosixCloseOnExec(path, duplicated, "posix-file-descriptor")
        return duplicated
    } catch (t: Throwable) {
        posixClose(duplicated)
        throw t
    }
}

internal fun DirectoryHandle.requirePosixDirectoryDescriptor(): Int =
    when (this) {
        is PosixDirectoryHandle -> fd
        else ->
            throw FilesystemException(
                "Directory handle is not backed by a POSIX file descriptor: $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = "posix-directory-descriptor",
            )
    }

internal fun PosixRawDirectoryHandle.requirePosixDirectoryDescriptor(): Int =
    requirePosixDirectoryHandle().fd

private fun posixFileDescriptorOf(handle: OpenFileHandle): Int? =
    when (handle) {
        is PosixDescriptorHandle -> handle.fd
        else -> null
    }

fun FilesystemProvider.openPosixRawDirectory(
    path: Path,
    followSymlinks: Boolean = true,
): PosixRawDirectoryHandle = openDirectory(path, followSymlinks).requirePosixRawDirectoryHandle()

fun Filesystem.openPosixRawDirectory(
    path: Path,
    followSymlinks: Boolean = true,
): PosixRawDirectoryHandle = openDirectory(path, followSymlinks).requirePosixRawDirectoryHandle()

fun FilesystemProvider.openPosixRawDirectory(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): PosixRawDirectoryHandle {
    requireLocalPosixRawSupport(path, "open-posix-raw-directory")
    return platformOpenPosixRawDirectory(path, followSymlinks)
}

fun Filesystem.openPosixRawDirectory(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): PosixRawDirectoryHandle = platformOpenPosixRawDirectory(path, followSymlinks)

fun FilesystemProvider.statPosixRaw(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): PosixRawFileMetadata {
    requireLocalPosixRawSupport(path, "stat-posix-raw")
    return platformStatPosixRaw(path, followSymlinks)
}

fun FilesystemProvider.statPosixRawOrNull(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): PosixRawFileMetadata? =
    try {
        statPosixRaw(path, followSymlinks)
    } catch (e: FilesystemException) {
        if (e.code == FilesystemErrorCode.NOT_FOUND) {
            null
        } else {
            throw e
        }
    }

fun FilesystemProvider.statPosixRawResult(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): PosixRawStatResult = statPosixRawOrNull(path, followSymlinks)?.toStatResult() ?: PosixRawMissing(path)

fun Filesystem.statPosixRaw(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): PosixRawFileMetadata = platformStatPosixRaw(path, followSymlinks)

fun Filesystem.statPosixRawOrNull(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): PosixRawFileMetadata? =
    try {
        statPosixRaw(path, followSymlinks)
    } catch (e: FilesystemException) {
        if (e.code == FilesystemErrorCode.NOT_FOUND) {
            null
        } else {
            throw e
        }
    }

fun Filesystem.statPosixRawResult(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): PosixRawStatResult = statPosixRawOrNull(path, followSymlinks)?.toStatResult() ?: PosixRawMissing(path)

fun FilesystemProvider.existsPosixRaw(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): Boolean = statPosixRawOrNull(path, followSymlinks) != null

fun Filesystem.existsPosixRaw(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): Boolean = statPosixRawOrNull(path, followSymlinks) != null

fun FilesystemProvider.openPosixRawReadOnly(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): PosixRawReadableFileHandle {
    requireLocalPosixRawSupport(path, "open-posix-raw")
    return platformOpenPosixRaw(path, OpenOptions.readOnly(followSymlinks)).also {
        require(it is PosixRawReadableFileHandle) {
            "Expected a readable POSIX raw handle for $path"
        }
    }
}

fun Filesystem.openPosixRawReadOnly(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): PosixRawReadableFileHandle = platformOpenPosixRaw(path, OpenOptions.readOnly(followSymlinks))

fun FilesystemProvider.openPosixRawReadWrite(
    path: PosixRawPath,
    create: Boolean = false,
    createNew: Boolean = false,
    truncateExisting: Boolean = false,
    followSymlinks: Boolean = true,
): PosixRawFileHandle {
    requireLocalPosixRawSupport(path, "open-posix-raw")
    return platformOpenPosixRaw(
        path,
        OpenOptions.readWrite(
            createDisposition = createDisposition(create, createNew, truncateExisting),
            followSymlinks = followSymlinks,
        ),
    )
}

fun Filesystem.openPosixRawReadWrite(
    path: PosixRawPath,
    create: Boolean = false,
    createNew: Boolean = false,
    truncateExisting: Boolean = false,
    followSymlinks: Boolean = true,
): PosixRawFileHandle =
    platformOpenPosixRaw(
        path,
        OpenOptions.readWrite(
            createDisposition = createDisposition(create, createNew, truncateExisting),
            followSymlinks = followSymlinks,
        ),
    )

fun FilesystemProvider.openPosixRawWriteOnly(
    path: PosixRawPath,
    create: Boolean = false,
    createNew: Boolean = false,
    truncateExisting: Boolean = false,
    followSymlinks: Boolean = true,
): PosixRawWritableFileHandle {
    requireLocalPosixRawSupport(path, "open-posix-raw")
    return platformOpenPosixRaw(
        path,
        OpenOptions.writeOnly(
            createDisposition = createDisposition(create, createNew, truncateExisting),
            followSymlinks = followSymlinks,
        ),
    ).also {
        require(it is PosixRawWritableFileHandle) {
            "Expected a writable POSIX raw handle for $path"
        }
    }
}

fun Filesystem.openPosixRawWriteOnly(
    path: PosixRawPath,
    create: Boolean = false,
    createNew: Boolean = false,
    truncateExisting: Boolean = false,
    followSymlinks: Boolean = true,
): PosixRawWritableFileHandle =
    platformOpenPosixRaw(
        path,
        OpenOptions.writeOnly(
            createDisposition = createDisposition(create, createNew, truncateExisting),
            followSymlinks = followSymlinks,
        ),
    )

fun FilesystemProvider.listPosixRaw(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): List<PosixRawName> =
    openPosixRawDirectory(path, followSymlinks).use { directory ->
        directory.listRaw()
    }

fun Filesystem.listPosixRaw(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): List<PosixRawName> =
    openPosixRawDirectory(path, followSymlinks).use { directory ->
        directory.listRaw()
    }

fun FilesystemProvider.listPosixRawSorted(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): List<PosixRawName> =
    openPosixRawDirectory(path, followSymlinks).use { directory ->
        directory.listRawSorted()
    }

fun Filesystem.listPosixRawSorted(
    path: PosixRawPath,
    followSymlinks: Boolean = true,
): List<PosixRawName> =
    openPosixRawDirectory(path, followSymlinks).use { directory ->
        directory.listRawSorted()
    }

fun FilesystemProvider.readPosixRawLink(path: PosixRawPath): PosixRawPath {
    requireLocalPosixRawSupport(path, "readlink-posix-raw")
    return platformReadPosixRawLink(path)
}

fun Filesystem.readPosixRawLink(path: PosixRawPath): PosixRawPath = platformReadPosixRawLink(path)

private fun FilesystemProvider.requireLocalPosixRawSupport(
    path: PosixRawPath,
    operation: String,
) {
    if (this === LocalFileSystem) {
        return
    }
    throw FilesystemException(
        "POSIX raw-path APIs are only supported by LocalFileSystem for $path",
        path = Path(path.toString()),
        code = FilesystemErrorCode.UNSUPPORTED,
        operation = operation,
    )
}

internal expect fun platformOpenPosixRawDirectory(
    path: PosixRawPath,
    followSymlinks: Boolean,
): PosixRawDirectoryHandle

internal expect fun platformOpenPosixRaw(
    path: PosixRawPath,
    options: OpenOptions,
): PosixRawFileHandle

internal expect fun platformStatPosixRaw(
    path: PosixRawPath,
    followSymlinks: Boolean,
): PosixRawFileMetadata

internal expect fun platformReadPosixRawLink(path: PosixRawPath): PosixRawPath

internal expect fun posixImportedDataSync(path: Path, fd: Int)

internal expect fun posixImportedFullSync(path: Path, fd: Int)

internal expect fun posixImportedPreallocate(path: Path, fd: Int, size: Long): PreallocationResult

internal expect fun posixImportedPunchHole(path: Path, fd: Int, offset: Long, length: Long): HolePunchResult

internal expect fun clearPosixErrno()

internal expect fun entryTypeOf(stat: PosixStat): EntryType

internal class PosixFilesystemDelegate(
    private val capabilities: FilesystemCapabilities,
    private val dataSync: (Path, Int) -> Unit,
    private val fullSync: (Path, Int) -> Unit,
    private val metadataFromStat: (Path, PosixStat, Boolean) -> FileMetadata,
    private val setTimestampsImpl: (Path, FileTimestampUpdate, Boolean) -> Unit,
    private val copyTimestamps: (Path, PosixStat, Path, Boolean, MetadataPreservationProfile) -> MetadataPreservationProfile,
    private val copyTimestampsToHandle: (Path, PosixStat, Path, Int, MetadataPreservationProfile) -> MetadataPreservationProfile,
    private val moveNoReplace: (Path, Path, Boolean) -> Unit,
    private val moveNoReplaceRelative: (Int, PosixRawName, Path, Int, PosixRawName, Path, Boolean) -> Unit,
    private val preallocate: (Path, Int, Long) -> PreallocationResult,
    private val punchHole: (Path, Int, Long, Long) -> HolePunchResult,
) {
    fun capabilities(): FilesystemCapabilities = capabilities

    fun tempDirectory(): Path = posixTempDirectoryPath(getenv("TMPDIR")?.toKString())

    fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle {
        val flags = O_RDONLY or O_DIRECTORY or (if (!followSymlinks) O_NOFOLLOW else 0)
        val fd =
            openPosixDescriptorWithCloseOnExec(path, flags, operation = "open-directory") { openFlags ->
                posixOpen(path.toString(), openFlags, 0)
            }
        if (fd < 0) {
            val err = errno
            if (!followSymlinks && isPosixDirectorySymlinkRejection(path, err) { stat(path, followSymlinks = false) }) {
                throw FilesystemException(
                    "Path is a symbolic link and followSymlinks=false: $path",
                    path = path,
                    code = FilesystemErrorCode.INVALID_ARGUMENT,
                    operation = "open-directory",
                )
            }
            throw errnoException("open-directory", path, err)
        }
        try {
            if (openedPosixType(path, fd) != EntryType.DIRECTORY) {
                throw FilesystemException(
                    "Path is not a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.NOT_DIRECTORY,
                    operation = "open-directory",
                )
            }
            return PosixDirectoryHandle(
                path = path,
                fd = fd,
                metadataFromStat = metadataFromStat,
                dataSync = dataSync,
                fullSync = fullSync,
                moveNoReplaceRelative = moveNoReplaceRelative,
                preallocate = preallocate,
                punchHole = punchHole,
            )
        } catch (t: Throwable) {
            posixClose(fd)
            throw t
        }
    }

    fun openRawDirectory(
        path: PosixRawPath,
        followSymlinks: Boolean,
    ): PosixRawDirectoryHandle {
        val syscallPath = if (followSymlinks) path else normalizeNofollowRawPath(path)
        val displayPath = Path(syscallPath.toString())
        val flags = O_RDONLY or O_DIRECTORY or (if (!followSymlinks) O_NOFOLLOW else 0)
        val fd =
            memScoped {
                val rawPath = syscallPath.toCString(this)
                openPosixDescriptorWithCloseOnExec(displayPath, flags, operation = "open-directory") { openFlags ->
                    kotlin_filesystem_posix_openat(kotlin_filesystem_posix_at_fdcwd(), rawPath.reinterpret(), openFlags, 0)
                }
            }
        if (fd < 0) {
            val err = errno
            if (
                !followSymlinks &&
                isPosixDirectorySymlinkRejection(displayPath, err) {
                    platformStatPosixRaw(syscallPath, followSymlinks = false).toDisplayMetadata()
                }
            ) {
                throw FilesystemException(
                    "Path is a symbolic link and followSymlinks=false: $displayPath",
                    path = displayPath,
                    code = FilesystemErrorCode.INVALID_ARGUMENT,
                    operation = "open-directory",
                )
            }
            throw errnoException("open-directory", displayPath, err)
        }
        try {
            if (openedPosixType(displayPath, fd) != EntryType.DIRECTORY) {
                throw FilesystemException(
                    "Path is not a directory: $displayPath",
                    path = displayPath,
                    code = FilesystemErrorCode.NOT_DIRECTORY,
                    operation = "open-directory",
                )
            }
            return PosixDirectoryHandle(
                path = displayPath,
                fd = fd,
                metadataFromStat = metadataFromStat,
                dataSync = dataSync,
                fullSync = fullSync,
                moveNoReplaceRelative = moveNoReplaceRelative,
                preallocate = preallocate,
                punchHole = punchHole,
                rawPath = syscallPath,
            )
        } catch (t: Throwable) {
            posixClose(fd)
            throw t
        }
    }

    fun open(
        path: Path,
        options: OpenOptions,
    ): FileHandle {
        val creationMode = posixCreationMode(path, options.creationAttributes, "open", DEFAULT_FILE_MODE)
        val flags =
            (when (options.accessMode) {
                AccessMode.READ_ONLY -> O_RDONLY
                AccessMode.WRITE_ONLY -> O_WRONLY
                AccessMode.READ_WRITE -> O_RDWR
            }) or
                (when (options.createDisposition) {
                    CreateDisposition.OPEN_EXISTING -> 0
                    CreateDisposition.OPEN_OR_CREATE -> O_CREAT
                    CreateDisposition.CREATE_NEW -> O_CREAT or O_EXCL
                    CreateDisposition.TRUNCATE_EXISTING -> O_TRUNC
                    CreateDisposition.CREATE_OR_TRUNCATE -> O_CREAT or O_TRUNC
                }) or
                (if (!options.followSymlinks) O_NOFOLLOW else 0)

        val fd = openPosixDescriptorWithCloseOnExec(path, flags, operation = "open") { openFlags ->
            posixOpen(path.toString(), openFlags, creationMode)
        }
        if (fd < 0) {
            val err = errno
            if (!options.followSymlinks && err == ELOOP) {
                throw FilesystemException(
                    "Path is a symbolic link and followSymlinks=false: $path",
                    path = path,
                    code = FilesystemErrorCode.INVALID_ARGUMENT,
                    operation = "open",
                )
            }
            throw errnoException("open", path, err)
        }
        try {
            if (openedPosixType(path, fd) == EntryType.DIRECTORY) {
                throw FilesystemException(
                    "Path is a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.IS_DIRECTORY,
                    operation = "open",
                )
            }
            return PosixFileHandle(path, fd, dataSync, fullSync, preallocate, punchHole)
        } catch (e: Throwable) {
            posixClose(fd)
            throw e
        }
    }

    fun openRaw(
        path: PosixRawPath,
        options: OpenOptions,
    ): PosixRawFileHandle {
        val syscallPath = if (options.followSymlinks) path else normalizeNofollowRawPath(path)
        val displayPath = Path(syscallPath.toString())
        val creationMode = posixCreationMode(displayPath, options.creationAttributes, "open", DEFAULT_FILE_MODE)
        val flags =
            (when (options.accessMode) {
                AccessMode.READ_ONLY -> O_RDONLY
                AccessMode.WRITE_ONLY -> O_WRONLY
                AccessMode.READ_WRITE -> O_RDWR
            }) or
                (when (options.createDisposition) {
                    CreateDisposition.OPEN_EXISTING -> 0
                    CreateDisposition.OPEN_OR_CREATE -> O_CREAT
                    CreateDisposition.CREATE_NEW -> O_CREAT or O_EXCL
                    CreateDisposition.TRUNCATE_EXISTING -> O_TRUNC
                    CreateDisposition.CREATE_OR_TRUNCATE -> O_CREAT or O_TRUNC
                }) or
                (if (!options.followSymlinks) O_NOFOLLOW else 0)
        val fd =
            memScoped {
                val rawPath = syscallPath.toCString(this)
                openPosixDescriptorWithCloseOnExec(displayPath, flags, operation = "open") { openFlags ->
                    kotlin_filesystem_posix_openat(
                        kotlin_filesystem_posix_at_fdcwd(),
                        rawPath.reinterpret(),
                        openFlags,
                        creationMode,
                    )
                }
            }
        if (fd < 0) {
            val err = errno
            if (!options.followSymlinks && err == ELOOP) {
                throw FilesystemException(
                    "Path is a symbolic link and followSymlinks=false: $displayPath",
                    path = displayPath,
                    code = FilesystemErrorCode.INVALID_ARGUMENT,
                    operation = "open",
                )
            }
            throw errnoException("open", displayPath, err)
        }
        try {
            if (openedPosixType(displayPath, fd) == EntryType.DIRECTORY) {
                throw FilesystemException(
                    "Path is a directory: $displayPath",
                    path = displayPath,
                    code = FilesystemErrorCode.IS_DIRECTORY,
                    operation = "open",
                )
            }
            return PosixRawFileHandleDelegate(
                delegate = PosixFileHandle(displayPath, fd, dataSync, fullSync, preallocate, punchHole),
                rawPath = syscallPath,
            )
        } catch (e: Throwable) {
            posixClose(fd)
            throw e
        }
    }

    fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle {
        val creationMode = posixCreationMode(path, creationAttributes, "open-atomic-append", DEFAULT_FILE_MODE)
        val flags =
            O_WRONLY or
                O_APPEND or
                (if (create) O_CREAT else 0) or
                (if (!followSymlinks) O_NOFOLLOW else 0)

        val fd =
            openPosixDescriptorWithCloseOnExec(path, flags, operation = "open-atomic-append") { openFlags ->
                posixOpen(path.toString(), openFlags, creationMode)
            }
        if (fd < 0) {
            val err = errno
            if (!followSymlinks && err == ELOOP) {
                throw FilesystemException(
                    "Path is a symbolic link and followSymlinks=false: $path",
                    path = path,
                    code = FilesystemErrorCode.INVALID_ARGUMENT,
                    operation = "open-atomic-append",
                )
            }
            throw errnoException("open-atomic-append", path, err)
        }
        try {
            if (openedPosixType(path, fd) == EntryType.DIRECTORY) {
                throw FilesystemException(
                    "Path is a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.IS_DIRECTORY,
                    operation = "open-atomic-append",
                )
            }
            return PosixAtomicAppendingFileHandle(path, fd, dataSync, fullSync)
        } catch (e: Throwable) {
            posixClose(fd)
            throw e
        }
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
                    retryPosixIntCall { posixStat(syscallPath.toString(), info.ptr) }
                } else {
                    retryPosixIntCall { posixLstat(syscallPath.toString(), info.ptr) }
                }

            if (rc != 0) {
                val err = errno
                if (err == ENOENT || err == ENOTDIR) {
                    throw FilesystemException(
                        "Path does not exist: $path",
                        path = path,
                        code = FilesystemErrorCode.NOT_FOUND,
                        operation = FilesystemOperation.STAT.tag(),
                    )
                }
                throw errnoException("stat", path, err)
            }

            metadataFromStat(path, info, followSymlinks)
        }

    fun statRaw(
        path: PosixRawPath,
        followSymlinks: Boolean,
    ): PosixRawFileMetadata =
        memScoped {
            val syscallPath = if (followSymlinks) path else normalizeNofollowRawPath(path)
            val displayPath = Path(syscallPath.toString())
            val info = alloc<PosixStat>()
            val rawPath = syscallPath.toCString(this)
            val statFlags = if (followSymlinks) 0 else kotlin_filesystem_posix_at_symlink_nofollow()
            val rc =
                retryPosixIntCall {
                    kotlin_filesystem_posix_fstatat(
                        kotlin_filesystem_posix_at_fdcwd(),
                        rawPath.reinterpret(),
                        info.ptr,
                        statFlags,
                    )
                }

            if (rc != 0) {
                val err = errno
                if (err == ENOENT || err == ENOTDIR) {
                    throw FilesystemException(
                        "Path does not exist: $displayPath",
                        path = displayPath,
                        code = FilesystemErrorCode.NOT_FOUND,
                        operation = FilesystemOperation.STAT.tag("stat-posix-raw"),
                    )
                }
                throw errnoException("stat", displayPath, err)
            }

            metadataFromStat(displayPath, info, followSymlinks).toPosixRawFileMetadata(syscallPath)
        }

    fun sameFile(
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

    fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        followSymlinks: Boolean,
    ) {
        if (update.isEmpty) {
            return
        }
        if (update.createdAt != null) {
            throw FilesystemException(
                "Creation timestamp updates are not supported on this POSIX backend for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = "set-timestamps",
            )
        }
        val current = stat(path, followSymlinks)
        val effective =
            FileTimestampUpdate(
                modifiedAt = update.modifiedAt ?: current.modifiedAt,
                accessedAt = update.accessedAt ?: current.accessedAt,
            )
        if (effective.isEmpty) {
            return
        }
        setTimestampsImpl(path, effective, followSymlinks)
    }

    fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        followSymlinks: Boolean,
    ) {
        if (!followSymlinks && stat(path, followSymlinks = false).isSymbolicLink) {
            throw FilesystemException(
                "Setting POSIX permissions on a symbolic link without following it is not supported for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = "set-posix-permissions",
            )
        }
        if (retryPosixIntCall { kotlin_filesystem_posix_chmod(path.toString(), permissions.modeBits) } != 0) {
            throw errnoException("set-posix-permissions", path, errno)
        }
    }

    fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "DOS attributes are not supported on this POSIX backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "set-dos-attributes",
        )
    }

    fun setOwner(
        path: Path,
        owner: FileOwner,
        followSymlinks: Boolean,
    ) {
        val ownerId = requirePosixOwnerId(path, owner, "set-owner")
        val rc =
            if (followSymlinks) {
                retryPosixIntCall {
                    chown(
                        path.toString(),
                        ownerId,
                        (-1).convert(),
                    )
                }
            } else {
                val nofollowPath = normalizeNofollowPath(path)
                retryPosixIntCall {
                    lchown(
                        nofollowPath.toString(),
                        ownerId,
                        (-1).convert(),
                    )
                }
            }
        if (rc != 0) {
            throw errnoException("set-owner", path, errno)
        }
    }

    fun setGroup(
        path: Path,
        group: FileGroup,
        followSymlinks: Boolean,
    ) {
        val groupId = requirePosixGroupId(path, group, "set-group")
        val rc =
            if (followSymlinks) {
                retryPosixIntCall {
                    chown(
                        path.toString(),
                        (-1).convert(),
                        groupId,
                    )
                }
            } else {
                val nofollowPath = normalizeNofollowPath(path)
                retryPosixIntCall {
                    lchown(
                        nofollowPath.toString(),
                        (-1).convert(),
                        groupId,
                    )
                }
            }
        if (rc != 0) {
            throw errnoException("set-group", path, errno)
        }
    }

    fun createDirectory(
        path: Path,
        creationAttributes: CreationAttributes,
    ) {
        val creationMode = posixCreationMode(path, creationAttributes, "mkdir", DEFAULT_DIRECTORY_MODE)
        if (retryPosixIntCall { kotlin_filesystem_posix_mkdir(path.toString(), creationMode) } == 0) {
            return
        }
        throw errnoException("mkdir", path, errno)
    }

    fun listEach(
        path: Path,
        emit: (Path) -> Unit,
    ) {
        val directory = opendirChecked(path)
        try {
            forEachDirectoryEntry(
                path = path,
                directory = directory,
                readEntryName = { handle ->
                    clearPosixErrno()
                    readdir(handle)?.pointed?.d_name?.toKString()
                },
                errnoProvider = { errno },
                emit = emit,
            )
        } finally {
            closedir(directory)
        }
    }

    fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path {
        val (candidate, fd) =
            createPosixTempDescriptor(directory, prefix, suffix, creationAttributes, operation = "create-temp")
        if (posixClose(fd) != 0) {
            val err = errno
            retryPosixIntCall { remove(candidate.toString()) }
            throw errnoException("close", candidate, err)
        }
        return candidate
    }

    fun createAtomicReplaceTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): AtomicReplaceTempFile {
        val (candidate, fd) =
            createPosixTempDescriptor(directory, prefix, suffix, creationAttributes, operation = "create-temp")
        try {
            val identity = posixHandleIdentity(candidate, fd, metadataFromStat)
            return PosixAtomicReplaceTempFile(
                delegate = PosixFileHandle(candidate, fd, dataSync, fullSync, preallocate, punchHole),
                initialIdentity = identity,
            )
        } catch (t: Throwable) {
            posixClose(fd)
            throw t
        }
    }

    fun createTempDirectory(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path {
        if (suffix.isEmpty()) {
            return createPosixTempDirectoryWithoutSuffix(directory, prefix, creationAttributes)
        }
        val creationMode =
            posixCreationMode(directory, creationAttributes, "create-temp-directory", DEFAULT_DIRECTORY_MODE)

        repeat(128) {
            val (candidate, fd) =
                createPosixTempDescriptor(
                    directory,
                    prefix,
                    suffix,
                    creationAttributes,
                    operation = "create-temp-directory",
                )
            var closeError: FilesystemException? = null
            if (posixClose(fd) != 0) {
                closeError = errnoException("close", candidate, errno)
            }
            if (retryPosixIntCall { remove(candidate.toString()) } != 0) {
                if (closeError != null) {
                    closeError.addSuppressed(errnoException("remove", candidate, errno))
                    throw closeError
                }
                throw errnoException("remove", candidate)
            }
            closeError?.let { throw it }

            if (retryPosixIntCall { kotlin_filesystem_posix_mkdir(candidate.toString(), creationMode) } == 0) {
                return candidate
            }
            if (errno != EEXIST) {
                throw errnoException("create-temp-directory", candidate)
            }
        }

        throw FilesystemException(
            "Failed to create a unique temp directory in $directory after repeated attempts",
            path = directory,
            code = FilesystemErrorCode.IO,
            operation = "create-temp-directory",
        )
    }

    fun createSymbolicLink(
        linkPath: Path,
        target: Path,
        targetIsDirectory: Boolean?,
    ) {
        if (retryPosixIntCall { posixSymlink(target.toString(), linkPath.toString()) } != 0) {
            throw errnoException("symlink", target, targetPath = linkPath)
        }
    }

    fun readLinkInfo(path: Path): LinkInfo {
        val target = readLink(path)
        val followedMetadata = runCatching { stat(path, followSymlinks = true) }.getOrNull()
        return LinkInfo(
            kind = LinkKind.SYMBOLIC_LINK,
            target = target,
            isRelative = !target.toString().startsWith("/"),
            targetIsDirectoryHint = followedMetadata?.isDirectory,
        )
    }

    fun readLink(path: Path): Path {
        var capacity = 256
        while (true) {
            val buffer = ByteArray(capacity)
            val read =
                buffer.usePinned { pinned ->
                    retryPosixSsizeCall {
                        posixReadlink(path.toString(), pinned.addressOf(0), buffer.size.convert())
                    }
                }
            if (read < 0) {
                throw errnoException("readlink", path)
            }
            val count = read.toInt()
            if (count < buffer.size) {
                return Path(buffer.copyOf(count).decodeToString())
            }
            capacity *= 2
        }
    }

    fun createLinkFromInfo(
        link: Path,
        info: LinkInfo,
    ) {
        if (info.kind != LinkKind.SYMBOLIC_LINK) {
            throw FilesystemException(
                "Link kind ${info.kind} is unsupported on this backend: $link",
                path = link,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = "symlink",
            )
        }
        createSymbolicLink(link, info.target, info.targetIsDirectoryHint)
    }

    fun readRawLink(path: PosixRawPath): PosixRawPath {
        val syscallPath = normalizeNofollowRawPath(path)
        val displayPath = Path(syscallPath.toString())
        return readPosixLinkBytes(
            childPath = displayPath,
            initialCapacity = 256,
        ) { buffer, capacity ->
            memScoped {
                val rawPath = syscallPath.toCString(this)
                retryPosixSsizeCall {
                    kotlin_filesystem_posix_readlinkat(
                        kotlin_filesystem_posix_at_fdcwd(),
                        rawPath.reinterpret(),
                        buffer.reinterpret(),
                        capacity,
                    )
                }
            }
        }
    }

    fun createHardLink(
        linkPath: Path,
        existing: Path,
    ) {
        if (retryPosixIntCall { link(existing.toString(), linkPath.toString()) } != 0) {
            throw errnoException("hardlink", existing, targetPath = linkPath)
        }
    }

    fun copyFileMetadata(
        source: Path,
        target: Path,
        followSourceSymlinks: Boolean,
        followTargetSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile = memScoped {
        if (preservation.isEmpty) {
            return@memScoped MetadataPreservationProfile.NONE
        }
        val info = alloc<PosixStat>()
        val sourcePath = if (followSourceSymlinks) source else normalizeNofollowPath(source)
        val rc =
            if (followSourceSymlinks) {
                retryPosixIntCall { posixStat(sourcePath.toString(), info.ptr) }
            } else {
                retryPosixIntCall { posixLstat(sourcePath.toString(), info.ptr) }
            }
        if (rc != 0) {
            val err = errno
            if (err == ENOENT || err == ENOTDIR) {
                return@memScoped MetadataPreservationProfile.NONE
            }
            throw errnoException("copy-metadata", source, err, targetPath = target)
        }
        val entryType = entryTypeOf(info)
        if (entryType != EntryType.FILE && entryType != EntryType.DIRECTORY) {
            return@memScoped MetadataPreservationProfile.NONE
        }

        var applied = MetadataPreservationProfile.NONE
        if (MetadataPreservationAspect.POSIX_MODE in preservation) {
            val permissionBits = metadataFromStat(source, info, followSourceSymlinks).permissions?.modeBits
            if (permissionBits != null && retryPosixIntCall { kotlin_filesystem_posix_chmod(target.toString(), permissionBits) } != 0) {
                throw errnoException("copy-metadata", source, targetPath = target)
            }
            if (permissionBits != null) {
                applied += MetadataPreservationAspect.POSIX_MODE
            }
        }
        if (MetadataPreservationAspect.OWNER in preservation || MetadataPreservationAspect.GROUP in preservation) {
            applied +=
                copyPosixOwnership(
                    source = source,
                    target = target,
                    followTargetSymlinks = followTargetSymlinks,
                    ownerToCopy = if (MetadataPreservationAspect.OWNER in preservation) info.st_uid else null,
                    groupToCopy = if (MetadataPreservationAspect.GROUP in preservation) info.st_gid else null,
                )
        }
        if (preservation.preservesAnyTimestamp) {
            applied +=
                if (sourceMetadataSnapshot != null) {
                    copyPosixSnapshotTimestamps(
                        source = source,
                        sourceMetadataSnapshot = sourceMetadataSnapshot,
                        target = target,
                        followTargetSymlinks = followTargetSymlinks,
                        preservation = preservation,
                        setTimestampsImpl = setTimestampsImpl,
                    )
                } else {
                    copyTimestamps(source, info, target, followTargetSymlinks, preservation)
                }
        }
        applied
    }

    fun copyFileMetadataToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle?,
        target: Path,
        targetHandle: WritableFileHandle,
        followSourceSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile? {
        val targetFd = posixFileDescriptorOf(targetHandle) ?: return null
        if (preservation.isEmpty) {
            return MetadataPreservationProfile.NONE
        }

        var applied = MetadataPreservationProfile.NONE
        val copied = withPosixCopySourceStat(source, sourceHandle, followSourceSymlinks) { sourceInfo ->
            if (MetadataPreservationAspect.POSIX_MODE in preservation) {
                val permissionBits = metadataFromStat(source, sourceInfo, followSourceSymlinks).permissions?.modeBits
                if (permissionBits != null && retryPosixIntCall { kotlin_filesystem_posix_fchmod(targetFd, permissionBits) } != 0) {
                    throw errnoException("copy-metadata", source, targetPath = target)
                }
                if (permissionBits != null) {
                    applied += MetadataPreservationAspect.POSIX_MODE
                }
            }
            if (MetadataPreservationAspect.OWNER in preservation || MetadataPreservationAspect.GROUP in preservation) {
                applied +=
                    copyPosixOwnershipToHandle(
                        source = source,
                        target = target,
                        targetFd = targetFd,
                        ownerToCopy = if (MetadataPreservationAspect.OWNER in preservation) sourceInfo.st_uid else null,
                        groupToCopy = if (MetadataPreservationAspect.GROUP in preservation) sourceInfo.st_gid else null,
                    )
            }
            if (preservation.preservesAnyTimestamp) {
                applied +=
                    if (sourceMetadataSnapshot != null) {
                        copyPosixSnapshotTimestampsToHandle(
                            source = source,
                            sourceMetadataSnapshot = sourceMetadataSnapshot,
                            target = target,
                            targetFd = targetFd,
                            preservation = preservation,
                        )
                    } else {
                        copyTimestampsToHandle(source, sourceInfo, target, targetFd, preservation)
                    }
            }
        }
        return if (copied) applied else MetadataPreservationProfile.NONE
    }

    private fun copyPosixSnapshotTimestamps(
        source: Path,
        sourceMetadataSnapshot: FileMetadata,
        target: Path,
        followTargetSymlinks: Boolean,
        preservation: MetadataPreservationProfile,
        setTimestampsImpl: (Path, FileTimestampUpdate, Boolean) -> Unit,
    ): MetadataPreservationProfile {
        val update = posixSnapshotTimestampUpdate(sourceMetadataSnapshot, preservation)
        if (update.isEmpty) {
            return MetadataPreservationProfile.NONE
        }
        setTimestampsImpl(target, update, followTargetSymlinks)
        return appliedPosixSnapshotTimestampPreservation(update)
    }

    private fun copyPosixOwnership(
        source: Path,
        target: Path,
        followTargetSymlinks: Boolean,
        ownerToCopy: platform.posix.uid_t?,
        groupToCopy: platform.posix.gid_t?,
    ): MetadataPreservationProfile {
        if (ownerToCopy == null && groupToCopy == null) {
            return MetadataPreservationProfile.NONE
        }
        val rc =
            if (followTargetSymlinks) {
                retryPosixIntCall {
                    chown(
                        target.toString(),
                        ownerToCopy ?: (-1).convert(),
                        groupToCopy ?: (-1).convert(),
                    )
                }
            } else {
                val targetPath = normalizeNofollowPath(target)
                retryPosixIntCall {
                    lchown(
                        targetPath.toString(),
                        ownerToCopy ?: (-1).convert(),
                        groupToCopy ?: (-1).convert(),
                    )
                }
            }
        if (rc != 0) {
            throw errnoException("copy-metadata", source, targetPath = target)
        }
        var applied = MetadataPreservationProfile.NONE
        if (ownerToCopy != null) {
            applied += MetadataPreservationAspect.OWNER
        }
        if (groupToCopy != null) {
            applied += MetadataPreservationAspect.GROUP
        }
        return applied
    }

    private fun copyPosixOwnershipToHandle(
        source: Path,
        target: Path,
        targetFd: Int,
        ownerToCopy: platform.posix.uid_t?,
        groupToCopy: platform.posix.gid_t?,
    ): MetadataPreservationProfile {
        if (ownerToCopy == null && groupToCopy == null) {
            return MetadataPreservationProfile.NONE
        }
        if (
            retryPosixIntCall {
                fchown(
                    targetFd,
                    ownerToCopy ?: (-1).convert(),
                    groupToCopy ?: (-1).convert(),
                )
            } != 0
        ) {
            throw errnoException("copy-metadata", source, targetPath = target)
        }
        var applied = MetadataPreservationProfile.NONE
        if (ownerToCopy != null) {
            applied += MetadataPreservationAspect.OWNER
        }
        if (groupToCopy != null) {
            applied += MetadataPreservationAspect.GROUP
        }
        return applied
    }

    private fun copyPosixSnapshotTimestampsToHandle(
        source: Path,
        sourceMetadataSnapshot: FileMetadata,
        target: Path,
        targetFd: Int,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile {
        val update = posixSnapshotTimestampUpdate(sourceMetadataSnapshot, preservation)
        if (update.isEmpty) {
            return MetadataPreservationProfile.NONE
        }
        if (
            retryPosixIntCall {
                kotlin_filesystem_posix_futimens_set(
                    targetFd,
                    update.accessedAt?.epochSeconds ?: 0L,
                    update.accessedAt?.nanosecondsOfSecond?.toLong() ?: 0L,
                    if (update.accessedAt != null) 0 else 1,
                    update.modifiedAt?.epochSeconds ?: 0L,
                    update.modifiedAt?.nanosecondsOfSecond?.toLong() ?: 0L,
                    if (update.modifiedAt != null) 0 else 1,
                )
            } != 0
        ) {
            throw errnoException("copy-metadata", source, targetPath = target)
        }
        return appliedPosixSnapshotTimestampPreservation(update)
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

        if (retryPosixIntCall { rename(source.toString(), target.toString()) } != 0) {
            throw errnoException(if (atomic) "rename-atomic" else "rename", source, targetPath = target)
        }
    }

    fun syncDirectory(path: Path) {
        val metadata = stat(path, followSymlinks = true)
        if (!metadata.isDirectory) {
            throw FilesystemException(
                "Path is not a directory: $path",
                path = path,
                code = FilesystemErrorCode.NOT_DIRECTORY,
                operation = "sync-directory",
            )
        }

        val fd =
            openPosixDescriptorWithCloseOnExec(
                path,
                O_RDONLY or O_DIRECTORY,
                operation = "open-directory",
            ) { openFlags ->
                posixOpen(path.toString(), openFlags, 0)
            }
        if (fd < 0) {
            throw errnoException("open-directory", path)
        }
        try {
            if (retryPosixIntCall { fsync(fd) } != 0) {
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
        if (retryPosixIntCall { remove(path.toString()) } == 0) {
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

internal fun <T> forEachDirectoryEntry(
    path: Path,
    directory: T,
    readEntryName: (T) -> String?,
    errnoProvider: () -> Int,
    emit: (Path) -> Unit,
) {
    while (true) {
        val name = readEntryName(directory)
        if (name == null) {
            val err = errnoProvider()
            if (err == 0) {
                return
            }
            throw errnoException("list", path, err)
        }
        if (name != "." && name != "..") {
            emit(childOf(path, name))
        }
    }
}

internal fun posixTempDirectoryPath(tmpDir: String?): Path = Path(tmpDir?.ifEmpty { "/tmp" } ?: "/tmp")

internal class PosixDirectoryHandle(
    override val path: Path,
    internal val fd: Int,
    private val metadataFromStat: (Path, PosixStat, Boolean) -> FileMetadata,
    private val dataSync: (Path, Int) -> Unit,
    private val fullSync: (Path, Int) -> Unit,
    private val moveNoReplaceRelative: (Int, PosixRawName, Path, Int, PosixRawName, Path, Boolean) -> Unit,
    private val preallocate: (Path, Int, Long) -> PreallocationResult,
    private val punchHole: (Path, Int, Long, Long) -> HolePunchResult,
    override val rawPath: PosixRawPath = PosixRawPath.utf8(path.toString()),
    private val lifecycle: HandleLifecycleState = HandleLifecycleState(),
) : SelfStatDirectoryHandle, PosixRawDirectoryHandle {
    override fun statSelf(): FileMetadata =
        memScoped {
            checkOpen()
            val info = alloc<PosixStat>()
            if (retryPosixIntCall { fstat(fd, info.ptr) } != 0) {
                throw errnoException("stat", path)
            }
            metadataFromStat(path, info, true)
        }

    override val semantics: DirectoryHandleSemantics
        get() = DirectoryHandleSemantics.ANCHORED

    override fun listEntriesEach(visitor: (DirectoryEntry) -> Unit) {
        listRawEntriesEach { entry ->
            entry.toUtf8DirectoryEntryOrNull()?.let(visitor)
        }
    }

    override fun listEach(visitor: (EntryName) -> Unit) {
        listRawEntriesEach { entry ->
            entry.toUtf8DirectoryEntryOrNull()?.let { visitor(it.name) }
        }
    }

    override fun listRawEntriesEach(visitor: (PosixRawDirectoryEntry) -> Unit) {
        checkOpen()
        val listingFd =
            memScoped {
                val dot = POSIX_DOT_BYTES.toCString(this)
                retryPosixIntCall {
                    kotlin_filesystem_posix_openat(fd, dot.reinterpret(), O_RDONLY or O_DIRECTORY or O_CLOEXEC, 0)
                }
            }
        if (listingFd < 0) {
            throw errnoException("open-directory-list", path)
        }
        val directory = fdopendir(listingFd)
        if (directory == null) {
            val err = errno
            posixClose(listingFd)
            throw errnoException("fdopendir", path, err)
        }

        try {
            while (true) {
                clearPosixErrno()
                val entry = readdir(directory)
                if (entry == null) {
                    val err = errno
                    if (err == 0) {
                        return
                    }
                    throw errnoException("list", path, err)
                }
                val entryName = posixRawDirectoryEntry(rawPath, entry)
                if (entryName != null) {
                    visitor(entryName)
                }
            }
        } finally {
            closedir(directory)
        }
    }

    override fun stat(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): FileMetadata = stat(posixRawNameOf(name), symlinkPolicy).toDisplayMetadata()

    override fun stat(
        name: PosixRawName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): PosixRawFileMetadata {
        checkOpen()
        val childPath = rawChildDisplayPath(path, name)
        return memScoped {
            val info = alloc<PosixStat>()
            val flags = if (symlinkPolicy.followsFinalComponent) 0 else kotlin_filesystem_posix_at_symlink_nofollow()
            val rawName = name.toCString(this)
            val rc = retryPosixIntCall { kotlin_filesystem_posix_fstatat(fd, rawName.reinterpret(), info.ptr, flags) }
            if (rc != 0) {
                val err = errno
                if (err == ENOENT || err == ENOTDIR) {
                    throw FilesystemException(
                        "Path does not exist: $childPath",
                        path = childPath,
                        code = FilesystemErrorCode.NOT_FOUND,
                        operation = FilesystemOperation.STAT.tag(),
                    )
                }
                throw errnoException("stat", childPath, err)
            }
            metadataFromStat(childPath, info, symlinkPolicy.followsFinalComponent).toPosixRawFileMetadata(rawPath.resolve(name))
        }
    }

    override fun openReadOnly(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): ReadableFileHandle = openReadOnly(posixRawNameOf(name), symlinkPolicy)

    override fun open(
        name: EntryName,
        request: OpenRequest,
    ): OpenFileHandle {
        val childPath = directoryEntryPath(path, name)
        val options =
            request.toOpenOptionsOrNull()
                ?: throw FilesystemException(
                    "DirectoryHandle.open does not support ${request.intent::class.simpleName}: $childPath",
                    path = childPath,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operation = "open",
                )
        return openRelativeRaw(posixRawNameOf(name), options)
    }

    override fun openReadOnly(
        name: PosixRawName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): PosixRawReadableFileHandle = openRelativeRaw(name, OpenOptions.readOnly(symlinkPolicy = symlinkPolicy))

    override fun openReadWrite(
        name: EntryName,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): FileHandle = openReadWrite(posixRawNameOf(name), create, createNew, truncateExisting, symlinkPolicy)

    override fun openReadWrite(
        name: PosixRawName,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): PosixRawFileHandle =
        openRelativeRaw(
            name,
            OpenOptions.readWrite(
                createDisposition = createDisposition(create, createNew, truncateExisting),
                symlinkPolicy = symlinkPolicy,
            ),
        )

    override fun openWriteOnly(
        name: EntryName,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): WritableFileHandle = openWriteOnly(posixRawNameOf(name), create, createNew, truncateExisting, symlinkPolicy)

    override fun openWriteOnly(
        name: PosixRawName,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): PosixRawWritableFileHandle =
        openRelativeRaw(
            name,
            OpenOptions.writeOnly(
                createDisposition = createDisposition(create, createNew, truncateExisting),
                symlinkPolicy = symlinkPolicy,
            ),
        )

    override fun openDirectory(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): DirectoryHandle = openDirectory(posixRawNameOf(name), symlinkPolicy).requirePosixDirectoryHandle()

    override fun openDirectory(
        name: PosixRawName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): PosixRawDirectoryHandle {
        checkOpen()
        val childPath = rawChildDisplayPath(path, name)
        val flags = O_RDONLY or O_DIRECTORY or (if (!symlinkPolicy.followsFinalComponent) O_NOFOLLOW else 0)
        val childFd =
            memScoped {
                val rawName = name.toCString(this)
                openPosixDescriptorWithCloseOnExec(childPath, flags, operation = "open-directory") { openFlags ->
                    kotlin_filesystem_posix_openat(fd, rawName.reinterpret(), openFlags, 0)
                }
            }
        if (childFd < 0) {
            val err = errno
            if (
                !symlinkPolicy.followsFinalComponent &&
                isPosixDirectorySymlinkRejection(childPath, err) {
                    stat(name, SymlinkPolicy.NoFollowFinal).toDisplayMetadata()
                }
            ) {
                throw FilesystemException(
                    "Path is a symbolic link and followSymlinks=false: $childPath",
                    path = childPath,
                    code = FilesystemErrorCode.INVALID_ARGUMENT,
                    operation = "open-directory",
                )
            }
            throw errnoException("open-directory", childPath, err)
        }
        try {
            if (openedPosixType(childPath, childFd) != EntryType.DIRECTORY) {
                throw FilesystemException(
                    "Path is not a directory: $childPath",
                    path = childPath,
                    code = FilesystemErrorCode.NOT_DIRECTORY,
                    operation = "open-directory",
                )
            }
            return PosixDirectoryHandle(
                path = childPath,
                fd = childFd,
                metadataFromStat = metadataFromStat,
                dataSync = dataSync,
                fullSync = fullSync,
                moveNoReplaceRelative = moveNoReplaceRelative,
                preallocate = preallocate,
                punchHole = punchHole,
                rawPath = rawPath.resolve(name),
            )
        } catch (t: Throwable) {
            posixClose(childFd)
            throw t
        }
    }

    override fun createDirectory(name: EntryName) {
        createDirectory(posixRawNameOf(name))
    }

    override fun createDirectory(name: PosixRawName) {
        checkOpen()
        val childPath = rawChildDisplayPath(path, name)
        val rc =
            memScoped {
                val rawName = name.toCString(this)
                retryPosixIntCall { kotlin_filesystem_posix_mkdirat(fd, rawName.reinterpret(), DEFAULT_DIRECTORY_MODE) }
            }
        if (rc != 0) {
            throw errnoException("mkdir", childPath, errno)
        }
    }

    override fun delete(
        name: EntryName,
        ignoreMissing: Boolean,
    ) {
        delete(posixRawNameOf(name), ignoreMissing)
    }

    override fun delete(
        name: PosixRawName,
        ignoreMissing: Boolean,
    ) {
        checkOpen()
        val childPath = rawChildDisplayPath(path, name)
        val deleted =
            memScoped {
                val rawName = name.toCString(this)
                retryPosixIntCall { kotlin_filesystem_posix_unlinkat(fd, rawName.reinterpret(), 0) }
            }
        if (deleted == 0) {
            return
        }

        val deleteError = errno
        if (ignoreMissing && (deleteError == ENOENT || deleteError == ENOTDIR)) {
            return
        }
        if (deleteError == EISDIR || deleteError == EPERM) {
            val removedDirectory =
                memScoped {
                    val rawName = name.toCString(this)
                    retryPosixIntCall {
                        kotlin_filesystem_posix_unlinkat(
                            fd,
                            rawName.reinterpret(),
                            kotlin_filesystem_posix_unlinkat_removedir(),
                        )
                    }
                }
            if (removedDirectory == 0) {
                return
            }
            val removeDirError = errno
            if (ignoreMissing && (removeDirError == ENOENT || removeDirError == ENOTDIR)) {
                return
            }
            throw errnoException("delete", childPath, removeDirError)
        }

        throw errnoException("delete", childPath, deleteError)
    }

    override fun move(
        name: EntryName,
        targetDirectory: DirectoryHandle,
        targetName: EntryName,
        replaceExisting: Boolean,
        atomic: Boolean,
    ) {
        move(posixRawNameOf(name), targetDirectory.requirePosixRawDirectoryHandle(), posixRawNameOf(targetName), replaceExisting, atomic)
    }

    override fun move(
        name: PosixRawName,
        targetDirectory: PosixRawDirectoryHandle,
        targetName: PosixRawName,
        replaceExisting: Boolean,
        atomic: Boolean,
    ) {
        checkOpen()
        val targetHandle = targetDirectory.requirePosixDirectoryHandle()
        targetHandle.checkOpen()
        val sourcePath = rawChildDisplayPath(path, name)
        val targetPath = rawChildDisplayPath(targetHandle.path, targetName)

        if (!replaceExisting) {
            moveNoReplaceRelative(fd, name, sourcePath, targetHandle.fd, targetName, targetPath, atomic)
            return
        }

        val rc =
            memScoped {
                val rawSource = name.toCString(this)
                val rawTarget = targetName.toCString(this)
                retryPosixIntCall {
                    kotlin_filesystem_posix_renameat(
                        fd,
                        rawSource.reinterpret(),
                        targetHandle.fd,
                        rawTarget.reinterpret(),
                    )
                }
            }
        if (rc != 0) {
            throw errnoException(if (atomic) "rename-atomic" else "rename", sourcePath, errno, targetPath = targetPath)
        }
    }

    override fun createHardLink(
        name: EntryName,
        existingDirectory: DirectoryHandle,
        existingName: EntryName,
    ) {
        createHardLink(posixRawNameOf(name), existingDirectory.requirePosixRawDirectoryHandle(), posixRawNameOf(existingName))
    }

    override fun createHardLink(
        name: PosixRawName,
        existingDirectory: PosixRawDirectoryHandle,
        existingName: PosixRawName,
    ) {
        checkOpen()
        val existingHandle = existingDirectory.requirePosixDirectoryHandle()
        existingHandle.checkOpen()
        val linkPath = rawChildDisplayPath(path, name)
        val existingPath = rawChildDisplayPath(existingHandle.path, existingName)
        val rc =
            memScoped {
                val rawExisting = existingName.toCString(this)
                val rawLink = name.toCString(this)
                retryPosixIntCall {
                    kotlin_filesystem_posix_linkat(
                        existingHandle.fd,
                        rawExisting.reinterpret(),
                        fd,
                        rawLink.reinterpret(),
                        0,
                    )
                }
            }
        if (rc != 0) {
            throw errnoException("hardlink", existingPath, errno, targetPath = linkPath)
        }
    }

    override fun createSymbolicLink(
        name: EntryName,
        target: Path,
        targetIsDirectory: Boolean?,
    ) {
        createSymbolicLink(posixRawNameOf(name), PosixRawPath.utf8(target.toString()))
    }

    override fun createSymbolicLink(
        name: PosixRawName,
        target: PosixRawPath,
    ) {
        checkOpen()
        val linkPath = rawChildDisplayPath(path, name)
        val rc =
            memScoped {
                val rawTarget = target.toCString(this)
                val rawLink = name.toCString(this)
                retryPosixIntCall {
                    kotlin_filesystem_posix_symlinkat(rawTarget.reinterpret(), fd, rawLink.reinterpret())
                }
            }
        if (rc != 0) {
            throw errnoException("symlink", Path(target.toString()), errno, targetPath = linkPath)
        }
    }

    override fun readLink(name: EntryName): Path = Path(readRawLink(posixRawNameOf(name)).toString())

    override fun readRawLink(name: PosixRawName): PosixRawPath {
        checkOpen()
        val childPath = rawChildDisplayPath(path, name)
        return readPosixLinkBytes(
            childPath = childPath,
            initialCapacity = 256,
        ) { buffer, capacity ->
            memScoped {
                val rawName = name.toCString(this)
                retryPosixSsizeCall {
                    kotlin_filesystem_posix_readlinkat(fd, rawName.reinterpret(), buffer.reinterpret(), capacity)
                }
            }
        }
    }

    override fun sync() {
        checkOpen()
        if (retryPosixIntCall { fsync(fd) } != 0) {
            throw errnoException("fsync-directory", path)
        }
    }

    @Throws(FilesystemException::class)
    override fun close() {
        closeHandleFailClosed(lifecycle) {
            if (posixClose(fd) != 0) {
                throw errnoException("close", path)
            }
        }
    }

    private fun openRelativeRaw(
        name: PosixRawName,
        options: OpenOptions,
    ): PosixRawFileHandle {
        checkOpen()
        val childPath = rawChildDisplayPath(path, name)
        val flags =
            (when (options.accessMode) {
                AccessMode.READ_ONLY -> O_RDONLY
                AccessMode.WRITE_ONLY -> O_WRONLY
                AccessMode.READ_WRITE -> O_RDWR
            }) or
                (when (options.createDisposition) {
                    CreateDisposition.OPEN_EXISTING -> 0
                    CreateDisposition.OPEN_OR_CREATE -> O_CREAT
                    CreateDisposition.CREATE_NEW -> O_CREAT or O_EXCL
                    CreateDisposition.TRUNCATE_EXISTING -> O_TRUNC
                    CreateDisposition.CREATE_OR_TRUNCATE -> O_CREAT or O_TRUNC
                }) or
                (if (!options.followSymlinks) O_NOFOLLOW else 0)
        val childFd =
            memScoped {
                val rawName = name.toCString(this)
                openPosixDescriptorWithCloseOnExec(childPath, flags, operation = "open") { openFlags ->
                    kotlin_filesystem_posix_openat(fd, rawName.reinterpret(), openFlags, DEFAULT_FILE_MODE)
                }
            }
        if (childFd < 0) {
            val err = errno
            if (!options.followSymlinks && err == ELOOP) {
                throw FilesystemException(
                    "Path is a symbolic link and followSymlinks=false: $childPath",
                    path = childPath,
                    code = FilesystemErrorCode.INVALID_ARGUMENT,
                    operation = "open",
                )
            }
            throw errnoException("open", childPath, err)
        }
        try {
            if (openedPosixType(childPath, childFd) == EntryType.DIRECTORY) {
                throw FilesystemException(
                    "Path is a directory: $childPath",
                    path = childPath,
                    code = FilesystemErrorCode.IS_DIRECTORY,
                    operation = "open",
                )
            }
            return PosixRawFileHandleDelegate(
                delegate = PosixFileHandle(childPath, childFd, dataSync, fullSync, preallocate, punchHole),
                rawPath = rawPath.resolve(name),
            )
        } catch (t: Throwable) {
            posixClose(childFd)
            throw t
        }
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path, "Directory handle")
    }
}

private class PosixRawFileHandleDelegate(
    internal val delegate: PosixFileHandle,
    override val rawPath: PosixRawPath,
) : PosixRawFileHandle, PosixDescriptorHandle, FileHandle by delegate {
    override val path: Path
        get() = delegate.path

    override val fd: Int
        get() = delegate.fd
}

private fun importPosixReadableDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership,
): ReadableFileHandle = importPosixFileDescriptorHandle(path, fd, ownership)

private fun importPosixWritableDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership,
): WritableFileHandle = importPosixFileDescriptorHandle(path, fd, ownership)

private fun importPosixFileDescriptorHandle(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership,
): FileHandle =
    PosixFileHandle(
        path = path,
        fd = fd,
        dataSync = ::posixImportedDataSync,
        fullSync = ::posixImportedFullSync,
        preallocate = ::posixImportedPreallocate,
        punchHole = ::posixImportedPunchHole,
        closeAction = posixImportedCloseAction(path, ownership),
    )

private fun importPosixAtomicAppendDescriptor(
    path: Path,
    fd: Int,
    ownership: HandleImportOwnership,
    unsafe: Boolean,
): AtomicAppendingFileHandle =
    validatedPosixAtomicAppendDescriptor(path, fd, unsafe).let { validatedFd ->
    PosixAtomicAppendingFileHandle(
        path = path,
        fd = validatedFd,
        dataSync = ::posixImportedDataSync,
        fullSync = ::posixImportedFullSync,
        closeAction = posixImportedCloseAction(path, ownership),
    )
    }

private fun validatedPosixAtomicAppendDescriptor(
    path: Path,
    fd: Int,
    unsafe: Boolean,
): Int {
    if (unsafe) {
        return fd
    }
    val statusFlags = retryPosixIntCall { fcntl(fd, F_GETFL) }
    if (statusFlags < 0) {
        throw errnoException("posix-file-descriptor", path)
    }
    if (statusFlags and O_APPEND == 0) {
        throw FilesystemException(
            "Imported descriptor for $path is not opened with O_APPEND; pass unsafe = true only for a trusted append-configured descriptor.",
            path = path,
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = "posix-file-descriptor",
        )
    }
    return fd
}

private fun posixImportedCloseAction(
    path: Path,
    ownership: HandleImportOwnership,
): (Int) -> Unit =
    when (ownership) {
        HandleImportOwnership.TAKE_OWNERSHIP ->
            { importedFd ->
                if (posixClose(importedFd) != 0) {
                    throw errnoException("close", path)
                }
            }
        HandleImportOwnership.BORROW -> { _ -> }
    }

internal class PosixFileHandle(
    override val path: Path,
    override val fd: Int,
    private val dataSync: (Path, Int) -> Unit,
    private val fullSync: (Path, Int) -> Unit,
    private val preallocate: (Path, Int, Long) -> PreallocationResult,
    private val punchHole: (Path, Int, Long, Long) -> HolePunchResult,
    private val closeAction: (Int) -> Unit = { importedFd ->
        if (posixClose(importedFd) != 0) {
            throw errnoException("close", path)
        }
    },
) : FileHandle, PosixDescriptorHandle {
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
            val read = retryPosixSsizeCall { pread(fd, pinned.addressOf(destinationOffset), byteCount.convert(), offset.convert()) }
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
            val written = retryPosixSsizeCall { pwrite(fd, pinned.addressOf(sourceOffset), byteCount.convert(), offset.convert()) }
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
            if (retryPosixIntCall { fstat(fd, info.ptr) } != 0) {
                throw errnoException("fstat", path)
            }
            info.st_size
        }
    }

    override fun truncate(size: Long) {
        checkOpen()
        requireOffset(size)
        if (retryPosixIntCall { ftruncate(fd, size.convert()) } != 0) {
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
        closeHandleFailClosed(lifecycle) {
            closeAction(fd)
        }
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
        emptyFileMappingOrNull(this, offset, length, mode)?.let { return it }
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
            val rc = retryPosixIntCall { fcntl(fd, command, lock.ptr) }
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

internal class PosixAtomicAppendingFileHandle(
    override val path: Path,
    override val fd: Int,
    private val dataSync: (Path, Int) -> Unit,
    private val fullSync: (Path, Int) -> Unit,
    private val closeAction: (Int) -> Unit = { importedFd ->
        if (posixClose(importedFd) != 0) {
            throw errnoException("close", path)
        }
    },
) : AtomicAppendingFileHandle, PosixDescriptorHandle {
    private val lifecycle = HandleLifecycleState()

    override fun size(): Long {
        checkOpen()
        return memScoped {
            val info = alloc<PosixStat>()
            if (retryPosixIntCall { fstat(fd, info.ptr) } != 0) {
                throw errnoException("fstat", path)
            }
            info.st_size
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

        source.usePinned { pinned ->
            val written = retryPosixSsizeCall { write(fd, pinned.addressOf(sourceOffset), byteCount.convert()) }
            if (written < 0) {
                throw errnoException("append", path)
            }
            return written.toInt()
        }
    }

    override fun sync(mode: SyncMode) {
        checkOpen()
        when (mode) {
            SyncMode.DATA -> dataSync(path, fd)
            SyncMode.FULL -> fullSync(path, fd)
        }
    }

    override fun close() {
        closeHandleFailClosed(lifecycle) {
            closeAction(fd)
        }
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path)
    }
}

private class PosixAtomicReplaceTempFile(
    internal val delegate: PosixFileHandle,
    private val initialIdentity: FileIdentity?,
) : AtomicReplaceTempFile, PosixDescriptorHandle, FileHandle by delegate {
    override val fd: Int
        get() = delegate.fd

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
            if (retryPosixIntCall { fcntl(fd, F_SETLK, lock.ptr) } != 0) {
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

internal fun posixSparseCopyFileToOpenHandle(
    source: Path,
    sourceHandle: ReadableFileHandle,
    target: Path,
    targetHandle: WritableFileHandle,
    bufferSize: Int,
): CopyResult? {
    val sourceFd = (sourceHandle as? PosixDescriptorHandle)?.fd ?: return null
    if (targetHandle !is PosixDescriptorHandle) {
        return null
    }
    val logicalSize = sourceHandle.size()
    if (logicalSize == 0L) {
        targetHandle.truncate(0L)
        return CopyResult(bytesCopied = 0L, method = CopyMethod.BUFFERED)
    }

    val firstDataOffset = retryPosixSsizeCall { lseek(sourceFd, 0, POSIX_SEEK_DATA_WHENCE) }
    if (firstDataOffset < 0L) {
        return when (val error = errno) {
            EINVAL,
            ENOSYS,
            ENOTSUP,
            EOPNOTSUPP,
                -> null
            ENXIO -> {
                targetHandle.truncate(0L)
                targetHandle.truncate(logicalSize)
                CopyResult(bytesCopied = logicalSize, method = CopyMethod.SPARSE_AWARE)
            }
            else -> throw errnoException("copy-sparse", source, error, targetPath = target)
        }
    }

    val initialHoleOffset =
        if (firstDataOffset == 0L) {
            val firstHole = retryPosixSsizeCall { lseek(sourceFd, 0, POSIX_SEEK_HOLE_WHENCE) }
            if (firstHole < 0L) {
                throw errnoException("copy-sparse", source, errno, targetPath = target)
            }
            if (firstHole >= logicalSize) {
                return null
            }
            firstHole
        } else {
            null
        }

    targetHandle.truncate(0L)
    targetHandle.truncate(logicalSize)

    var observedHole = firstDataOffset > 0L
    var extentOffset = firstDataOffset
    var pendingHoleOffset = initialHoleOffset
    while (extentOffset < logicalSize) {
        val holeOffset =
            pendingHoleOffset ?: retryPosixSsizeCall { lseek(sourceFd, extentOffset, POSIX_SEEK_HOLE_WHENCE) }
        pendingHoleOffset = null
        if (holeOffset < 0L) {
            throw errnoException("copy-sparse", source, errno, targetPath = target)
        }
        val extentLength = holeOffset - extentOffset
        if (extentLength > 0L) {
            copyExtentRange(sourceHandle, targetHandle, extentOffset, extentLength, bufferSize)
        }
        if (holeOffset >= logicalSize) {
            break
        }
        val nextDataOffset = retryPosixSsizeCall { lseek(sourceFd, holeOffset, POSIX_SEEK_DATA_WHENCE) }
        if (nextDataOffset < 0L) {
            val error = errno
            if (error == ENXIO) {
                observedHole = true
                break
            }
            throw errnoException("copy-sparse", source, error, targetPath = target)
        }
        if (nextDataOffset > holeOffset) {
            observedHole = true
        }
        extentOffset = nextDataOffset
    }

    return CopyResult(
        bytesCopied = logicalSize,
        method = if (observedHole) CopyMethod.SPARSE_AWARE else CopyMethod.BUFFERED,
    )
}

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

internal fun resizeOnlyPreallocate(
    path: Path,
    fd: Int,
    size: Long,
): PreallocationResult {
    if (retryPosixIntCall { ftruncate(fd, size.convert()) } != 0) {
        throw errnoException("ftruncate-preallocate", path)
    }
    return PreallocationResult.RESIZED_ONLY
}

private fun posixHandleIdentity(
    path: Path,
    fd: Int,
    metadataFromStat: (Path, PosixStat, Boolean) -> FileMetadata,
): FileIdentity? =
    memScoped {
        val info = alloc<PosixStat>()
        if (retryPosixIntCall { fstat(fd, info.ptr) } != 0) {
            throw errnoException("fstat", path)
        }
        metadataFromStat(path, info, true).fileIdentity
    }

private fun posixSnapshotTimestampUpdate(
    snapshot: FileMetadata,
    preservation: MetadataPreservationProfile,
): FileTimestampUpdate =
    FileTimestampUpdate(
        modifiedAt =
            snapshot.modifiedAt?.takeIf {
                MetadataPreservationAspect.LAST_MODIFIED_TIME in preservation
            },
        accessedAt =
            snapshot.accessedAt?.takeIf {
                MetadataPreservationAspect.LAST_ACCESSED_TIME in preservation
            },
    )

private fun appliedPosixSnapshotTimestampPreservation(update: FileTimestampUpdate): MetadataPreservationProfile {
    var applied = MetadataPreservationProfile.NONE
    if (update.modifiedAt != null) {
        applied += MetadataPreservationAspect.LAST_MODIFIED_TIME
    }
    if (update.accessedAt != null) {
        applied += MetadataPreservationAspect.LAST_ACCESSED_TIME
    }
    return applied
}

private fun FileMetadata.toPosixRawFileMetadata(rawPath: PosixRawPath): PosixRawFileMetadata =
    PosixRawFileMetadata(
        rawPath = rawPath,
        type = type,
        size = size,
        fileIdentity = fileIdentity,
        allocation = allocation,
        createdAt = createdAt,
        modifiedAt = modifiedAt,
        accessedAt = accessedAt,
        changedAt = changedAt,
        permissions = permissions,
        dosAttributes = dosAttributes,
        owner = owner,
        group = group,
        linkCount = linkCount,
        posixFileFlags = posixFileFlags,
        windowsReparseMetadata = windowsReparseMetadata,
        windowsReparseTag = windowsReparseTag,
    )

private fun posixRawNameOf(name: EntryName): PosixRawName = PosixRawName.utf8(name.toString())

private fun normalizeNofollowRawPath(path: PosixRawPath): PosixRawPath {
    val normalized = normalizeNofollowRawPathBytes(path.rawBytes())
    return if (normalized.contentEquals(path.rawBytes())) {
        path
    } else {
        PosixRawPath.of(normalized)
    }
}

private fun normalizeNofollowRawPathBytes(path: ByteArray): ByteArray {
    var normalized = trimTrailingRawSeparators(path)
    while (!normalized.contentEquals(POSIX_DOT_BYTES) && !normalized.contentEquals(POSIX_DOT_DOT_BYTES)) {
        if (normalized.isEmpty()) {
            return normalized
        }
        val rootLength = if (normalized.firstOrNull() == POSIX_PATH_SEPARATOR_BYTE) 1 else 0
        val separatorIndex = lastRawSeparatorIndex(normalized)
        val segmentStart = if (separatorIndex < rootLength) rootLength else separatorIndex + 1
        if (segmentStart >= normalized.size || !rawSegmentEquals(normalized, segmentStart, POSIX_DOT_BYTES)) {
            return normalized
        }
        normalized =
            if (segmentStart == rootLength && rootLength > 0) {
                normalized.copyOfRange(0, rootLength)
            } else {
                normalized.copyOfRange(0, segmentStart - 1)
            }
        normalized = if (normalized.isEmpty()) POSIX_DOT_BYTES else trimTrailingRawSeparators(normalized)
    }
    return normalized
}

private fun trimTrailingRawSeparators(path: ByteArray): ByteArray {
    var end = path.size
    while (end > 1 && path[end - 1] == POSIX_PATH_SEPARATOR_BYTE) {
        end -= 1
    }
    return if (end == path.size) path else path.copyOfRange(0, end)
}

private fun lastRawSeparatorIndex(path: ByteArray): Int {
    for (index in path.lastIndex downTo 0) {
        if (path[index] == POSIX_PATH_SEPARATOR_BYTE) {
            return index
        }
    }
    return -1
}

private fun rawSegmentEquals(
    path: ByteArray,
    startIndex: Int,
    segment: ByteArray,
): Boolean {
    if (path.size - startIndex != segment.size) {
        return false
    }
    for (index in segment.indices) {
        if (path[startIndex + index] != segment[index]) {
            return false
        }
    }
    return true
}

private fun rawChildDisplayPath(
    directory: Path,
    name: PosixRawName,
): Path {
    val base = directory.toString()
    return when {
        base.isEmpty() -> Path(name.toString())
        base.endsWith('/') -> Path(base + name.toString())
        else -> Path("$base/${name.toString()}")
    }
}

private fun comparePosixRawNames(
    first: PosixRawName,
    second: PosixRawName,
): Int = comparePosixRawByteArrays(first.rawBytes(), second.rawBytes())

private fun comparePosixRawByteArrays(
    first: ByteArray,
    second: ByteArray,
): Int {
    val commonLength = minOf(first.size, second.size)
    for (index in 0 until commonLength) {
        val left = first[index].toInt() and 0xff
        val right = second[index].toInt() and 0xff
        if (left != right) {
            return left.compareTo(right)
        }
    }
    return first.size.compareTo(second.size)
}

private fun escapePosixBytes(
    bytes: ByteArray,
    allowSlash: Boolean,
): String =
    buildString {
        bytes.forEach { value ->
            val code = value.toInt() and 0xff
            when {
                code == '/'.code && allowSlash -> append('/')
                code in 0x20..0x7e && code != '\\'.code -> append(code.toChar())
                else -> {
                    append("\\x")
                    append(code.toString(16).padStart(2, '0'))
                }
            }
        }
    }

private fun readPosixDirentNameBytes(entry: CPointer<platform.posix.dirent>): ByteArray {
    var length = 0
    while (entry.pointed.d_name[length] != POSIX_NUL_BYTE) {
        length += 1
    }
    val bytes = ByteArray(length)
    for (index in 0 until length) {
        bytes[index] = entry.pointed.d_name[index]
    }
    return bytes
}

private fun posixRawDirectoryEntry(
    rawDirectory: PosixRawPath,
    entry: CPointer<platform.posix.dirent>,
): PosixRawDirectoryEntry? {
    val nameBytes = readPosixDirentNameBytes(entry)
    if (nameBytes.contentEquals(POSIX_DOT_BYTES) || nameBytes.contentEquals(POSIX_DOT_DOT_BYTES)) {
        return null
    }
    val rawName = PosixRawName.of(nameBytes)
    return PosixRawDirectoryEntry(
        rawName = rawName,
        rawPath = rawDirectory.resolve(rawName),
        typeHint = posixDirentTypeHint(entry),
    )
}

private fun posixDirentTypeHint(entry: CPointer<platform.posix.dirent>): EntryType? =
    when (entry.pointed.d_type.toInt() and 0xFF) {
        platform.posix.DT_REG.toInt() -> EntryType.FILE
        platform.posix.DT_DIR.toInt() -> EntryType.DIRECTORY
        platform.posix.DT_LNK.toInt() -> EntryType.SYMLINK
        platform.posix.DT_FIFO.toInt() -> EntryType.FIFO
        platform.posix.DT_SOCK.toInt() -> EntryType.SOCKET
        platform.posix.DT_BLK.toInt() -> EntryType.BLOCK_DEVICE
        platform.posix.DT_CHR.toInt() -> EntryType.CHARACTER_DEVICE
        platform.posix.DT_UNKNOWN.toInt() -> null
        else -> EntryType.OTHER
    }

private fun readPosixCStringBytes(pointer: CPointer<ByteVar>): ByteArray {
    var length = 0
    while (pointer[length] != POSIX_NUL_BYTE) {
        length += 1
    }
    val bytes = ByteArray(length)
    for (index in 0 until length) {
        bytes[index] = pointer[index]
    }
    return bytes
}

private fun PosixRawName.toCString(scope: kotlinx.cinterop.MemScope): CPointer<ByteVar> =
    rawBytes().toCString(scope)

private fun PosixRawPath.toCString(scope: kotlinx.cinterop.MemScope): CPointer<ByteVar> =
    rawBytes().toCString(scope)

private fun ByteArray.toCString(scope: kotlinx.cinterop.MemScope): CPointer<ByteVar> {
    val cString = scope.allocArray<ByteVar>(size + 1)
    for (index in indices) {
        cString[index] = this[index]
    }
    cString[size] = POSIX_NUL_BYTE
    return cString
}

private inline fun readPosixLinkBytes(
    childPath: Path,
    initialCapacity: Int,
    crossinline block: (CPointer<ByteVar>, ULong) -> Long,
): PosixRawPath {
    var capacity = initialCapacity.coerceAtLeast(64)
    while (true) {
        val buffer = ByteArray(capacity)
        val count =
            buffer.usePinned { pinned ->
                block(pinned.addressOf(0), capacity.toULong())
            }
        if (count < 0) {
            throw errnoException("readlink", childPath)
        }
        if (count.toInt() < capacity) {
            return PosixRawPath.of(buffer.copyOf(count.toInt()))
        }
        capacity *= 2
    }
}

internal inline fun retryPosixIntCall(
    errnoProvider: () -> Int = { errno },
    block: () -> Int,
): Int {
    while (true) {
        val rc = block()
        if (rc != -1 || errnoProvider() != EINTR) {
            return rc
        }
    }
}

internal inline fun openPosixDescriptorWithCloseOnExec(
    path: Path,
    flags: Int,
    operation: String,
    openWithFlags: (Int) -> Int,
): Int {
    val cloexecFd = retryPosixIntCall { openWithFlags(flags or O_CLOEXEC) }
    if (cloexecFd >= 0) {
        try {
            ensurePosixCloseOnExec(path, cloexecFd, operation)
            return cloexecFd
        } catch (t: Throwable) {
            posixClose(cloexecFd)
            throw t
        }
    }
    if (errno != EINVAL) {
        return -1
    }

    val fallbackFd = retryPosixIntCall { openWithFlags(flags) }
    if (fallbackFd < 0) {
        return -1
    }

    try {
        ensurePosixCloseOnExec(path, fallbackFd, operation)
        return fallbackFd
    } catch (t: Throwable) {
        posixClose(fallbackFd)
        throw t
    }
}

private fun ensurePosixCloseOnExec(
    path: Path,
    fd: Int,
    operation: String,
) {
    val descriptorFlags = retryPosixIntCall { fcntl(fd, F_GETFD) }
    if (descriptorFlags < 0) {
        throw errnoException(operation, path)
    }
    if (retryPosixIntCall { fcntl(fd, F_SETFD, descriptorFlags or FD_CLOEXEC) } != 0) {
        throw errnoException(operation, path)
    }
}

private inline fun isPosixDirectorySymlinkRejection(
    path: Path,
    errnoValue: Int,
    statNoFollow: () -> FileMetadata,
): Boolean {
    if (errnoValue == ELOOP) {
        return true
    }
    if (errnoValue != ENOTDIR) {
        return false
    }
    return try {
        statNoFollow().isSymbolicLink
    } catch (_: Throwable) {
        false
    }
}

internal inline fun retryPosixSsizeCall(
    errnoProvider: () -> Int = { errno },
    block: () -> Long,
): Long {
    while (true) {
        val rc = block()
        if (rc >= 0L || errnoProvider() != EINTR) {
            return rc
        }
    }
}

internal fun errnoException(
    operation: String,
    path: Path,
    explicitErrno: Int = errno,
    targetPath: Path? = null,
    operationKind: FilesystemOperation = FilesystemOperation.fromLegacyLabel(operation),
): FilesystemException {
    val message = strerror(explicitErrno)?.toKString() ?: "errno=$explicitErrno"
    val subject =
        if (targetPath != null) {
            "$path -> $targetPath"
        } else {
            path.toString()
        }
    return FilesystemException(
        "$operation failed for $subject: $message",
        path = path,
        targetPath = targetPath,
        code = filesystemErrorCodeForErrno(explicitErrno),
        operationKind = operationKind,
        operationDetail = operation,
        platformError = FilesystemPlatformError.PosixErrno(explicitErrno),
    )
}

private fun createPosixTempDescriptor(
    directory: Path,
    prefix: String,
    suffix: String,
    creationAttributes: CreationAttributes,
    operation: String,
): Pair<Path, Int> {
    val requestedPermissions = validatePosixCreationAttributes(directory, creationAttributes, operation)
    val template = posixTempTemplateBuffer(directory, prefix, suffix)
    val templatePath = posixTempTemplatePath(directory, prefix, suffix)
    val fd =
        template.usePinned { pinned ->
            retryPosixIntCall {
                if (suffix.isEmpty()) {
                    kotlin_filesystem_posix_mkstemp(pinned.addressOf(0).reinterpret())
                } else {
                    kotlin_filesystem_posix_mkstemps(
                        pinned.addressOf(0).reinterpret(),
                        suffix.encodeToByteArray().size,
                    )
                }
            }
        }
    if (fd < 0) {
        throw errnoException(operation, templatePath)
    }

    val candidate = posixTempTemplateResultPath(template)
    try {
        ensurePosixCloseOnExec(candidate, fd, operation)
        if (requestedPermissions != null) {
            val chmodResult =
                retryPosixIntCall {
                    kotlin_filesystem_posix_fchmod(fd, requestedPermissions.modeBits.convert())
                }
            if (chmodResult != 0) {
                throw errnoException(operation, candidate, errno)
            }
        }
        return candidate to fd
    } catch (t: Throwable) {
        posixClose(fd)
        retryPosixIntCall { remove(candidate.toString()) }
        throw t
    }
}

private fun posixCreationMode(
    path: Path,
    creationAttributes: CreationAttributes,
    operation: String,
    defaultMode: Int,
): Int = validatePosixCreationAttributes(path, creationAttributes, operation)?.modeBits ?: defaultMode

internal fun posixFileCreationMode(
    path: Path,
    creationAttributes: CreationAttributes,
    operation: String,
): Int = posixCreationMode(path, creationAttributes, operation, DEFAULT_FILE_MODE)

private fun validatePosixCreationAttributes(
    path: Path,
    creationAttributes: CreationAttributes,
    operation: String,
): PosixPermissions? {
    if (creationAttributes.windowsSecurityDescriptor != null) {
        throw FilesystemException(
            "Windows security descriptors are not supported on this POSIX backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = operation,
        )
    }
    return creationAttributes.posixPermissions
}

private fun requirePosixOwnerId(
    path: Path,
    owner: FileOwner,
    operation: String,
): platform.posix.uid_t =
    when (val id = owner.id) {
        is Uid -> id.value.toLong().convert()
        null ->
            throw FilesystemException(
                "POSIX owner updates require a numeric uid for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = operation,
            )
        else ->
            throw FilesystemException(
                "POSIX owner updates require a uid for $path, got ${id::class.simpleName}",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = operation,
            )
    }

private fun requirePosixGroupId(
    path: Path,
    group: FileGroup,
    operation: String,
): platform.posix.gid_t =
    when (val id = group.id) {
        is Gid -> id.value.toLong().convert()
        null ->
            throw FilesystemException(
                "POSIX group updates require a numeric gid for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = operation,
            )
        else ->
            throw FilesystemException(
                "POSIX group updates require a gid for $path, got ${id::class.simpleName}",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = operation,
            )
    }

private fun createPosixTempDirectoryWithoutSuffix(
    directory: Path,
    prefix: String,
    creationAttributes: CreationAttributes,
): Path {
    val requestedPermissions = validatePosixCreationAttributes(directory, creationAttributes, "create-temp-directory")
    val template = posixTempTemplateBuffer(directory, prefix, suffix = "")
    val templatePath = posixTempTemplatePath(directory, prefix, suffix = "")
    val result =
        template.usePinned { pinned ->
            retryPosixIntCall {
                kotlin_filesystem_posix_mkdtemp(pinned.addressOf(0).reinterpret())
            }
        }
    if (result != 0) {
        throw errnoException("create-temp-directory", templatePath)
    }
    val candidate = posixTempTemplateResultPath(template)
    if (requestedPermissions != null) {
        val chmodResult = retryPosixIntCall { kotlin_filesystem_posix_chmod(candidate.toString(), requestedPermissions.modeBits) }
        if (chmodResult != 0) {
            val err = errno
            retryPosixIntCall { remove(candidate.toString()) }
            throw errnoException("create-temp-directory", candidate, err)
        }
    }
    return candidate
}

private fun posixTempTemplatePath(
    directory: Path,
    prefix: String,
    suffix: String,
): Path = childOf(directory, "$prefix$POSIX_TEMP_PLACEHOLDER$suffix")

private fun posixTempTemplateBuffer(
    directory: Path,
    prefix: String,
    suffix: String,
): ByteArray = posixTempTemplatePath(directory, prefix, suffix).toString().encodeToByteArray() + POSIX_NUL_BYTE

private fun posixTempTemplateResultPath(buffer: ByteArray): Path {
    val nulIndex = buffer.indexOf(POSIX_NUL_BYTE).let { if (it >= 0) it else buffer.size }
    return Path(buffer.copyOf(nulIndex).decodeToString())
}

private fun posixFileDescriptorOf(handle: OpenFileHandle?): Int? =
    when (handle) {
        is PosixDescriptorHandle -> handle.fd
        else -> null
    }

private inline fun withPosixCopySourceStat(
    source: Path,
    sourceHandle: ReadableFileHandle?,
    followSourceSymlinks: Boolean,
    block: (PosixStat) -> Unit,
): Boolean {
    memScoped {
        val info = alloc<PosixStat>()
        val sourceFd = posixFileDescriptorOf(sourceHandle)
        val sourcePath = if (followSourceSymlinks) source else normalizeNofollowPath(source)
        val rc =
            when {
                sourceFd != null -> retryPosixIntCall { fstat(sourceFd, info.ptr) }
                followSourceSymlinks -> retryPosixIntCall { posixStat(sourcePath.toString(), info.ptr) }
                else -> retryPosixIntCall { posixLstat(sourcePath.toString(), info.ptr) }
            }
        if (rc != 0) {
            val err = errno
            if (err == ENOENT || err == ENOTDIR) {
                return false
            }
            throw errnoException("copy-metadata", source, err)
        }
        if (entryTypeOf(info) != EntryType.FILE) {
            return false
        }
        block(info)
    }
    return true
}

internal fun openedPosixType(
    path: Path,
    fd: Int,
): EntryType =
    memScoped {
        val info = alloc<PosixStat>()
        if (retryPosixIntCall { fstat(fd, info.ptr) } != 0) {
            throw errnoException("fstat-open", path)
        }
        entryTypeOf(info)
    }

private fun filesystemErrorCodeForErrno(errno: Int): FilesystemErrorCode =
    when (errno) {
        ENOENT -> FilesystemErrorCode.NOT_FOUND
        EEXIST -> FilesystemErrorCode.ALREADY_EXISTS
        ENOTDIR -> FilesystemErrorCode.NOT_DIRECTORY
        EISDIR -> FilesystemErrorCode.IS_DIRECTORY
        ENOTEMPTY -> FilesystemErrorCode.DIRECTORY_NOT_EMPTY
        EACCES, EPERM -> FilesystemErrorCode.ACCESS_DENIED
        EAGAIN -> FilesystemErrorCode.WOULD_BLOCK
        ELOOP -> FilesystemErrorCode.INVALID_ARGUMENT
        EINVAL -> FilesystemErrorCode.INVALID_ARGUMENT
        EXDEV -> FilesystemErrorCode.CROSS_DEVICE
        ENOSPC -> FilesystemErrorCode.OUT_OF_SPACE
        ENOTSUP, EOPNOTSUPP, ENOSYS -> FilesystemErrorCode.UNSUPPORTED
        else -> FilesystemErrorCode.IO
    }
