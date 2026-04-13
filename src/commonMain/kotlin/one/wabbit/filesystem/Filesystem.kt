@file:OptIn(
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.experimental.ExperimentalObjCRefinement::class,
)

package one.wabbit.filesystem

import kotlinx.io.files.Path
import kotlin.concurrent.atomics.AtomicInt
import kotlin.jvm.JvmInline
import kotlin.native.HiddenFromObjC
import kotlin.time.Instant

enum class EntryType {
    FILE,
    DIRECTORY,
    SYMLINK,
    FIFO,
    SOCKET,
    BLOCK_DEVICE,
    CHARACTER_DEVICE,
    OTHER,
    MISSING,

    ;

    val isSpecialFile: Boolean
        get() =
            when (this) {
                FIFO, SOCKET, BLOCK_DEVICE, CHARACTER_DEVICE -> true
                else -> false
            }

    internal val requiresExplicitSpecialFilePolicy: Boolean
        get() =
            when (this) {
                FILE, DIRECTORY, SYMLINK, MISSING -> false
                FIFO, SOCKET, BLOCK_DEVICE, CHARACTER_DEVICE, OTHER -> true
            }
}

internal const val POSIX_MODE_TYPE_MASK: Int = 0xF000
internal const val POSIX_MODE_FIFO: Int = 0x1000
internal const val POSIX_MODE_CHARACTER_DEVICE: Int = 0x2000
internal const val POSIX_MODE_DIRECTORY: Int = 0x4000
internal const val POSIX_MODE_BLOCK_DEVICE: Int = 0x6000
internal const val POSIX_MODE_FILE: Int = 0x8000
internal const val POSIX_MODE_SYMLINK: Int = 0xA000
internal const val POSIX_MODE_SOCKET: Int = 0xC000

internal enum class LexicalPathStyle {
    POSIX,
    WINDOWS,
}

internal expect fun platformLexicalPathStyle(): LexicalPathStyle

internal fun entryTypeOfPosixModeBits(modeBits: Int): EntryType =
    when (modeBits and POSIX_MODE_TYPE_MASK) {
        POSIX_MODE_FILE -> EntryType.FILE
        POSIX_MODE_DIRECTORY -> EntryType.DIRECTORY
        POSIX_MODE_SYMLINK -> EntryType.SYMLINK
        POSIX_MODE_FIFO -> EntryType.FIFO
        POSIX_MODE_SOCKET -> EntryType.SOCKET
        POSIX_MODE_BLOCK_DEVICE -> EntryType.BLOCK_DEVICE
        POSIX_MODE_CHARACTER_DEVICE -> EntryType.CHARACTER_DEVICE
        else -> EntryType.OTHER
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

enum class CopyMethod {
    BUFFERED,
    FAST_COPY,
    SPARSE_AWARE,
    CLONE,
    SYMLINK,
}

enum class TreeTransferStrategy {
    BUFFERED,
    SPARSE_AWARE,
    CLONE_OR_SPARSE,
}

/**
 * Ownership policy when importing an existing platform handle into a filesystem wrapper.
 *
 * [TAKE_OWNERSHIP] adopts the imported handle: closing the wrapper closes the underlying
 * descriptor, HANDLE, or channel.
 *
 * [BORROW] keeps ownership with the caller: closing the wrapper only closes the wrapper view.
 */
enum class HandleImportOwnership {
    TAKE_OWNERSHIP,
    BORROW,
}

data class TreeTransferResult(
    val bytesCopied: Long = 0L,
    val filesCopied: Long = 0L,
    val symlinksCopied: Long = 0L,
    val bufferedFilesCopied: Long = 0L,
    val fastCopiedFiles: Long = 0L,
    val sparseAwareFilesCopied: Long = 0L,
    val clonedFilesCopied: Long = 0L,
    val directoriesCreated: Long = 0L,
    val entriesDeleted: Long = 0L,
    val entriesReplaced: Long = 0L,
    val metadataRequestedEntries: Long = 0L,
    val metadataFullyAppliedEntries: Long = 0L,
    val metadataPartiallyAppliedEntries: Long = 0L,
) {
    init {
        require(bytesCopied >= 0L) { "bytesCopied must be >= 0, got $bytesCopied" }
        require(filesCopied >= 0L) { "filesCopied must be >= 0, got $filesCopied" }
        require(symlinksCopied >= 0L) { "symlinksCopied must be >= 0, got $symlinksCopied" }
        require(bufferedFilesCopied >= 0L) { "bufferedFilesCopied must be >= 0, got $bufferedFilesCopied" }
        require(fastCopiedFiles >= 0L) { "fastCopiedFiles must be >= 0, got $fastCopiedFiles" }
        require(sparseAwareFilesCopied >= 0L) {
            "sparseAwareFilesCopied must be >= 0, got $sparseAwareFilesCopied"
        }
        require(clonedFilesCopied >= 0L) { "clonedFilesCopied must be >= 0, got $clonedFilesCopied" }
        require(directoriesCreated >= 0L) { "directoriesCreated must be >= 0, got $directoriesCreated" }
        require(entriesDeleted >= 0L) { "entriesDeleted must be >= 0, got $entriesDeleted" }
        require(entriesReplaced >= 0L) { "entriesReplaced must be >= 0, got $entriesReplaced" }
        require(metadataRequestedEntries >= 0L) { "metadataRequestedEntries must be >= 0, got $metadataRequestedEntries" }
        require(metadataFullyAppliedEntries >= 0L) { "metadataFullyAppliedEntries must be >= 0, got $metadataFullyAppliedEntries" }
        require(metadataPartiallyAppliedEntries >= 0L) { "metadataPartiallyAppliedEntries must be >= 0, got $metadataPartiallyAppliedEntries" }
        require(bufferedFilesCopied + fastCopiedFiles + sparseAwareFilesCopied + clonedFilesCopied <= filesCopied) {
            "tree copy-method counts must not exceed filesCopied"
        }
        require(metadataFullyAppliedEntries + metadataPartiallyAppliedEntries <= metadataRequestedEntries) {
            "metadata-applied counts must not exceed metadataRequestedEntries"
        }
    }

    val totalEntriesCopied: Long
        get() = filesCopied + symlinksCopied + directoriesCreated

    val metadataUnappliedEntries: Long
        get() = metadataRequestedEntries - metadataFullyAppliedEntries - metadataPartiallyAppliedEntries
}

data class CopyResult(
    val bytesCopied: Long,
    val method: CopyMethod,
    val metadataPreservation: MetadataPreservationResult = MetadataPreservationResult.NONE,
) {
    init {
        require(bytesCopied >= 0L) {
            "bytesCopied must be >= 0, got $bytesCopied"
        }
    }

    val usedSparseAwareCopy: Boolean
        get() = method == CopyMethod.SPARSE_AWARE

    val usedFastCopy: Boolean
        get() = method == CopyMethod.FAST_COPY

    val usedClone: Boolean
        get() = method == CopyMethod.CLONE
}

/**
 * How a [DirectoryHandle] resolves child names relative to the directory it opened.
 *
 * [ANCHORED] means child operations are resolved against the opened directory object itself.
 * Renaming or replacing the original path does not retarget the handle.
 *
 * [VERIFIED_PATH_FALLBACK] means the backend re-resolves the original path for child operations,
 * but verifies that it still names the same directory before using it. This prevents accidental
 * retargeting after replacement, but the handle can become stale after rename or removal.
 *
 * [BEST_EFFORT_PATH_FALLBACK] means the backend still re-resolves the original path for child
 * operations but cannot always prove that it names the exact same directory object. It may still
 * reject obvious retargeting such as missing paths, non-directories, or canonical-path changes.
 */
enum class DirectoryHandleSemantics {
    ANCHORED,
    VERIFIED_PATH_FALLBACK,
    BEST_EFFORT_PATH_FALLBACK,
    ;

    val isAnchored: Boolean
        get() = this == ANCHORED
}

/**
 * Backend-wide guarantee level for a capability.
 *
 * These values describe what this backend can generally provide, not what every path,
 * filesystem instance, or provider can guarantee for a specific file. Features that depend
 * on per-filesystem support, provider behavior, or best-effort emulation should report
 * [BEST_EFFORT] rather than [GUARANTEED].
 */
enum class CapabilityGuarantee {
    GUARANTEED,
    BEST_EFFORT,
    UNAVAILABLE,
    ;

    val isGuaranteed: Boolean
        get() = this == GUARANTEED

    val isBestEffort: Boolean
        get() = this == BEST_EFFORT

    val isAvailable: Boolean
        get() = this != UNAVAILABLE

    val isUnavailable: Boolean
        get() = this == UNAVAILABLE

    companion object {
        @Deprecated("Use GUARANTEED instead.", ReplaceWith("GUARANTEED"))
        val SUPPORTED: CapabilityGuarantee
            get() = GUARANTEED

        @Deprecated("Use BEST_EFFORT instead.", ReplaceWith("BEST_EFFORT"))
        val EMULATED: CapabilityGuarantee
            get() = BEST_EFFORT

        @Deprecated("Use UNAVAILABLE instead.", ReplaceWith("UNAVAILABLE"))
        val UNSUPPORTED: CapabilityGuarantee
            get() = UNAVAILABLE
    }
}

@Deprecated("Use CapabilityGuarantee instead.")
typealias CapabilitySupport = CapabilityGuarantee

enum class ReplaceDurability {
    FULLY_DURABLE,
    NO_DIRECTORY_DURABILITY,
    UNSUPPORTED,
}

private fun ReplaceDurability.satisfiesMinimum(required: ReplaceDurability): Boolean =
    when (required) {
        ReplaceDurability.FULLY_DURABLE -> this == ReplaceDurability.FULLY_DURABLE
        ReplaceDurability.NO_DIRECTORY_DURABILITY -> this != ReplaceDurability.UNSUPPORTED
        ReplaceDurability.UNSUPPORTED -> true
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
    ;

    val isRetryable: Boolean
        get() = this == WOULD_BLOCK

    val isPermissionLike: Boolean
        get() = this == ACCESS_DENIED

    val isNameResolutionLike: Boolean
        get() = this == NOT_FOUND || this == NOT_DIRECTORY
}

enum class FilesystemPlatformErrorDomain {
    POSIX_ERRNO,
    WINDOWS_WIN32,
    JVM_EXCEPTION,
}

sealed interface FilesystemPlatformError {
    val domain: FilesystemPlatformErrorDomain
    val rawCode: Long?
    val typeName: String?

    data class PosixErrno(
        val errno: Int,
    ) : FilesystemPlatformError {
        override val domain: FilesystemPlatformErrorDomain
            get() = FilesystemPlatformErrorDomain.POSIX_ERRNO

        override val rawCode: Long
            get() = errno.toLong()

        override val typeName: String?
            get() = null
    }

    data class WindowsWin32(
        val win32Code: Long,
    ) : FilesystemPlatformError {
        override val domain: FilesystemPlatformErrorDomain
            get() = FilesystemPlatformErrorDomain.WINDOWS_WIN32

        override val rawCode: Long
            get() = win32Code

        override val typeName: String?
            get() = null
    }

    data class JvmExceptionType(
        val exceptionClassName: String,
    ) : FilesystemPlatformError {
        override val domain: FilesystemPlatformErrorDomain
            get() = FilesystemPlatformErrorDomain.JVM_EXCEPTION

        override val rawCode: Long?
            get() = null

        override val typeName: String
            get() = exceptionClassName
    }
}

enum class FilesystemOperation {
    APPEND,
    ATOMIC_REPLACE,
    ATOMIC_REPLACE_PUBLISH,
    ATOMIC_REPLACE_TEMP_VERIFY,
    CLOSE,
    CLOSE_HANDLE,
    CLOSED,
    CLONE,
    COPY,
    COPY_FAST,
    COPY_TREE,
    COPY_METADATA,
    CREATE_FILE_MAPPING,
    CREATE_TEMP_FILE,
    CREATE_TEMP_DIRECTORY,
    DELETE,
    DUPLICATE_HANDLE,
    FALLOCATE_PUNCH_HOLE,
    FCNTL_UNLOCK,
    FDATASYNC,
    FDOPENDIR,
    FILE_CHANNEL,
    FSTAT,
    FSTAT_OPEN,
    F_PREALLOCATE,
    FSYNC,
    FSYNC_DIRECTORY,
    FTRUNCATE,
    FTRUNCATE_PREALLOCATE,
    FULL_FILE_SYNC,
    FLUSH_FILE_BUFFERS,
    FLUSH_VIEW_OF_FILE,
    FSCTL_SET_SPARSE,
    FSCTL_SET_ZERO_DATA,
    GETRANDOM,
    HARDLINK,
    LIST,
    LOCK,
    MAP_VIEW_OF_FILE,
    MEMORY_MAP,
    MEMORY_MAP_DIRECT_VIEW,
    MEMORY_MAP_WINDOW_GET,
    MEMORY_MAP_WINDOW_SET,
    MKDIR,
    MSYNC,
    MUNMAP,
    OPEN,
    OPEN_ATOMIC_APPEND,
    OPEN_DIRECTORY,
    OPEN_DIRECTORY_LIST,
    OPEN_POSIX_DIRECTORY,
    OPEN_POSIX_RAW_DIRECTORY,
    OPENDIR,
    POSIX_DIRECTORY_DESCRIPTOR,
    POSIX_FALLOCATE,
    POSIX_FILE_DESCRIPTOR,
    PREAD,
    PWRITE,
    READ_EXACT,
    READLINK,
    REMOVE,
    RENAME,
    RENAME_ATOMIC,
    REPLACE_TREE,
    REPLACE_FILE,
    SAME_FILE,
    SET_ACL,
    SET_DOS_ATTRIBUTES,
    SET_EXTENDED_ATTRIBUTE,
    SET_GROUP,
    SET_OWNER,
    SET_POSIX_PERMISSIONS,
    SET_POSIX_FILE_FLAGS,
    SET_TIMESTAMPS,
    SET_WINDOWS_SECURITY_DESCRIPTOR,
    SIZE,
    STAT,
    SYNC_TREE,
    SYMLINK,
    SYNC_DIRECTORY,
    TRUNCATE,
    TRY_LOCK,
    UNLOCK,
    VALIDATE_NO_SYMLINKS,
    WALK,
    WINDOWS_HANDLE,
    WRITE_ALL_BYTES,
    GET_ACL,
    LIST_EXTENDED_ATTRIBUTES,
    READ_EXTENDED_ATTRIBUTE,
    READ_WINDOWS_SECURITY_DESCRIPTOR,
    REMOVE_EXTENDED_ATTRIBUTE,
    UNMAP_VIEW_OF_FILE,
    UNKNOWN,
    ;

    companion object
}

private val LEGACY_OPERATION_KIND_BY_LABEL: Map<String, FilesystemOperation> =
    linkedMapOf(
        "append" to FilesystemOperation.APPEND,
        "atomic-replace" to FilesystemOperation.ATOMIC_REPLACE,
        "atomic-replace-publish" to FilesystemOperation.ATOMIC_REPLACE_PUBLISH,
        "atomic-replace-temp-verify" to FilesystemOperation.ATOMIC_REPLACE_TEMP_VERIFY,
        "close" to FilesystemOperation.CLOSE,
        "CloseHandle" to FilesystemOperation.CLOSE_HANDLE,
        "closed" to FilesystemOperation.CLOSED,
        "clone" to FilesystemOperation.CLONE,
        "copy" to FilesystemOperation.COPY,
        "copy-fast" to FilesystemOperation.COPY_FAST,
        "copy-tree" to FilesystemOperation.COPY_TREE,
        "copy-metadata" to FilesystemOperation.COPY_METADATA,
        "CreateFileMappingW" to FilesystemOperation.CREATE_FILE_MAPPING,
        "create-temp" to FilesystemOperation.CREATE_TEMP_FILE,
        "create-temp-directory" to FilesystemOperation.CREATE_TEMP_DIRECTORY,
        "delete" to FilesystemOperation.DELETE,
        "DuplicateHandle" to FilesystemOperation.DUPLICATE_HANDLE,
        "fallocate-punch-hole" to FilesystemOperation.FALLOCATE_PUNCH_HOLE,
        "fcntl-unlock" to FilesystemOperation.FCNTL_UNLOCK,
        "fdatasync" to FilesystemOperation.FDATASYNC,
        "fdopendir" to FilesystemOperation.FDOPENDIR,
        "file-channel" to FilesystemOperation.FILE_CHANNEL,
        "FSCTL_SET_SPARSE" to FilesystemOperation.FSCTL_SET_SPARSE,
        "FSCTL_SET_ZERO_DATA" to FilesystemOperation.FSCTL_SET_ZERO_DATA,
        "fstat" to FilesystemOperation.FSTAT,
        "fstat-open" to FilesystemOperation.FSTAT_OPEN,
        "F_PREALLOCATE" to FilesystemOperation.F_PREALLOCATE,
        "fsync" to FilesystemOperation.FSYNC,
        "fsync-directory" to FilesystemOperation.FSYNC_DIRECTORY,
        "ftruncate" to FilesystemOperation.FTRUNCATE,
        "ftruncate-preallocate" to FilesystemOperation.FTRUNCATE_PREALLOCATE,
        "F_FULLFSYNC" to FilesystemOperation.FULL_FILE_SYNC,
        "FlushFileBuffers" to FilesystemOperation.FLUSH_FILE_BUFFERS,
        "FlushViewOfFile" to FilesystemOperation.FLUSH_VIEW_OF_FILE,
        "getrandom" to FilesystemOperation.GETRANDOM,
        "hardlink" to FilesystemOperation.HARDLINK,
        "list" to FilesystemOperation.LIST,
        "lock" to FilesystemOperation.LOCK,
        "MapViewOfFile" to FilesystemOperation.MAP_VIEW_OF_FILE,
        "mmap" to FilesystemOperation.MEMORY_MAP,
        "mmap-direct-view" to FilesystemOperation.MEMORY_MAP_DIRECT_VIEW,
        "mmap-window-get" to FilesystemOperation.MEMORY_MAP_WINDOW_GET,
        "mmap-window-set" to FilesystemOperation.MEMORY_MAP_WINDOW_SET,
        "mkdir" to FilesystemOperation.MKDIR,
        "msync" to FilesystemOperation.MSYNC,
        "munmap" to FilesystemOperation.MUNMAP,
        "open" to FilesystemOperation.OPEN,
        "open-atomic-append" to FilesystemOperation.OPEN_ATOMIC_APPEND,
        "open-directory" to FilesystemOperation.OPEN_DIRECTORY,
        "open-directory-list" to FilesystemOperation.OPEN_DIRECTORY_LIST,
        "open-posix-directory" to FilesystemOperation.OPEN_POSIX_DIRECTORY,
        "open-posix-raw-directory" to FilesystemOperation.OPEN_POSIX_RAW_DIRECTORY,
        "opendir" to FilesystemOperation.OPENDIR,
        "posix-directory-descriptor" to FilesystemOperation.POSIX_DIRECTORY_DESCRIPTOR,
        "posix_fallocate" to FilesystemOperation.POSIX_FALLOCATE,
        "posix-file-descriptor" to FilesystemOperation.POSIX_FILE_DESCRIPTOR,
        "pread" to FilesystemOperation.PREAD,
        "pwrite" to FilesystemOperation.PWRITE,
        "read-exact" to FilesystemOperation.READ_EXACT,
        "readlink" to FilesystemOperation.READLINK,
        "remove" to FilesystemOperation.REMOVE,
        "rename" to FilesystemOperation.RENAME,
        "rename-atomic" to FilesystemOperation.RENAME_ATOMIC,
        "replace-tree" to FilesystemOperation.REPLACE_TREE,
        "replace-file" to FilesystemOperation.REPLACE_FILE,
        "same-file" to FilesystemOperation.SAME_FILE,
        "get-acl" to FilesystemOperation.GET_ACL,
        "set-acl" to FilesystemOperation.SET_ACL,
        "list-extended-attributes" to FilesystemOperation.LIST_EXTENDED_ATTRIBUTES,
        "read-extended-attribute" to FilesystemOperation.READ_EXTENDED_ATTRIBUTE,
        "set-extended-attribute" to FilesystemOperation.SET_EXTENDED_ATTRIBUTE,
        "remove-extended-attribute" to FilesystemOperation.REMOVE_EXTENDED_ATTRIBUTE,
        "read-windows-security-descriptor" to FilesystemOperation.READ_WINDOWS_SECURITY_DESCRIPTOR,
        "set-windows-security-descriptor" to FilesystemOperation.SET_WINDOWS_SECURITY_DESCRIPTOR,
        "set-dos-attributes" to FilesystemOperation.SET_DOS_ATTRIBUTES,
        "set-group" to FilesystemOperation.SET_GROUP,
        "set-owner" to FilesystemOperation.SET_OWNER,
        "set-posix-permissions" to FilesystemOperation.SET_POSIX_PERMISSIONS,
        "set-posix-file-flags" to FilesystemOperation.SET_POSIX_FILE_FLAGS,
        "set-timestamps" to FilesystemOperation.SET_TIMESTAMPS,
        "size" to FilesystemOperation.SIZE,
        "stat" to FilesystemOperation.STAT,
        "sync-tree" to FilesystemOperation.SYNC_TREE,
        "symlink" to FilesystemOperation.SYMLINK,
        "sync-directory" to FilesystemOperation.SYNC_DIRECTORY,
        "truncate" to FilesystemOperation.TRUNCATE,
        "tryLock" to FilesystemOperation.TRY_LOCK,
        "unlock" to FilesystemOperation.UNLOCK,
        "validate-no-symlinks" to FilesystemOperation.VALIDATE_NO_SYMLINKS,
        "walk" to FilesystemOperation.WALK,
        "windows-handle" to FilesystemOperation.WINDOWS_HANDLE,
        "write-all-bytes" to FilesystemOperation.WRITE_ALL_BYTES,
        "UnmapViewOfFile" to FilesystemOperation.UNMAP_VIEW_OF_FILE,
    )

private val DEFAULT_OPERATION_DETAIL_BY_KIND: Map<FilesystemOperation, String> =
    buildMap {
        LEGACY_OPERATION_KIND_BY_LABEL.forEach { (label, kind) ->
            putIfAbsent(kind, label)
        }
    }

internal val FilesystemOperation.defaultOperationDetail: String
    get() = DEFAULT_OPERATION_DETAIL_BY_KIND[this] ?: name.lowercase().replace('_', '-')

internal data class OperationTag(
    val kind: FilesystemOperation,
    val detail: String = kind.defaultOperationDetail,
)

internal fun FilesystemOperation.tag(detail: String = defaultOperationDetail): OperationTag =
    OperationTag(this, detail)

internal fun FilesystemOperation.Companion.fromLegacyLabel(label: String?): FilesystemOperation =
    if (label == null) {
        FilesystemOperation.UNKNOWN
    } else {
        LEGACY_OPERATION_KIND_BY_LABEL[label] ?: FilesystemOperation.UNKNOWN
    }

/**
 * Global backend capability guarantees.
 *
 * This is not a per-path probe. [CapabilityGuarantee.BEST_EFFORT] means the backend has an
 * implementation or common platform support, but a specific filesystem, provider, handle, or
 * path can still report runtime `UNSUPPORTED` or omit metadata for that object.
 */
data class FilesystemCapabilities(
    val dataOnlySync: CapabilityGuarantee,
    val fullSync: CapabilityGuarantee,
    val directorySync: CapabilityGuarantee,
    val atomicReplace: CapabilityGuarantee,
    val noReplaceMove: CapabilityGuarantee,
    val atomicAppend: CapabilityGuarantee,
    val noSymlinkPathResolution: CapabilityGuarantee,
    val replaceDurability: ReplaceDurability,
    val preallocation: CapabilityGuarantee,
    val holePunching: CapabilityGuarantee,
    val rangeLocks: CapabilityGuarantee,
    val memoryMap: CapabilityGuarantee,
    val directMappedViews: CapabilityGuarantee,
    val creationTimestamp: CapabilityGuarantee,
)

/**
 * Backend-wide metadata preservation guarantees for high-level copy/replace operations.
 *
 * This is not a per-path or per-filesystem probe. [CapabilityGuarantee.BEST_EFFORT] means the
 * backend has code paths for the aspect, but the underlying object, provider, filesystem, or
 * caller privileges may still prevent it from being applied at runtime.
 */
data class MetadataPreservationCapabilities(
    val guarantees: Map<MetadataPreservationAspect, CapabilityGuarantee>,
) {
    init {
        val missing = MetadataPreservationAspect.entries.filterNot(guarantees::containsKey)
        require(missing.isEmpty()) {
            "metadata preservation guarantees must cover every aspect, missing: $missing"
        }
    }

    operator fun get(aspect: MetadataPreservationAspect): CapabilityGuarantee = guarantees.getValue(aspect)

    val guaranteed: MetadataPreservationProfile
        get() = profileFor { it == CapabilityGuarantee.GUARANTEED }

    val bestEffort: MetadataPreservationProfile
        get() = profileFor { it == CapabilityGuarantee.BEST_EFFORT }

    val available: MetadataPreservationProfile
        get() = profileFor(CapabilityGuarantee::isAvailable)

    private fun profileFor(matches: (CapabilityGuarantee) -> Boolean): MetadataPreservationProfile =
        MetadataPreservationProfile(
            guarantees.entries
                .filter { (_, guarantee) -> matches(guarantee) }
                .mapTo(linkedSetOf()) { (aspect, _) -> aspect },
        )
}

internal fun metadataPreservationCapabilitiesOf(
    vararg overrides: Pair<MetadataPreservationAspect, CapabilityGuarantee>,
): MetadataPreservationCapabilities {
    val guarantees = LinkedHashMap<MetadataPreservationAspect, CapabilityGuarantee>(MetadataPreservationAspect.entries.size)
    for (aspect in MetadataPreservationAspect.entries) {
        guarantees[aspect] = CapabilityGuarantee.UNAVAILABLE
    }
    for ((aspect, guarantee) in overrides) {
        guarantees[aspect] = guarantee
    }
    return MetadataPreservationCapabilities(guarantees)
}

data class FileMetadata(
    val path: Path,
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
    val exists: Boolean
        get() = type != EntryType.MISSING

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

    companion object {
        fun missing(path: Path): FileMetadata = FileMetadata(path = path, type = EntryType.MISSING)
    }
}

sealed interface StatResult {
    val path: Path

    val exists: Boolean
        get() = this is Found

    val metadataOrNull: FileMetadata?
        get() =
            when (this) {
                is Found -> metadata
                is Missing -> null
            }

    data class Found(
        val metadata: FileMetadata,
    ) : StatResult {
        init {
            require(metadata.exists) {
                "StatResult.Found requires existing metadata for ${metadata.path}"
            }
        }

        override val path: Path
            get() = metadata.path
    }

    data class Missing(
        override val path: Path,
    ) : StatResult
}

fun FileMetadata.toStatResult(): StatResult =
    if (exists) {
        StatResult.Found(this)
    } else {
        StatResult.Missing(path)
    }

data class PosixPermissions(
    val modeBits: Int,
) {
    init {
        require(modeBits in 0..0x0FFF) {
            "modeBits must be between 0 and 0x0FFF, got $modeBits"
        }
    }

    val ownerRead: Boolean
        get() = (modeBits and 0x100) != 0

    val ownerWrite: Boolean
        get() = (modeBits and 0x080) != 0

    val ownerExecute: Boolean
        get() = (modeBits and 0x040) != 0

    val groupRead: Boolean
        get() = (modeBits and 0x020) != 0

    val groupWrite: Boolean
        get() = (modeBits and 0x010) != 0

    val groupExecute: Boolean
        get() = (modeBits and 0x008) != 0

    val othersRead: Boolean
        get() = (modeBits and 0x004) != 0

    val othersWrite: Boolean
        get() = (modeBits and 0x002) != 0

    val othersExecute: Boolean
        get() = (modeBits and 0x001) != 0
}

class WindowsSecurityDescriptor private constructor(
    private val bytes: ByteArray,
) {
    init {
        require(bytes.isNotEmpty()) {
            "Windows security descriptor must not be empty"
        }
    }

    val selfRelativeBytes: ByteArray
        get() = bytes.copyOf()

    val size: Int
        get() = bytes.size

    fun toByteArray(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean =
        other is WindowsSecurityDescriptor && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "WindowsSecurityDescriptor(size=$size)"

    companion object {
        operator fun invoke(selfRelativeBytes: ByteArray): WindowsSecurityDescriptor =
            WindowsSecurityDescriptor(selfRelativeBytes.copyOf())
    }
}

data class CreationAttributes(
    val posixPermissions: PosixPermissions? = null,
    val windowsSecurityDescriptor: WindowsSecurityDescriptor? = null,
) {
    init {
        require(posixPermissions == null || windowsSecurityDescriptor == null) {
            "CreationAttributes cannot combine POSIX permissions with a Windows security descriptor"
        }
    }

    val isEmpty: Boolean
        get() = posixPermissions == null && windowsSecurityDescriptor == null

    val isNotEmpty: Boolean
        get() = !isEmpty

    companion object {
        val NONE: CreationAttributes = CreationAttributes()
    }
}

data class DosFileAttributes(
    val readOnly: Boolean = false,
    val hidden: Boolean = false,
    val system: Boolean = false,
    val archive: Boolean = false,
)

@JvmInline
value class EntryName private constructor(
    private val raw: String,
) {
    fun toPath(): Path = Path(raw)

    override fun toString(): String = raw

    companion object {
        fun parse(name: String): EntryName = EntryName(requireDirectoryEntryName(Path(name)))

        fun parse(name: Path): EntryName = EntryName(requireDirectoryEntryName(name))
    }
}

sealed interface FileOwnerId

sealed interface FileGroupId

@JvmInline
value class Uid(
    val value: ULong,
) : FileOwnerId

@JvmInline
value class Gid(
    val value: ULong,
) : FileGroupId

@JvmInline
value class Sid(
    val value: String,
) : FileOwnerId, FileGroupId {
    init {
        require(value.isNotEmpty()) {
            "SID must not be empty"
        }
    }
}

data class FileOwner(
    val name: String? = null,
    val id: FileOwnerId? = null,
) {
    init {
        require(name != null || id != null) {
            "FileOwner requires at least a name or an id"
        }
    }
}

data class FileGroup(
    val name: String? = null,
    val id: FileGroupId? = null,
) {
    init {
        require(name != null || id != null) {
            "FileGroup requires at least a name or an id"
        }
    }
}

data class FileTimestamps(
    val createdAt: Instant? = null,
    val modifiedAt: Instant? = null,
    val accessedAt: Instant? = null,
    val changedAt: Instant? = null,
)

internal data class UnixTimestamp(
    val seconds: Long,
    val nanoseconds: Long,
)

internal fun Instant.toUnixTimestamp(): UnixTimestamp =
    UnixTimestamp(
        seconds = epochSeconds,
        nanoseconds = nanosecondsOfSecond.toLong(),
    )

internal fun floorDivLong(
    dividend: Long,
    divisor: Long,
): Long {
    require(divisor > 0L) { "divisor must be > 0, got $divisor" }
    val quotient = dividend / divisor
    val remainder = dividend % divisor
    return if (remainder != 0L && dividend < 0L) quotient - 1L else quotient
}

internal fun floorModLong(
    dividend: Long,
    divisor: Long,
): Long = dividend - floorDivLong(dividend, divisor) * divisor

data class FileTimestampUpdate(
    val createdAt: Instant? = null,
    val modifiedAt: Instant? = null,
    val accessedAt: Instant? = null,
) {
    val isEmpty: Boolean
        get() = createdAt == null && modifiedAt == null && accessedAt == null
}

/**
 * Opaque best-effort identifier for the underlying file object.
 *
 * Intended for same-file detection, cycle detection, and weak cache invalidation hints.
 * It is not a content fingerprint, may be absent, and may change after delete/recreate,
 * atomic replace, copy, restore, or on providers/filesystems with weaker identity support.
 *
 * The byte payload is opaque. Do not parse it, assume a schema, or treat it as stable across
 * providers, filesystems, or library versions. Backends may optionally attach structured
 * [objectId] details when the platform exposes stable same-file fields such as POSIX
 * device/inode or a Windows file id.
 */
class FileIdentity private constructor(
    private val bytes: ByteArray,
    val objectId: FileObjectId? = null,
) {
    val size: Int
        get() = bytes.size

    fun toByteArray(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean =
        other is FileIdentity &&
            bytes.contentEquals(other.bytes) &&
            objectId == other.objectId

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + (objectId?.hashCode() ?: 0)

    override fun toString(): String = "FileIdentity(size=$size, objectId=$objectId)"

    companion object {
        fun fromBytes(
            bytes: ByteArray,
            objectId: FileObjectId? = null,
        ): FileIdentity = FileIdentity(bytes.copyOf(), objectId)

        internal fun fromUtf8(
            value: String,
            objectId: FileObjectId? = null,
        ): FileIdentity = FileIdentity(value.encodeToByteArray(), objectId)
    }
}

sealed interface FileObjectId

data class PosixFileObjectId(
    val deviceId: ULong,
    val inode: ULong,
) : FileObjectId

data class WindowsFileObjectId(
    val volumeSerialNumber: ULong,
    val fileId: WindowsFileId,
) : FileObjectId

class WindowsFileId private constructor(
    private val bytes: ByteArray,
) {
    init {
        require(bytes.isNotEmpty()) {
            "Windows file id must not be empty"
        }
    }

    val size: Int
        get() = bytes.size

    fun toByteArray(): ByteArray = bytes.copyOf()

    fun toHexString(): String = buildString(bytes.size * 2) { bytes.forEach { appendHexByte(it) } }

    override fun equals(other: Any?): Boolean = other is WindowsFileId && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = toHexString()

    companion object {
        fun fromBytes(bytes: ByteArray): WindowsFileId = WindowsFileId(bytes.copyOf())

        fun fromHex(hex: String): WindowsFileId {
            require(hex.isNotEmpty()) {
                "Windows file id hex must not be empty"
            }
            require(hex.all(::isHexDigitChar)) {
                "Windows file id hex must contain only hexadecimal digits, got $hex"
            }
            val normalized =
                if ((hex.length and 1) == 0) {
                    hex
                } else {
                    "0$hex"
                }
            val parsed = ByteArray(normalized.length / 2)
            var sourceIndex = 0
            var targetIndex = 0
            while (sourceIndex < normalized.length) {
                val high = hexDigitValue(normalized[sourceIndex])
                val low = hexDigitValue(normalized[sourceIndex + 1])
                parsed[targetIndex] = ((high shl 4) or low).toByte()
                sourceIndex += 2
                targetIndex++
            }
            return fromBytes(parsed)
        }

        fun fromULong(value: ULong): WindowsFileId = fromHex(value.toString(16).padStart(16, '0'))
    }
}

data class FileAllocationInfo(
    val allocatedSize: Long? = null,
    val blockCount: Long? = null,
    val isSparse: Boolean? = null,
    val isCompressed: Boolean? = null,
) {
    init {
        require(allocatedSize == null || allocatedSize >= 0L) {
            "allocatedSize must be >= 0 when present, got $allocatedSize"
        }
        require(blockCount == null || blockCount >= 0L) {
            "blockCount must be >= 0 when present, got $blockCount"
        }
    }
}

data class PosixFileFlags(
    val rawBits: ULong,
)

data class WindowsReparseMetadata(
    val tag: Long,
    val isLinkLike: Boolean,
)

enum class AclPrincipalKind {
    USER,
    GROUP,
    UNKNOWN,
}

data class AclPrincipal(
    val name: String,
    val kind: AclPrincipalKind? = null,
) {
    init {
        require(name.isNotEmpty()) {
            "ACL principal name must not be empty"
        }
    }
}

enum class FileAclEntryType {
    ALLOW,
    DENY,
    AUDIT,
    ALARM,
}

enum class FileAclPermission {
    READ_DATA,
    WRITE_DATA,
    APPEND_DATA,
    READ_NAMED_ATTRIBUTES,
    WRITE_NAMED_ATTRIBUTES,
    EXECUTE,
    DELETE_CHILD,
    READ_ATTRIBUTES,
    WRITE_ATTRIBUTES,
    DELETE,
    READ_ACL,
    WRITE_ACL,
    WRITE_OWNER,
    SYNCHRONIZE,
}

enum class FileAclFlag {
    FILE_INHERIT,
    DIRECTORY_INHERIT,
    NO_PROPAGATE_INHERIT,
    INHERIT_ONLY,
}

data class FileAclEntry(
    val principal: AclPrincipal,
    val type: FileAclEntryType,
    val permissions: Set<FileAclPermission>,
    val flags: Set<FileAclFlag> = emptySet(),
)

data class FileAcl(
    val entries: List<FileAclEntry>,
) {
    companion object {
        val EMPTY: FileAcl = FileAcl(emptyList())
    }
}

@JvmInline
value class ExtendedAttributeName private constructor(
    private val raw: String,
) {
    override fun toString(): String = raw

    companion object {
        fun parse(name: String): ExtendedAttributeName {
            require(name.isNotEmpty()) {
                "Extended attribute name must not be empty"
            }
            require('\u0000' !in name) {
                "Extended attribute name must not contain NUL characters"
            }
            return ExtendedAttributeName(name)
        }
    }
}

enum class ExtendedAttributeWriteMode {
    UPSERT,
    CREATE_ONLY,
    REPLACE_ONLY,
}

enum class LinkKind {
    SYMBOLIC_LINK,
    JUNCTION,
}

/**
 * Best-effort metadata about a filesystem link entry itself.
 *
 * [target] preserves the stored link target text as returned by the current backend. On Windows,
 * [kind] distinguishes symbolic links from junctions so callers do not have to infer that from a
 * reparse tag. [targetIsDirectoryHint] is a stored hint when the platform provides one; it may be
 * `null` for backends that do not record directory-vs-file link kinds.
 */
data class LinkInfo(
    val kind: LinkKind,
    val target: Path,
    val isRelative: Boolean,
    val targetIsDirectoryHint: Boolean?,
    val windowsReparseTag: Long? = null,
) {
    val storedTargetText: String
        get() = target.toString()
}

/**
 * Weak change hint derived from cheap metadata.
 *
 * If any field differs, the file is definitely different.
 * If all fields match, the file may still have changed.
 */
data class FileStamp(
    val type: EntryType,
    val size: Long?,
    val modifiedAt: Instant?,
    val identity: FileIdentity?,
)

/**
 * Metadata aspects that copy/replace operations may preserve.
 *
 * Support is backend-dependent. Callers can request a richer profile than the current backend can
 * honor, but that does not imply every aspect is available on every platform or filesystem.
 */
enum class MetadataPreservationAspect {
    POSIX_MODE,
    DOS_ATTRIBUTES,
    OWNER,
    GROUP,
    ACL,
    SECURITY_DESCRIPTOR,
    EXTENDED_ATTRIBUTES,
    LAST_MODIFIED_TIME,
    LAST_ACCESSED_TIME,
    CREATION_TIME,
    FILE_FLAGS,
    WINDOWS_REPARSE_METADATA,
}

/**
 * Best-effort metadata preservation request for high-level copy/replace operations.
 *
 * Use the companion constants for the common subsets, or build an explicit profile when you need
 * tighter control over which metadata categories should be carried forward.
 */
data class MetadataPreservationProfile(
    val aspects: Set<MetadataPreservationAspect> = emptySet(),
) {
    constructor(vararg aspects: MetadataPreservationAspect) : this(linkedSetOf(*aspects))

    val isEmpty: Boolean
        get() = aspects.isEmpty()

    val isNotEmpty: Boolean
        get() = aspects.isNotEmpty()

    operator fun contains(aspect: MetadataPreservationAspect): Boolean = aspect in aspects

    operator fun plus(aspect: MetadataPreservationAspect): MetadataPreservationProfile =
        MetadataPreservationProfile(aspects + aspect)

    operator fun plus(other: MetadataPreservationProfile): MetadataPreservationProfile =
        MetadataPreservationProfile(aspects + other.aspects)

    operator fun minus(other: MetadataPreservationProfile): MetadataPreservationProfile =
        MetadataPreservationProfile(aspects - other.aspects)

    fun intersect(other: MetadataPreservationProfile): MetadataPreservationProfile =
        MetadataPreservationProfile(aspects intersect other.aspects)

    companion object {
        val NONE = MetadataPreservationProfile()

        val PERMISSIONS =
            MetadataPreservationProfile(
                MetadataPreservationAspect.POSIX_MODE,
                MetadataPreservationAspect.DOS_ATTRIBUTES,
            )

        val TIMESTAMPS =
            MetadataPreservationProfile(
                MetadataPreservationAspect.LAST_MODIFIED_TIME,
                MetadataPreservationAspect.LAST_ACCESSED_TIME,
            )

        /**
         * Compatibility profile used by the legacy `preserveTimestamps` booleans.
         *
         * On JVM-like and Windows backends the old flag already copied creation time when the
         * runtime could set it, so the compatibility mapping keeps that behavior.
         */
        val LEGACY_TIMESTAMPS = TIMESTAMPS + MetadataPreservationAspect.CREATION_TIME

        fun legacy(
            preservePermissions: Boolean,
            preserveTimestamps: Boolean,
        ): MetadataPreservationProfile {
            var profile = NONE
            if (preservePermissions) {
                profile += PERMISSIONS
            }
            if (preserveTimestamps) {
                profile += LEGACY_TIMESTAMPS
            }
            return profile
        }
    }
}

internal val MetadataPreservationProfile.preservesAnyTimestamp: Boolean
    get() =
        MetadataPreservationAspect.LAST_MODIFIED_TIME in this ||
            MetadataPreservationAspect.LAST_ACCESSED_TIME in this ||
            MetadataPreservationAspect.CREATION_TIME in this

internal fun requestedTimestampPreservation(
    preservation: MetadataPreservationProfile,
    includeCreationTime: Boolean,
): MetadataPreservationProfile {
    var applied = MetadataPreservationProfile.NONE
    if (MetadataPreservationAspect.LAST_MODIFIED_TIME in preservation) {
        applied += MetadataPreservationAspect.LAST_MODIFIED_TIME
    }
    if (MetadataPreservationAspect.LAST_ACCESSED_TIME in preservation) {
        applied += MetadataPreservationAspect.LAST_ACCESSED_TIME
    }
    if (includeCreationTime && MetadataPreservationAspect.CREATION_TIME in preservation) {
        applied += MetadataPreservationAspect.CREATION_TIME
    }
    return applied
}

data class MetadataPreservationResult(
    val requested: MetadataPreservationProfile,
    val applied: MetadataPreservationProfile,
) {
    init {
        require((applied.aspects - requested.aspects).isEmpty()) {
            "applied preservation aspects must be a subset of requested aspects"
        }
    }

    val unapplied: MetadataPreservationProfile
        get() = requested - applied

    val isEmpty: Boolean
        get() = requested.isEmpty && applied.isEmpty

    val isFullyApplied: Boolean
        get() = requested == applied

    companion object {
        val NONE =
            MetadataPreservationResult(
                requested = MetadataPreservationProfile.NONE,
                applied = MetadataPreservationProfile.NONE,
            )
    }
}

/**
 * Symlink handling policy for path-based APIs.
 *
 * [Follow] follows the final path component normally.
 * [NoFollowFinal] normalizes no-follow path spellings such as `link/` or `link/.` and rejects a
 * final symbolic link at the operation boundary.
 * [RejectAnyInPath] adds whole-path symlink rejection on top of no-follow-final leaf semantics.
 * Most backends enforce that with a best-effort user-space preflight. Linux additionally attempts
 * kernel-enforced resolution for path-based open, open-directory, and atomic-append opens when
 * `openat2` is available.
 * [CopyLinkItself] is only valid for copy sources and copies the link entry rather than the
 * followed file contents.
 */
data object FollowSymlinkPolicy : LookupSymlinkPolicy, CopySourceSymlinkPolicy, DeleteSymlinkPolicy {
    override val followsFinalComponent: Boolean
        get() = true

    override val rejectsAnyInPath: Boolean
        get() = false

    override val copiesLinkItself: Boolean
        get() = false

    override fun toString(): String = "Follow"
}

data object NoFollowFinalSymlinkPolicy :
    LookupSymlinkPolicy,
    CopySourceSymlinkPolicy,
    EntryPathSymlinkPolicy,
    DeleteSymlinkPolicy {
    override val followsFinalComponent: Boolean
        get() = false

    override val rejectsAnyInPath: Boolean
        get() = false

    override val copiesLinkItself: Boolean
        get() = false

    override fun toString(): String = "NoFollowFinal"
}

data object RejectAnyInPathSymlinkPolicy :
    LookupSymlinkPolicy,
    CopySourceSymlinkPolicy,
    EntryPathSymlinkPolicy,
    DeleteSymlinkPolicy {
    override val followsFinalComponent: Boolean
        get() = false

    override val rejectsAnyInPath: Boolean
        get() = true

    override val copiesLinkItself: Boolean
        get() = false

    override fun toString(): String = "RejectAnyInPath"
}

data object CopyLinkItselfSymlinkPolicy : CopySourceSymlinkPolicy {
    override val followsFinalComponent: Boolean
        get() = false

    override val rejectsAnyInPath: Boolean
        get() = false

    override val copiesLinkItself: Boolean
        get() = true

    override fun toString(): String = "CopyLinkItself"
}

sealed interface LookupSymlinkPolicy {
    val followsFinalComponent: Boolean
    val rejectsAnyInPath: Boolean

    companion object {
        val Follow: LookupSymlinkPolicy = one.wabbit.filesystem.FollowSymlinkPolicy
        val NoFollowFinal: LookupSymlinkPolicy = one.wabbit.filesystem.NoFollowFinalSymlinkPolicy
        val RejectAnyInPath: LookupSymlinkPolicy = one.wabbit.filesystem.RejectAnyInPathSymlinkPolicy
    }
}

sealed interface CopySourceSymlinkPolicy {
    val followsFinalComponent: Boolean
    val rejectsAnyInPath: Boolean
    val copiesLinkItself: Boolean

    companion object {
        val Follow: CopySourceSymlinkPolicy = one.wabbit.filesystem.FollowSymlinkPolicy
        val NoFollowFinal: CopySourceSymlinkPolicy = one.wabbit.filesystem.NoFollowFinalSymlinkPolicy
        val RejectAnyInPath: CopySourceSymlinkPolicy = one.wabbit.filesystem.RejectAnyInPathSymlinkPolicy
        val CopyLinkItself: CopySourceSymlinkPolicy = one.wabbit.filesystem.CopyLinkItselfSymlinkPolicy
    }
}

sealed interface EntryPathSymlinkPolicy {
    val rejectsAnyInPath: Boolean

    companion object {
        val NoFollowFinal: EntryPathSymlinkPolicy = one.wabbit.filesystem.NoFollowFinalSymlinkPolicy
        val RejectAnyInPath: EntryPathSymlinkPolicy = one.wabbit.filesystem.RejectAnyInPathSymlinkPolicy
    }
}

sealed interface DeleteSymlinkPolicy {
    val followsFinalComponent: Boolean
    val rejectsAnyInPath: Boolean

    companion object {
        val Follow: DeleteSymlinkPolicy = one.wabbit.filesystem.FollowSymlinkPolicy
        val NoFollowFinal: DeleteSymlinkPolicy = one.wabbit.filesystem.NoFollowFinalSymlinkPolicy
        val RejectAnyInPath: DeleteSymlinkPolicy = one.wabbit.filesystem.RejectAnyInPathSymlinkPolicy
    }
}

object SymlinkPolicy {
    val Follow = FollowSymlinkPolicy
    val NoFollowFinal = NoFollowFinalSymlinkPolicy
    val RejectAnyInPath = RejectAnyInPathSymlinkPolicy
    val CopyLinkItself = CopyLinkItselfSymlinkPolicy
}

internal fun lookupSymlinkPolicy(
    followSymlinks: Boolean,
    rejectAnyInPath: Boolean = false,
): LookupSymlinkPolicy =
    if (rejectAnyInPath) {
        LookupSymlinkPolicy.RejectAnyInPath
    } else if (followSymlinks) {
        LookupSymlinkPolicy.Follow
    } else {
        LookupSymlinkPolicy.NoFollowFinal
    }

internal fun copySourceSymlinkPolicy(
    followSymlinks: Boolean,
    rejectAnyInPath: Boolean = false,
): CopySourceSymlinkPolicy =
    if (rejectAnyInPath) {
        CopySourceSymlinkPolicy.RejectAnyInPath
    } else if (followSymlinks) {
        CopySourceSymlinkPolicy.Follow
    } else {
        CopySourceSymlinkPolicy.NoFollowFinal
    }

internal fun deleteSymlinkPolicy(
    followSymlinks: Boolean,
    rejectAnyInPath: Boolean = false,
): DeleteSymlinkPolicy =
    if (rejectAnyInPath) {
        DeleteSymlinkPolicy.RejectAnyInPath
    } else if (followSymlinks) {
        DeleteSymlinkPolicy.Follow
    } else {
        DeleteSymlinkPolicy.NoFollowFinal
    }

internal fun entryPathSymlinkPolicy(rejectAnyInPath: Boolean = false): EntryPathSymlinkPolicy =
    if (rejectAnyInPath) {
        EntryPathSymlinkPolicy.RejectAnyInPath
    } else {
        EntryPathSymlinkPolicy.NoFollowFinal
    }

internal fun lookupPolicyForEntryPath(policy: EntryPathSymlinkPolicy): LookupSymlinkPolicy =
    if (policy.rejectsAnyInPath) {
        LookupSymlinkPolicy.RejectAnyInPath
    } else {
        LookupSymlinkPolicy.NoFollowFinal
    }

internal fun lookupPolicyForCopySource(policy: CopySourceSymlinkPolicy): LookupSymlinkPolicy =
    when {
        policy.rejectsAnyInPath -> LookupSymlinkPolicy.RejectAnyInPath
        policy.followsFinalComponent -> LookupSymlinkPolicy.Follow
        else -> LookupSymlinkPolicy.NoFollowFinal
    }

internal fun defaultReplaceTargetPathPolicy(policy: EntryPathSymlinkPolicy): ReplaceTargetPathPolicy =
    if (policy.rejectsAnyInPath) {
        ReplaceTargetPathPolicy.REJECT_ANY_IN_PATH
    } else {
        ReplaceTargetPathPolicy.REPLACE_PATH_ENTRY
    }

internal fun logicalMetadataSize(
    type: EntryType,
    rawSize: Long?,
): Long? =
    // Directory, symlink, and explicit special-file sizes are backend/provider-specific
    // and do not represent a portable logical content length.
    if (
        type == EntryType.DIRECTORY ||
        type == EntryType.SYMLINK ||
        type.isSpecialFile
    ) {
        null
    } else {
        rawSize
    }

fun FileMetadata.toStamp(): FileStamp =
    FileStamp(
        type = type,
        size = size,
        modifiedAt = modifiedAt,
        identity = fileIdentity,
    )

enum class AccessMode {
    READ_ONLY,
    WRITE_ONLY,
    READ_WRITE,
}

enum class CreateDisposition {
    OPEN_EXISTING,
    OPEN_OR_CREATE,
    CREATE_NEW,
    TRUNCATE_EXISTING,
    CREATE_OR_TRUNCATE,
}

sealed interface OpenIntent {
    data object ReadOnly : OpenIntent

    data class ReadWrite(
        val disposition: CreateDisposition = CreateDisposition.OPEN_EXISTING,
    ) : OpenIntent

    data class WriteOnly(
        val disposition: CreateDisposition = CreateDisposition.OPEN_EXISTING,
    ) : OpenIntent

    data class Append(
        val create: Boolean = true,
        val atomic: Boolean = false,
    ) : OpenIntent
}

data class OpenRequest(
    val intent: OpenIntent,
    val symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    val creationAttributes: CreationAttributes = CreationAttributes.NONE,
) {
    init {
        when (val openIntent = intent) {
            OpenIntent.ReadOnly ->
                require(creationAttributes.isEmpty) {
                    "Read-only opens cannot apply creationAttributes."
                }

            is OpenIntent.Append ->
                require(openIntent.create || creationAttributes.isEmpty) {
                    "Append opens require create=true when creationAttributes are supplied."
                }

            is OpenIntent.ReadWrite ->
                require(openIntent.disposition.creates || creationAttributes.isEmpty) {
                    "Read-write opens require a create-capable disposition when creationAttributes are supplied."
                }

            is OpenIntent.WriteOnly ->
                require(openIntent.disposition.creates || creationAttributes.isEmpty) {
                    "Write-only opens require a create-capable disposition when creationAttributes are supplied."
                }
        }
    }
}

data class OpenOptions(
    val accessMode: AccessMode = AccessMode.READ_ONLY,
    val createDisposition: CreateDisposition = CreateDisposition.OPEN_EXISTING,
    val symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    val creationAttributes: CreationAttributes = CreationAttributes.NONE,
) {
    init {
        require(accessMode != AccessMode.READ_ONLY || createDisposition == CreateDisposition.OPEN_EXISTING) {
            "Read-only opens cannot create or truncate files."
        }
        require(createDisposition.creates || creationAttributes.isEmpty) {
            "creationAttributes require a create-capable disposition."
        }
    }

    val read: Boolean
        get() = accessMode != AccessMode.WRITE_ONLY

    val write: Boolean
        get() = accessMode != AccessMode.READ_ONLY

    val create: Boolean
        get() =
            createDisposition == CreateDisposition.OPEN_OR_CREATE ||
                createDisposition == CreateDisposition.CREATE_OR_TRUNCATE

    val createNew: Boolean
        get() = createDisposition == CreateDisposition.CREATE_NEW

    val truncateExisting: Boolean
        get() =
            createDisposition == CreateDisposition.TRUNCATE_EXISTING ||
                createDisposition == CreateDisposition.CREATE_OR_TRUNCATE

    val followSymlinks: Boolean
        get() = symlinkPolicy.followsFinalComponent

    val rejectSymlinksInPath: Boolean
        get() = symlinkPolicy.rejectsAnyInPath

    companion object {
        fun readOnly(
            symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        ): OpenOptions = OpenOptions(accessMode = AccessMode.READ_ONLY, symlinkPolicy = symlinkPolicy)

        fun readOnly(
            followSymlinks: Boolean,
        ): OpenOptions = OpenOptions(accessMode = AccessMode.READ_ONLY, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

        fun readWrite(
            createDisposition: CreateDisposition = CreateDisposition.OPEN_EXISTING,
            symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
            creationAttributes: CreationAttributes = CreationAttributes.NONE,
        ): OpenOptions =
            OpenOptions(
                accessMode = AccessMode.READ_WRITE,
                createDisposition = createDisposition,
                symlinkPolicy = symlinkPolicy,
                creationAttributes = creationAttributes,
            )

        fun readWrite(
            createDisposition: CreateDisposition = CreateDisposition.OPEN_EXISTING,
            followSymlinks: Boolean,
            creationAttributes: CreationAttributes = CreationAttributes.NONE,
        ): OpenOptions =
            OpenOptions(
                accessMode = AccessMode.READ_WRITE,
                createDisposition = createDisposition,
                symlinkPolicy = lookupSymlinkPolicy(followSymlinks),
                creationAttributes = creationAttributes,
            )

        fun writeOnly(
            createDisposition: CreateDisposition = CreateDisposition.OPEN_EXISTING,
            symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
            creationAttributes: CreationAttributes = CreationAttributes.NONE,
        ): OpenOptions =
            OpenOptions(
                accessMode = AccessMode.WRITE_ONLY,
                createDisposition = createDisposition,
                symlinkPolicy = symlinkPolicy,
                creationAttributes = creationAttributes,
            )

        fun writeOnly(
            createDisposition: CreateDisposition = CreateDisposition.OPEN_EXISTING,
            followSymlinks: Boolean,
            creationAttributes: CreationAttributes = CreationAttributes.NONE,
        ): OpenOptions =
            OpenOptions(
                accessMode = AccessMode.WRITE_ONLY,
                createDisposition = createDisposition,
                symlinkPolicy = lookupSymlinkPolicy(followSymlinks),
                creationAttributes = creationAttributes,
            )
    }
}

internal val CreateDisposition.creates: Boolean
    get() =
        this == CreateDisposition.OPEN_OR_CREATE ||
            this == CreateDisposition.CREATE_NEW ||
            this == CreateDisposition.CREATE_OR_TRUNCATE

internal fun createDisposition(
    create: Boolean,
    createNew: Boolean,
    truncateExisting: Boolean,
): CreateDisposition =
    when {
        create && createNew -> throw IllegalArgumentException("create and createNew are mutually exclusive.")
        createNew && truncateExisting -> throw IllegalArgumentException("createNew already implies an empty new file; truncateExisting is redundant.")
        create && truncateExisting -> CreateDisposition.CREATE_OR_TRUNCATE
        create -> CreateDisposition.OPEN_OR_CREATE
        createNew -> CreateDisposition.CREATE_NEW
        truncateExisting -> CreateDisposition.TRUNCATE_EXISTING
        else -> CreateDisposition.OPEN_EXISTING
    }

internal fun OpenRequest.toOpenOptionsOrNull(): OpenOptions? =
    when (val openIntent = intent) {
        OpenIntent.ReadOnly -> OpenOptions.readOnly(symlinkPolicy = symlinkPolicy)
        is OpenIntent.ReadWrite ->
            OpenOptions.readWrite(
                createDisposition = openIntent.disposition,
                symlinkPolicy = symlinkPolicy,
                creationAttributes = creationAttributes,
            )
        is OpenIntent.WriteOnly ->
            OpenOptions.writeOnly(
                createDisposition = openIntent.disposition,
                symlinkPolicy = symlinkPolicy,
                creationAttributes = creationAttributes,
            )
        is OpenIntent.Append -> null
    }

@Suppress("DEPRECATION")
data class ReplaceOptions(
    val fileSyncMode: SyncMode = SyncMode.FULL,
    val syncFile: Boolean = true,
    val syncDirectory: Boolean = true,
    val requireAtomicMoveAttempt: Boolean = false,
    val requireDirectorySyncAvailability: Boolean = false,
    val minimumReplaceDurability: ReplaceDurability? = null,
    val createParentDirectories: Boolean = true,
    @Deprecated(
        message = "Use metadataPreservation instead.",
        replaceWith = ReplaceWith("metadataPreservation = MetadataPreservationProfile.PERMISSIONS"),
    )
    val preservePermissions: Boolean = true,
    @Deprecated(
        message = "Use metadataPreservation instead.",
        replaceWith = ReplaceWith("metadataPreservation = MetadataPreservationProfile.LEGACY_TIMESTAMPS"),
    )
    val preserveTimestamps: Boolean = false,
    val metadataPreservation: MetadataPreservationProfile? = null,
    @Deprecated(
        message = "atomicReplace always replaces the target path entry. Use targetPathPolicy instead.",
        replaceWith = ReplaceWith("targetPathPolicy"),
    )
    val targetSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    val targetPathPolicy: ReplaceTargetPathPolicy = defaultReplaceTargetPathPolicy(targetSymlinkPolicy),
    val atomicMoveFallback: AtomicMoveFallback = AtomicMoveFallback.FALLBACK_TO_NON_ATOMIC,
    val tempCreationAttributes: CreationAttributes = CreationAttributes.NONE,
    val tempPrefix: String? = null,
    val tempSuffix: String = ".tmp",
) {
    init {
        require(!requireDirectorySyncAvailability || syncDirectory) {
            "ReplaceOptions.requireDirectorySyncAvailability=true requires syncDirectory=true"
        }
        if (minimumReplaceDurability == ReplaceDurability.FULLY_DURABLE) {
            require(syncFile) {
                "ReplaceOptions.minimumReplaceDurability=FULLY_DURABLE requires syncFile=true"
            }
            require(syncDirectory) {
                "ReplaceOptions.minimumReplaceDurability=FULLY_DURABLE requires syncDirectory=true"
            }
        }
        if (targetSymlinkPolicy == EntryPathSymlinkPolicy.RejectAnyInPath) {
            require(targetPathPolicy == ReplaceTargetPathPolicy.REJECT_ANY_IN_PATH) {
                "ReplaceOptions.targetPathPolicy must be REJECT_ANY_IN_PATH when " +
                    "targetSymlinkPolicy=RejectAnyInPath"
            }
        }
    }

    val rejectSymlinksInTargetPath: Boolean
        get() = targetPathPolicy == ReplaceTargetPathPolicy.REJECT_ANY_IN_PATH

    @Suppress("DEPRECATION")
    val effectiveMetadataPreservation: MetadataPreservationProfile
        get() = metadataPreservation ?: MetadataPreservationProfile.legacy(preservePermissions, preserveTimestamps)
}

/**
 * Atomic replace always targets the pathname entry itself. The only symlink-sensitive choice is
 * whether the library should reject any symlink encountered while resolving the parent path.
 */
enum class ReplaceTargetPathPolicy {
    REPLACE_PATH_ENTRY,
    REJECT_ANY_IN_PATH,
}

/**
 * Controls what [Filesystem.atomicReplace] should do after an atomic move attempt fails because
 * the backend cannot honor it for the current path or filesystem.
 */
enum class AtomicMoveFallback {
    FALLBACK_TO_NON_ATOMIC,
    FAIL,
}

/**
 * Reports whether the final replace move completed atomically or via a non-atomic fallback move.
 */
enum class AtomicReplaceMoveMode {
    ATOMIC,
    NON_ATOMIC,
}

sealed interface AtomicReplaceOutcome {
    val moveMode: AtomicReplaceMoveMode
    val attemptedAtomicMove: Boolean

    data object Atomic : AtomicReplaceOutcome {
        override val moveMode: AtomicReplaceMoveMode
            get() = AtomicReplaceMoveMode.ATOMIC

        override val attemptedAtomicMove: Boolean
            get() = true
    }

    data object NonAtomicFallback : AtomicReplaceOutcome {
        override val moveMode: AtomicReplaceMoveMode
            get() = AtomicReplaceMoveMode.NON_ATOMIC

        override val attemptedAtomicMove: Boolean
            get() = true
    }

    data object NonAtomicDirect : AtomicReplaceOutcome {
        override val moveMode: AtomicReplaceMoveMode
            get() = AtomicReplaceMoveMode.NON_ATOMIC

        override val attemptedAtomicMove: Boolean
            get() = false
    }
}

/**
 * Result from [Filesystem.atomicReplaceResult] and [Filesystem.atomicReplaceBytesResult].
 */
data class AtomicReplaceResult(
    val outcome: AtomicReplaceOutcome,
    val metadataPreservation: MetadataPreservationResult = MetadataPreservationResult.NONE,
) {
    val moveMode: AtomicReplaceMoveMode
        get() = outcome.moveMode

    val attemptedAtomicMove: Boolean
        get() = outcome.attemptedAtomicMove

    val usedAtomicMove: Boolean
        get() = outcome == AtomicReplaceOutcome.Atomic

    val usedNonAtomicFallback: Boolean
        get() = outcome == AtomicReplaceOutcome.NonAtomicFallback

    val usedNonAtomicDirect: Boolean
        get() = outcome == AtomicReplaceOutcome.NonAtomicDirect
}

data class ListOptions(
    val symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
) {

    val followSymlinks: Boolean
        get() = symlinkPolicy.followsFinalComponent

    constructor(followSymlinks: Boolean) : this(symlinkPolicy = lookupSymlinkPolicy(followSymlinks))
}

data class TraversalOptions(
    val symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    val maxDepth: Int = Int.MAX_VALUE,
) {
    init {
        require(maxDepth >= 0) {
            "maxDepth must be >= 0, got $maxDepth"
        }
    }

    val followSymlinks: Boolean
        get() = symlinkPolicy.followsFinalComponent

    constructor(
        followSymlinks: Boolean,
        maxDepth: Int = Int.MAX_VALUE,
    ) : this(symlinkPolicy = lookupSymlinkPolicy(followSymlinks), maxDepth = maxDepth)
}

/**
 * Recursive deletion treats followed directory symlinks conservatively.
 *
 * When [recursive] is true and [symlinkPolicy] is [DeleteSymlinkPolicy.Follow], deletion will
 * refuse directory symlinks rather than partially deleting the referent tree through the link path.
 * Delete the link with [DeleteSymlinkPolicy.NoFollowFinal], or resolve the referent path explicitly.
 */
data class DeleteOptions(
    val recursive: Boolean = false,
    val ignoreMissing: Boolean = true,
    val symlinkPolicy: DeleteSymlinkPolicy = DeleteSymlinkPolicy.NoFollowFinal,
    val allowDeleteRoot: Boolean = false,
)

/**
 * Controls how copy-style APIs handle special filesystem entries such as FIFOs and device nodes.
 *
 * [REFUSE] is the safe default. Copying a special entry throws before any streaming begins.
 *
 * [STREAM_IF_EXPLICIT] allows best-effort byte streaming through special entries when the backend
 * can open them. This does not preserve the special entry type and may block on FIFOs, sockets,
 * devices, or other special files depending on peer availability and platform behavior.
 */
enum class SpecialFilePolicy {
    REFUSE,
    STREAM_IF_EXPLICIT,
    ;

    val allowsStreaming: Boolean
        get() = this == STREAM_IF_EXPLICIT
}

data class CopyOptions(
    val replaceExisting: Boolean = false,
    val sourceSymlinkPolicy: CopySourceSymlinkPolicy = CopySourceSymlinkPolicy.Follow,
    val targetSymlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    val createParentDirectories: Boolean = false,
    @Deprecated(
        message = "Use metadataPreservation instead.",
        replaceWith = ReplaceWith("metadataPreservation = MetadataPreservationProfile.PERMISSIONS"),
    )
    val preservePermissions: Boolean = false,
    @Deprecated(
        message = "Use metadataPreservation instead.",
        replaceWith = ReplaceWith("metadataPreservation = MetadataPreservationProfile.LEGACY_TIMESTAMPS"),
    )
    val preserveTimestamps: Boolean = false,
    val metadataPreservation: MetadataPreservationProfile? = null,
    val bufferSize: Int = 64 * 1024,
    val specialFilePolicy: SpecialFilePolicy = SpecialFilePolicy.REFUSE,
) {
    val followSourceSymlinks: Boolean
        get() = sourceSymlinkPolicy.followsFinalComponent

    val followTargetSymlinks: Boolean
        get() = targetSymlinkPolicy.followsFinalComponent

    val rejectSourceSymlinksInPath: Boolean
        get() = sourceSymlinkPolicy.rejectsAnyInPath

    val rejectTargetSymlinksInPath: Boolean
        get() = targetSymlinkPolicy.rejectsAnyInPath

    val copySourceLinkItself: Boolean
        get() = sourceSymlinkPolicy.copiesLinkItself

    @Suppress("DEPRECATION")
    val effectiveMetadataPreservation: MetadataPreservationProfile
        get() = metadataPreservation ?: MetadataPreservationProfile.legacy(preservePermissions, preserveTimestamps)
}

data class TreeTransferOptions(
    val sourceSymlinkPolicy: CopySourceSymlinkPolicy = CopySourceSymlinkPolicy.CopyLinkItself,
    val targetSymlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    val createParentDirectories: Boolean = false,
    val replaceExisting: Boolean = false,
    val deleteExtraneous: Boolean = false,
    val transferStrategy: TreeTransferStrategy = TreeTransferStrategy.CLONE_OR_SPARSE,
    @Deprecated(
        message = "Use metadataPreservation instead.",
        replaceWith = ReplaceWith("metadataPreservation = MetadataPreservationProfile.PERMISSIONS"),
    )
    val preservePermissions: Boolean = false,
    @Deprecated(
        message = "Use metadataPreservation instead.",
        replaceWith = ReplaceWith("metadataPreservation = MetadataPreservationProfile.LEGACY_TIMESTAMPS"),
    )
    val preserveTimestamps: Boolean = false,
    val metadataPreservation: MetadataPreservationProfile? = null,
    val bufferSize: Int = 64 * 1024,
    val specialFilePolicy: SpecialFilePolicy = SpecialFilePolicy.REFUSE,
) {
    val followSourceSymlinks: Boolean
        get() = sourceSymlinkPolicy.followsFinalComponent

    val followTargetSymlinks: Boolean
        get() = targetSymlinkPolicy.followsFinalComponent

    val rejectSourceSymlinksInPath: Boolean
        get() = sourceSymlinkPolicy.rejectsAnyInPath

    val rejectTargetSymlinksInPath: Boolean
        get() = targetSymlinkPolicy.rejectsAnyInPath

    val copySourceLinksItself: Boolean
        get() = sourceSymlinkPolicy.copiesLinkItself

    @Suppress("DEPRECATION")
    val effectiveMetadataPreservation: MetadataPreservationProfile
        get() = metadataPreservation ?: MetadataPreservationProfile.legacy(preservePermissions, preserveTimestamps)
}

/**
 * Structured filesystem failure.
 *
 * Use [code] and [operationKind] for programmatic handling.
 * [operationDetail] remains a diagnostic label and may reflect a high-level action,
 * a backend-specific primitive, or a syscall label. The deprecated [operation] alias remains for
 * source compatibility only.
 * [platformError] carries raw platform diagnostics when the backend has them
 * available, such as `errno`, Win32 error codes, or JVM exception type names.
 */
open class FilesystemException(
    message: String,
    val path: Path? = null,
    val targetPath: Path? = null,
    val code: FilesystemErrorCode = FilesystemErrorCode.IO,
    val operationKind: FilesystemOperation = FilesystemOperation.UNKNOWN,
    /** Diagnostic label; use [operationKind] for stable branching logic. */
    val operationDetail: String? = null,
    val platformError: FilesystemPlatformError? = null,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {
    @Deprecated("Use operationDetail instead.")
    val operation: String?
        get() = operationDetail

    val isRetryable: Boolean
        get() = code.isRetryable

    val isPermissionLike: Boolean
        get() = code.isPermissionLike

    val isNameResolutionLike: Boolean
        get() = code.isNameResolutionLike

    internal constructor(
        message: String,
        path: Path? = null,
        targetPath: Path? = null,
        code: FilesystemErrorCode = FilesystemErrorCode.IO,
        operation: OperationTag,
        platformError: FilesystemPlatformError? = null,
        cause: Throwable? = null,
    ) : this(
        message = message,
        path = path,
        targetPath = targetPath,
        code = code,
        operationKind = operation.kind,
        operationDetail = operation.detail,
        platformError = platformError,
        cause = cause,
    )

    @Deprecated(
        message = "Compatibility shim only. Use the OperationTag constructor or explicit operationKind/operationDetail.",
    )
    constructor(
        message: String,
        path: Path? = null,
        targetPath: Path? = null,
        code: FilesystemErrorCode = FilesystemErrorCode.IO,
        operation: String? = null,
        platformError: FilesystemPlatformError? = null,
        cause: Throwable? = null,
    ) : this(
        message = message,
        path = path,
        targetPath = targetPath,
        code = code,
        operationKind = FilesystemOperation.fromLegacyLabel(operation),
        operationDetail = operation,
        platformError = platformError,
        cause = cause,
    )
}

/**
 * Advisory range-lock semantics are platform dependent.
 *
 * On JVM and Windows, locks are tied closely to the opened handle.
 * On POSIX, record locks are process-scoped rather than strictly handle-scoped:
 * another fd for the same file in the same process can interact with them, and
 * closing a related fd may release locks unexpectedly.
 *
 * Callers should treat this object as a best-effort release handle, not as a
 * portable ownership boundary with identical semantics on every backend.
 */
interface FileRangeLock {
    val path: Path
    val kind: LockKind
    val offset: Long
    val length: Long

    @Throws(FilesystemException::class)
    fun release()

    @Throws(FilesystemException::class)
    fun close() {
        release()
    }
}

interface BinaryReadableView {
    val path: Path
    val length: Long

    @Throws(FilesystemException::class)
    fun getByte(offset: Long): Byte

    @Throws(FilesystemException::class)
    fun readInto(
        destination: ByteArray,
        destinationOffset: Int = 0,
        sourceOffset: Long = 0L,
        byteCount: Int = destination.size - destinationOffset,
    ): Int

    @Throws(FilesystemException::class)
    fun readBytes(
        sourceOffset: Long = 0L,
        byteCount: Int = remainingByteCount(length, sourceOffset),
    ): ByteArray {
        requireWindowSlice(length, sourceOffset, byteCount)
        val bytes = ByteArray(byteCount)
        val read = readInto(bytes, sourceOffset = sourceOffset, byteCount = byteCount)
        return if (read == byteCount) bytes else bytes.copyOf(read)
    }

    @Throws(FilesystemException::class)
    fun getU16Be(offset: Long): UShort {
        requireWindowSlice(length, offset, 2)
        return (((unsignedByte(getByte(offset)) shl 8) or unsignedByte(getByte(offset + 1L))).toInt()).toUShort()
    }

    @Throws(FilesystemException::class)
    fun getU16Le(offset: Long): UShort {
        requireWindowSlice(length, offset, 2)
        return (((unsignedByte(getByte(offset + 1L)) shl 8) or unsignedByte(getByte(offset))).toInt()).toUShort()
    }

    @Throws(FilesystemException::class)
    fun getU32Be(offset: Long): UInt {
        requireWindowSlice(length, offset, 4)
        return (
            (unsignedByte(getByte(offset)) shl 24) or
                (unsignedByte(getByte(offset + 1L)) shl 16) or
                (unsignedByte(getByte(offset + 2L)) shl 8) or
                unsignedByte(getByte(offset + 3L))
        ).toUInt()
    }

    @Throws(FilesystemException::class)
    fun getU32Le(offset: Long): UInt {
        requireWindowSlice(length, offset, 4)
        return (
            (unsignedByte(getByte(offset + 3L)) shl 24) or
                (unsignedByte(getByte(offset + 2L)) shl 16) or
                (unsignedByte(getByte(offset + 1L)) shl 8) or
                unsignedByte(getByte(offset))
        ).toUInt()
    }

    @Throws(FilesystemException::class)
    fun getU64Be(offset: Long): ULong {
        requireWindowSlice(length, offset, 8)
        return (
            (unsignedByteULong(getByte(offset)) shl 56) or
                (unsignedByteULong(getByte(offset + 1L)) shl 48) or
                (unsignedByteULong(getByte(offset + 2L)) shl 40) or
                (unsignedByteULong(getByte(offset + 3L)) shl 32) or
                (unsignedByteULong(getByte(offset + 4L)) shl 24) or
                (unsignedByteULong(getByte(offset + 5L)) shl 16) or
                (unsignedByteULong(getByte(offset + 6L)) shl 8) or
                unsignedByteULong(getByte(offset + 7L))
        )
    }

    @Throws(FilesystemException::class)
    fun getU64Le(offset: Long): ULong {
        requireWindowSlice(length, offset, 8)
        return (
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
}

interface BinaryWritableView : BinaryReadableView {
    @Throws(FilesystemException::class)
    fun setByte(
        offset: Long,
        value: Byte,
    )

    @Throws(FilesystemException::class)
    fun writeFrom(
        source: ByteArray,
        sourceOffset: Int = 0,
        destinationOffset: Long = 0L,
        byteCount: Int = source.size - sourceOffset,
    ): Int

    @Throws(FilesystemException::class)
    fun putU16Be(
        offset: Long,
        value: UShort,
    ) {
        requireWindowSlice(length, offset, 2)
        setByte(offset, ((value.toInt() shr 8) and 0xff).toByte())
        setByte(offset + 1L, (value.toInt() and 0xff).toByte())
    }

    @Throws(FilesystemException::class)
    fun putU16Le(
        offset: Long,
        value: UShort,
    ) {
        requireWindowSlice(length, offset, 2)
        setByte(offset, (value.toInt() and 0xff).toByte())
        setByte(offset + 1L, ((value.toInt() shr 8) and 0xff).toByte())
    }

    @Throws(FilesystemException::class)
    fun putU32Be(
        offset: Long,
        value: UInt,
    ) {
        requireWindowSlice(length, offset, 4)
        setByte(offset, ((value shr 24) and 0xffu).toByte())
        setByte(offset + 1L, ((value shr 16) and 0xffu).toByte())
        setByte(offset + 2L, ((value shr 8) and 0xffu).toByte())
        setByte(offset + 3L, (value and 0xffu).toByte())
    }

    @Throws(FilesystemException::class)
    fun putU32Le(
        offset: Long,
        value: UInt,
    ) {
        requireWindowSlice(length, offset, 4)
        setByte(offset, (value and 0xffu).toByte())
        setByte(offset + 1L, ((value shr 8) and 0xffu).toByte())
        setByte(offset + 2L, ((value shr 16) and 0xffu).toByte())
        setByte(offset + 3L, ((value shr 24) and 0xffu).toByte())
    }

    @Throws(FilesystemException::class)
    fun putU64Be(
        offset: Long,
        value: ULong,
    ) {
        requireWindowSlice(length, offset, 8)
        setByte(offset, ((value shr 56) and 0xffu).toByte())
        setByte(offset + 1L, ((value shr 48) and 0xffu).toByte())
        setByte(offset + 2L, ((value shr 40) and 0xffu).toByte())
        setByte(offset + 3L, ((value shr 32) and 0xffu).toByte())
        setByte(offset + 4L, ((value shr 24) and 0xffu).toByte())
        setByte(offset + 5L, ((value shr 16) and 0xffu).toByte())
        setByte(offset + 6L, ((value shr 8) and 0xffu).toByte())
        setByte(offset + 7L, (value and 0xffu).toByte())
    }

    @Throws(FilesystemException::class)
    fun putU64Le(
        offset: Long,
        value: ULong,
    ) {
        requireWindowSlice(length, offset, 8)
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

interface ReadableMemoryMappedWindow : BinaryReadableView {
    override val path: Path
    val mode: MemoryMapMode
    val offset: Long
    override val length: Long

    @Throws(FilesystemException::class)
    override fun getByte(offset: Long): Byte

    @Throws(FilesystemException::class)
    operator fun get(index: Long): Byte = getByte(index)

    @Throws(FilesystemException::class)
    operator fun get(index: Int): Byte = getByte(index.toLong())
}

interface MemoryMappedWindow : ReadableMemoryMappedWindow, BinaryWritableView {

    @Throws(FilesystemException::class)
    override fun setByte(
        offset: Long,
        value: Byte,
    )

    @Throws(FilesystemException::class)
    operator fun set(
        index: Long,
        value: Byte,
    ) {
        setByte(index, value)
    }

    @Throws(FilesystemException::class)
    operator fun set(
        index: Int,
        value: Byte,
    ) {
        setByte(index.toLong(), value)
    }
}

interface ReadableMemoryMappedRegion : BinaryReadableView {
    override val path: Path
    val mode: MemoryMapMode
    val offset: Long
    override val length: Long

    @Throws(FilesystemException::class)
    fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int = 0,
        byteCount: Int = destination.size - destinationOffset,
    ): Int

    @Throws(FilesystemException::class)
    fun window(
        offset: Long = 0L,
        length: Long = this.length - offset,
    ): ReadableMemoryMappedWindow

    @Throws(FilesystemException::class)
    override fun getByte(offset: Long): Byte {
        requireWindowOffset(length, offset)
        val byte = ByteArray(1)
        val read = readAt(offset, byte, 0, 1)
        check(read == 1) {
            "Failed to read byte from mapped region for $path at offset $offset"
        }
        return byte[0]
    }

    @Throws(FilesystemException::class)
    override fun readInto(
        destination: ByteArray,
        destinationOffset: Int,
        sourceOffset: Long,
        byteCount: Int,
    ): Int = readAt(sourceOffset, destination, destinationOffset, byteCount)

    @Throws(FilesystemException::class)
    fun close()
}

interface MemoryMappedRegion : ReadableMemoryMappedRegion, BinaryWritableView {
    @Throws(FilesystemException::class)
    fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int = 0,
        byteCount: Int = source.size - sourceOffset,
    ): Int

    @Throws(FilesystemException::class)
    override fun window(
        offset: Long,
        length: Long,
    ): MemoryMappedWindow

    @Throws(FilesystemException::class)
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

    @Throws(FilesystemException::class)
    override fun writeFrom(
        source: ByteArray,
        sourceOffset: Int,
        destinationOffset: Long,
        byteCount: Int,
    ): Int = writeAt(destinationOffset, source, sourceOffset, byteCount)

    @Throws(FilesystemException::class)
    fun sync()
}

interface OpenFileHandle {
    val path: Path

    @Throws(FilesystemException::class)
    fun size(): Long

    @Throws(FilesystemException::class)
    fun close()
}

/**
 * Best-effort metadata hint returned by directory enumeration.
 *
 * [name] is always a single entry name relative to the listed directory, never a full path.
 * [path] is the full child path when the enumerator knows the listed directory path.
 * [typeHint], [fileIdentity], and [metadata] are optional because not every backend can expose
 * them cheaply during enumeration.
 */
data class DirectoryEntry(
    val name: EntryName,
    val typeHint: EntryType? = null,
    val fileIdentity: FileIdentity? = null,
    val path: Path? = null,
    val metadata: FileMetadata? = null,
) {
    init {
        path?.let {
            require(fileNameOf(it) == name.toString()) {
                "DirectoryEntry.path must end with name $name, got $it"
            }
        }
        metadata?.let {
            path?.let { entryPath ->
                require(it.path == entryPath) {
                    "DirectoryEntry.metadata.path must match path $entryPath, got ${it.path}"
                }
            }
        }
    }

    val bestEffortType: EntryType?
        get() = metadata?.type ?: typeHint

    val bestEffortFileIdentity: FileIdentity?
        get() = metadata?.fileIdentity ?: fileIdentity

    fun pathIn(directory: Path): Path = path ?: childOf(directory, name.toString())
}

/**
 * Rich entry returned by tree traversal.
 *
 * [metadata] is always populated because traversal already stats each visited path in order to
 * drive recursion and cycle detection. [name] is the final lexical component of [path], or empty
 * for roots that do not have a filename component.
 */
data class WalkEntry(
    val path: Path,
    val depth: Int,
    val metadata: FileMetadata,
    val name: Path = Path(fileNameOf(path)),
) {
    init {
        require(depth >= 0) {
            "depth must be >= 0, got $depth"
        }
        require(metadata.path == path) {
            "WalkEntry.metadata.path must match path $path, got ${metadata.path}"
        }
    }

    val typeHint: EntryType
        get() = metadata.type

    val fileIdentity: FileIdentity?
        get() = metadata.fileIdentity
}

/**
 * Open directory handle for relative entry operations.
 *
 * Relative paths accepted by this API are intentionally limited to a single entry name:
 * no separators, no absolute roots, and no `.` / `..` segments. Deeper traversal composes by
 * opening child directories one level at a time.
 */
interface DirectoryHandle {
    val path: Path

    val semantics: DirectoryHandleSemantics
        get() = DirectoryHandleSemantics.VERIFIED_PATH_FALLBACK

    @Throws(FilesystemException::class)
    fun listEntriesEach(visitor: (DirectoryEntry) -> Unit) {
        listEach { name -> visitor(DirectoryEntry(name = name, path = directoryEntryPath(path, name))) }
    }

    @Throws(FilesystemException::class)
    fun listEntries(): List<DirectoryEntry> =
        buildList {
            listEntriesEach(::add)
        }

    @Throws(FilesystemException::class)
    fun listEntriesSorted(): List<DirectoryEntry> = listEntries().sortedBy { it.name.toString() }

    @Throws(FilesystemException::class)
    fun listEach(visitor: (EntryName) -> Unit)

    @Throws(FilesystemException::class)
    fun list(): List<EntryName> =
        buildList {
            listEach(::add)
        }

    @Throws(FilesystemException::class)
    fun listSorted(): List<EntryName> = list().sortedBy { it.toString() }

    @Throws(FilesystemException::class)
    fun stat(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): FileMetadata

    @Throws(FilesystemException::class)
    fun statResult(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): StatResult = stat(name, symlinkPolicy).toStatResult()

    @Throws(FilesystemException::class)
    fun exists(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): Boolean = statResult(name, symlinkPolicy).exists

    @Throws(FilesystemException::class)
    fun open(
        name: EntryName,
        request: OpenRequest,
    ): OpenFileHandle

    @HiddenFromObjC
    @Throws(FilesystemException::class)
    fun openReadOnly(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): ReadableFileHandle

    @HiddenFromObjC
    @Throws(FilesystemException::class)
    fun openReadWrite(
        name: EntryName,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): FileHandle

    @HiddenFromObjC
    @Throws(FilesystemException::class)
    fun openWriteOnly(
        name: EntryName,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): WritableFileHandle

    @Throws(FilesystemException::class)
    fun openDirectory(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): DirectoryHandle

    @Throws(FilesystemException::class)
    fun createDirectory(name: EntryName)

    @Throws(FilesystemException::class)
    fun delete(
        name: EntryName,
        ignoreMissing: Boolean = false,
    )

    @Throws(FilesystemException::class)
    fun move(
        name: EntryName,
        targetDirectory: DirectoryHandle,
        targetName: EntryName,
        replaceExisting: Boolean = false,
        atomic: Boolean = false,
    )

    @Throws(FilesystemException::class)
    fun createHardLink(
        name: EntryName,
        existingDirectory: DirectoryHandle,
        existingName: EntryName,
    )

    @Throws(FilesystemException::class)
    fun createSymbolicLink(
        name: EntryName,
        target: Path,
        targetIsDirectory: Boolean? = null,
    )

    @Throws(FilesystemException::class)
    fun readLink(name: EntryName): Path

    @Throws(FilesystemException::class)
    fun sync()

    @Throws(FilesystemException::class)
    fun close()
}

internal interface SelfStatDirectoryHandle : DirectoryHandle {
    @Throws(FilesystemException::class)
    fun statSelf(): FileMetadata
}

/**
 * Canonical relative path for rooted capability traversal.
 *
 * This rejects absolute paths, drive-prefixed paths, UNC paths, empty segments, and `.` / `..`
 * traversal. The normalized textual form always uses `/` between segments.
 */
@JvmInline
value class RelativePath private constructor(
    private val normalized: String,
) {
    val isEmpty: Boolean
        get() = normalized.isEmpty()

    val segments: List<String>
        get() = if (normalized.isEmpty()) emptyList() else normalized.split('/')

    fun toPath(): Path = Path(normalized)

    override fun toString(): String = normalized

    companion object {
        val EMPTY: RelativePath = RelativePath("")

        fun parse(path: Path): RelativePath = parse(path.toString())

        fun parse(path: String): RelativePath = parseRelativePath(path)

        fun of(vararg segments: String): RelativePath = fromSegments(segments.asList())

        fun fromSegments(segments: List<String>): RelativePath {
            if (segments.isEmpty()) {
                return EMPTY
            }
            segments.forEach { segment ->
                EntryName.parse(segment)
            }
            return RelativePath(segments.joinToString("/"))
        }
    }
}

/**
 * Relative resolution policy for [RootHandle] operations.
 *
 * [Follow] follows symlinks in intermediate directories and at the final component.
 * [NoFollowFinal] follows intermediate directory symlinks but rejects a final symlink.
 * [RejectAnyInPath] resolves each segment through handle-relative no-follow directory opens and
 * rejects symlinks anywhere in the relative path when the root handle is anchored. When the root
 * handle is degraded to verified-path fallback semantics, the same logical policy still applies
 * but the runtime guarantees are weaker because child lookups are path-reopened.
 */
enum class ResolutionPolicy {
    Follow,
    NoFollowFinal,
    RejectAnyInPath,
}

/**
 * Multi-segment rooted filesystem capability.
 *
 * A [RootHandle] resolves [RelativePath] objects relative to an already-open directory capability
 * instead of re-parsing absolute paths on every operation. When [semantics] is
 * [DirectoryHandleSemantics.ANCHORED], intermediate traversal is rooted in the opened directory
 * object itself. Fallback semantics still re-resolve child lookups by path, but
 * [DirectoryHandleSemantics.VERIFIED_PATH_FALLBACK] can prove that the path still names the same
 * directory while [DirectoryHandleSemantics.BEST_EFFORT_PATH_FALLBACK] only rejects more obvious
 * retargeting.
 */
interface RootHandle {
    val path: Path

    val semantics: DirectoryHandleSemantics

    @Throws(FilesystemException::class)
    fun listEntriesEach(visitor: (DirectoryEntry) -> Unit) {
        listEach { name -> visitor(DirectoryEntry(name = name, path = directoryEntryPath(path, name))) }
    }

    @Throws(FilesystemException::class)
    fun listEntries(): List<DirectoryEntry> =
        buildList {
            listEntriesEach(::add)
        }

    @Throws(FilesystemException::class)
    fun listEntriesSorted(): List<DirectoryEntry> = listEntries().sortedBy { it.name.toString() }

    @Throws(FilesystemException::class)
    fun listEach(visitor: (EntryName) -> Unit)

    @Throws(FilesystemException::class)
    fun list(): List<EntryName> =
        buildList {
            listEach(::add)
        }

    @Throws(FilesystemException::class)
    fun listSorted(): List<EntryName> = list().sortedBy { it.toString() }

    @Throws(FilesystemException::class)
    fun stat(
        path: RelativePath,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.NoFollowFinal,
    ): FileMetadata

    @Throws(FilesystemException::class)
    fun statResult(
        path: RelativePath,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.NoFollowFinal,
    ): StatResult = stat(path, resolutionPolicy).toStatResult()

    @Throws(FilesystemException::class)
    fun exists(
        path: RelativePath,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.NoFollowFinal,
    ): Boolean = statResult(path, resolutionPolicy).exists

    @Throws(FilesystemException::class)
    fun open(
        path: RelativePath,
        request: OpenRequest,
    ): OpenFileHandle

    @HiddenFromObjC
    @Throws(FilesystemException::class)
    fun openReadOnly(
        path: RelativePath,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.Follow,
    ): ReadableFileHandle

    @HiddenFromObjC
    @Throws(FilesystemException::class)
    fun openReadWrite(
        path: RelativePath,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.Follow,
    ): FileHandle

    @HiddenFromObjC
    @Throws(FilesystemException::class)
    fun openWriteOnly(
        path: RelativePath,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.Follow,
    ): WritableFileHandle

    @Throws(FilesystemException::class)
    fun openDirectory(
        path: RelativePath,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.NoFollowFinal,
    ): RootHandle

    @Throws(FilesystemException::class)
    fun createDirectory(path: RelativePath)

    @Throws(FilesystemException::class)
    fun createDirectories(path: RelativePath)

    @Throws(FilesystemException::class)
    fun delete(
        path: RelativePath,
        ignoreMissing: Boolean = false,
    )

    @Throws(FilesystemException::class)
    fun move(
        source: RelativePath,
        targetRoot: RootHandle,
        target: RelativePath,
        replaceExisting: Boolean = false,
        atomic: Boolean = false,
    )

    @Throws(FilesystemException::class)
    fun createHardLink(
        link: RelativePath,
        existingRoot: RootHandle,
        existing: RelativePath,
    )

    @Throws(FilesystemException::class)
    fun createSymbolicLink(
        link: RelativePath,
        target: Path,
        targetIsDirectory: Boolean? = null,
    )

    @Throws(FilesystemException::class)
    fun readLink(path: RelativePath): Path

    @Throws(FilesystemException::class)
    fun close()
}

interface ReadableFileHandle : OpenFileHandle {
    override val path: Path

    /**
     * Reads up to [byteCount] bytes from [offset] into [destination]. Returns `0` on EOF.
     */
    @Throws(FilesystemException::class)
    fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int = 0,
        byteCount: Int = destination.size - destinationOffset,
    ): Int

    @Throws(FilesystemException::class)
    fun mapReadOnly(
        offset: Long,
        length: Long,
    ): ReadableMemoryMappedRegion
}

interface WritableFileHandle : OpenFileHandle {
    override val path: Path

    /**
     * Writes up to [byteCount] bytes to [offset].
     */
    @Throws(FilesystemException::class)
    fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int = 0,
        byteCount: Int = source.size - sourceOffset,
    ): Int

    @Throws(FilesystemException::class)
    fun truncate(size: Long)

    @Throws(FilesystemException::class)
    fun sync(mode: SyncMode = SyncMode.FULL)

    @Throws(FilesystemException::class)
    fun preallocate(size: Long): PreallocationResult

    @Throws(FilesystemException::class)
    fun punchHole(
        offset: Long,
        length: Long,
    ): HolePunchResult

    @Throws(FilesystemException::class)
    fun tryLock(
        kind: LockKind = LockKind.EXCLUSIVE,
        offset: Long = 0L,
        length: Long = 0L,
    ): FileRangeLock?

    @Throws(FilesystemException::class)
    fun lock(
        kind: LockKind = LockKind.EXCLUSIVE,
        offset: Long = 0L,
        length: Long = 0L,
    ): FileRangeLock
}

/**
 * Convenience append-only wrapper over a writable file handle.
 *
 * Each append computes the current EOF and writes from there. That is suitable for basic
 * single-writer convenience, but it is not a substitute for kernel-level `O_APPEND` style
 * atomic append semantics across concurrent writers.
 */
interface AppendingFileHandle : OpenFileHandle {
    override val path: Path

    @Throws(FilesystemException::class)
    fun append(
        source: ByteArray,
        sourceOffset: Int = 0,
        byteCount: Int = source.size - sourceOffset,
    ): Long

    @Throws(FilesystemException::class)
    fun sync(mode: SyncMode = SyncMode.FULL)
}

/**
 * Append-only handle backed by kernel/provider append mode.
 *
 * Unlike [AppendingFileHandle], each append is issued through append semantics such as
 * `O_APPEND`, `FILE_APPEND_DATA`, or the closest provider-backed equivalent.
 * The operation returns the number of bytes appended, not a synthetic starting offset.
 */
interface AtomicAppendingFileHandle : OpenFileHandle {
    override val path: Path

    @Throws(FilesystemException::class)
    override fun size(): Long

    @Throws(FilesystemException::class)
    fun append(
        source: ByteArray,
        sourceOffset: Int = 0,
        byteCount: Int = source.size - sourceOffset,
    ): Int

    @Throws(FilesystemException::class)
    fun sync(mode: SyncMode = SyncMode.FULL)
}

interface FileHandle : ReadableFileHandle, WritableFileHandle {
    override val path: Path

    @Throws(FilesystemException::class)
    fun mapReadWrite(
        offset: Long,
        length: Long,
    ): MemoryMappedRegion

    @Throws(FilesystemException::class)
    fun mapPrivate(
        offset: Long,
        length: Long,
    ): MemoryMappedRegion
}

private fun unsupportedProviderCreationAttributes(
    path: Path?,
    operationKind: FilesystemOperation,
    operationDetail: String,
): Nothing {
    throw FilesystemException(
        message = "This FilesystemProvider implementation does not support creationAttributes for $operationDetail",
        path = path,
        code = FilesystemErrorCode.UNSUPPORTED,
        operationKind = operationKind,
        operationDetail = operationDetail,
    )
}

private fun unsupportedProviderMetadataOperation(
    path: Path?,
    operationKind: FilesystemOperation,
    operationDetail: String,
    featureDescription: String,
): Nothing {
    throw FilesystemException(
        message = "This FilesystemProvider implementation does not support $featureDescription for $operationDetail",
        path = path,
        code = FilesystemErrorCode.UNSUPPORTED,
        operationKind = operationKind,
        operationDetail = operationDetail,
    )
}

/**
 * Public filesystem abstraction for local or provider-backed implementations.
 *
 * [LocalFileSystem] is the default platform implementation. [Filesystem] remains as the
 * compatibility singleton facade for existing call sites.
 *
 * Fallible operations are annotated with `@Throws(FilesystemException::class)` so Kotlin/Native
 * exports them as throwing Objective-C/Swift methods instead of surfacing uncaught exceptions.
 *
 * Missing-path behavior is operation-specific:
 * - [stat] returns [FileMetadata] with [EntryType.MISSING]
 * - [statResult] returns [StatResult.Missing]
 * - [exists] returns `false`
 *
 * Unsupported features, permission failures, directory/type mismatches, and other runtime I/O
 * errors still throw [FilesystemException]. Methods whose names include `BestEffortNoSymlinks`
 * perform a user-space preflight and are not kernel-enforced or race-free. High-level helpers
 * such as [cloneOrCopyResult] and [atomicReplaceResult] report fallback behavior explicitly in
 * their result values.
 */
interface FilesystemProvider {
    fun capabilities(): FilesystemCapabilities

    fun metadataPreservationCapabilities(): MetadataPreservationCapabilities

    fun tempDirectory(): Path

    @Throws(FilesystemException::class)
    fun open(
        path: Path,
        request: OpenRequest,
    ): OpenFileHandle =
        when (val intent = request.intent) {
            OpenIntent.ReadOnly -> openReadOnly(path, request.symlinkPolicy)
            is OpenIntent.ReadWrite ->
                openReadWrite(
                    path = path,
                    create = intent.disposition.creates,
                    createNew = intent.disposition == CreateDisposition.CREATE_NEW,
                    truncateExisting =
                        intent.disposition == CreateDisposition.TRUNCATE_EXISTING ||
                            intent.disposition == CreateDisposition.CREATE_OR_TRUNCATE,
                    symlinkPolicy = request.symlinkPolicy,
                    creationAttributes = request.creationAttributes,
                )
            is OpenIntent.WriteOnly ->
                openWriteOnly(
                    path = path,
                    create = intent.disposition.creates,
                    createNew = intent.disposition == CreateDisposition.CREATE_NEW,
                    truncateExisting =
                        intent.disposition == CreateDisposition.TRUNCATE_EXISTING ||
                            intent.disposition == CreateDisposition.CREATE_OR_TRUNCATE,
                    symlinkPolicy = request.symlinkPolicy,
                    creationAttributes = request.creationAttributes,
                )
            is OpenIntent.Append ->
                if (intent.atomic) {
                    openAtomicAppend(
                        path = path,
                        create = intent.create,
                        symlinkPolicy = request.symlinkPolicy,
                        creationAttributes = request.creationAttributes,
                    )
                } else {
                    openAppend(
                        path = path,
                        create = intent.create,
                        symlinkPolicy = request.symlinkPolicy,
                        creationAttributes = request.creationAttributes,
                    )
                }
        }

    @Throws(FilesystemException::class)
    fun openRoot(
        path: Path,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.NoFollowFinal,
    ): RootHandle = openRootHandle(path, resolutionPolicy, ::openDirectory)

    @Throws(FilesystemException::class)
    fun openAnchoredRoot(
        path: Path,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.NoFollowFinal,
    ): RootHandle =
        requireAnchoredRootHandle(
            openRoot(path, resolutionPolicy),
            path,
            FilesystemOperation.OPEN_DIRECTORY.tag("open-anchored-root"),
        )

    @Throws(FilesystemException::class)
    fun openDirectory(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): DirectoryHandle

    @Throws(FilesystemException::class)
    fun openAnchoredDirectory(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): DirectoryHandle =
        requireAnchoredDirectoryHandle(
            openDirectory(path, symlinkPolicy),
            path,
            FilesystemOperation.OPEN_DIRECTORY.tag("open-anchored-directory"),
        )

    @Throws(FilesystemException::class)
    fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle

    @Throws(FilesystemException::class)
    fun openAnchoredDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle = openAnchoredDirectory(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun openDirectoryBestEffortNoSymlinks(path: Path): DirectoryHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadOnly(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): ReadableFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadOnly(
        path: Path,
        followSymlinks: Boolean,
    ): ReadableFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadOnlyBestEffortNoSymlinks(path: Path): ReadableFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadWrite(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): FileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadWrite(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        creationAttributes: CreationAttributes,
    ): FileHandle {
        if (creationAttributes.isEmpty) {
            return openReadWrite(path, create, createNew, truncateExisting, symlinkPolicy)
        }
        unsupportedProviderCreationAttributes(path, FilesystemOperation.OPEN, "open-read-write")
    }

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadWrite(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        followSymlinks: Boolean,
    ): FileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadWrite(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): FileHandle =
        openReadWrite(
            path = path,
            create = create,
            createNew = createNew,
            truncateExisting = truncateExisting,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks),
            creationAttributes = creationAttributes,
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadWriteBestEffortNoSymlinks(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
    ): FileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadWriteBestEffortNoSymlinks(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        creationAttributes: CreationAttributes,
    ): FileHandle =
        openReadWrite(
            path = path,
            create = create,
            createNew = createNew,
            truncateExisting = truncateExisting,
            symlinkPolicy = LookupSymlinkPolicy.RejectAnyInPath,
            creationAttributes = creationAttributes,
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openWriteOnly(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): WritableFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openWriteOnly(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        creationAttributes: CreationAttributes,
    ): WritableFileHandle {
        if (creationAttributes.isEmpty) {
            return openWriteOnly(path, create, createNew, truncateExisting, symlinkPolicy)
        }
        unsupportedProviderCreationAttributes(path, FilesystemOperation.OPEN, "open-write-only")
    }

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openWriteOnly(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        followSymlinks: Boolean,
    ): WritableFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openWriteOnly(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): WritableFileHandle =
        openWriteOnly(
            path = path,
            create = create,
            createNew = createNew,
            truncateExisting = truncateExisting,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks),
            creationAttributes = creationAttributes,
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openWriteOnlyBestEffortNoSymlinks(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
    ): WritableFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openWriteOnlyBestEffortNoSymlinks(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        creationAttributes: CreationAttributes,
    ): WritableFileHandle =
        openWriteOnly(
            path = path,
            create = create,
            createNew = createNew,
            truncateExisting = truncateExisting,
            symlinkPolicy = LookupSymlinkPolicy.RejectAnyInPath,
            creationAttributes = creationAttributes,
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAppend(
        path: Path,
        create: Boolean = true,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): AppendingFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAppend(
        path: Path,
        create: Boolean = true,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        creationAttributes: CreationAttributes,
    ): AppendingFileHandle =
        if (creationAttributes.isEmpty) {
            openAppend(path, create, symlinkPolicy)
        } else {
            DefaultAppendingFileHandle(
                openWriteOnly(
                    path = path,
                    create = create,
                    symlinkPolicy = symlinkPolicy,
                    creationAttributes = creationAttributes,
                ),
            )
        }

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAppend(
        path: Path,
        create: Boolean = true,
        followSymlinks: Boolean,
    ): AppendingFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAppend(
        path: Path,
        create: Boolean = true,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AppendingFileHandle =
        openAppend(
            path = path,
            create = create,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks),
            creationAttributes = creationAttributes,
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAtomicAppend(
        path: Path,
        create: Boolean = true,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): AtomicAppendingFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAtomicAppend(
        path: Path,
        create: Boolean = true,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle {
        if (creationAttributes.isEmpty) {
            return openAtomicAppend(path, create, symlinkPolicy)
        }
        unsupportedProviderCreationAttributes(path, FilesystemOperation.OPEN_ATOMIC_APPEND, "open-atomic-append")
    }

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        rejectSymlinksInPath: Boolean,
    ): AtomicAppendingFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        rejectSymlinksInPath: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle =
        openAtomicAppend(
            path = path,
            create = create,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks, rejectAnyInPath = rejectSymlinksInPath),
            creationAttributes = creationAttributes,
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAtomicAppendBestEffortNoSymlinks(
        path: Path,
        create: Boolean = true,
    ): AtomicAppendingFileHandle

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAtomicAppendBestEffortNoSymlinks(
        path: Path,
        create: Boolean = true,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle =
        openAtomicAppend(
            path = path,
            create = create,
            symlinkPolicy = LookupSymlinkPolicy.RejectAnyInPath,
            creationAttributes = creationAttributes,
        )

    @Throws(FilesystemException::class)
    fun readAllBytes(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): ByteArray

    @Throws(FilesystemException::class)
    fun readAllBytes(
        path: Path,
        followSymlinks: Boolean,
    ): ByteArray

    @Throws(FilesystemException::class)
    fun writeAllBytes(
        path: Path,
        bytes: ByteArray,
        createParentDirectories: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    )

    @Throws(FilesystemException::class)
    fun writeAllBytes(
        path: Path,
        bytes: ByteArray,
        createParentDirectories: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        creationAttributes: CreationAttributes,
    ) {
        if (createParentDirectories) {
            ensureParentDirectoriesForLookupPath(
                path,
                creationAttributes,
                symlinkPolicy,
                operation = FilesystemOperation.WRITE_ALL_BYTES.tag(),
            )
        }
        openWriteOnly(
            path = path,
            create = true,
            truncateExisting = true,
            symlinkPolicy = symlinkPolicy,
            creationAttributes = creationAttributes,
        ).use { handle ->
            handle.writeAllBytes(bytes)
        }
    }

    @Throws(FilesystemException::class)
    fun writeAllBytes(
        path: Path,
        bytes: ByteArray,
        createParentDirectories: Boolean,
        followSymlinks: Boolean,
    )

    @Throws(FilesystemException::class)
    fun writeAllBytes(
        path: Path,
        bytes: ByteArray,
        createParentDirectories: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ) {
        writeAllBytes(
            path = path,
            bytes = bytes,
            createParentDirectories = createParentDirectories,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks),
            creationAttributes = creationAttributes,
        )
    }

    @Throws(FilesystemException::class)
    fun appendBytes(
        path: Path,
        bytes: ByteArray,
        create: Boolean = true,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): Long

    @Throws(FilesystemException::class)
    fun appendBytes(
        path: Path,
        bytes: ByteArray,
        create: Boolean = true,
        followSymlinks: Boolean,
    ): Long

    @Throws(FilesystemException::class)
    fun appendBytesAtomically(
        path: Path,
        bytes: ByteArray,
        create: Boolean = true,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): Int

    @Throws(FilesystemException::class)
    fun appendBytesAtomically(
        path: Path,
        bytes: ByteArray,
        create: Boolean,
        followSymlinks: Boolean,
        rejectSymlinksInPath: Boolean,
    ): Int

    @Throws(FilesystemException::class)
    fun copy(
        source: Path,
        target: Path,
        options: CopyOptions,
    ): Long

    @Throws(FilesystemException::class)
    fun copyResult(
        source: Path,
        target: Path,
        options: CopyOptions,
    ): CopyResult

    @Throws(FilesystemException::class)
    fun copySparse(
        source: Path,
        target: Path,
        options: CopyOptions = CopyOptions(),
    ): Long

    @Throws(FilesystemException::class)
    fun copySparseResult(
        source: Path,
        target: Path,
        options: CopyOptions = CopyOptions(),
    ): CopyResult

    @Throws(FilesystemException::class)
    fun cloneOrCopy(
        source: Path,
        target: Path,
        options: CopyOptions = CopyOptions(),
    ): Long

    @Throws(FilesystemException::class)
    fun cloneOrCopyResult(
        source: Path,
        target: Path,
        options: CopyOptions = CopyOptions(),
    ): CopyResult

    @Throws(FilesystemException::class)
    fun copy(
        source: Path,
        target: Path,
        replaceExisting: Boolean = false,
        sourceSymlinkPolicy: CopySourceSymlinkPolicy = CopySourceSymlinkPolicy.Follow,
        targetSymlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        createParentDirectories: Boolean = false,
        bufferSize: Int = 64 * 1024,
        specialFilePolicy: SpecialFilePolicy = SpecialFilePolicy.REFUSE,
    ): Long

    @Throws(FilesystemException::class)
    fun copy(
        source: Path,
        target: Path,
        replaceExisting: Boolean,
        followSourceSymlinks: Boolean,
        followTargetSymlinks: Boolean,
        createParentDirectories: Boolean,
        bufferSize: Int,
        specialFilePolicy: SpecialFilePolicy = SpecialFilePolicy.REFUSE,
    ): Long

    @Throws(FilesystemException::class)
    fun copyTree(
        source: Path,
        target: Path,
        options: TreeTransferOptions = TreeTransferOptions(),
    ): TreeTransferResult

    @Throws(FilesystemException::class)
    fun syncTree(
        source: Path,
        target: Path,
        options: TreeTransferOptions = TreeTransferOptions(),
    ): TreeTransferResult

    @Throws(FilesystemException::class)
    fun replaceTree(
        source: Path,
        target: Path,
        options: TreeTransferOptions = TreeTransferOptions(),
    ): TreeTransferResult

    @Throws(FilesystemException::class)
    fun stat(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): FileMetadata

    @Throws(FilesystemException::class)
    fun statResult(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): StatResult = stat(path, symlinkPolicy).toStatResult()

    @Throws(FilesystemException::class)
    fun stat(
        path: Path,
        followSymlinks: Boolean,
    ): FileMetadata

    @Throws(FilesystemException::class)
    fun sameFile(
        first: Path,
        second: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): Boolean

    @Throws(FilesystemException::class)
    fun sameFile(
        first: Path,
        second: Path,
        followSymlinks: Boolean,
    ): Boolean

    @Throws(FilesystemException::class)
    fun exists(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): Boolean = statResult(path, symlinkPolicy).exists

    @Throws(FilesystemException::class)
    fun exists(
        path: Path,
        followSymlinks: Boolean,
    ): Boolean = exists(path, lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun stamp(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): FileStamp

    @Throws(FilesystemException::class)
    fun stamp(
        path: Path,
        followSymlinks: Boolean,
    ): FileStamp

    @Throws(FilesystemException::class)
    fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    )

    @Throws(FilesystemException::class)
    fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        followSymlinks: Boolean,
    )

    @Throws(FilesystemException::class)
    fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    )

    @Throws(FilesystemException::class)
    fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        followSymlinks: Boolean,
    )

    @Throws(FilesystemException::class)
    fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    )

    @Throws(FilesystemException::class)
    fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        followSymlinks: Boolean,
    )

    @Throws(FilesystemException::class)
    fun owner(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): FileOwner? = stat(path, symlinkPolicy).owner

    @Throws(FilesystemException::class)
    fun owner(
        path: Path,
        followSymlinks: Boolean,
    ): FileOwner? = owner(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun group(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): FileGroup? = stat(path, symlinkPolicy).group

    @Throws(FilesystemException::class)
    fun group(
        path: Path,
        followSymlinks: Boolean,
    ): FileGroup? = group(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun posixFileFlags(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): PosixFileFlags? = stat(path, symlinkPolicy).posixFileFlags

    @Throws(FilesystemException::class)
    fun posixFileFlags(
        path: Path,
        followSymlinks: Boolean,
    ): PosixFileFlags? = posixFileFlags(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setOwner(
        path: Path,
        owner: FileOwner,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        unsupportedProviderMetadataOperation(path, FilesystemOperation.SET_OWNER, "set-owner", "owner updates")
    }

    @Throws(FilesystemException::class)
    fun setOwner(
        path: Path,
        owner: FileOwner,
        followSymlinks: Boolean,
    ) = setOwner(path, owner, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setGroup(
        path: Path,
        group: FileGroup,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        unsupportedProviderMetadataOperation(path, FilesystemOperation.SET_GROUP, "set-group", "group updates")
    }

    @Throws(FilesystemException::class)
    fun setGroup(
        path: Path,
        group: FileGroup,
        followSymlinks: Boolean,
    ) = setGroup(path, group, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun acl(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): FileAcl =
        unsupportedProviderMetadataOperation(path, FilesystemOperation.GET_ACL, "get-acl", "ACL queries")

    @Throws(FilesystemException::class)
    fun acl(
        path: Path,
        followSymlinks: Boolean,
    ): FileAcl = acl(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setAcl(
        path: Path,
        acl: FileAcl,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        unsupportedProviderMetadataOperation(path, FilesystemOperation.SET_ACL, "set-acl", "ACL updates")
    }

    @Throws(FilesystemException::class)
    fun setAcl(
        path: Path,
        acl: FileAcl,
        followSymlinks: Boolean,
    ) = setAcl(path, acl, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun listExtendedAttributes(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): List<ExtendedAttributeName> =
        unsupportedProviderMetadataOperation(
            path,
            FilesystemOperation.LIST_EXTENDED_ATTRIBUTES,
            "list-extended-attributes",
            "extended attribute enumeration",
        )

    @Throws(FilesystemException::class)
    fun listExtendedAttributes(
        path: Path,
        followSymlinks: Boolean,
    ): List<ExtendedAttributeName> = listExtendedAttributes(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun readExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): ByteArray? =
        unsupportedProviderMetadataOperation(
            path,
            FilesystemOperation.READ_EXTENDED_ATTRIBUTE,
            "read-extended-attribute",
            "extended attribute reads",
        )

    @Throws(FilesystemException::class)
    fun readExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        followSymlinks: Boolean,
    ): ByteArray? = readExtendedAttribute(path, name, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun writeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        value: ByteArray,
        mode: ExtendedAttributeWriteMode = ExtendedAttributeWriteMode.UPSERT,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        unsupportedProviderMetadataOperation(
            path,
            FilesystemOperation.SET_EXTENDED_ATTRIBUTE,
            "set-extended-attribute",
            "extended attribute updates",
        )
    }

    @Throws(FilesystemException::class)
    fun writeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        value: ByteArray,
        mode: ExtendedAttributeWriteMode = ExtendedAttributeWriteMode.UPSERT,
        followSymlinks: Boolean,
    ) = writeExtendedAttribute(path, name, value, mode, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun removeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        ignoreMissing: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        unsupportedProviderMetadataOperation(
            path,
            FilesystemOperation.REMOVE_EXTENDED_ATTRIBUTE,
            "remove-extended-attribute",
            "extended attribute removal",
        )
    }

    @Throws(FilesystemException::class)
    fun removeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        ignoreMissing: Boolean = false,
        followSymlinks: Boolean,
    ) = removeExtendedAttribute(path, name, ignoreMissing, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun windowsSecurityDescriptor(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): WindowsSecurityDescriptor =
        unsupportedProviderMetadataOperation(
            path,
            FilesystemOperation.READ_WINDOWS_SECURITY_DESCRIPTOR,
            "read-windows-security-descriptor",
            "Windows security descriptor queries",
        )

    @Throws(FilesystemException::class)
    fun windowsSecurityDescriptor(
        path: Path,
        followSymlinks: Boolean,
    ): WindowsSecurityDescriptor = windowsSecurityDescriptor(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setWindowsSecurityDescriptor(
        path: Path,
        descriptor: WindowsSecurityDescriptor,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        unsupportedProviderMetadataOperation(
            path,
            FilesystemOperation.SET_WINDOWS_SECURITY_DESCRIPTOR,
            "set-windows-security-descriptor",
            "Windows security descriptor updates",
        )
    }

    @Throws(FilesystemException::class)
    fun setWindowsSecurityDescriptor(
        path: Path,
        descriptor: WindowsSecurityDescriptor,
        followSymlinks: Boolean,
    ) = setWindowsSecurityDescriptor(path, descriptor, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setPosixFileFlags(
        path: Path,
        flags: PosixFileFlags,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        unsupportedProviderMetadataOperation(
            path,
            FilesystemOperation.SET_POSIX_FILE_FLAGS,
            "set-posix-file-flags",
            "POSIX file-flag updates",
        )
    }

    @Throws(FilesystemException::class)
    fun setPosixFileFlags(
        path: Path,
        flags: PosixFileFlags,
        followSymlinks: Boolean,
    ) = setPosixFileFlags(path, flags, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun createDirectory(
        path: Path,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
        symlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    )

    @Throws(FilesystemException::class)
    fun createDirectories(
        path: Path,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
        symlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    )

    @Throws(FilesystemException::class)
    fun listEach(
        path: Path,
        options: ListOptions = ListOptions(),
        visitor: (Path) -> Unit,
    )

    @Throws(FilesystemException::class)
    fun listEntriesEach(
        path: Path,
        options: ListOptions = ListOptions(),
        visitor: (DirectoryEntry) -> Unit,
    )

    @Throws(FilesystemException::class)
    fun listEntries(
        path: Path,
        options: ListOptions = ListOptions(),
    ): List<DirectoryEntry> =
        buildList {
            listEntriesEach(path, options, ::add)
        }

    @Throws(FilesystemException::class)
    fun listEntriesSorted(
        path: Path,
        options: ListOptions = ListOptions(),
    ): List<DirectoryEntry> = listEntries(path, options).sortedBy { it.name.toString() }

    @Throws(FilesystemException::class)
    fun list(
        path: Path,
        options: ListOptions = ListOptions(),
    ): List<Path>

    @Throws(FilesystemException::class)
    fun listSorted(
        path: Path,
        options: ListOptions = ListOptions(),
    ): List<Path>

    @Throws(FilesystemException::class)
    fun walkSequence(
        path: Path,
        options: TraversalOptions = TraversalOptions(),
    ): Sequence<Path>

    @Throws(FilesystemException::class)
    fun walkEntriesSequence(
        path: Path,
        options: TraversalOptions = TraversalOptions(),
    ): Sequence<WalkEntry>

    @Throws(FilesystemException::class)
    fun walk(
        path: Path,
        options: TraversalOptions = TraversalOptions(),
    ): List<Path>

    @Throws(FilesystemException::class)
    fun walkEntries(
        path: Path,
        options: TraversalOptions = TraversalOptions(),
    ): List<WalkEntry> =
        buildList {
            walkEntriesSequence(path, options).forEach(::add)
        }

    @Throws(FilesystemException::class)
    fun delete(
        path: Path,
        recursive: Boolean = false,
        ignoreMissing: Boolean = true,
        allowDeleteRoot: Boolean = false,
    )

    @Throws(FilesystemException::class)
    fun delete(
        path: Path,
        options: DeleteOptions = DeleteOptions(),
    )

    @Throws(FilesystemException::class)
    fun createTempFile(
        directory: Path,
        prefix: String = ".tmp-",
        suffix: String = ".tmp",
    ): Path

    @Throws(FilesystemException::class)
    fun createTempFile(
        directory: Path,
        prefix: String = ".tmp-",
        suffix: String = ".tmp",
        creationAttributes: CreationAttributes,
    ): Path {
        if (creationAttributes.isEmpty) {
            return createTempFile(directory, prefix, suffix)
        }
        unsupportedProviderCreationAttributes(directory, FilesystemOperation.CREATE_TEMP_FILE, "create-temp-file")
    }

    @Throws(FilesystemException::class)
    fun createTempDirectory(
        prefix: String = ".tmp-",
        suffix: String = "",
    ): Path

    @Throws(FilesystemException::class)
    fun createTempDirectory(
        prefix: String = ".tmp-",
        suffix: String = "",
        creationAttributes: CreationAttributes,
    ): Path = createTempDirectory(tempDirectory(), prefix, suffix, creationAttributes)

    @Throws(FilesystemException::class)
    fun createTempDirectory(
        directory: Path,
        prefix: String = ".tmp-",
        suffix: String = "",
    ): Path

    @Throws(FilesystemException::class)
    fun createTempDirectory(
        directory: Path,
        prefix: String = ".tmp-",
        suffix: String = "",
        creationAttributes: CreationAttributes,
    ): Path {
        if (creationAttributes.isEmpty) {
            return createTempDirectory(directory, prefix, suffix)
        }
        unsupportedProviderCreationAttributes(directory, FilesystemOperation.CREATE_TEMP_DIRECTORY, "create-temp-directory")
    }

    @Throws(FilesystemException::class)
    fun createSymbolicLink(
        link: Path,
        target: Path,
        targetIsDirectory: Boolean? = null,
        linkSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    )

    @Throws(FilesystemException::class)
    fun readLinkInfo(
        path: Path,
        symlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    ): LinkInfo

    @Throws(FilesystemException::class)
    fun readLink(
        path: Path,
        symlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    ): Path

    @Throws(FilesystemException::class)
    fun createHardLink(
        link: Path,
        existing: Path,
        linkSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
        existingSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    )

    @Throws(FilesystemException::class)
    fun requireNoSymlinksInPath(
        path: Path,
        allowMissingLeaf: Boolean = false,
    )

    @Throws(FilesystemException::class)
    fun move(
        source: Path,
        target: Path,
        replaceExisting: Boolean = false,
        atomic: Boolean = false,
        sourceSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
        targetSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    )

    @Throws(FilesystemException::class)
    fun syncDirectory(
        path: Path,
        symlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    )

    @Throws(FilesystemException::class)
    fun atomicReplace(
        target: Path,
        options: ReplaceOptions = ReplaceOptions(),
        writer: (FileHandle) -> Unit,
    )

    @Throws(FilesystemException::class)
    @Deprecated(
        message = "The temp path parameter is advisory only and may not name a visible filesystem entry. Use the handle-only overload instead.",
        replaceWith = ReplaceWith("atomicReplace(target, options) { handle -> writer(handle, handle.path) }"),
    )
    fun atomicReplace(
        target: Path,
        options: ReplaceOptions = ReplaceOptions(),
        writer: (FileHandle, Path) -> Unit,
    )

    @Throws(FilesystemException::class)
    fun atomicReplaceResult(
        target: Path,
        options: ReplaceOptions = ReplaceOptions(),
        writer: (FileHandle) -> Unit,
    ): AtomicReplaceResult

    @Throws(FilesystemException::class)
    @Deprecated(
        message = "The temp path parameter is advisory only and may not name a visible filesystem entry. Use the handle-only overload instead.",
        replaceWith = ReplaceWith("atomicReplaceResult(target, options) { handle -> writer(handle, handle.path) }"),
    )
    fun atomicReplaceResult(
        target: Path,
        options: ReplaceOptions = ReplaceOptions(),
        writer: (FileHandle, Path) -> Unit,
    ): AtomicReplaceResult

    @Throws(FilesystemException::class)
    fun atomicReplaceBytes(
        target: Path,
        bytes: ByteArray,
        options: ReplaceOptions = ReplaceOptions(),
    )

    @Throws(FilesystemException::class)
    fun atomicReplaceBytesResult(
        target: Path,
        bytes: ByteArray,
        options: ReplaceOptions = ReplaceOptions(),
    ): AtomicReplaceResult
}

typealias FileSystem = FilesystemProvider

/**
 * Compatibility singleton facade over the active local filesystem backend.
 *
 * Fallible operations are annotated with `@Throws(FilesystemException::class)` so Kotlin/Native
 * exports them as throwing Objective-C/Swift methods instead of surfacing uncaught exceptions.
 *
 * Missing-path behavior is operation-specific:
 * - [stat] returns [FileMetadata] with [EntryType.MISSING]
 * - [statResult] returns [StatResult.Missing]
 * - [exists] returns `false`
 *
 * Unsupported features, permission failures, directory/type mismatches, and other runtime I/O
 * errors still throw [FilesystemException]. Methods whose names include `BestEffortNoSymlinks`
 * perform a user-space preflight and are not kernel-enforced or race-free. High-level helpers
 * such as [cloneOrCopyResult] and [atomicReplaceResult] report fallback behavior explicitly in
 * their result values.
 */
object Filesystem {
    private const val DEFAULT_COPY_BUFFER_SIZE: Int = 64 * 1024

    /**
     * Returns backend-wide capability guarantees for this platform implementation.
     *
     * This is intentionally not a per-path or per-handle probe. Use it to decide whether a
     * feature is generally guaranteed, merely best-effort, or unavailable on the active backend.
     * Path-specific behavior can still vary at runtime based on the filesystem, provider, mount,
     * or concrete object being accessed.
     */
    fun capabilities(): FilesystemCapabilities = PlatformFilesystem.capabilities()

    /**
     * Returns backend-wide metadata preservation guarantees for copy/replace operations.
     *
     * This complements [capabilities] for metadata replay details such as owners, ACLs, DOS
     * attributes, timestamps, and reparse metadata. It is still not a per-path probe: a
     * [CapabilityGuarantee.BEST_EFFORT] aspect may fail at runtime when the underlying object,
     * filesystem, provider, or privileges do not allow it.
     */
    fun metadataPreservationCapabilities(): MetadataPreservationCapabilities =
        PlatformFilesystem.metadataPreservationCapabilities()

    fun tempDirectory(): Path = PlatformFilesystem.tempDirectory()

    @Throws(FilesystemException::class)
    fun open(
        path: Path,
        request: OpenRequest,
    ): OpenFileHandle =
        when (val intent = request.intent) {
            OpenIntent.ReadOnly -> open(path, OpenOptions.readOnly(symlinkPolicy = request.symlinkPolicy))
            is OpenIntent.ReadWrite ->
                open(
                    path,
                    OpenOptions.readWrite(
                        createDisposition = intent.disposition,
                        symlinkPolicy = request.symlinkPolicy,
                        creationAttributes = request.creationAttributes,
                    ),
                )
            is OpenIntent.WriteOnly ->
                open(
                    path,
                    OpenOptions.writeOnly(
                        createDisposition = intent.disposition,
                        symlinkPolicy = request.symlinkPolicy,
                        creationAttributes = request.creationAttributes,
                    ),
                )
            is OpenIntent.Append ->
                if (intent.atomic) {
                    openAtomicAppend(
                        path = path,
                        create = intent.create,
                        symlinkPolicy = request.symlinkPolicy,
                        creationAttributes = request.creationAttributes,
                    )
                } else {
                    openAppend(
                        path = path,
                        create = intent.create,
                        symlinkPolicy = request.symlinkPolicy,
                        creationAttributes = request.creationAttributes,
                    )
                }
        }

    @Throws(FilesystemException::class)
    fun openRoot(
        path: Path,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.NoFollowFinal,
    ): RootHandle = openRootHandle(path, resolutionPolicy, ::openDirectory)

    @Throws(FilesystemException::class)
    fun openAnchoredRoot(
        path: Path,
        resolutionPolicy: ResolutionPolicy = ResolutionPolicy.NoFollowFinal,
    ): RootHandle =
        requireAnchoredRootHandle(
            openRoot(path, resolutionPolicy),
            path,
            FilesystemOperation.OPEN_DIRECTORY.tag("open-anchored-root"),
        )

    @Throws(FilesystemException::class)
    fun openDirectory(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): DirectoryHandle {
        val effectivePath = effectivePathForSymlinkPolicy(path, symlinkPolicy)
        if (symlinkPolicy.rejectsAnyInPath) {
            validateNoSymlinksInPath(
                path = path,
                missingPathPolicy = MissingPathPolicy.NONE,
                operation = FilesystemOperation.OPEN_DIRECTORY.tag(),
            )
            PlatformFilesystem.openDirectoryRejectingSymlinksInPathOrNull(
                effectivePath,
                symlinkPolicy.followsFinalComponent,
            )?.let { return it }
        }
        return PlatformFilesystem.openDirectory(effectivePath, symlinkPolicy.followsFinalComponent)
    }

    @Throws(FilesystemException::class)
    fun openAnchoredDirectory(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): DirectoryHandle =
        requireAnchoredDirectoryHandle(
            openDirectory(path, symlinkPolicy),
            path,
            FilesystemOperation.OPEN_DIRECTORY.tag("open-anchored-directory"),
        )

    @Throws(FilesystemException::class)
    fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle = openDirectory(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun openAnchoredDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle = openAnchoredDirectory(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    /**
     * Best-effort whole-path no-symlink preflight before a directory open.
     *
     * This validates the current path components in user space and then performs a separate open.
     * It is not race-free and must not be treated as a security boundary against concurrent path
     * replacement. For stronger guarantees, use anchored/rooted handle traversal primitives.
     */
    @Throws(FilesystemException::class)
    fun openDirectoryBestEffortNoSymlinks(path: Path): DirectoryHandle =
        openDirectory(
            path = path,
            symlinkPolicy = LookupSymlinkPolicy.RejectAnyInPath,
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadOnly(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): ReadableFileHandle = open(path, OpenOptions.readOnly(symlinkPolicy = symlinkPolicy))

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadOnly(
        path: Path,
        followSymlinks: Boolean,
    ): ReadableFileHandle = openReadOnly(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    /**
     * Best-effort whole-path no-symlink preflight before a read-only open.
     *
     * This validates the current path components in user space and then performs a separate open.
     * It is not race-free and must not be treated as a security boundary against concurrent path
     * replacement. For stronger guarantees, use handle-based traversal primitives instead.
     */
    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadOnlyBestEffortNoSymlinks(path: Path): ReadableFileHandle =
        open(
            path,
            OpenOptions.readOnly(symlinkPolicy = LookupSymlinkPolicy.RejectAnyInPath),
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadWrite(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): FileHandle =
        open(
            path,
            OpenOptions.readWrite(
                createDisposition = createDisposition(create, createNew, truncateExisting),
                symlinkPolicy = symlinkPolicy,
                creationAttributes = creationAttributes,
            ),
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadWrite(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): FileHandle =
        openReadWrite(
            path = path,
            create = create,
            createNew = createNew,
            truncateExisting = truncateExisting,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks),
            creationAttributes = creationAttributes,
        )

    /**
     * Best-effort whole-path no-symlink preflight before a read-write open.
     *
     * This validates the current path components in user space and then performs a separate open.
     * It is not race-free and must not be treated as a security boundary against concurrent path
     * replacement. For stronger guarantees, use handle-based traversal primitives instead.
     */
    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openReadWriteBestEffortNoSymlinks(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): FileHandle =
        open(
            path,
            OpenOptions.readWrite(
                createDisposition = createDisposition(create, createNew, truncateExisting),
                symlinkPolicy = LookupSymlinkPolicy.RejectAnyInPath,
                creationAttributes = creationAttributes,
            ),
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openWriteOnly(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): WritableFileHandle =
        open(
            path,
            OpenOptions.writeOnly(
                createDisposition = createDisposition(create, createNew, truncateExisting),
                symlinkPolicy = symlinkPolicy,
                creationAttributes = creationAttributes,
            ),
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openWriteOnly(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): WritableFileHandle =
        openWriteOnly(
            path = path,
            create = create,
            createNew = createNew,
            truncateExisting = truncateExisting,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks),
            creationAttributes = creationAttributes,
        )

    /**
     * Best-effort whole-path no-symlink preflight before a write-only open.
     *
     * This validates the current path components in user space and then performs a separate open.
     * It is not race-free and must not be treated as a security boundary against concurrent path
     * replacement. For stronger guarantees, use handle-based traversal primitives instead.
     */
    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openWriteOnlyBestEffortNoSymlinks(
        path: Path,
        create: Boolean = false,
        createNew: Boolean = false,
        truncateExisting: Boolean = false,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): WritableFileHandle =
        open(
            path,
            OpenOptions.writeOnly(
                createDisposition = createDisposition(create, createNew, truncateExisting),
                symlinkPolicy = LookupSymlinkPolicy.RejectAnyInPath,
                creationAttributes = creationAttributes,
            ),
        )

    /**
     * Opens a convenience append handle that writes each buffer at the current EOF.
     *
     * This does not provide kernel-enforced atomic append semantics across concurrent writers.
     */
    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAppend(
        path: Path,
        create: Boolean = true,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): AppendingFileHandle =
        DefaultAppendingFileHandle(
            openWriteOnly(
                path = path,
                create = create,
                symlinkPolicy = symlinkPolicy,
                creationAttributes = creationAttributes,
            ),
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAppend(
        path: Path,
        create: Boolean = true,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): AppendingFileHandle =
        openAppend(
            path,
            create = create,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks),
            creationAttributes = creationAttributes,
        )

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAtomicAppend(
        path: Path,
        create: Boolean = true,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): AtomicAppendingFileHandle {
        require(create || creationAttributes.isEmpty) {
            "creationAttributes require create=true for openAtomicAppend"
        }
        val effectivePath = effectivePathForSymlinkPolicy(path, symlinkPolicy)
        if (symlinkPolicy.rejectsAnyInPath) {
            validateNoSymlinksInPath(
                path = path,
                missingPathPolicy = if (create) MissingPathPolicy.LEAF_ONLY else MissingPathPolicy.NONE,
                operation = FilesystemOperation.OPEN_ATOMIC_APPEND.tag(),
            )
            PlatformFilesystem.openAtomicAppendRejectingSymlinksInPathOrNull(
                effectivePath,
                create = create,
                followSymlinks = symlinkPolicy.followsFinalComponent,
                creationAttributes = creationAttributes,
            )?.let { return it }
        }
        return PlatformFilesystem.openAtomicAppend(
            effectivePath,
            create = create,
            followSymlinks = symlinkPolicy.followsFinalComponent,
            creationAttributes = creationAttributes,
        )
    }

    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        rejectSymlinksInPath: Boolean,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): AtomicAppendingFileHandle =
        openAtomicAppend(
            path = path,
            create = create,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks, rejectAnyInPath = rejectSymlinksInPath),
            creationAttributes = creationAttributes,
        )

    /**
     * Best-effort whole-path no-symlink preflight before an atomic-append open.
     *
     * This validates the current path components in user space and then performs a separate open.
     * It is not race-free and must not be treated as a security boundary against concurrent path
     * replacement. For stronger guarantees, use handle-based traversal primitives instead.
     */
    @Throws(FilesystemException::class)
    @HiddenFromObjC
    fun openAtomicAppendBestEffortNoSymlinks(
        path: Path,
        create: Boolean = true,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): AtomicAppendingFileHandle =
        openAtomicAppend(
            path = path,
            create = create,
            symlinkPolicy = LookupSymlinkPolicy.RejectAnyInPath,
            creationAttributes = creationAttributes,
        )

    internal fun open(
        path: Path,
        options: OpenOptions = OpenOptions(),
    ): FileHandle {
        val effectivePath = effectivePathForFollowPolicy(path, options.followSymlinks)
        if (options.rejectSymlinksInPath) {
            validateNoSymlinksInPath(
                path = path,
                missingPathPolicy =
                    if (options.create || options.createNew) {
                        MissingPathPolicy.LEAF_ONLY
                    } else {
                        MissingPathPolicy.NONE
                    },
                operation = FilesystemOperation.OPEN.tag(),
            )
            PlatformFilesystem.openRejectingSymlinksInPathOrNull(
                effectivePath,
                options,
            )?.let { return it }
        }
        return PlatformFilesystem.open(effectivePath, platformOpenOptions(options))
    }

    private fun platformOpenOptions(options: OpenOptions): OpenOptions =
        if (!options.rejectSymlinksInPath) {
            options
        } else {
            options.copy(symlinkPolicy = lookupSymlinkPolicy(options.followSymlinks))
        }

    @Throws(FilesystemException::class)
    fun readAllBytes(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): ByteArray =
        openReadOnly(path, symlinkPolicy = symlinkPolicy).use { handle ->
            handle.readAllBytes()
        }

    @Throws(FilesystemException::class)
    fun readAllBytes(
        path: Path,
        followSymlinks: Boolean,
    ): ByteArray = readAllBytes(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    /**
     * Truncates or creates [path] and writes [bytes] from offset 0.
     *
     * This is a simple convenience write, not a crash-safe replace. Use [atomicReplaceBytes]
     * when replace durability matters.
     */
    @Throws(FilesystemException::class)
    fun writeAllBytes(
        path: Path,
        bytes: ByteArray,
        createParentDirectories: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ) {
        if (createParentDirectories) {
            ensureParentDirectoriesForLookupPath(
                path,
                creationAttributes,
                symlinkPolicy,
                operation = FilesystemOperation.WRITE_ALL_BYTES.tag(),
            )
        }
        openWriteOnly(
            path = path,
            create = true,
            truncateExisting = true,
            symlinkPolicy = symlinkPolicy,
            creationAttributes = creationAttributes,
        ).use { handle ->
            handle.writeAllBytes(bytes)
        }
    }

    @Throws(FilesystemException::class)
    fun writeAllBytes(
        path: Path,
        bytes: ByteArray,
        createParentDirectories: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ) {
        writeAllBytes(
            path = path,
            bytes = bytes,
            createParentDirectories = createParentDirectories,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks),
            creationAttributes = creationAttributes,
        )
    }

    /**
     * Convenience append that writes [bytes] at the current EOF and returns the starting offset.
     *
     * This is not a substitute for kernel-level atomic append across concurrent writers.
     */
    @Throws(FilesystemException::class)
    fun appendBytes(
        path: Path,
        bytes: ByteArray,
        create: Boolean = true,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): Long =
        openAppend(path, create = create, symlinkPolicy = symlinkPolicy).use { handle ->
            handle.append(bytes)
        }

    @Throws(FilesystemException::class)
    fun appendBytes(
        path: Path,
        bytes: ByteArray,
        create: Boolean = true,
        followSymlinks: Boolean,
    ): Long = appendBytes(path, bytes, create = create, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun appendBytesAtomically(
        path: Path,
        bytes: ByteArray,
        create: Boolean = true,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): Int =
        openAtomicAppend(
            path = path,
            create = create,
            symlinkPolicy = symlinkPolicy,
        ).use { handle ->
            handle.append(bytes)
        }

    @Throws(FilesystemException::class)
    fun appendBytesAtomically(
        path: Path,
        bytes: ByteArray,
        create: Boolean,
        followSymlinks: Boolean,
        rejectSymlinksInPath: Boolean,
    ): Int =
        appendBytesAtomically(
            path = path,
            bytes = bytes,
            create = create,
            symlinkPolicy = lookupSymlinkPolicy(followSymlinks, rejectAnyInPath = rejectSymlinksInPath),
        )

    /**
     * Copies file bytes from [source] to [target].
     *
     * This is a straightforward read/write copy. It is not a crash-safe replace.
     * Metadata preservation is best-effort and controlled by [CopyOptions.metadataPreservation]
     * or the older compatibility booleans on [CopyOptions].
     */
    @Throws(FilesystemException::class)
    fun copy(
        source: Path,
        target: Path,
        options: CopyOptions,
    ): Long = copyResult(source, target, options).bytesCopied

    @Throws(FilesystemException::class)
    fun copyResult(
        source: Path,
        target: Path,
        options: CopyOptions,
    ): CopyResult = copyPathResult(source, target, options, CopyTransferStrategy.FAST_OR_BUFFERED)

    /**
     * Copies file bytes while preserving sparse zero runs when possible.
     *
     * This is still a best-effort file copy rather than a crash-safe replace. Logical bytes are
     * preserved; sparse layout preservation is opportunistic and may use unwritten extents and/or
     * hole punching on the destination when the backend supports it.
     */
    @Throws(FilesystemException::class)
    fun copySparse(
        source: Path,
        target: Path,
        options: CopyOptions = CopyOptions(),
    ): Long = copySparseResult(source, target, options).bytesCopied

    @Throws(FilesystemException::class)
    fun copySparseResult(
        source: Path,
        target: Path,
        options: CopyOptions = CopyOptions(),
    ): CopyResult = copyPathResult(source, target, options, CopyTransferStrategy.SPARSE_AWARE)

    /**
     * Attempts a clone/reflink copy first and falls back to sparse-aware copying.
     *
     * Backends that do not expose a real clone primitive report the fallback path in the returned
     * [CopyResult].
     */
    @Throws(FilesystemException::class)
    fun cloneOrCopy(
        source: Path,
        target: Path,
        options: CopyOptions = CopyOptions(),
    ): Long = cloneOrCopyResult(source, target, options).bytesCopied

    @Throws(FilesystemException::class)
    fun cloneOrCopyResult(
        source: Path,
        target: Path,
        options: CopyOptions = CopyOptions(),
    ): CopyResult = copyPathResult(source, target, options, CopyTransferStrategy.CLONE_OR_FAST_OR_SPARSE)

    @Throws(FilesystemException::class)
    fun copy(
        source: Path,
        target: Path,
        replaceExisting: Boolean = false,
        sourceSymlinkPolicy: CopySourceSymlinkPolicy = CopySourceSymlinkPolicy.Follow,
        targetSymlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
        createParentDirectories: Boolean = false,
        bufferSize: Int = DEFAULT_COPY_BUFFER_SIZE,
        specialFilePolicy: SpecialFilePolicy = SpecialFilePolicy.REFUSE,
    ): Long =
        copy(
            source = source,
            target = target,
            options =
                CopyOptions(
                    replaceExisting = replaceExisting,
                    sourceSymlinkPolicy = sourceSymlinkPolicy,
                    targetSymlinkPolicy = targetSymlinkPolicy,
                    createParentDirectories = createParentDirectories,
                    bufferSize = bufferSize,
                    specialFilePolicy = specialFilePolicy,
                ),
        )

    @Throws(FilesystemException::class)
    fun copy(
        source: Path,
        target: Path,
        replaceExisting: Boolean,
        followSourceSymlinks: Boolean,
        followTargetSymlinks: Boolean,
        createParentDirectories: Boolean,
        bufferSize: Int,
        specialFilePolicy: SpecialFilePolicy,
    ): Long =
        copy(
            source = source,
            target = target,
            replaceExisting = replaceExisting,
            sourceSymlinkPolicy = copySourceSymlinkPolicy(followSourceSymlinks),
            targetSymlinkPolicy = lookupSymlinkPolicy(followTargetSymlinks),
            createParentDirectories = createParentDirectories,
            bufferSize = bufferSize,
            specialFilePolicy = specialFilePolicy,
        )

    /**
     * Recursively copies a file or directory tree from [source] to [target].
     *
     * Directory roots are copied as path entries. If [source] is a directory and [target] is
     * missing, [target] becomes the copied root directory rather than a parent container.
     */
    @Throws(FilesystemException::class)
    fun copyTree(
        source: Path,
        target: Path,
        options: TreeTransferOptions = TreeTransferOptions(),
    ): TreeTransferResult = treeTransfer(source, target, options, TreeTransferMode.COPY)

    /**
     * Recursively updates [target] from [source] without deleting target-only entries.
     *
     * This always behaves as if [TreeTransferOptions.replaceExisting] were `true`.
     */
    @Throws(FilesystemException::class)
    fun syncTree(
        source: Path,
        target: Path,
        options: TreeTransferOptions = TreeTransferOptions(),
    ): TreeTransferResult = treeTransfer(source, target, options, TreeTransferMode.SYNC)

    /**
     * Recursively mirrors [source] onto [target].
     *
     * This always behaves as if [TreeTransferOptions.replaceExisting] and
     * [TreeTransferOptions.deleteExtraneous] were both `true`.
     *
     * Unlike [atomicReplace], this is not an atomic or crash-safe whole-tree operation.
     */
    @Throws(FilesystemException::class)
    fun replaceTree(
        source: Path,
        target: Path,
        options: TreeTransferOptions = TreeTransferOptions(),
    ): TreeTransferResult = treeTransfer(source, target, options, TreeTransferMode.REPLACE)

    /**
     * Returns metadata for [path].
     *
     * Missing paths are reported as [FileMetadata] with [EntryType.MISSING] instead of throwing.
     * Unsupported operations, permission failures, type mismatches, and other runtime I/O errors
     * still throw [FilesystemException].
     */
    @Throws(FilesystemException::class)
    fun stat(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): FileMetadata {
        val effectivePath = preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.STAT.tag())
        val metadata = PlatformFilesystem.stat(effectivePath, symlinkPolicy.followsFinalComponent)
        return if (metadata.path == path) metadata else metadata.copy(path = path)
    }

    @Throws(FilesystemException::class)
    fun stat(
        path: Path,
        followSymlinks: Boolean,
    ): FileMetadata = stat(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    /**
     * Returns [StatResult.Found] or [StatResult.Missing] without collapsing real filesystem
     * errors into "missing".
     */
    @Throws(FilesystemException::class)
    fun statResult(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): StatResult = stat(path, symlinkPolicy).toStatResult()

    @Throws(FilesystemException::class)
    fun statResult(
        path: Path,
        followSymlinks: Boolean,
    ): StatResult = statResult(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    /**
     * Best-effort same-file comparison.
     *
     * Returns `false` if either path is missing. Throws on other filesystem errors.
     */
    @Throws(FilesystemException::class)
    fun sameFile(
        first: Path,
        second: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): Boolean =
        PlatformFilesystem.sameFile(
            preparedPathForPathApi(first, symlinkPolicy, operation = FilesystemOperation.SAME_FILE.tag()),
            preparedPathForPathApi(second, symlinkPolicy, operation = FilesystemOperation.SAME_FILE.tag()),
            symlinkPolicy.followsFinalComponent,
        )

    @Throws(FilesystemException::class)
    fun sameFile(
        first: Path,
        second: Path,
        followSymlinks: Boolean,
    ): Boolean = sameFile(first, second, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    /**
     * Returns `true` when [path] currently exists under the chosen symlink policy.
     *
     * Missing or `ENOTDIR`-style resolution failures return `false`. Unsupported operations,
     * permission failures, and other runtime I/O errors still throw [FilesystemException].
     */
    @Throws(FilesystemException::class)
    fun exists(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): Boolean = statResult(path, symlinkPolicy = symlinkPolicy).exists

    @Throws(FilesystemException::class)
    fun exists(
        path: Path,
        followSymlinks: Boolean,
    ): Boolean = exists(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    /**
     * Returns a weak metadata-based change hint for [path].
     *
     * Missing paths return a stamp with [EntryType.MISSING]. Unsupported operations and other
     * runtime errors still throw [FilesystemException].
     */
    @Throws(FilesystemException::class)
    fun stamp(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.NoFollowFinal,
    ): FileStamp = stat(path, symlinkPolicy).toStamp()

    @Throws(FilesystemException::class)
    fun stamp(
        path: Path,
        followSymlinks: Boolean,
    ): FileStamp = stamp(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        if (update.isEmpty) {
            return
        }
        PlatformFilesystem.setTimestamps(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.SET_TIMESTAMPS.tag()),
            update,
            symlinkPolicy.followsFinalComponent,
        )
    }

    @Throws(FilesystemException::class)
    fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        followSymlinks: Boolean,
    ) {
        setTimestamps(path, update, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))
    }

    @Throws(FilesystemException::class)
    fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        PlatformFilesystem.setPosixPermissions(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.SET_POSIX_PERMISSIONS.tag()),
            permissions,
            symlinkPolicy.followsFinalComponent,
        )
    }

    @Throws(FilesystemException::class)
    fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        followSymlinks: Boolean,
    ) {
        setPosixPermissions(path, permissions, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))
    }

    @Throws(FilesystemException::class)
    fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        PlatformFilesystem.setDosAttributes(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.SET_DOS_ATTRIBUTES.tag()),
            attributes,
            symlinkPolicy.followsFinalComponent,
        )
    }

    @Throws(FilesystemException::class)
    fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        followSymlinks: Boolean,
    ) {
        setDosAttributes(path, attributes, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))
    }

    @Throws(FilesystemException::class)
    fun owner(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): FileOwner? = stat(path, symlinkPolicy).owner

    @Throws(FilesystemException::class)
    fun owner(
        path: Path,
        followSymlinks: Boolean,
    ): FileOwner? = owner(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun group(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): FileGroup? = stat(path, symlinkPolicy).group

    @Throws(FilesystemException::class)
    fun group(
        path: Path,
        followSymlinks: Boolean,
    ): FileGroup? = group(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun posixFileFlags(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): PosixFileFlags? = stat(path, symlinkPolicy).posixFileFlags

    @Throws(FilesystemException::class)
    fun posixFileFlags(
        path: Path,
        followSymlinks: Boolean,
    ): PosixFileFlags? = posixFileFlags(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setOwner(
        path: Path,
        owner: FileOwner,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        PlatformFilesystem.setOwner(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.SET_OWNER.tag()),
            owner,
            symlinkPolicy.followsFinalComponent,
        )
    }

    @Throws(FilesystemException::class)
    fun setOwner(
        path: Path,
        owner: FileOwner,
        followSymlinks: Boolean,
    ) = setOwner(path, owner, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setGroup(
        path: Path,
        group: FileGroup,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        PlatformFilesystem.setGroup(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.SET_GROUP.tag()),
            group,
            symlinkPolicy.followsFinalComponent,
        )
    }

    @Throws(FilesystemException::class)
    fun setGroup(
        path: Path,
        group: FileGroup,
        followSymlinks: Boolean,
    ) = setGroup(path, group, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun acl(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): FileAcl =
        PlatformFilesystem.readAcl(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.GET_ACL.tag()),
            symlinkPolicy.followsFinalComponent,
        )

    @Throws(FilesystemException::class)
    fun acl(
        path: Path,
        followSymlinks: Boolean,
    ): FileAcl = acl(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setAcl(
        path: Path,
        acl: FileAcl,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        PlatformFilesystem.setAcl(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.SET_ACL.tag()),
            acl,
            symlinkPolicy.followsFinalComponent,
        )
    }

    @Throws(FilesystemException::class)
    fun setAcl(
        path: Path,
        acl: FileAcl,
        followSymlinks: Boolean,
    ) = setAcl(path, acl, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun listExtendedAttributes(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): List<ExtendedAttributeName> =
        PlatformFilesystem.listExtendedAttributes(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.LIST_EXTENDED_ATTRIBUTES.tag()),
            symlinkPolicy.followsFinalComponent,
        )

    @Throws(FilesystemException::class)
    fun listExtendedAttributes(
        path: Path,
        followSymlinks: Boolean,
    ): List<ExtendedAttributeName> = listExtendedAttributes(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun readExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): ByteArray? =
        PlatformFilesystem.readExtendedAttribute(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.READ_EXTENDED_ATTRIBUTE.tag()),
            name,
            symlinkPolicy.followsFinalComponent,
        )

    @Throws(FilesystemException::class)
    fun readExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        followSymlinks: Boolean,
    ): ByteArray? = readExtendedAttribute(path, name, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun writeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        value: ByteArray,
        mode: ExtendedAttributeWriteMode = ExtendedAttributeWriteMode.UPSERT,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        PlatformFilesystem.writeExtendedAttribute(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.SET_EXTENDED_ATTRIBUTE.tag()),
            name,
            value,
            mode,
            symlinkPolicy.followsFinalComponent,
        )
    }

    @Throws(FilesystemException::class)
    fun writeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        value: ByteArray,
        mode: ExtendedAttributeWriteMode = ExtendedAttributeWriteMode.UPSERT,
        followSymlinks: Boolean,
    ) = writeExtendedAttribute(path, name, value, mode, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun removeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        ignoreMissing: Boolean = false,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        PlatformFilesystem.removeExtendedAttribute(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.REMOVE_EXTENDED_ATTRIBUTE.tag()),
            name,
            ignoreMissing,
            symlinkPolicy.followsFinalComponent,
        )
    }

    @Throws(FilesystemException::class)
    fun removeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        ignoreMissing: Boolean = false,
        followSymlinks: Boolean,
    ) = removeExtendedAttribute(path, name, ignoreMissing, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun windowsSecurityDescriptor(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ): WindowsSecurityDescriptor =
        PlatformFilesystem.readWindowsSecurityDescriptor(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.READ_WINDOWS_SECURITY_DESCRIPTOR.tag()),
            symlinkPolicy.followsFinalComponent,
        )

    @Throws(FilesystemException::class)
    fun windowsSecurityDescriptor(
        path: Path,
        followSymlinks: Boolean,
    ): WindowsSecurityDescriptor = windowsSecurityDescriptor(path, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setWindowsSecurityDescriptor(
        path: Path,
        descriptor: WindowsSecurityDescriptor,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        PlatformFilesystem.setWindowsSecurityDescriptor(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.SET_WINDOWS_SECURITY_DESCRIPTOR.tag()),
            descriptor,
            symlinkPolicy.followsFinalComponent,
        )
    }

    @Throws(FilesystemException::class)
    fun setWindowsSecurityDescriptor(
        path: Path,
        descriptor: WindowsSecurityDescriptor,
        followSymlinks: Boolean,
    ) = setWindowsSecurityDescriptor(path, descriptor, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun setPosixFileFlags(
        path: Path,
        flags: PosixFileFlags,
        symlinkPolicy: LookupSymlinkPolicy = LookupSymlinkPolicy.Follow,
    ) {
        PlatformFilesystem.setPosixFileFlags(
            preparedPathForPathApi(path, symlinkPolicy, operation = FilesystemOperation.SET_POSIX_FILE_FLAGS.tag()),
            flags,
            symlinkPolicy.followsFinalComponent,
        )
    }

    @Throws(FilesystemException::class)
    fun setPosixFileFlags(
        path: Path,
        flags: PosixFileFlags,
        followSymlinks: Boolean,
    ) = setPosixFileFlags(path, flags, symlinkPolicy = lookupSymlinkPolicy(followSymlinks))

    @Throws(FilesystemException::class)
    fun createDirectory(
        path: Path,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
        symlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    ) {
        PlatformFilesystem.createDirectory(
            preparedPathForEntryApi(path, symlinkPolicy, FilesystemOperation.MKDIR.tag(), MissingPathPolicy.LEAF_ONLY),
            creationAttributes,
        )
    }

    @Throws(FilesystemException::class)
    fun createDirectories(
        path: Path,
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
        symlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    ) {
        createDirectoriesImpl(path, creationAttributes, symlinkPolicy)
    }

    @Throws(FilesystemException::class)
    fun listEach(
        path: Path,
        options: ListOptions = ListOptions(),
        visitor: (Path) -> Unit,
    ) {
        listEachImpl(path, options, visitor)
    }

    @Throws(FilesystemException::class)
    fun listEntriesEach(
        path: Path,
        options: ListOptions = ListOptions(),
        visitor: (DirectoryEntry) -> Unit,
    ) {
        listEntriesEachImpl(path, options, visitor)
    }

    @Throws(FilesystemException::class)
    fun listEntries(
        path: Path,
        options: ListOptions = ListOptions(),
    ): List<DirectoryEntry> =
        buildList {
            listEntriesEach(path, options, ::add)
        }

    @Throws(FilesystemException::class)
    fun listEntriesSorted(
        path: Path,
        options: ListOptions = ListOptions(),
    ): List<DirectoryEntry> = listEntries(path, options).sortedBy { it.name.toString() }

    @Throws(FilesystemException::class)
    fun list(
        path: Path,
        options: ListOptions = ListOptions(),
    ): List<Path> =
        buildList {
            listEach(path, options, ::add)
        }

    @Throws(FilesystemException::class)
    fun listSorted(
        path: Path,
        options: ListOptions = ListOptions(),
    ): List<Path> = list(path, options).sortedBy { it.toString() }

    @Throws(FilesystemException::class)
    fun walkSequence(
        path: Path,
        options: TraversalOptions = TraversalOptions(),
    ): Sequence<Path> = walkSequenceImpl(path, options)

    @Throws(FilesystemException::class)
    fun walkEntriesSequence(
        path: Path,
        options: TraversalOptions = TraversalOptions(),
    ): Sequence<WalkEntry> = walkEntriesSequenceImpl(path, options)

    @Throws(FilesystemException::class)
    fun walk(
        path: Path,
        options: TraversalOptions = TraversalOptions(),
    ): List<Path> = walkSequence(path, options).toList()

    @Throws(FilesystemException::class)
    fun walkEntries(
        path: Path,
        options: TraversalOptions = TraversalOptions(),
    ): List<WalkEntry> = walkEntriesSequence(path, options).toList()

    @Throws(FilesystemException::class)
    fun delete(
        path: Path,
        recursive: Boolean = false,
        ignoreMissing: Boolean = true,
        allowDeleteRoot: Boolean = false,
    ) {
        delete(
            path,
            DeleteOptions(
                recursive = recursive,
                ignoreMissing = ignoreMissing,
                symlinkPolicy = deleteSymlinkPolicy(followSymlinks = false),
                allowDeleteRoot = allowDeleteRoot,
            ),
        )
    }

    @Throws(FilesystemException::class)
    fun delete(
        path: Path,
        options: DeleteOptions = DeleteOptions(),
    ) {
        deleteImpl(path, options)
    }

    @Throws(FilesystemException::class)
    fun createTempFile(
        directory: Path,
        prefix: String = ".tmp-",
        suffix: String = ".tmp",
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): Path {
        validateTempNameFragment(prefix, "prefix")
        validateTempNameFragment(suffix, "suffix")
        return PlatformFilesystem.createTempFile(directory, prefix, suffix, creationAttributes)
    }

    @Throws(FilesystemException::class)
    fun createTempDirectory(
        prefix: String = ".tmp-",
        suffix: String = "",
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): Path {
        validateTempNameFragment(prefix, "prefix")
        validateTempNameFragment(suffix, "suffix")
        return PlatformFilesystem.createTempDirectory(tempDirectory(), prefix, suffix, creationAttributes)
    }

    @Throws(FilesystemException::class)
    fun createTempDirectory(
        directory: Path,
        prefix: String = ".tmp-",
        suffix: String = "",
        creationAttributes: CreationAttributes = CreationAttributes.NONE,
    ): Path {
        validateTempNameFragment(prefix, "prefix")
        validateTempNameFragment(suffix, "suffix")
        return PlatformFilesystem.createTempDirectory(directory, prefix, suffix, creationAttributes)
    }

    @Throws(FilesystemException::class)
    fun createSymbolicLink(
        link: Path,
        target: Path,
        targetIsDirectory: Boolean? = null,
        linkSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    ) {
        PlatformFilesystem.createSymbolicLink(
            preparedPathForEntryApi(
                link,
                linkSymlinkPolicy,
                FilesystemOperation.SYMLINK.tag("create-symbolic-link"),
                MissingPathPolicy.LEAF_ONLY,
            ),
            target,
            targetIsDirectory,
        )
    }

    @Throws(FilesystemException::class)
    fun readLinkInfo(
        path: Path,
        symlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    ): LinkInfo =
        PlatformFilesystem.readLinkInfo(
            preparedPathForEntryApi(path, symlinkPolicy, FilesystemOperation.READLINK.tag("read-link")),
        )

    @Throws(FilesystemException::class)
    fun readLink(
        path: Path,
        symlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    ): Path = readLinkInfo(path, symlinkPolicy).target

    @Throws(FilesystemException::class)
    fun createHardLink(
        link: Path,
        existing: Path,
        linkSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
        existingSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    ) {
        PlatformFilesystem.createHardLink(
            preparedPathForEntryApi(
                link,
                linkSymlinkPolicy,
                FilesystemOperation.HARDLINK.tag("create-hard-link"),
                MissingPathPolicy.LEAF_ONLY,
            ),
            preparedPathForEntryApi(
                existing,
                existingSymlinkPolicy,
                FilesystemOperation.HARDLINK.tag("create-hard-link"),
            ),
        )
    }

    /**
     * Best-effort whole-path no-symlink validation.
     *
     * This walks the current path components in user space. It is useful for policy checks and
     * guardrails, but it is not race-free and must not be treated as a secure substitute for
     * handle-based `openat`-style traversal.
     */
    @Throws(FilesystemException::class)
    fun requireNoSymlinksInPath(
        path: Path,
        allowMissingLeaf: Boolean = false,
    ) {
        validateNoSymlinksInPath(
            path = path,
            missingPathPolicy =
                if (allowMissingLeaf) {
                    MissingPathPolicy.LEAF_ONLY
                } else {
                    MissingPathPolicy.NONE
                },
            operation = FilesystemOperation.VALIDATE_NO_SYMLINKS.tag(),
        )
    }

    @Throws(FilesystemException::class)
    fun move(
        source: Path,
        target: Path,
        replaceExisting: Boolean = false,
        atomic: Boolean = false,
        sourceSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
        targetSymlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    ) {
        PlatformFilesystem.move(
            source = preparedPathForEntryApi(source, sourceSymlinkPolicy, FilesystemOperation.RENAME.tag("move")),
            target =
                preparedPathForEntryApi(
                    target,
                    targetSymlinkPolicy,
                    FilesystemOperation.RENAME.tag("move"),
                    MissingPathPolicy.LEAF_ONLY,
                ),
            replaceExisting = replaceExisting,
            atomic = atomic,
        )
    }

    @Throws(FilesystemException::class)
    fun syncDirectory(
        path: Path,
        symlinkPolicy: EntryPathSymlinkPolicy = EntryPathSymlinkPolicy.NoFollowFinal,
    ) {
        PlatformFilesystem.syncDirectory(
            preparedPathForEntryApi(path, symlinkPolicy, FilesystemOperation.SYNC_DIRECTORY.tag()),
        )
    }

    /**
     * Replaces [target] by writing a temp file in the target directory, then moving it into place.
     *
     * Failure is not all-or-nothing after the move step.
     * If the temp file is written and moved successfully, and a later durability step such as
     * file or directory sync fails, this function still throws even though [target] may already
     * contain the new contents.
     *
     * When metadata preservation is enabled and [target] already exists, the implementation
     * best-effort copies the requested metadata from the existing target onto the temp file before
     * the replace move. This keeps things like mode bits, DOS attrs, and selected timestamps
     * stable across replace operations when the backend can honor them. It does not guarantee
     * ownership, ACL, xattr, or creation-time preservation on every backend.
     *
     * The replace move always attempts the strongest operation the backend might support.
     * Backends that report [CapabilityGuarantee.BEST_EFFORT] for atomic replace still attempt an
     * atomic move first, then honor [ReplaceOptions.atomicMoveFallback] if the runtime reports
     * that atomic replacement is unavailable for the current path or filesystem.
     *
     * In other words, an exception from this function does not imply that the old target survived.
     */
    @Throws(FilesystemException::class)
    fun atomicReplace(
        target: Path,
        options: ReplaceOptions = ReplaceOptions(),
        writer: (FileHandle) -> Unit,
    ) {
        atomicReplaceResult(
            target = target,
            options = options,
            writer = writer,
        )
    }

    @Throws(FilesystemException::class)
    @Deprecated(
        message = "The temp path parameter is advisory only and may not name a visible filesystem entry. Use the handle-only overload instead.",
        replaceWith = ReplaceWith("atomicReplace(target, options) { handle -> writer(handle, handle.path) }"),
    )
    fun atomicReplace(
        target: Path,
        options: ReplaceOptions = ReplaceOptions(),
        writer: (FileHandle, Path) -> Unit,
    ) {
        atomicReplace(target, options) { handle -> writer(handle, handle.path) }
    }

    /**
     * Like [atomicReplace], but returns whether the replace move actually completed atomically or
     * whether a non-atomic fallback path was used.
     *
     * This is the API to use when callers need to distinguish:
     * - atomic move succeeded
     * - atomic move was attempted and fell back to non-atomic replace
     * - atomic move was required and therefore failed
     */
    @Throws(FilesystemException::class)
    fun atomicReplaceResult(
        target: Path,
        options: ReplaceOptions = ReplaceOptions(),
        writer: (FileHandle) -> Unit,
    ): AtomicReplaceResult =
        atomicReplaceImpl(
            target = target,
            options = options,
            capabilities = ::capabilities,
            createDirectories = ::createDirectories,
            createTempFile = PlatformFilesystem::createAtomicReplaceTempFile,
            copyFileMetadata = PlatformFilesystem::copyFileMetadata,
            move = ::move,
            syncDirectory = ::syncDirectory,
            delete = { path, recursive, ignoreMissing -> delete(path, recursive, ignoreMissing) },
            writer = writer,
        )

    @Throws(FilesystemException::class)
    @Deprecated(
        message = "The temp path parameter is advisory only and may not name a visible filesystem entry. Use the handle-only overload instead.",
        replaceWith = ReplaceWith("atomicReplaceResult(target, options) { handle -> writer(handle, handle.path) }"),
    )
    fun atomicReplaceResult(
        target: Path,
        options: ReplaceOptions = ReplaceOptions(),
        writer: (FileHandle, Path) -> Unit,
    ): AtomicReplaceResult =
        atomicReplaceResult(target, options) { handle -> writer(handle, handle.path) }

    /**
     * Convenience wrapper around [atomicReplace] that writes [bytes] to the replacement temp file.
     *
     * Like [atomicReplace], this can throw after the move has already succeeded. If a later sync
     * step fails, [target] may already have been replaced with the new bytes.
     */
    @Throws(FilesystemException::class)
    fun atomicReplaceBytes(
        target: Path,
        bytes: ByteArray,
        options: ReplaceOptions = ReplaceOptions(),
    ) {
        atomicReplaceBytesResult(target, bytes, options)
    }

    @Throws(FilesystemException::class)
    fun atomicReplaceBytesResult(
        target: Path,
        bytes: ByteArray,
        options: ReplaceOptions = ReplaceOptions(),
    ): AtomicReplaceResult =
        atomicReplaceResult(target, options) { handle ->
            handle.writeFullyAt(0L, bytes)
            handle.truncate(bytes.size.toLong())
        }
}

@Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
object LocalFileSystem : FilesystemProvider {
    override fun capabilities(): FilesystemCapabilities = Filesystem.capabilities()

    override fun metadataPreservationCapabilities(): MetadataPreservationCapabilities =
        Filesystem.metadataPreservationCapabilities()

    override fun tempDirectory(): Path = Filesystem.tempDirectory()

    override fun open(
        path: Path,
        request: OpenRequest,
    ): OpenFileHandle = Filesystem.open(path, request)

    override fun openDirectory(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): DirectoryHandle = Filesystem.openDirectory(path, symlinkPolicy)

    override fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle = Filesystem.openDirectory(path, followSymlinks)

    override fun openAnchoredDirectory(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): DirectoryHandle = Filesystem.openAnchoredDirectory(path, symlinkPolicy)

    override fun openAnchoredDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle = Filesystem.openAnchoredDirectory(path, followSymlinks)

    override fun openDirectoryBestEffortNoSymlinks(path: Path): DirectoryHandle =
        Filesystem.openDirectoryBestEffortNoSymlinks(path)

    @HiddenFromObjC
    override fun openReadOnly(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): ReadableFileHandle = Filesystem.openReadOnly(path, symlinkPolicy)

    @HiddenFromObjC
    override fun openReadOnly(
        path: Path,
        followSymlinks: Boolean,
    ): ReadableFileHandle = Filesystem.openReadOnly(path, followSymlinks)

    @HiddenFromObjC
    override fun openReadOnlyBestEffortNoSymlinks(path: Path): ReadableFileHandle =
        Filesystem.openReadOnlyBestEffortNoSymlinks(path)

    @HiddenFromObjC
    override fun openReadWrite(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): FileHandle = Filesystem.openReadWrite(path, create, createNew, truncateExisting, symlinkPolicy)

    @HiddenFromObjC
    override fun openReadWrite(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
        creationAttributes: CreationAttributes,
    ): FileHandle =
        Filesystem.openReadWrite(path, create, createNew, truncateExisting, symlinkPolicy, creationAttributes)

    @HiddenFromObjC
    override fun openReadWrite(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        followSymlinks: Boolean,
    ): FileHandle = Filesystem.openReadWrite(path, create, createNew, truncateExisting, followSymlinks)

    @HiddenFromObjC
    override fun openReadWrite(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): FileHandle =
        Filesystem.openReadWrite(path, create, createNew, truncateExisting, followSymlinks, creationAttributes)

    @HiddenFromObjC
    override fun openReadWriteBestEffortNoSymlinks(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
    ): FileHandle = Filesystem.openReadWriteBestEffortNoSymlinks(path, create, createNew, truncateExisting)

    @HiddenFromObjC
    override fun openReadWriteBestEffortNoSymlinks(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        creationAttributes: CreationAttributes,
    ): FileHandle =
        Filesystem.openReadWriteBestEffortNoSymlinks(path, create, createNew, truncateExisting, creationAttributes)

    @HiddenFromObjC
    override fun openWriteOnly(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): WritableFileHandle = Filesystem.openWriteOnly(path, create, createNew, truncateExisting, symlinkPolicy)

    @HiddenFromObjC
    override fun openWriteOnly(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
        creationAttributes: CreationAttributes,
    ): WritableFileHandle =
        Filesystem.openWriteOnly(path, create, createNew, truncateExisting, symlinkPolicy, creationAttributes)

    @HiddenFromObjC
    override fun openWriteOnly(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        followSymlinks: Boolean,
    ): WritableFileHandle = Filesystem.openWriteOnly(path, create, createNew, truncateExisting, followSymlinks)

    @HiddenFromObjC
    override fun openWriteOnly(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): WritableFileHandle =
        Filesystem.openWriteOnly(path, create, createNew, truncateExisting, followSymlinks, creationAttributes)

    @HiddenFromObjC
    override fun openWriteOnlyBestEffortNoSymlinks(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
    ): WritableFileHandle = Filesystem.openWriteOnlyBestEffortNoSymlinks(path, create, createNew, truncateExisting)

    @HiddenFromObjC
    override fun openWriteOnlyBestEffortNoSymlinks(
        path: Path,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        creationAttributes: CreationAttributes,
    ): WritableFileHandle =
        Filesystem.openWriteOnlyBestEffortNoSymlinks(path, create, createNew, truncateExisting, creationAttributes)

    @HiddenFromObjC
    override fun openAppend(
        path: Path,
        create: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): AppendingFileHandle = Filesystem.openAppend(path, create, symlinkPolicy)

    @HiddenFromObjC
    override fun openAppend(
        path: Path,
        create: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
        creationAttributes: CreationAttributes,
    ): AppendingFileHandle = Filesystem.openAppend(path, create, symlinkPolicy, creationAttributes)

    @HiddenFromObjC
    override fun openAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
    ): AppendingFileHandle = Filesystem.openAppend(path, create, followSymlinks)

    @HiddenFromObjC
    override fun openAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AppendingFileHandle = Filesystem.openAppend(path, create, followSymlinks, creationAttributes)

    @HiddenFromObjC
    override fun openAtomicAppend(
        path: Path,
        create: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): AtomicAppendingFileHandle = Filesystem.openAtomicAppend(path, create, symlinkPolicy)

    @HiddenFromObjC
    override fun openAtomicAppend(
        path: Path,
        create: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle = Filesystem.openAtomicAppend(path, create, symlinkPolicy, creationAttributes)

    @HiddenFromObjC
    override fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        rejectSymlinksInPath: Boolean,
    ): AtomicAppendingFileHandle =
        Filesystem.openAtomicAppend(path, create, followSymlinks, rejectSymlinksInPath)

    @HiddenFromObjC
    override fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        rejectSymlinksInPath: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle =
        Filesystem.openAtomicAppend(path, create, followSymlinks, rejectSymlinksInPath, creationAttributes)

    @HiddenFromObjC
    override fun openAtomicAppendBestEffortNoSymlinks(
        path: Path,
        create: Boolean,
    ): AtomicAppendingFileHandle = Filesystem.openAtomicAppendBestEffortNoSymlinks(path, create)

    @HiddenFromObjC
    override fun openAtomicAppendBestEffortNoSymlinks(
        path: Path,
        create: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle =
        Filesystem.openAtomicAppendBestEffortNoSymlinks(path, create, creationAttributes)

    override fun readAllBytes(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): ByteArray = Filesystem.readAllBytes(path, symlinkPolicy)

    override fun readAllBytes(
        path: Path,
        followSymlinks: Boolean,
    ): ByteArray = Filesystem.readAllBytes(path, followSymlinks)

    override fun writeAllBytes(
        path: Path,
        bytes: ByteArray,
        createParentDirectories: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.writeAllBytes(path, bytes, createParentDirectories, symlinkPolicy)
    }

    override fun writeAllBytes(
        path: Path,
        bytes: ByteArray,
        createParentDirectories: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
        creationAttributes: CreationAttributes,
    ) {
        Filesystem.writeAllBytes(path, bytes, createParentDirectories, symlinkPolicy, creationAttributes)
    }

    override fun writeAllBytes(
        path: Path,
        bytes: ByteArray,
        createParentDirectories: Boolean,
        followSymlinks: Boolean,
    ) {
        Filesystem.writeAllBytes(path, bytes, createParentDirectories, followSymlinks)
    }

    override fun writeAllBytes(
        path: Path,
        bytes: ByteArray,
        createParentDirectories: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ) {
        Filesystem.writeAllBytes(path, bytes, createParentDirectories, followSymlinks, creationAttributes)
    }

    override fun appendBytes(
        path: Path,
        bytes: ByteArray,
        create: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): Long = Filesystem.appendBytes(path, bytes, create, symlinkPolicy)

    override fun appendBytes(
        path: Path,
        bytes: ByteArray,
        create: Boolean,
        followSymlinks: Boolean,
    ): Long = Filesystem.appendBytes(path, bytes, create, followSymlinks)

    override fun appendBytesAtomically(
        path: Path,
        bytes: ByteArray,
        create: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): Int = Filesystem.appendBytesAtomically(path, bytes, create, symlinkPolicy)

    override fun appendBytesAtomically(
        path: Path,
        bytes: ByteArray,
        create: Boolean,
        followSymlinks: Boolean,
        rejectSymlinksInPath: Boolean,
    ): Int = Filesystem.appendBytesAtomically(path, bytes, create, followSymlinks, rejectSymlinksInPath)

    override fun copy(
        source: Path,
        target: Path,
        options: CopyOptions,
    ): Long = Filesystem.copy(source, target, options)

    override fun copyResult(
        source: Path,
        target: Path,
        options: CopyOptions,
    ): CopyResult = Filesystem.copyResult(source, target, options)

    override fun copySparse(
        source: Path,
        target: Path,
        options: CopyOptions,
    ): Long = Filesystem.copySparse(source, target, options)

    override fun copySparseResult(
        source: Path,
        target: Path,
        options: CopyOptions,
    ): CopyResult = Filesystem.copySparseResult(source, target, options)

    override fun cloneOrCopy(
        source: Path,
        target: Path,
        options: CopyOptions,
    ): Long = Filesystem.cloneOrCopy(source, target, options)

    override fun cloneOrCopyResult(
        source: Path,
        target: Path,
        options: CopyOptions,
    ): CopyResult = Filesystem.cloneOrCopyResult(source, target, options)

    override fun copy(
        source: Path,
        target: Path,
        replaceExisting: Boolean,
        sourceSymlinkPolicy: CopySourceSymlinkPolicy,
        targetSymlinkPolicy: LookupSymlinkPolicy,
        createParentDirectories: Boolean,
        bufferSize: Int,
        specialFilePolicy: SpecialFilePolicy,
    ): Long =
        Filesystem.copy(
            source = source,
            target = target,
            replaceExisting = replaceExisting,
            sourceSymlinkPolicy = sourceSymlinkPolicy,
            targetSymlinkPolicy = targetSymlinkPolicy,
            createParentDirectories = createParentDirectories,
            bufferSize = bufferSize,
            specialFilePolicy = specialFilePolicy,
        )

    override fun copy(
        source: Path,
        target: Path,
        replaceExisting: Boolean,
        followSourceSymlinks: Boolean,
        followTargetSymlinks: Boolean,
        createParentDirectories: Boolean,
        bufferSize: Int,
        specialFilePolicy: SpecialFilePolicy,
    ): Long =
        Filesystem.copy(
            source,
            target,
            replaceExisting,
            followSourceSymlinks,
            followTargetSymlinks,
            createParentDirectories,
            bufferSize,
            specialFilePolicy,
        )

    override fun copyTree(
        source: Path,
        target: Path,
        options: TreeTransferOptions,
    ): TreeTransferResult = Filesystem.copyTree(source, target, options)

    override fun syncTree(
        source: Path,
        target: Path,
        options: TreeTransferOptions,
    ): TreeTransferResult = Filesystem.syncTree(source, target, options)

    override fun replaceTree(
        source: Path,
        target: Path,
        options: TreeTransferOptions,
    ): TreeTransferResult = Filesystem.replaceTree(source, target, options)

    override fun stat(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): FileMetadata = Filesystem.stat(path, symlinkPolicy)

    override fun statResult(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): StatResult = Filesystem.statResult(path, symlinkPolicy)

    override fun stat(
        path: Path,
        followSymlinks: Boolean,
    ): FileMetadata = Filesystem.stat(path, followSymlinks)

    override fun sameFile(
        first: Path,
        second: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): Boolean = Filesystem.sameFile(first, second, symlinkPolicy)

    override fun sameFile(
        first: Path,
        second: Path,
        followSymlinks: Boolean,
    ): Boolean = Filesystem.sameFile(first, second, followSymlinks)

    override fun exists(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): Boolean = Filesystem.exists(path, symlinkPolicy)

    override fun exists(
        path: Path,
        followSymlinks: Boolean,
    ): Boolean = Filesystem.exists(path, followSymlinks)

    override fun stamp(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): FileStamp = Filesystem.stamp(path, symlinkPolicy)

    override fun stamp(
        path: Path,
        followSymlinks: Boolean,
    ): FileStamp = Filesystem.stamp(path, followSymlinks)

    override fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.setTimestamps(path, update, symlinkPolicy)
    }

    override fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        followSymlinks: Boolean,
    ) {
        Filesystem.setTimestamps(path, update, followSymlinks)
    }

    override fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.setPosixPermissions(path, permissions, symlinkPolicy)
    }

    override fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        followSymlinks: Boolean,
    ) {
        Filesystem.setPosixPermissions(path, permissions, followSymlinks)
    }

    override fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.setDosAttributes(path, attributes, symlinkPolicy)
    }

    override fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        followSymlinks: Boolean,
    ) {
        Filesystem.setDosAttributes(path, attributes, followSymlinks)
    }

    override fun setOwner(
        path: Path,
        owner: FileOwner,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.setOwner(path, owner, symlinkPolicy)
    }

    override fun setOwner(
        path: Path,
        owner: FileOwner,
        followSymlinks: Boolean,
    ) {
        Filesystem.setOwner(path, owner, followSymlinks)
    }

    override fun setGroup(
        path: Path,
        group: FileGroup,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.setGroup(path, group, symlinkPolicy)
    }

    override fun setGroup(
        path: Path,
        group: FileGroup,
        followSymlinks: Boolean,
    ) {
        Filesystem.setGroup(path, group, followSymlinks)
    }

    override fun acl(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): FileAcl = Filesystem.acl(path, symlinkPolicy)

    override fun acl(
        path: Path,
        followSymlinks: Boolean,
    ): FileAcl = Filesystem.acl(path, followSymlinks)

    override fun setAcl(
        path: Path,
        acl: FileAcl,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.setAcl(path, acl, symlinkPolicy)
    }

    override fun setAcl(
        path: Path,
        acl: FileAcl,
        followSymlinks: Boolean,
    ) {
        Filesystem.setAcl(path, acl, followSymlinks)
    }

    override fun listExtendedAttributes(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): List<ExtendedAttributeName> = Filesystem.listExtendedAttributes(path, symlinkPolicy)

    override fun listExtendedAttributes(
        path: Path,
        followSymlinks: Boolean,
    ): List<ExtendedAttributeName> = Filesystem.listExtendedAttributes(path, followSymlinks)

    override fun readExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): ByteArray? = Filesystem.readExtendedAttribute(path, name, symlinkPolicy)

    override fun readExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        followSymlinks: Boolean,
    ): ByteArray? = Filesystem.readExtendedAttribute(path, name, followSymlinks)

    override fun writeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        value: ByteArray,
        mode: ExtendedAttributeWriteMode,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.writeExtendedAttribute(path, name, value, mode, symlinkPolicy)
    }

    override fun writeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        value: ByteArray,
        mode: ExtendedAttributeWriteMode,
        followSymlinks: Boolean,
    ) {
        Filesystem.writeExtendedAttribute(path, name, value, mode, followSymlinks)
    }

    override fun removeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        ignoreMissing: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.removeExtendedAttribute(path, name, ignoreMissing, symlinkPolicy)
    }

    override fun removeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        ignoreMissing: Boolean,
        followSymlinks: Boolean,
    ) {
        Filesystem.removeExtendedAttribute(path, name, ignoreMissing, followSymlinks)
    }

    override fun windowsSecurityDescriptor(
        path: Path,
        symlinkPolicy: LookupSymlinkPolicy,
    ): WindowsSecurityDescriptor = Filesystem.windowsSecurityDescriptor(path, symlinkPolicy)

    override fun windowsSecurityDescriptor(
        path: Path,
        followSymlinks: Boolean,
    ): WindowsSecurityDescriptor = Filesystem.windowsSecurityDescriptor(path, followSymlinks)

    override fun setWindowsSecurityDescriptor(
        path: Path,
        descriptor: WindowsSecurityDescriptor,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.setWindowsSecurityDescriptor(path, descriptor, symlinkPolicy)
    }

    override fun setWindowsSecurityDescriptor(
        path: Path,
        descriptor: WindowsSecurityDescriptor,
        followSymlinks: Boolean,
    ) {
        Filesystem.setWindowsSecurityDescriptor(path, descriptor, followSymlinks)
    }

    override fun setPosixFileFlags(
        path: Path,
        flags: PosixFileFlags,
        symlinkPolicy: LookupSymlinkPolicy,
    ) {
        Filesystem.setPosixFileFlags(path, flags, symlinkPolicy)
    }

    override fun setPosixFileFlags(
        path: Path,
        flags: PosixFileFlags,
        followSymlinks: Boolean,
    ) {
        Filesystem.setPosixFileFlags(path, flags, followSymlinks)
    }

    override fun createDirectory(
        path: Path,
        creationAttributes: CreationAttributes,
        symlinkPolicy: EntryPathSymlinkPolicy,
    ) {
        Filesystem.createDirectory(path, creationAttributes, symlinkPolicy)
    }

    override fun createDirectories(
        path: Path,
        creationAttributes: CreationAttributes,
        symlinkPolicy: EntryPathSymlinkPolicy,
    ) {
        Filesystem.createDirectories(path, creationAttributes, symlinkPolicy)
    }

    override fun listEach(
        path: Path,
        options: ListOptions,
        visitor: (Path) -> Unit,
    ) {
        Filesystem.listEach(path, options, visitor)
    }

    override fun listEntriesEach(
        path: Path,
        options: ListOptions,
        visitor: (DirectoryEntry) -> Unit,
    ) {
        Filesystem.listEntriesEach(path, options, visitor)
    }

    override fun listEntries(
        path: Path,
        options: ListOptions,
    ): List<DirectoryEntry> = Filesystem.listEntries(path, options)

    override fun listEntriesSorted(
        path: Path,
        options: ListOptions,
    ): List<DirectoryEntry> = Filesystem.listEntriesSorted(path, options)

    override fun list(
        path: Path,
        options: ListOptions,
    ): List<Path> = Filesystem.list(path, options)

    override fun listSorted(
        path: Path,
        options: ListOptions,
    ): List<Path> = Filesystem.listSorted(path, options)

    override fun walkSequence(
        path: Path,
        options: TraversalOptions,
    ): Sequence<Path> = Filesystem.walkSequence(path, options)

    override fun walkEntriesSequence(
        path: Path,
        options: TraversalOptions,
    ): Sequence<WalkEntry> = Filesystem.walkEntriesSequence(path, options)

    override fun walk(
        path: Path,
        options: TraversalOptions,
    ): List<Path> = Filesystem.walk(path, options)

    override fun walkEntries(
        path: Path,
        options: TraversalOptions,
    ): List<WalkEntry> = Filesystem.walkEntries(path, options)

    override fun delete(
        path: Path,
        recursive: Boolean,
        ignoreMissing: Boolean,
        allowDeleteRoot: Boolean,
    ) {
        Filesystem.delete(path, recursive, ignoreMissing, allowDeleteRoot)
    }

    override fun delete(
        path: Path,
        options: DeleteOptions,
    ) {
        Filesystem.delete(path, options)
    }

    override fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
    ): Path = Filesystem.createTempFile(directory, prefix, suffix)

    override fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path = Filesystem.createTempFile(directory, prefix, suffix, creationAttributes)

    override fun createTempDirectory(
        prefix: String,
        suffix: String,
    ): Path = Filesystem.createTempDirectory(prefix, suffix)

    override fun createTempDirectory(
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path = Filesystem.createTempDirectory(prefix, suffix, creationAttributes)

    override fun createTempDirectory(
        directory: Path,
        prefix: String,
        suffix: String,
    ): Path = Filesystem.createTempDirectory(directory, prefix, suffix)

    override fun createTempDirectory(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path = Filesystem.createTempDirectory(directory, prefix, suffix, creationAttributes)

    override fun createSymbolicLink(
        link: Path,
        target: Path,
        targetIsDirectory: Boolean?,
        linkSymlinkPolicy: EntryPathSymlinkPolicy,
    ) {
        Filesystem.createSymbolicLink(link, target, targetIsDirectory, linkSymlinkPolicy)
    }

    override fun readLinkInfo(
        path: Path,
        symlinkPolicy: EntryPathSymlinkPolicy,
    ): LinkInfo = Filesystem.readLinkInfo(path, symlinkPolicy)

    override fun readLink(
        path: Path,
        symlinkPolicy: EntryPathSymlinkPolicy,
    ): Path = Filesystem.readLink(path, symlinkPolicy)

    override fun createHardLink(
        link: Path,
        existing: Path,
        linkSymlinkPolicy: EntryPathSymlinkPolicy,
        existingSymlinkPolicy: EntryPathSymlinkPolicy,
    ) {
        Filesystem.createHardLink(link, existing, linkSymlinkPolicy, existingSymlinkPolicy)
    }

    override fun requireNoSymlinksInPath(
        path: Path,
        allowMissingLeaf: Boolean,
    ) {
        Filesystem.requireNoSymlinksInPath(path, allowMissingLeaf)
    }

    override fun move(
        source: Path,
        target: Path,
        replaceExisting: Boolean,
        atomic: Boolean,
        sourceSymlinkPolicy: EntryPathSymlinkPolicy,
        targetSymlinkPolicy: EntryPathSymlinkPolicy,
    ) {
        Filesystem.move(source, target, replaceExisting, atomic, sourceSymlinkPolicy, targetSymlinkPolicy)
    }

    override fun syncDirectory(
        path: Path,
        symlinkPolicy: EntryPathSymlinkPolicy,
    ) {
        Filesystem.syncDirectory(path, symlinkPolicy)
    }

    override fun atomicReplace(
        target: Path,
        options: ReplaceOptions,
        writer: (FileHandle) -> Unit,
    ) {
        Filesystem.atomicReplace(target, options, writer)
    }

    override fun atomicReplace(
        target: Path,
        options: ReplaceOptions,
        writer: (FileHandle, Path) -> Unit,
    ) {
        Filesystem.atomicReplace(target, options, writer)
    }

    override fun atomicReplaceResult(
        target: Path,
        options: ReplaceOptions,
        writer: (FileHandle) -> Unit,
    ): AtomicReplaceResult = Filesystem.atomicReplaceResult(target, options, writer)

    override fun atomicReplaceResult(
        target: Path,
        options: ReplaceOptions,
        writer: (FileHandle, Path) -> Unit,
    ): AtomicReplaceResult = Filesystem.atomicReplaceResult(target, options, writer)

    override fun atomicReplaceBytes(
        target: Path,
        bytes: ByteArray,
        options: ReplaceOptions,
    ) {
        Filesystem.atomicReplaceBytes(target, bytes, options)
    }

    override fun atomicReplaceBytesResult(
        target: Path,
        bytes: ByteArray,
        options: ReplaceOptions,
    ): AtomicReplaceResult = Filesystem.atomicReplaceBytesResult(target, bytes, options)
}

inline fun <T : OpenFileHandle, R> T.use(block: (T) -> R): R {
    return useAndClose(close = ::close) {
        block(this)
    }
}

inline fun <T : DirectoryHandle, R> T.use(block: (T) -> R): R {
    return useAndClose(close = ::close) {
        block(this)
    }
}

inline fun <T : RootHandle, R> T.use(block: (T) -> R): R {
    return useAndClose(close = ::close) {
        block(this)
    }
}

fun DirectoryHandle.requireAnchored(operation: String = "require-anchored-directory"): DirectoryHandle {
    if (semantics.isAnchored) {
        return this
    }
    throw FilesystemException(
        "Directory handle for $path is not anchored; semantics=$semantics",
        path = path,
        code = FilesystemErrorCode.UNSUPPORTED,
        operationKind = FilesystemOperation.OPEN_DIRECTORY,
        operationDetail = operation,
    )
}

inline fun <T : FileRangeLock, R> T.use(block: (T) -> R): R {
    return useAndClose(close = ::close) {
        block(this)
    }
}

inline fun <T : ReadableMemoryMappedRegion, R> T.use(block: (T) -> R): R {
    return useAndClose(close = ::close) {
        block(this)
    }
}

internal class DefaultAppendingFileHandle(
    private val delegate: WritableFileHandle,
) : AppendingFileHandle {
    override val path: Path
        get() = delegate.path

    override fun size(): Long = delegate.size()

    override fun append(
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Long {
        requireSlice(
            arraySize = source.size,
            sliceOffset = sourceOffset,
            byteCount = byteCount,
        )
        val offset = delegate.size()
        delegate.writeFullyAt(offset, source, sourceOffset, byteCount)
        return offset
    }

    override fun sync(mode: SyncMode) {
        delegate.sync(mode)
    }

    override fun close() {
        delegate.close()
    }
}

internal interface AtomicReplaceTempFile : FileHandle {
    val namespacePathOrNull: Path?
        get() = path

    fun verifyPathStillMatches()

    fun publishToTarget(
        target: Path,
        capability: CapabilityGuarantee,
        fallback: AtomicMoveFallback,
        move: (Path, Path, Boolean, Boolean) -> Unit,
    ): AtomicReplaceResult {
        val source = checkNotNull(namespacePathOrNull) {
            "Atomic replace temp file for $path does not have a visible namespace path to publish"
        }
        return performAtomicReplaceMove(
            source = source,
            target = target,
            capability = capability,
            fallback = fallback,
            move = move,
        )
    }

    fun cleanupAfterFailure(delete: (Path, Boolean, Boolean) -> Unit) {
        val cleanupPath = namespacePathOrNull ?: return
        verifyPathStillMatches()
        delete(cleanupPath, false, true)
    }
}

internal fun preserveCopiedFileMetadata(
    source: Path,
    sourceHandle: ReadableFileHandle?,
    sourceMetadataSnapshot: FileMetadata?,
    target: Path,
    targetHandle: WritableFileHandle,
    followSourceSymlinks: Boolean,
    followTargetSymlinks: Boolean,
    preservation: MetadataPreservationProfile,
    copyFileMetadataToOpenHandle:
        (
            Path,
            ReadableFileHandle?,
            Path,
            WritableFileHandle,
            Boolean,
            FileMetadata?,
            MetadataPreservationProfile,
        ) -> MetadataPreservationProfile? = PlatformFilesystem::copyFileMetadataToOpenHandle,
    copyFileMetadataByPath:
        (
            Path,
            Path,
            Boolean,
            Boolean,
            FileMetadata?,
            MetadataPreservationProfile,
        ) -> MetadataPreservationProfile = PlatformFilesystem::copyFileMetadata,
): MetadataPreservationResult {
    if (preservation.isEmpty) {
        return MetadataPreservationResult.NONE
    }
    val appliedByHandle =
        copyFileMetadataToOpenHandle(
            source,
            sourceHandle,
            target,
            targetHandle,
            followSourceSymlinks,
            sourceMetadataSnapshot,
            preservation,
        )
    if (appliedByHandle != null) {
        return MetadataPreservationResult(
            requested = preservation,
            applied = appliedByHandle.intersect(preservation),
        )
    }
    return MetadataPreservationResult(
        requested = preservation,
        applied =
            copyFileMetadataByPath(
                source,
                target,
                followSourceSymlinks,
                followTargetSymlinks,
                sourceMetadataSnapshot,
                preservation,
            ).intersect(preservation),
    )
}

internal fun preserveAtomicReplaceTempMetadata(
    source: Path,
    sourceMetadataSnapshot: FileMetadata?,
    targetTemp: AtomicReplaceTempFile,
    targetHandle: WritableFileHandle,
    preservation: MetadataPreservationProfile,
    copyFileMetadataToOpenHandle:
        (
            Path,
            ReadableFileHandle?,
            Path,
            WritableFileHandle,
            Boolean,
            FileMetadata?,
            MetadataPreservationProfile,
        ) -> MetadataPreservationProfile? = PlatformFilesystem::copyFileMetadataToOpenHandle,
    copyFileMetadataByPath:
        (
            Path,
            Path,
            Boolean,
            Boolean,
            FileMetadata?,
            MetadataPreservationProfile,
        ) -> MetadataPreservationProfile = PlatformFilesystem::copyFileMetadata,
): MetadataPreservationResult {
    if (preservation.isEmpty) {
        return MetadataPreservationResult.NONE
    }
    val appliedByHandle =
        copyFileMetadataToOpenHandle(
            source,
            null,
            targetTemp.path,
            targetHandle,
            false,
            sourceMetadataSnapshot,
            preservation,
        )
    if (appliedByHandle != null) {
        return MetadataPreservationResult(
            requested = preservation,
            applied = appliedByHandle.intersect(preservation),
        )
    }
    val targetPath = targetTemp.namespacePathOrNull
    if (targetPath == null) {
        return MetadataPreservationResult(
            requested = preservation,
            applied = MetadataPreservationProfile.NONE,
        )
    }
    return MetadataPreservationResult(
        requested = preservation,
        applied =
            copyFileMetadataByPath(
                source,
                targetPath,
                false,
                true,
                sourceMetadataSnapshot,
                preservation,
            ).intersect(preservation),
    )
}

internal fun <T : DirectoryHandle> requireAnchoredDirectoryHandle(
    handle: T,
    path: Path,
    operation: OperationTag,
): T {
    if (handle.semantics.isAnchored) {
        return handle
    }

    var closeFailure: Throwable? = null
    try {
        handle.close()
    } catch (t: Throwable) {
        closeFailure = t
    }

    val error =
        FilesystemException(
            "Anchored directory handles are unavailable for $path; semantics=${handle.semantics}",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = operation,
        )
    closeFailure?.let(error::addSuppressed)
    throw error
}

internal fun <T : RootHandle> requireAnchoredRootHandle(
    handle: T,
    path: Path,
    operation: OperationTag,
): T {
    if (handle.semantics.isAnchored) {
        return handle
    }

    var closeFailure: Throwable? = null
    try {
        handle.close()
    } catch (t: Throwable) {
        closeFailure = t
    }

    val error =
        FilesystemException(
            "Anchored root handles are unavailable for $path; semantics=${handle.semantics}",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = operation,
        )
    closeFailure?.let(error::addSuppressed)
    throw error
}

private class DirectoryRootHandle(
    val directory: DirectoryHandle,
    private val closeDirectoryOnClose: Boolean = true,
) : RootHandle {
    override val path: Path
        get() = directory.path

    override val semantics: DirectoryHandleSemantics
        get() = directory.semantics

    override fun listEach(visitor: (EntryName) -> Unit) {
        directory.listEach(visitor)
    }

    override fun listEntriesEach(visitor: (DirectoryEntry) -> Unit) {
        directory.listEntriesEach(visitor)
    }

    override fun stat(
        path: RelativePath,
        resolutionPolicy: ResolutionPolicy,
    ): FileMetadata =
        if (path.isEmpty) {
            directory.rootHandleMetadata()
        } else {
            withResolvedParentDirectory(directory, path, resolutionPolicy) { parent, leaf ->
                parent.stat(leaf, resolutionPolicy.leafSymlinkPolicy)
            }
        }

    override fun open(
        path: RelativePath,
        request: OpenRequest,
    ): OpenFileHandle {
        val resolutionPolicy = request.symlinkPolicy.toResolutionPolicy()
        if (path.isEmpty) {
            throw rootHandleDirectoryOpenError(directory.path)
        }
        return withResolvedParentDirectory(directory, path, resolutionPolicy) { parent, leaf ->
            parent.open(
                leaf,
                request.copy(symlinkPolicy = resolutionPolicy.leafSymlinkPolicy),
            )
        }
    }

    override fun openReadOnly(
        path: RelativePath,
        resolutionPolicy: ResolutionPolicy,
    ): ReadableFileHandle =
        if (path.isEmpty) {
            throw rootHandleDirectoryOpenError(directory.path)
        } else {
            withResolvedParentDirectory(directory, path, resolutionPolicy) { parent, leaf ->
                parent.openReadOnly(leaf, resolutionPolicy.leafSymlinkPolicy)
            }
        }

    override fun openReadWrite(
        path: RelativePath,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        resolutionPolicy: ResolutionPolicy,
    ): FileHandle =
        if (path.isEmpty) {
            throw rootHandleDirectoryOpenError(directory.path)
        } else {
            withResolvedParentDirectory(directory, path, resolutionPolicy) { parent, leaf ->
                parent.openReadWrite(
                    leaf,
                    create = create,
                    createNew = createNew,
                    truncateExisting = truncateExisting,
                    symlinkPolicy = resolutionPolicy.leafSymlinkPolicy,
                )
            }
        }

    override fun openWriteOnly(
        path: RelativePath,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        resolutionPolicy: ResolutionPolicy,
    ): WritableFileHandle =
        if (path.isEmpty) {
            throw rootHandleDirectoryOpenError(directory.path)
        } else {
            withResolvedParentDirectory(directory, path, resolutionPolicy) { parent, leaf ->
                parent.openWriteOnly(
                    leaf,
                    create = create,
                    createNew = createNew,
                    truncateExisting = truncateExisting,
                    symlinkPolicy = resolutionPolicy.leafSymlinkPolicy,
                )
            }
        }

    override fun openDirectory(
        path: RelativePath,
        resolutionPolicy: ResolutionPolicy,
    ): RootHandle =
        if (path.isEmpty) {
            DirectoryRootHandle(directory, closeDirectoryOnClose = false)
        } else {
            openResolvedRelativeDirectory(
                directory = directory,
                segments = path.segments,
                intermediatePolicy = resolutionPolicy.intermediateDirectorySymlinkPolicy,
                finalPolicy = resolutionPolicy.leafSymlinkPolicy,
                label = "path",
            ).asRoot()
        }

    override fun createDirectory(path: RelativePath) {
        requireRootHandleLeafPath(path, directory.path, operation = FilesystemOperation.MKDIR.tag())
        withResolvedParentDirectory(directory, path, ROOT_HANDLE_MUTATION_RESOLUTION_POLICY) { parent, leaf ->
            parent.createDirectory(leaf)
        }
    }

    override fun createDirectories(path: RelativePath) {
        createRootHandleDirectories(directory, path)
    }

    override fun delete(
        path: RelativePath,
        ignoreMissing: Boolean,
    ) {
        requireRootHandleLeafPath(path, directory.path, operation = FilesystemOperation.DELETE.tag())
        if (ignoreMissing && !exists(path, resolutionPolicy = ROOT_HANDLE_MUTATION_RESOLUTION_POLICY)) {
            return
        }
        withResolvedParentDirectory(directory, path, ROOT_HANDLE_MUTATION_RESOLUTION_POLICY) { parent, leaf ->
            parent.delete(leaf, ignoreMissing = ignoreMissing)
        }
    }

    override fun move(
        source: RelativePath,
        targetRoot: RootHandle,
        target: RelativePath,
        replaceExisting: Boolean,
        atomic: Boolean,
    ) {
        requireRootHandleLeafPath(source, directory.path, operation = FilesystemOperation.RENAME.tag("move"))
        requireRootHandleLeafPath(target, targetRoot.path, operation = FilesystemOperation.RENAME.tag("move"))
        val targetDirectory = requireDirectoryBackedRootHandle(targetRoot, operation = FilesystemOperation.RENAME.tag("move"))
        withResolvedParentDirectory(directory, source, ROOT_HANDLE_MUTATION_RESOLUTION_POLICY) { sourceParent, sourceLeaf ->
            withResolvedParentDirectory(targetDirectory, target, ROOT_HANDLE_MUTATION_RESOLUTION_POLICY) { targetParent, targetLeaf ->
                sourceParent.move(
                    sourceLeaf,
                    targetDirectory = targetParent,
                    targetName = targetLeaf,
                    replaceExisting = replaceExisting,
                    atomic = atomic,
                )
            }
        }
    }

    override fun createHardLink(
        link: RelativePath,
        existingRoot: RootHandle,
        existing: RelativePath,
    ) {
        requireRootHandleLeafPath(link, directory.path, operation = FilesystemOperation.HARDLINK.tag("link"))
        requireRootHandleLeafPath(existing, existingRoot.path, operation = FilesystemOperation.HARDLINK.tag("link"))
        val existingDirectory = requireDirectoryBackedRootHandle(existingRoot, operation = FilesystemOperation.HARDLINK.tag("link"))
        withResolvedParentDirectory(directory, link, ROOT_HANDLE_MUTATION_RESOLUTION_POLICY) { linkParent, linkLeaf ->
            withResolvedParentDirectory(existingDirectory, existing, ROOT_HANDLE_MUTATION_RESOLUTION_POLICY) { existingParent, existingLeaf ->
                linkParent.createHardLink(
                    name = linkLeaf,
                    existingDirectory = existingParent,
                    existingName = existingLeaf,
                )
            }
        }
    }

    override fun createSymbolicLink(
        link: RelativePath,
        target: Path,
        targetIsDirectory: Boolean?,
    ) {
        requireRootHandleLeafPath(link, directory.path, operation = FilesystemOperation.SYMLINK.tag())
        withResolvedParentDirectory(directory, link, ROOT_HANDLE_MUTATION_RESOLUTION_POLICY) { parent, leaf ->
            parent.createSymbolicLink(leaf, target, targetIsDirectory)
        }
    }

    override fun readLink(path: RelativePath): Path {
        requireRootHandleLeafPath(path, directory.path, operation = FilesystemOperation.READLINK.tag())
        return withResolvedParentDirectory(directory, path, ROOT_HANDLE_MUTATION_RESOLUTION_POLICY) { parent, leaf ->
            parent.readLink(leaf)
        }
    }

    override fun close() {
        if (closeDirectoryOnClose) {
            directory.close()
        }
    }
}

private val ROOT_HANDLE_MUTATION_RESOLUTION_POLICY: ResolutionPolicy = ResolutionPolicy.NoFollowFinal

private fun requireRootHandleLeafPath(
    path: RelativePath,
    rootPath: Path,
    operation: OperationTag,
) {
    if (!path.isEmpty) {
        return
    }
    throw FilesystemException(
        "Relative path must not be empty for $operation under $rootPath",
        path = rootPath,
        code = FilesystemErrorCode.INVALID_ARGUMENT,
        operation = operation,
    )
}

private fun requireDirectoryBackedRootHandle(
    root: RootHandle,
    operation: OperationTag,
): DirectoryHandle =
    when (root) {
        is DirectoryRootHandle -> root.directory
        else ->
            throw FilesystemException(
                "Root handle for ${root.path} does not expose directory-backed relative $operation operations",
                path = root.path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = operation,
            )
    }

private fun createRootHandleDirectories(
    directory: DirectoryHandle,
    path: RelativePath,
) {
    if (path.isEmpty) {
        return
    }
    var current = directory
    var currentOwned = false
    try {
        path.segments.forEach { segment ->
            val name = EntryName.parse(segment)
            val childPath = directoryEntryPath(current.path, name)
            val metadata = current.statResult(name, LookupSymlinkPolicy.NoFollowFinal)
            when {
                metadata.metadataOrNull?.isDirectory == true -> Unit
                metadata.exists ->
                    throw FilesystemException(
                        "Path already exists and is not a directory: $childPath",
                        path = childPath,
                        code = FilesystemErrorCode.ALREADY_EXISTS,
                        operation = FilesystemOperation.MKDIR.tag("mkdirs"),
                    )
                else -> current.createDirectory(name)
            }
            val next = current.openDirectory(name, LookupSymlinkPolicy.NoFollowFinal)
            if (currentOwned) {
                current.close()
            }
            current = next
            currentOwned = true
        }
    } finally {
        if (currentOwned) {
            runCatching { current.close() }
        }
    }
}

private fun DirectoryHandle.rootHandleMetadata(): FileMetadata =
    when (this) {
        is SelfStatDirectoryHandle -> statSelf()
        else -> Filesystem.stat(path)
    }

private fun rootHandleDirectoryOpenError(path: Path): FilesystemException =
    FilesystemException(
        "Path is a directory: $path",
        path = path,
        code = FilesystemErrorCode.IS_DIRECTORY,
        operation = FilesystemOperation.OPEN.tag(),
    )

private inline fun <T> withResolvedParentDirectory(
    directory: DirectoryHandle,
    path: RelativePath,
    resolutionPolicy: ResolutionPolicy,
    block: (DirectoryHandle, EntryName) -> T,
): T {
    require(!path.isEmpty) {
        "path must not be empty"
    }
    val segments = path.segments
    val leaf = EntryName.parse(segments.last())
    if (segments.size == 1) {
        return block(directory, leaf)
    }
    val parentHandle =
        openResolvedRelativeDirectory(
            directory = directory,
            segments = segments.subList(0, segments.lastIndex),
            intermediatePolicy = resolutionPolicy.intermediateDirectorySymlinkPolicy,
            finalPolicy = resolutionPolicy.intermediateDirectorySymlinkPolicy,
            label = "path parent",
        )
    return parentHandle.use {
        block(it, leaf)
    }
}

private fun openResolvedRelativeDirectory(
    directory: DirectoryHandle,
    segments: List<String>,
    intermediatePolicy: LookupSymlinkPolicy,
    finalPolicy: LookupSymlinkPolicy,
    label: String,
): DirectoryHandle {
    require(segments.isNotEmpty()) {
        "$label must not be empty"
    }
    var current = directory
    var currentOwned = false
    try {
        segments.forEachIndexed { index, segment ->
            val policy =
                if (index == segments.lastIndex) {
                    finalPolicy
                } else {
                    intermediatePolicy
                }
            val next = current.openDirectory(EntryName.parse(segment), symlinkPolicy = policy)
            if (currentOwned) {
                current.close()
            }
            current = next
            currentOwned = true
        }
        return current
    } catch (t: Throwable) {
        if (currentOwned) {
            runCatching { current.close() }
        }
        throw t
    }
}

fun RootHandle.requireAnchored(operation: String = "require-anchored-root"): RootHandle {
    if (semantics.isAnchored) {
        return this
    }
    throw FilesystemException(
        "Root handle for $path is not anchored; semantics=$semantics",
        path = path,
        code = FilesystemErrorCode.UNSUPPORTED,
        operationKind = FilesystemOperation.OPEN_DIRECTORY,
        operationDetail = operation,
    )
}

fun DirectoryHandle.asRoot(): RootHandle = DirectoryRootHandle(this)

internal fun atomicReplaceImpl(
    target: Path,
    options: ReplaceOptions,
    capabilities: () -> FilesystemCapabilities,
    stat: (Path, Boolean) -> FileMetadata = Filesystem::stat,
    createDirectories: (Path) -> Unit,
    createTempFile: (Path, String, String) -> AtomicReplaceTempFile,
    copyFileMetadataToOpenHandle:
        (
            Path,
            ReadableFileHandle?,
            Path,
            WritableFileHandle,
            Boolean,
            FileMetadata?,
            MetadataPreservationProfile,
        ) -> MetadataPreservationProfile? = PlatformFilesystem::copyFileMetadataToOpenHandle,
    copyFileMetadata: (Path, Path, Boolean, Boolean, FileMetadata?, MetadataPreservationProfile) -> MetadataPreservationProfile =
        PlatformFilesystem::copyFileMetadata,
    move: (Path, Path, Boolean, Boolean) -> Unit,
    syncDirectory: (Path) -> Unit,
    delete: (Path, Boolean, Boolean) -> Unit,
    writer: (FileHandle, Path) -> Unit,
): AtomicReplaceResult =
    atomicReplaceImpl(
        target = target,
        options = options,
        capabilities = capabilities,
        stat = stat,
        createDirectories = createDirectories,
        createTempFile = createTempFile,
        copyFileMetadataToOpenHandle = copyFileMetadataToOpenHandle,
        copyFileMetadata = copyFileMetadata,
        move = move,
        syncDirectory = syncDirectory,
        delete = delete,
        writer = { handle -> writer(handle, handle.path) },
    )

internal fun atomicReplaceImpl(
    target: Path,
    options: ReplaceOptions,
    capabilities: () -> FilesystemCapabilities,
    stat: (Path, Boolean) -> FileMetadata = Filesystem::stat,
    createDirectories: (Path) -> Unit,
    createTempFile: (Path, String, String) -> AtomicReplaceTempFile,
    copyFileMetadataToOpenHandle:
        (
            Path,
            ReadableFileHandle?,
            Path,
            WritableFileHandle,
            Boolean,
            FileMetadata?,
            MetadataPreservationProfile,
        ) -> MetadataPreservationProfile? = PlatformFilesystem::copyFileMetadataToOpenHandle,
    copyFileMetadata: (Path, Path, Boolean, Boolean, FileMetadata?, MetadataPreservationProfile) -> MetadataPreservationProfile =
        PlatformFilesystem::copyFileMetadata,
    move: (Path, Path, Boolean, Boolean) -> Unit,
    syncDirectory: (Path) -> Unit,
    delete: (Path, Boolean, Boolean) -> Unit,
    writer: (FileHandle) -> Unit,
): AtomicReplaceResult =
    atomicReplaceImpl(
        target = target,
        options = options,
        capabilities = capabilities,
        stat = stat,
        createDirectories = createDirectories,
        createTempFile = { directory, prefix, suffix, _ ->
            createTempFile(directory, prefix, suffix)
        },
        copyFileMetadataToOpenHandle = copyFileMetadataToOpenHandle,
        copyFileMetadata = copyFileMetadata,
        move = move,
        syncDirectory = syncDirectory,
        delete = delete,
        writer = writer,
    )

internal fun atomicReplaceImpl(
    target: Path,
    options: ReplaceOptions,
    capabilities: () -> FilesystemCapabilities,
    stat: (Path, Boolean) -> FileMetadata = Filesystem::stat,
    createDirectories: (Path) -> Unit,
    createTempFile: (Path, String, String, CreationAttributes) -> AtomicReplaceTempFile,
    copyFileMetadataToOpenHandle:
        (
            Path,
            ReadableFileHandle?,
            Path,
            WritableFileHandle,
            Boolean,
            FileMetadata?,
            MetadataPreservationProfile,
        ) -> MetadataPreservationProfile? = PlatformFilesystem::copyFileMetadataToOpenHandle,
    copyFileMetadata: (Path, Path, Boolean, Boolean, FileMetadata?, MetadataPreservationProfile) -> MetadataPreservationProfile =
        PlatformFilesystem::copyFileMetadata,
    move: (Path, Path, Boolean, Boolean) -> Unit,
    syncDirectory: (Path) -> Unit,
    delete: (Path, Boolean, Boolean) -> Unit,
    writer: (FileHandle, Path) -> Unit,
): AtomicReplaceResult =
    atomicReplaceImpl(
        target = target,
        options = options,
        capabilities = capabilities,
        stat = stat,
        createDirectories = createDirectories,
        createTempFile = createTempFile,
        copyFileMetadataToOpenHandle = copyFileMetadataToOpenHandle,
        copyFileMetadata = copyFileMetadata,
        move = move,
        syncDirectory = syncDirectory,
        delete = delete,
        writer = { handle -> writer(handle, handle.path) },
    )

internal fun atomicReplaceImpl(
    target: Path,
    options: ReplaceOptions,
    capabilities: () -> FilesystemCapabilities,
    stat: (Path, Boolean) -> FileMetadata = Filesystem::stat,
    createDirectories: (Path) -> Unit,
    createTempFile: (Path, String, String, CreationAttributes) -> AtomicReplaceTempFile,
    copyFileMetadataToOpenHandle:
        (
            Path,
            ReadableFileHandle?,
            Path,
            WritableFileHandle,
            Boolean,
            FileMetadata?,
            MetadataPreservationProfile,
        ) -> MetadataPreservationProfile? = PlatformFilesystem::copyFileMetadataToOpenHandle,
    copyFileMetadata: (Path, Path, Boolean, Boolean, FileMetadata?, MetadataPreservationProfile) -> MetadataPreservationProfile =
        PlatformFilesystem::copyFileMetadata,
    move: (Path, Path, Boolean, Boolean) -> Unit,
    syncDirectory: (Path) -> Unit,
    delete: (Path, Boolean, Boolean) -> Unit,
    writer: (FileHandle) -> Unit,
): AtomicReplaceResult {
    val filesystemCapabilities = capabilities()
    val parent = defaultReplaceParent(target)
    val tempPrefix = defaultReplaceTempPrefix(target, options.tempPrefix)
    val metadataPreservation = options.effectiveMetadataPreservation
    validateTempNameFragment(tempPrefix, "tempPrefix")
    validateTempNameFragment(options.tempSuffix, "tempSuffix")
    validateAtomicReplaceRequirements(target, options, filesystemCapabilities)
    if (options.rejectSymlinksInTargetPath) {
        validateNoSymlinksInPath(
            path = target,
            missingPathPolicy =
                if (options.createParentDirectories) {
                    MissingPathPolicy.TAIL_ALLOWED
                } else {
                    MissingPathPolicy.LEAF_ONLY
                },
            operation = FilesystemOperation.ATOMIC_REPLACE.tag(),
            stat = stat,
        )
    }
    val createdDirectories =
        if (options.createParentDirectories) {
            pathWithParents(parent).filter { candidate -> !isRootPath(candidate) && !stat(candidate, true).exists }
        } else {
            emptyList()
        }
    if (options.createParentDirectories) {
        createDirectories(parent)
    }
    val existingTargetMetadata =
        if (metadataPreservation.isNotEmpty) {
            stat(target, false)
        } else {
            FileMetadata.missing(target)
    }
    val tempFile = createTempFile(parent, tempPrefix, options.tempSuffix, options.tempCreationAttributes)
    var metadataResult =
        if (metadataPreservation.isNotEmpty) {
            MetadataPreservationResult(
                requested = metadataPreservation,
                applied = MetadataPreservationProfile.NONE,
            )
        } else {
            MetadataPreservationResult.NONE
        }
    var failure: Throwable? = null
    var movedSuccessfully = false
    var replaceResult: AtomicReplaceResult? = null
    try {
        try {
            try {
                writer(tempFile)
                tempFile.verifyPathStillMatches()
                if (metadataPreservation.isNotEmpty && existingTargetMetadata.isRegularFile) {
                    metadataResult =
                        preserveAtomicReplaceTempMetadata(
                            source = target,
                            sourceMetadataSnapshot = existingTargetMetadata,
                            targetTemp = tempFile,
                            targetHandle = tempFile,
                            preservation = metadataPreservation,
                            copyFileMetadataToOpenHandle = copyFileMetadataToOpenHandle,
                            copyFileMetadataByPath = copyFileMetadata,
                        )
                }
                if (options.syncFile) {
                    tempFile.sync(options.fileSyncMode)
                }
                tempFile.verifyPathStillMatches()
            } catch (t: Throwable) {
                failure = t
                throw t
            }
        } catch (t: Throwable) {
            if (failure == null) {
                failure = t
            }
            throw t
        }

        replaceResult =
            tempFile.publishToTarget(
                target = target,
                capability = filesystemCapabilities.atomicReplace,
                fallback = options.atomicMoveFallback,
                move = move,
            ).copy(metadataPreservation = metadataResult)
        movedSuccessfully = true
        if (options.syncDirectory && filesystemCapabilities.directorySync.isAvailable) {
            directoriesToSyncForAtomicReplace(parent, createdDirectories)
                .forEach(syncDirectory)
        }
    } catch (t: Throwable) {
        if (failure == null) {
            failure = t
        }
        throw t
    } finally {
        try {
            tempFile.close()
        } catch (closeFailure: Throwable) {
            val primary = failure
            if (primary == null) {
                failure = closeFailure
                throw closeFailure
            }
            primary.addSuppressed(closeFailure)
        }
        if (!movedSuccessfully) {
            try {
                tempFile.cleanupAfterFailure(delete)
            } catch (cleanupFailure: Throwable) {
                val primary = failure
                if (primary == null) {
                    throw cleanupFailure
                }
                primary.addSuppressed(cleanupFailure)
            }
        }
    }
    return checkNotNull(replaceResult) {
        "atomicReplaceImpl completed without a move result for $target"
    }
}

internal fun performAtomicReplaceMove(
    source: Path,
    target: Path,
    capability: CapabilityGuarantee,
    fallback: AtomicMoveFallback,
    move: (Path, Path, Boolean, Boolean) -> Unit,
): AtomicReplaceResult {
    if (capability.isUnavailable) {
        if (fallback == AtomicMoveFallback.FAIL) {
            throw FilesystemException(
                "Atomic rename is unavailable for atomic replace: $source -> $target",
                path = source,
                targetPath = target,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = "rename-atomic",
            )
        }
        move(source, target, true, false)
        return AtomicReplaceResult(
            outcome = AtomicReplaceOutcome.NonAtomicDirect,
        )
    }

    try {
        move(source, target, true, true)
        return AtomicReplaceResult(
            outcome = AtomicReplaceOutcome.Atomic,
        )
    } catch (t: Throwable) {
        if (!isAtomicMoveUnsupported(t) || fallback == AtomicMoveFallback.FAIL) {
            throw t
        }
    }

    move(source, target, true, false)
    return AtomicReplaceResult(
        outcome = AtomicReplaceOutcome.NonAtomicFallback,
    )
}

private fun isAtomicMoveUnsupported(error: Throwable): Boolean =
    error is FilesystemException && error.code == FilesystemErrorCode.UNSUPPORTED

private fun directoriesToSyncForAtomicReplace(
    parent: Path,
    createdDirectories: List<Path>,
): List<Path> {
    if (createdDirectories.isEmpty()) {
        return listOf(parent)
    }

    val syncChain = ArrayList<Path>(createdDirectories.size + 1)
    val createdRootParent = parentOf(createdDirectories.first()) ?: Path(".")
    if (!isRootPath(createdDirectories.first()) || parentOf(createdDirectories.first()) != null) {
        syncChain += createdRootParent
    }
    syncChain.addAll(createdDirectories)
    if (syncChain.lastOrNull() != parent) {
        syncChain += parent
    }
    return syncChain
}

private fun validateAtomicReplaceRequirements(
    target: Path,
    options: ReplaceOptions,
    capabilities: FilesystemCapabilities,
) {
    if (options.requireAtomicMoveAttempt && capabilities.atomicReplace.isUnavailable) {
        throw FilesystemException(
            "Atomic rename attempt is unavailable for atomic replace: $target",
            path = target,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "rename-atomic",
        )
    }

    if (options.requireDirectorySyncAvailability && capabilities.directorySync.isUnavailable) {
        throw FilesystemException(
            "Directory sync is unavailable for atomic replace: $target",
            path = target,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "sync-directory",
        )
    }

    val requiredDurability = options.minimumReplaceDurability ?: return
    if (!capabilities.replaceDurability.satisfiesMinimum(requiredDurability)) {
        throw FilesystemException(
            "Replace durability ${capabilities.replaceDurability} is weaker than required $requiredDurability for $target",
            path = target,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = "atomic-replace",
        )
    }
}

private enum class CopyTransferStrategy {
    FAST_OR_BUFFERED,
    BUFFERED_ONLY,
    SPARSE_AWARE,
    CLONE_OR_FAST_OR_SPARSE,
}

private fun requireSupportedCopySourceEntry(
    source: Path,
    target: Path,
    metadata: FileMetadata,
    operation: String,
    specialFilePolicy: SpecialFilePolicy,
) {
    if (metadata.type.requiresExplicitSpecialFilePolicy && !specialFilePolicy.allowsStreaming) {
        throw FilesystemException(
            "$operation does not support streaming special filesystem entries unless CopyOptions.specialFilePolicy or TreeTransferOptions.specialFilePolicy is set to SpecialFilePolicy.STREAM_IF_EXPLICIT: $source -> $target",
            path = source,
            targetPath = target,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = operation,
        )
    }
}

private fun requireSupportedCopyTargetEntry(
    source: Path,
    target: Path,
    metadata: FileMetadata,
    operation: String,
    specialFilePolicy: SpecialFilePolicy,
) {
    if (metadata.exists && metadata.type.requiresExplicitSpecialFilePolicy && !specialFilePolicy.allowsStreaming) {
        throw FilesystemException(
            "$operation does not support writing through special filesystem entries unless CopyOptions.specialFilePolicy or TreeTransferOptions.specialFilePolicy is set to SpecialFilePolicy.STREAM_IF_EXPLICIT: $source -> $target",
            path = source,
            targetPath = target,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = operation,
        )
    }
}

private enum class TreeTransferMode(
    val operation: String,
) {
    COPY("copy-tree"),
    SYNC("sync-tree"),
    REPLACE("replace-tree"),
    ;

    val operationTag: OperationTag
        get() =
            when (this) {
                COPY -> FilesystemOperation.COPY_TREE.tag(operation)
                SYNC -> FilesystemOperation.SYNC_TREE.tag(operation)
                REPLACE -> FilesystemOperation.REPLACE_TREE.tag(operation)
            }
}

private fun treeTransfer(
    source: Path,
    target: Path,
    options: TreeTransferOptions,
    mode: TreeTransferMode,
): TreeTransferResult {
    val effectiveOptions = effectiveTreeTransferOptions(options, mode)
    require(effectiveOptions.bufferSize > 0) {
        "bufferSize must be > 0, got ${effectiveOptions.bufferSize}"
    }

    if (effectiveOptions.rejectSourceSymlinksInPath) {
        validateNoSymlinksInPath(source, MissingPathPolicy.NONE, operation = mode.operationTag)
    }
    if (effectiveOptions.rejectTargetSymlinksInPath) {
        validateNoSymlinksInPath(
            path = target,
            missingPathPolicy =
                if (effectiveOptions.createParentDirectories) {
                    MissingPathPolicy.TAIL_ALLOWED
                } else {
                    MissingPathPolicy.LEAF_ONLY
                },
            operation = mode.operationTag,
        )
    }

    val sourceMetadataNoFollow = Filesystem.stat(source, followSymlinks = false)
    if (!sourceMetadataNoFollow.exists) {
        throw FilesystemException(
            "Source path does not exist: $source",
            path = source,
            targetPath = target,
            code = FilesystemErrorCode.NOT_FOUND,
            operation = mode.operation,
        )
    }
    val copiesSourceLinkItself = effectiveOptions.copySourceLinksItself && sourceMetadataNoFollow.isSymbolicLink
    val sourceMetadataEffective =
        if (copiesSourceLinkItself) {
            sourceMetadataNoFollow
        } else {
            Filesystem.stat(source, followSymlinks = effectiveOptions.followSourceSymlinks)
        }
    if (!sourceMetadataEffective.exists) {
        throw FilesystemException(
            "Source path does not exist under the selected symlink policy: $source",
            path = source,
            targetPath = target,
            code = FilesystemErrorCode.NOT_FOUND,
            operation = mode.operation,
        )
    }
    if (!copiesSourceLinkItself) {
        requireSupportedCopySourceEntry(
            source = source,
            target = target,
            metadata = sourceMetadataEffective,
            operation = mode.operation,
            specialFilePolicy = effectiveOptions.specialFilePolicy,
        )
    }

    if (
        copyWouldTargetSameFile(
            source = source,
            target = target,
            followSourceSymlinks = if (copiesSourceLinkItself) false else effectiveOptions.followSourceSymlinks,
            followTargetSymlinks = effectiveOptions.followTargetSymlinks,
            stat = Filesystem::stat,
            sameFile = Filesystem::sameFile,
        )
    ) {
        throw FilesystemException(
            "tree source and target must differ: $source",
            path = source,
            targetPath = target,
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = mode.operation,
        )
    }
    if (sourceMetadataEffective.isDirectory) {
        val followSourceForOverlapCheck =
            treeTransferFollowSourceSymlinks(sourceMetadataNoFollow, effectiveOptions)
        if (
            pathsLexicallyOverlap(source, target) ||
            treeTransferWouldOverlapResolvedTargetAncestors(
                source = source,
                sourceMetadata = sourceMetadataEffective,
                target = target,
                followSourceSymlinks = followSourceForOverlapCheck,
                followTargetLeafSymlinks = effectiveOptions.followTargetSymlinks,
                stat = Filesystem::stat,
                sameFile = Filesystem::sameFile,
            )
        ) {
            throw FilesystemException(
                "tree source and target must not overlap: $source -> $target",
                path = source,
                targetPath = target,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = mode.operation,
            )
        }
    }

    if (effectiveOptions.createParentDirectories) {
        parentOf(target)?.let(Filesystem::createDirectories)
    }

    return when {
        copiesSourceLinkItself ->
            treeTransferLeaf(
                source = source,
                target = target,
                sourceMetadataNoFollow = sourceMetadataNoFollow,
                sourceMetadataEffective = sourceMetadataEffective,
                options = effectiveOptions,
                mode = mode,
            )
        sourceMetadataEffective.isDirectory ->
            treeTransferDirectory(
                source = source,
                target = target,
                sourceMetadataNoFollow = sourceMetadataNoFollow,
                sourceMetadataEffective = sourceMetadataEffective,
                options = effectiveOptions,
                mode = mode,
                ancestorDirectories = HashSet(),
            )
        else ->
            treeTransferLeaf(
                source = source,
                target = target,
                sourceMetadataNoFollow = sourceMetadataNoFollow,
                sourceMetadataEffective = sourceMetadataEffective,
                options = effectiveOptions,
                mode = mode,
            )
    }
}

private fun effectiveTreeTransferOptions(
    options: TreeTransferOptions,
    mode: TreeTransferMode,
): TreeTransferOptions =
    when (mode) {
        TreeTransferMode.COPY -> options
        TreeTransferMode.SYNC -> options.copy(replaceExisting = true, deleteExtraneous = false)
        TreeTransferMode.REPLACE -> options.copy(replaceExisting = true, deleteExtraneous = true)
    }

private fun treeTransferLeaf(
    source: Path,
    target: Path,
    sourceMetadataNoFollow: FileMetadata,
    sourceMetadataEffective: FileMetadata,
    options: TreeTransferOptions,
    mode: TreeTransferMode,
): TreeTransferResult {
    val sourceCopiesLinkItself = options.copySourceLinksItself && sourceMetadataNoFollow.isSymbolicLink
    if (!sourceCopiesLinkItself) {
        requireSupportedCopySourceEntry(
            source = source,
            target = target,
            metadata = sourceMetadataEffective,
            operation = mode.operation,
            specialFilePolicy = options.specialFilePolicy,
        )
    }
    val targetMetadataNoFollow = Filesystem.stat(target, followSymlinks = false)
    val targetMetadataEffective =
        if (options.followTargetSymlinks) {
            Filesystem.stat(target, followSymlinks = true)
        } else {
            targetMetadataNoFollow
        }

    if (
        targetMetadataEffective.exists &&
        copyWouldTargetSameFile(
            source = source,
            target = target,
            followSourceSymlinks = treeTransferFollowSourceSymlinks(sourceMetadataNoFollow, options),
            followTargetSymlinks = options.followTargetSymlinks,
            stat = Filesystem::stat,
            sameFile = Filesystem::sameFile,
        )
    ) {
        throw FilesystemException(
            "tree source and target must differ: $source",
            path = source,
            targetPath = target,
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = mode.operation,
        )
    }
    if (targetMetadataEffective.exists && !options.replaceExisting) {
        throw FilesystemException(
            "Target already exists: $target",
            path = target,
            code = FilesystemErrorCode.ALREADY_EXISTS,
            operation = mode.operation,
        )
    }

    var result = TreeTransferResult()
    var copyOptions = treeTransferCopyOptions(options)
    if (
        targetMetadataEffective.exists &&
        (
            targetMetadataNoFollow.isDirectory ||
                (!sourceCopiesLinkItself && targetMetadataEffective.type != EntryType.FILE)
        )
    ) {
        result += deleteTreeTransferEntry(target, options)
        result += TreeTransferResult(entriesReplaced = 1L)
        copyOptions = copyOptions.copy(replaceExisting = false)
    } else if (targetMetadataEffective.exists) {
        result += TreeTransferResult(entriesReplaced = 1L)
    }

    return result +
        treeTransferCopyResult(
            copyPathResult(
                source = source,
                target = target,
                options = copyOptions,
                transferStrategy = options.transferStrategy.toCopyTransferStrategy(),
            ),
        )
}

private enum class TreeDirectoryFramePhase {
    ENTER,
    EXIT,
}

private data class TreeDirectoryFrame(
    val source: Path,
    val target: Path,
    val sourceMetadataNoFollow: FileMetadata,
    val sourceMetadataEffective: FileMetadata,
    val phase: TreeDirectoryFramePhase = TreeDirectoryFramePhase.ENTER,
)

private fun treeTransferDirectory(
    source: Path,
    target: Path,
    sourceMetadataNoFollow: FileMetadata,
    sourceMetadataEffective: FileMetadata,
    options: TreeTransferOptions,
    mode: TreeTransferMode,
    ancestorDirectories: MutableSet<FileIdentity>,
): TreeTransferResult {
    var result = TreeTransferResult()
    val metadataPreservation = options.effectiveMetadataPreservation
    val pending = ArrayDeque<TreeDirectoryFrame>()
    pending.addLast(
        TreeDirectoryFrame(
            source = source,
            target = target,
            sourceMetadataNoFollow = sourceMetadataNoFollow,
            sourceMetadataEffective = sourceMetadataEffective,
        ),
    )

    while (pending.isNotEmpty()) {
        val frame = pending.removeLast()
        if (frame.phase == TreeDirectoryFramePhase.EXIT) {
            result +=
                treeTransferMetadataResult(
                    MetadataPreservationResult(
                        requested = metadataPreservation,
                        applied =
                            if (metadataPreservation.isNotEmpty) {
                                PlatformFilesystem.copyFileMetadata(
                                    source = frame.source,
                                    target = frame.target,
                                    followSourceSymlinks = treeTransferFollowSourceSymlinks(frame.sourceMetadataNoFollow, options),
                                    followTargetSymlinks = options.followTargetSymlinks,
                                    sourceMetadataSnapshot = frame.sourceMetadataEffective,
                                    preservation = metadataPreservation,
                                ).intersect(metadataPreservation)
                            } else {
                                MetadataPreservationProfile.NONE
                            },
                    ),
                )
            if (options.followSourceSymlinks) {
                frame.sourceMetadataEffective.fileIdentity?.let(ancestorDirectories::remove)
            }
            continue
        }

        val targetMetadataNoFollow = Filesystem.stat(frame.target, followSymlinks = false)
        val targetMetadataEffective =
            if (options.followTargetSymlinks) {
                Filesystem.stat(frame.target, followSymlinks = true)
            } else {
                targetMetadataNoFollow
            }

        if (
            targetMetadataEffective.exists &&
            copyWouldTargetSameFile(
                source = frame.source,
                target = frame.target,
                followSourceSymlinks = treeTransferFollowSourceSymlinks(frame.sourceMetadataNoFollow, options),
                followTargetSymlinks = options.followTargetSymlinks,
                stat = Filesystem::stat,
                sameFile = Filesystem::sameFile,
            )
        ) {
            throw FilesystemException(
                "tree source and target must differ: ${frame.source}",
                path = frame.source,
                targetPath = frame.target,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = mode.operation,
            )
        }

        when {
            targetMetadataEffective.exists && targetMetadataEffective.isDirectory -> Unit
            targetMetadataEffective.exists && !options.replaceExisting ->
                throw FilesystemException(
                    "Target already exists: ${frame.target}",
                    path = frame.target,
                    code = FilesystemErrorCode.ALREADY_EXISTS,
                    operation = mode.operation,
                )
            targetMetadataEffective.exists -> {
                result += deleteTreeTransferEntry(frame.target, options)
                result += TreeTransferResult(directoriesCreated = 1L, entriesReplaced = 1L)
                Filesystem.createDirectory(frame.target)
            }
            else -> {
                Filesystem.createDirectory(frame.target)
                result += TreeTransferResult(directoriesCreated = 1L)
            }
        }

        if (options.followSourceSymlinks) {
            val identity = frame.sourceMetadataEffective.fileIdentity
            if (identity != null) {
                if (!ancestorDirectories.add(identity)) {
                    throw FilesystemException(
                        "Detected directory cycle while transferring tree: ${frame.source}",
                        path = frame.source,
                        targetPath = frame.target,
                        code = FilesystemErrorCode.INVALID_ARGUMENT,
                        operation = mode.operation,
                    )
                }
            }
        }
        pending.addLast(frame.copy(phase = TreeDirectoryFramePhase.EXIT))

        val childDirectories = ArrayList<TreeDirectoryFrame>()
        val plannedTargetChildren = TreeTransferPlannedTargetChildren()
        for (sourceChild in Filesystem.list(frame.source, ListOptions(treeTransferListingSymlinkPolicy(options.sourceSymlinkPolicy)))) {
            val childName = fileNameOf(sourceChild)
            val childTarget = childOf(frame.target, childName)
            plannedTargetChildren.add(childName, childTarget)

            val sourceChildMetadataNoFollow = Filesystem.stat(sourceChild, followSymlinks = false)
            if (!sourceChildMetadataNoFollow.exists) {
                throw FilesystemException(
                    "Source entry disappeared during ${mode.operation}: $sourceChild",
                    path = sourceChild,
                    targetPath = childTarget,
                    code = FilesystemErrorCode.NOT_FOUND,
                    operation = mode.operation,
                )
            }
            val sourceChildCopiesLinkItself = options.copySourceLinksItself && sourceChildMetadataNoFollow.isSymbolicLink
            val sourceChildMetadataEffective =
                if (sourceChildCopiesLinkItself) {
                    sourceChildMetadataNoFollow
                } else {
                    Filesystem.stat(sourceChild, followSymlinks = options.followSourceSymlinks)
                }
            if (!sourceChildMetadataEffective.exists) {
                throw FilesystemException(
                    "Source entry disappeared under the selected symlink policy: $sourceChild",
                    path = sourceChild,
                    targetPath = childTarget,
                    code = FilesystemErrorCode.NOT_FOUND,
                    operation = mode.operation,
                )
            }

            when {
                sourceChildCopiesLinkItself ->
                    result +=
                        treeTransferLeaf(
                            source = sourceChild,
                            target = childTarget,
                            sourceMetadataNoFollow = sourceChildMetadataNoFollow,
                            sourceMetadataEffective = sourceChildMetadataEffective,
                            options = options,
                            mode = mode,
                        )
                sourceChildMetadataEffective.isDirectory ->
                    childDirectories +=
                        TreeDirectoryFrame(
                            source = sourceChild,
                            target = childTarget,
                            sourceMetadataNoFollow = sourceChildMetadataNoFollow,
                            sourceMetadataEffective = sourceChildMetadataEffective,
                        )
                else ->
                    result +=
                        treeTransferLeaf(
                            source = sourceChild,
                            target = childTarget,
                            sourceMetadataNoFollow = sourceChildMetadataNoFollow,
                            sourceMetadataEffective = sourceChildMetadataEffective,
                            options = options,
                            mode = mode,
                        )
            }
        }

        if (options.deleteExtraneous) {
            for (targetChild in Filesystem.list(frame.target, ListOptions(options.targetSymlinkPolicy))) {
                if (!plannedTargetChildren.matchesExistingTargetEntry(targetChild)) {
                    result += deleteTreeTransferEntry(targetChild, options)
                }
            }
        }

        for (index in childDirectories.lastIndex downTo 0) {
            pending.addLast(childDirectories[index])
        }
    }

    return result
}

private class TreeTransferPlannedTargetChildren {
    private val rawNames = HashSet<String>()
    private val foldedNameCandidates = HashMap<String, MutableList<Path>>()

    fun add(
        childName: String,
        childTarget: Path,
    ) {
        rawNames += childName
        foldedNameCandidates.getOrPut(foldTreeTransferName(childName)) { ArrayList() } += childTarget
    }

    fun matchesExistingTargetEntry(targetChild: Path): Boolean {
        val targetName = fileNameOf(targetChild)
        if (targetName in rawNames) {
            return true
        }
        val candidates = foldedNameCandidates[foldTreeTransferName(targetName)] ?: return false
        return candidates.any { candidate ->
            Filesystem.sameFile(candidate, targetChild, followSymlinks = false)
        }
    }
}

private fun treeTransferFollowSourceSymlinks(
    sourceMetadataNoFollow: FileMetadata,
    options: TreeTransferOptions,
): Boolean = !(options.copySourceLinksItself && sourceMetadataNoFollow.isSymbolicLink) && options.followSourceSymlinks

private fun treeTransferCopyOptions(options: TreeTransferOptions): CopyOptions =
    CopyOptions(
        replaceExisting = options.replaceExisting,
        sourceSymlinkPolicy = options.sourceSymlinkPolicy,
        targetSymlinkPolicy = options.targetSymlinkPolicy,
        createParentDirectories = false,
        metadataPreservation = options.effectiveMetadataPreservation,
        bufferSize = options.bufferSize,
        specialFilePolicy = options.specialFilePolicy,
    )

private fun treeTransferCopyResult(copyResult: CopyResult): TreeTransferResult {
    return TreeTransferResult(
        bytesCopied = copyResult.bytesCopied,
        filesCopied = if (copyResult.method == CopyMethod.SYMLINK) 0L else 1L,
        symlinksCopied = if (copyResult.method == CopyMethod.SYMLINK) 1L else 0L,
        bufferedFilesCopied = if (copyResult.method == CopyMethod.BUFFERED) 1L else 0L,
        fastCopiedFiles = if (copyResult.method == CopyMethod.FAST_COPY) 1L else 0L,
        sparseAwareFilesCopied = if (copyResult.method == CopyMethod.SPARSE_AWARE) 1L else 0L,
        clonedFilesCopied = if (copyResult.method == CopyMethod.CLONE) 1L else 0L,
    ) + treeTransferMetadataResult(copyResult.metadataPreservation)
}

private fun treeTransferMetadataResult(metadata: MetadataPreservationResult): TreeTransferResult {
    if (metadata.requested.isEmpty) {
        return TreeTransferResult()
    }
    return TreeTransferResult(
        metadataRequestedEntries = 1L,
        metadataFullyAppliedEntries = if (metadata.isFullyApplied) 1L else 0L,
        metadataPartiallyAppliedEntries =
            if (metadata.applied.isNotEmpty && !metadata.isFullyApplied) {
                1L
            } else {
                0L
            },
    )
}

private fun deleteTreeTransferEntry(
    path: Path,
    options: TreeTransferOptions,
): TreeTransferResult {
    val traversal = TraversalOptions(treeTransferDeletionSymlinkPolicy(options.targetSymlinkPolicy))
    val deletedEntries = countEntriesForDelete(path, traversal)
    Filesystem.delete(
        path = path,
        options =
            DeleteOptions(
                recursive = true,
                ignoreMissing = false,
                symlinkPolicy =
                    deleteSymlinkPolicy(
                        followSymlinks = traversal.symlinkPolicy.followsFinalComponent,
                        rejectAnyInPath = traversal.symlinkPolicy.rejectsAnyInPath,
                    ),
            ),
    )
    return TreeTransferResult(entriesDeleted = deletedEntries)
}

private fun countEntriesForDelete(
    path: Path,
    traversal: TraversalOptions,
): Long {
    val targetPath = preparedPathForPathApi(path, traversal.symlinkPolicy, operation = FilesystemOperation.DELETE.tag())
    val targetMetadataNoFollow = Filesystem.stat(targetPath, followSymlinks = false)
    if (!targetMetadataNoFollow.exists) {
        return 0L
    }
    val targetMetadataFollowed =
        if (traversal.followSymlinks) {
            Filesystem.stat(targetPath, followSymlinks = true)
        } else {
            targetMetadataNoFollow
        }
    if (!targetMetadataFollowed.isDirectory) {
        return 1L
    }

    var count = 0L
    val visitedDirectories =
        if (traversal.followSymlinks) {
            HashSet<FileIdentity>()
        } else {
            null
        }
    val pending = ArrayDeque<Path>()
    pending.addLast(targetPath)
    while (pending.isNotEmpty()) {
        val current = pending.removeLast()
        val currentMetadataNoFollow = Filesystem.stat(current, followSymlinks = false)
        if (!currentMetadataNoFollow.exists) {
            continue
        }
        count += 1L

        val currentMetadataFollowed =
            if (traversal.followSymlinks) {
                Filesystem.stat(current, followSymlinks = true)
            } else {
                currentMetadataNoFollow
            }
        if (!currentMetadataFollowed.isDirectory) {
            continue
        }
        if (visitedDirectories != null) {
            val identity = currentMetadataFollowed.fileIdentity
            if (identity != null && !visitedDirectories.add(identity)) {
                continue
            }
        }
        Filesystem.listEach(current, ListOptions(traversal.symlinkPolicy)) { child ->
            pending.addLast(child)
        }
    }
    return count
}

private fun treeTransferListingSymlinkPolicy(policy: CopySourceSymlinkPolicy): LookupSymlinkPolicy =
    if (policy.copiesLinkItself) {
        LookupSymlinkPolicy.NoFollowFinal
    } else {
        lookupPolicyForCopySource(policy)
    }

private fun treeTransferDeletionSymlinkPolicy(policy: LookupSymlinkPolicy): LookupSymlinkPolicy =
    if (policy.rejectsAnyInPath) {
        LookupSymlinkPolicy.RejectAnyInPath
    } else {
        LookupSymlinkPolicy.NoFollowFinal
    }

private operator fun TreeTransferResult.plus(other: TreeTransferResult): TreeTransferResult =
    TreeTransferResult(
        bytesCopied = bytesCopied + other.bytesCopied,
        filesCopied = filesCopied + other.filesCopied,
        symlinksCopied = symlinksCopied + other.symlinksCopied,
        bufferedFilesCopied = bufferedFilesCopied + other.bufferedFilesCopied,
        fastCopiedFiles = fastCopiedFiles + other.fastCopiedFiles,
        sparseAwareFilesCopied = sparseAwareFilesCopied + other.sparseAwareFilesCopied,
        clonedFilesCopied = clonedFilesCopied + other.clonedFilesCopied,
        directoriesCreated = directoriesCreated + other.directoriesCreated,
        entriesDeleted = entriesDeleted + other.entriesDeleted,
        entriesReplaced = entriesReplaced + other.entriesReplaced,
        metadataRequestedEntries = metadataRequestedEntries + other.metadataRequestedEntries,
        metadataFullyAppliedEntries = metadataFullyAppliedEntries + other.metadataFullyAppliedEntries,
        metadataPartiallyAppliedEntries = metadataPartiallyAppliedEntries + other.metadataPartiallyAppliedEntries,
    )

private fun TreeTransferStrategy.toCopyTransferStrategy(): CopyTransferStrategy =
    when (this) {
        TreeTransferStrategy.BUFFERED -> CopyTransferStrategy.BUFFERED_ONLY
        TreeTransferStrategy.SPARSE_AWARE -> CopyTransferStrategy.SPARSE_AWARE
        TreeTransferStrategy.CLONE_OR_SPARSE -> CopyTransferStrategy.CLONE_OR_FAST_OR_SPARSE
    }

private fun pathsLexicallyOverlap(
    first: Path,
    second: Path,
): Boolean {
    val firstPath = lexicalTreePath(first)
    val secondPath = lexicalTreePath(second)
    val style = platformLexicalPathStyle()
    if (!lexicalPathComponentEquals(firstPath.basePath, secondPath.basePath, style)) {
        return false
    }
    return firstPath.segments.isPrefixOf(secondPath.segments, style) || secondPath.segments.isPrefixOf(firstPath.segments, style)
}

private fun treeTransferWouldOverlapResolvedTargetAncestors(
    source: Path,
    sourceMetadata: FileMetadata,
    target: Path,
    followSourceSymlinks: Boolean,
    followTargetLeafSymlinks: Boolean,
    stat: (Path, Boolean) -> FileMetadata,
    sameFile: (Path, Path, Boolean) -> Boolean,
): Boolean {
    val sourceIdentity = sourceMetadata.fileIdentity
    var current: Path? = if (followTargetLeafSymlinks) target else parentOf(target)
    while (current != null) {
        val currentMetadata = stat(current, true)
        if (currentMetadata.exists && currentMetadata.isDirectory) {
            val currentIdentity = currentMetadata.fileIdentity
            if (sourceIdentity != null && currentIdentity != null) {
                if (sourceIdentity == currentIdentity) {
                    return true
                }
            } else if (
                copyWouldTargetSameFile(
                    source = source,
                    target = current,
                    followSourceSymlinks = followSourceSymlinks,
                    followTargetSymlinks = true,
                    stat = stat,
                    sameFile = sameFile,
                )
            ) {
                return true
            }
        }
        current = parentOf(current)
    }
    return false
}

private data class LexicalTreePath(
    val basePath: String,
    val segments: List<String>,
)

private fun lexicalTreePath(path: Path): LexicalTreePath {
    val raw = trimTrailingSeparators(path.toString())
    if (raw.isEmpty() || raw == ".") {
        return LexicalTreePath(basePath = ".", segments = emptyList())
    }

    val rootLength = pathRootLength(raw)
    val absolute = isLexicallyAbsolutePath(raw)
    val basePath =
        when {
            absolute -> raw.substring(0, rootLength)
            rootLength > 0 -> raw.substring(0, rootLength)
            else -> "."
        }
    val remainder = if (rootLength > 0) raw.substring(rootLength) else raw
    val style = platformLexicalPathStyle()
    val normalizedSegments = ArrayList<String>()
    var segmentStart = 0
    while (segmentStart <= remainder.length) {
        val nextSeparator =
            if (segmentStart == remainder.length) {
                -1
            } else {
                findNextPathSeparator(remainder, segmentStart, style)
            }
        val segmentEnd = if (nextSeparator >= 0) nextSeparator else remainder.length
        val segment = remainder.substring(segmentStart, segmentEnd)
        when {
            segment.isEmpty() || segment == "." -> Unit
            segment == ".." ->
                if (normalizedSegments.isNotEmpty() && normalizedSegments.last() != "..") {
                    normalizedSegments.removeAt(normalizedSegments.lastIndex)
                } else if (!absolute) {
                    normalizedSegments += segment
                }
            else -> normalizedSegments += segment
        }
        if (nextSeparator < 0) {
            break
        }
        segmentStart = nextSeparator + 1
    }
    return LexicalTreePath(basePath = basePath, segments = normalizedSegments)
}

private fun List<String>.isPrefixOf(
    other: List<String>,
    style: LexicalPathStyle,
): Boolean {
    if (size > other.size) {
        return false
    }
    for (index in indices) {
        if (!lexicalPathComponentEquals(this[index], other[index], style)) {
            return false
        }
    }
    return true
}

private fun lexicalPathComponentEquals(
    first: String,
    second: String,
    style: LexicalPathStyle,
): Boolean =
    if (style == LexicalPathStyle.WINDOWS) {
        first.equals(second, ignoreCase = true)
    } else {
        first == second
    }

private fun foldTreeTransferName(name: String): String = name.lowercase()

private fun findNextPathSeparator(
    path: String,
    startIndex: Int,
    style: LexicalPathStyle,
): Int {
    var index = startIndex
    while (index < path.length) {
        if (isPathSeparator(path[index], style)) {
            return index
        }
        index++
    }
    return -1
}

private fun copyPathResult(
    source: Path,
    target: Path,
    options: CopyOptions,
    transferStrategy: CopyTransferStrategy,
): CopyResult {
    require(options.bufferSize > 0) {
        "bufferSize must be > 0, got ${options.bufferSize}"
    }
    if (options.rejectSourceSymlinksInPath) {
        validateNoSymlinksInPath(source, MissingPathPolicy.NONE, operation = FilesystemOperation.COPY.tag())
    }
    if (options.rejectTargetSymlinksInPath) {
        validateNoSymlinksInPath(
            path = target,
            missingPathPolicy =
                if (options.createParentDirectories) {
                    MissingPathPolicy.TAIL_ALLOWED
                } else {
                    MissingPathPolicy.LEAF_ONLY
                },
            operation = FilesystemOperation.COPY.tag(),
        )
    }
    if (
        copyWouldTargetSameFile(
            source = source,
            target = target,
            followSourceSymlinks = options.followSourceSymlinks,
            followTargetSymlinks = options.followTargetSymlinks,
            stat = Filesystem::stat,
            sameFile = Filesystem::sameFile,
        )
    ) {
        throw FilesystemException(
            "copy source and target must differ: $source",
            path = source,
            targetPath = target,
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = "copy",
        )
    }
    val metadataPreservation = options.effectiveMetadataPreservation
    val sourceMetadataNoFollow = Filesystem.stat(source, followSymlinks = false)
    if (options.copySourceLinkItself && sourceMetadataNoFollow.isSymbolicLink) {
        return copySymbolicLinkResult(source, target, options)
    }
    val sourceMetadataEffective = Filesystem.stat(source, followSymlinks = options.followSourceSymlinks)
    requireSupportedCopySourceEntry(
        source = source,
        target = target,
        metadata = sourceMetadataEffective,
        operation = "copy",
        specialFilePolicy = options.specialFilePolicy,
    )
    val targetMetadataEffective =
        if (Filesystem.stat(target, followSymlinks = false).exists) {
            Filesystem.stat(target, followSymlinks = options.followTargetSymlinks)
        } else {
            FileMetadata.missing(target)
        }
    requireSupportedCopyTargetEntry(
        source = source,
        target = target,
        metadata = targetMetadataEffective,
        operation = "copy",
        specialFilePolicy = options.specialFilePolicy,
    )
    if (options.createParentDirectories) {
        parentOf(target)?.let(Filesystem::createDirectories)
    }

    return Filesystem.openReadOnly(source, followSymlinks = options.followSourceSymlinks).use { input ->
        Filesystem.openWriteOnly(
            path = target,
            create = options.replaceExisting,
            createNew = !options.replaceExisting,
            truncateExisting = options.replaceExisting,
            followSymlinks = options.followTargetSymlinks,
        ).use { output ->
            val bytesResult =
                when (transferStrategy) {
                    CopyTransferStrategy.FAST_OR_BUFFERED ->
                        PlatformFilesystem.fastCopyFileToOpenHandle(source, input, target, output)
                            ?: CopyResult(
                                bytesCopied = input.copyTo(output, options.bufferSize),
                                method = CopyMethod.BUFFERED,
                            )
                    CopyTransferStrategy.BUFFERED_ONLY ->
                        CopyResult(
                            bytesCopied = input.copyTo(output, options.bufferSize),
                            method = CopyMethod.BUFFERED,
                        )
                    CopyTransferStrategy.SPARSE_AWARE -> input.copySparseTo(output, options.bufferSize)
                    CopyTransferStrategy.CLONE_OR_FAST_OR_SPARSE ->
                        if (PlatformFilesystem.cloneFileToOpenHandle(source, input, target, output)) {
                            CopyResult(
                                bytesCopied = input.size(),
                                method = CopyMethod.CLONE,
                            )
                        } else {
                            PlatformFilesystem.fastCopyFileToOpenHandle(source, input, target, output)
                                ?: input.copySparseTo(output, options.bufferSize)
                        }
                }
            val metadataResult =
                if (metadataPreservation.isNotEmpty) {
                    preserveCopiedFileMetadata(
                        source = source,
                        sourceHandle = input,
                        sourceMetadataSnapshot = sourceMetadataEffective,
                        target = target,
                        targetHandle = output,
                        followSourceSymlinks = options.followSourceSymlinks,
                        followTargetSymlinks = options.followTargetSymlinks,
                        preservation = metadataPreservation,
                    )
                } else {
                    MetadataPreservationResult.NONE
                }
            bytesResult.copy(metadataPreservation = metadataResult)
        }
    }
}

private fun copyWouldTargetSameFile(
    source: Path,
    target: Path,
    followSourceSymlinks: Boolean,
    followTargetSymlinks: Boolean,
    stat: (Path, Boolean) -> FileMetadata,
    sameFile: (Path, Path, Boolean) -> Boolean,
): Boolean {
    if (source == target) {
        return true
    }

    if (followSourceSymlinks == followTargetSymlinks) {
        return sameFile(source, target, followSourceSymlinks)
    }

    val sourceMetadata = stat(source, followSourceSymlinks)
    val targetMetadata = stat(target, followTargetSymlinks)
    if (!sourceMetadata.exists || !targetMetadata.exists) {
        return false
    }

    val sourceIdentity = sourceMetadata.fileIdentity ?: return false
    val targetIdentity = targetMetadata.fileIdentity ?: return false
    return sourceIdentity == targetIdentity
}

private fun copySymbolicLinkResult(
    source: Path,
    target: Path,
    options: CopyOptions,
): CopyResult {
    val existingTarget = Filesystem.stat(target, followSymlinks = false)
    if (existingTarget.exists) {
        if (!options.replaceExisting) {
            throw FilesystemException(
                "Target already exists: $target",
                path = target,
                code = FilesystemErrorCode.ALREADY_EXISTS,
                operation = "copy",
            )
        }
        Filesystem.delete(target, recursive = false, ignoreMissing = false)
    }

    PlatformFilesystem.createLinkFromInfo(
        link = target,
        info = Filesystem.readLinkInfo(source),
    )
    val metadataPreservation = options.effectiveMetadataPreservation
    val metadataResult =
        if (metadataPreservation.isNotEmpty) {
            MetadataPreservationResult(
                requested = metadataPreservation,
                applied =
                    PlatformFilesystem.copyFileMetadata(
                        source = source,
                        target = target,
                        followSourceSymlinks = false,
                        followTargetSymlinks = false,
                        sourceMetadataSnapshot = Filesystem.stat(source, followSymlinks = false),
                        preservation = metadataPreservation,
                    ).intersect(metadataPreservation),
            )
        } else {
            MetadataPreservationResult.NONE
        }
    return CopyResult(
        bytesCopied = 0L,
        method = CopyMethod.SYMLINK,
        metadataPreservation = metadataResult,
    )
}

private fun validateTempNameFragment(
    fragment: String,
    label: String,
) {
    require(fragment != "." && fragment != "..") {
        "$label must be a plain filename fragment, got $fragment"
    }
    require(fragment.indexOf('/') < 0 && fragment.indexOf('\\') < 0) {
        "$label must not contain path separators, got $fragment"
    }
    require(pathRootLength(fragment) == 0) {
        "$label must not be an absolute path, drive-prefixed path, or UNC path, got $fragment"
    }
}

internal data class CopyExtent(
    val offset: Long,
    val length: Long,
)

private fun appendCopyExtent(
    extents: MutableList<CopyExtent>,
    offset: Long,
    length: Long,
) {
    if (length <= 0L) {
        return
    }
    val previous = extents.lastOrNull()
    if (previous != null && previous.offset + previous.length == offset) {
        extents[extents.lastIndex] = previous.copy(length = previous.length + length)
        return
    }
    extents += CopyExtent(offset, length)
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

@Throws(FilesystemException::class)
fun ReadableFileHandle.readUpToAt(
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

    return readUpToAtImpl(
        handle = this,
        offset = offset,
        destination = destination,
        destinationOffset = destinationOffset,
        remaining = byteCount,
        total = 0,
    )
}

@Deprecated(
    message = "Use readUpToAt(...) for short-read semantics.",
    replaceWith = ReplaceWith("readUpToAt(offset, destination, destinationOffset, byteCount)"),
)
@Throws(FilesystemException::class)
fun ReadableFileHandle.readAtMostAt(
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int = 0,
    byteCount: Int = destination.size - destinationOffset,
): Int = readUpToAt(offset, destination, destinationOffset, byteCount)

@Deprecated(
    message = "readFullyAt(...) is a short-read API. Use readUpToAt(...) or readExactlyAt(...).",
    replaceWith = ReplaceWith("readUpToAt(offset, destination, destinationOffset, byteCount)"),
)
@Throws(FilesystemException::class)
fun ReadableFileHandle.readFullyAt(
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int = 0,
    byteCount: Int = destination.size - destinationOffset,
): Int = readUpToAt(offset, destination, destinationOffset, byteCount)

@Throws(FilesystemException::class)
fun ReadableFileHandle.readExactlyAt(
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int = 0,
    byteCount: Int = destination.size - destinationOffset,
): Int {
    val read = readUpToAt(offset, destination, destinationOffset, byteCount)
    requireExactRead(path, FilesystemOperation.READ_EXACT.tag(), offset, byteCount, read)
    return read
}

@Throws(FilesystemException::class)
fun ReadableFileHandle.readBytesAt(
    offset: Long,
    byteCount: Int,
): ByteArray {
    require(byteCount >= 0) {
        "byteCount must be >= 0, got $byteCount"
    }
    val bytes = ByteArray(byteCount)
    val read = readUpToAt(offset, bytes, 0, byteCount)
    return if (read == byteCount) bytes else bytes.copyOf(read)
}

@Throws(FilesystemException::class)
fun ReadableFileHandle.readAllBytes(): ByteArray {
    val size = size()
    require(size <= Int.MAX_VALUE.toLong()) {
        "File $path is too large to read into a single ByteArray: $size bytes"
    }
    return readBytesAt(0L, size.toInt())
}

@Throws(FilesystemException::class)
fun ReadableFileHandle.mapEntireReadOnly(
    offset: Long = 0L,
): ReadableMemoryMappedRegion {
    requireOffset(offset)
    val length = size() - offset
    require(length >= 0L) {
        "offset $offset is past the end of file $path"
    }
    return mapReadOnly(offset = offset, length = length)
}

@Throws(FilesystemException::class)
fun FileHandle.mapEntireReadWrite(
    offset: Long = 0L,
): MemoryMappedRegion {
    requireOffset(offset)
    val length = size() - offset
    require(length >= 0L) {
        "offset $offset is past the end of file $path"
    }
    return mapReadWrite(offset = offset, length = length)
}

@Throws(FilesystemException::class)
fun FileHandle.mapEntirePrivate(
    offset: Long = 0L,
): MemoryMappedRegion {
    requireOffset(offset)
    val length = size() - offset
    require(length >= 0L) {
        "offset $offset is past the end of file $path"
    }
    return mapPrivate(offset = offset, length = length)
}

@Throws(FilesystemException::class)
fun WritableFileHandle.writeFullyAt(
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

@Throws(FilesystemException::class)
fun WritableFileHandle.writeAllBytes(
    source: ByteArray,
    sourceOffset: Int = 0,
    byteCount: Int = source.size - sourceOffset,
): Int {
    val written = writeFullyAt(0L, source, sourceOffset, byteCount)
    truncate(byteCount.toLong())
    return written
}

@Throws(FilesystemException::class)
fun ReadableFileHandle.copyTo(
    destination: WritableFileHandle,
    bufferSize: Int = 64 * 1024,
): Long {
    require(bufferSize > 0) {
        "bufferSize must be > 0, got $bufferSize"
    }

    val buffer = ByteArray(bufferSize)
    var readOffset = 0L
    var writtenTotal = 0L

    while (true) {
        val read = readAt(readOffset, buffer, 0, buffer.size)
        if (read == 0) {
            break
        }
        destination.writeFullyAt(writtenTotal, buffer, 0, read)
        readOffset += read.toLong()
        writtenTotal += read.toLong()
    }

    destination.truncate(writtenTotal)
    return writtenTotal
}

/**
 * Copies logical bytes while preserving sparse layout when the backend can enumerate allocated
 * extents. Otherwise it falls back to scanning all-zero runs and punching holes on the destination
 * when the backend supports it.
 *
 * This is a sparse-aware best effort rather than an exact allocated-block clone. When extent
 * queries are unavailable, zero-filled data can still be represented as holes in the destination.
 */
@Throws(FilesystemException::class)
fun ReadableFileHandle.copySparseTo(
    destination: WritableFileHandle,
    bufferSize: Int = 64 * 1024,
): CopyResult {
    require(bufferSize > 0) {
        "bufferSize must be > 0, got $bufferSize"
    }

    PlatformFilesystem.sparseCopyFileToOpenHandle(path, this, destination.path, destination, bufferSize)?.let { return it }

    val buffer = ByteArray(bufferSize)
    val zeroRuns = ArrayList<CopyExtent>()
    var readOffset = 0L
    var observedZeroRun = false

    while (true) {
        val read = readAt(readOffset, buffer, 0, buffer.size)
        if (read == 0) {
            break
        }

        var index = 0
        while (index < read) {
            val runStart = index
            val zeroRun = buffer[index] == 0.toByte()
            index += 1
            while (index < read && (buffer[index] == 0.toByte()) == zeroRun) {
                index += 1
            }
            val runLength = index - runStart
            val runOffset = readOffset + runStart.toLong()
            if (zeroRun) {
                observedZeroRun = true
                appendCopyExtent(zeroRuns, runOffset, runLength.toLong())
            } else {
                destination.writeFullyAt(runOffset, buffer, runStart, runLength)
            }
        }

        readOffset += read.toLong()
    }

    destination.truncate(readOffset)
    if (observedZeroRun) {
        var holePunchUnsupported = false
        zeroRuns.forEach { extent ->
            if (holePunchUnsupported) {
                return@forEach
            }
            when (destination.punchHole(extent.offset, extent.length)) {
                HolePunchResult.UNSUPPORTED -> holePunchUnsupported = true
                HolePunchResult.PUNCHED,
                HolePunchResult.ZEROED_ONLY,
                -> Unit
            }
        }
    }

    return CopyResult(
        bytesCopied = readOffset,
        method = if (observedZeroRun) CopyMethod.SPARSE_AWARE else CopyMethod.BUFFERED,
    )
}

internal fun copyExtentRange(
    source: ReadableFileHandle,
    destination: WritableFileHandle,
    offset: Long,
    length: Long,
    bufferSize: Int,
) {
    requireOffset(offset)
    requirePositiveLength(length)
    require(bufferSize > 0) {
        "bufferSize must be > 0, got $bufferSize"
    }

    val buffer = ByteArray(bufferSize)
    var currentOffset = offset
    var remaining = length
    while (remaining > 0L) {
        val requested = minOf(buffer.size.toLong(), remaining).toInt()
        val read = source.readAt(currentOffset, buffer, 0, requested)
        requireExactRead(source.path, FilesystemOperation.COPY.tag("copy-sparse"), currentOffset, requested, read)
        destination.writeFullyAt(currentOffset, buffer, 0, read)
        currentOffset += read.toLong()
        remaining -= read.toLong()
    }
}

@Throws(FilesystemException::class)
fun ReadableMemoryMappedRegion.readUpToAt(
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

    return readMappedUpToAtImpl(
        region = this,
        offset = offset,
        destination = destination,
        destinationOffset = destinationOffset,
        remaining = byteCount,
        total = 0,
    )
}

@Deprecated(
    message = "Use readUpToAt(...) for short-read semantics.",
    replaceWith = ReplaceWith("readUpToAt(offset, destination, destinationOffset, byteCount)"),
)
@Throws(FilesystemException::class)
fun ReadableMemoryMappedRegion.readAtMostAt(
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int = 0,
    byteCount: Int = destination.size - destinationOffset,
): Int = readUpToAt(offset, destination, destinationOffset, byteCount)

@Deprecated(
    message = "readFullyAt(...) is a short-read API. Use readUpToAt(...) or readExactlyAt(...).",
    replaceWith = ReplaceWith("readUpToAt(offset, destination, destinationOffset, byteCount)"),
)
@Throws(FilesystemException::class)
fun ReadableMemoryMappedRegion.readFullyAt(
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int = 0,
    byteCount: Int = destination.size - destinationOffset,
): Int = readUpToAt(offset, destination, destinationOffset, byteCount)

@Throws(FilesystemException::class)
fun ReadableMemoryMappedRegion.readExactlyAt(
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int = 0,
    byteCount: Int = destination.size - destinationOffset,
): Int {
    val read = readUpToAt(offset, destination, destinationOffset, byteCount)
    requireExactRead(path, FilesystemOperation.READ_EXACT.tag(), offset, byteCount, read)
    return read
}

@Throws(FilesystemException::class)
fun ReadableMemoryMappedRegion.readBytesAt(
    offset: Long,
    byteCount: Int,
): ByteArray {
    require(byteCount >= 0) {
        "byteCount must be >= 0, got $byteCount"
    }
    val bytes = ByteArray(byteCount)
    val read = readUpToAt(offset, bytes, 0, byteCount)
    return if (read == byteCount) bytes else bytes.copyOf(read)
}

@Throws(FilesystemException::class)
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

@Throws(FilesystemException::class)
fun MemoryMappedWindow.readInto(
    destination: ByteArray,
    destinationOffset: Int = 0,
    sourceOffset: Int = 0,
    byteCount: Int = destination.size - destinationOffset,
): Int = readInto(destination, destinationOffset, sourceOffset.toLong(), byteCount)

@Throws(FilesystemException::class)
fun MemoryMappedWindow.writeFrom(
    source: ByteArray,
    sourceOffset: Int = 0,
    destinationOffset: Int = 0,
    byteCount: Int = source.size - sourceOffset,
): Int = writeFrom(source, sourceOffset, destinationOffset.toLong(), byteCount)

@Throws(FilesystemException::class)
fun MemoryMappedWindow.readBytes(
    sourceOffset: Int = 0,
    byteCount: Int = remainingByteCount(length, sourceOffset.toLong()),
): ByteArray = readBytes(sourceOffset.toLong(), byteCount)

internal expect object PlatformFilesystem {
    fun capabilities(): FilesystemCapabilities

    fun metadataPreservationCapabilities(): MetadataPreservationCapabilities

    fun tempDirectory(): Path

    fun openRejectingSymlinksInPathOrNull(
        path: Path,
        options: OpenOptions,
    ): FileHandle?

    fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle

    fun openDirectoryRejectingSymlinksInPathOrNull(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle?

    fun open(path: Path, options: OpenOptions): FileHandle

    fun createAtomicReplaceTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): AtomicReplaceTempFile

    fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle

    fun openAtomicAppendRejectingSymlinksInPathOrNull(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle?

    fun stat(path: Path, followSymlinks: Boolean): FileMetadata

    fun sameFile(first: Path, second: Path, followSymlinks: Boolean): Boolean

    fun setTimestamps(path: Path, update: FileTimestampUpdate, followSymlinks: Boolean)

    fun setPosixPermissions(path: Path, permissions: PosixPermissions, followSymlinks: Boolean)

    fun setDosAttributes(path: Path, attributes: DosFileAttributes, followSymlinks: Boolean)

    fun setOwner(path: Path, owner: FileOwner, followSymlinks: Boolean)

    fun setGroup(path: Path, group: FileGroup, followSymlinks: Boolean)

    fun readAcl(path: Path, followSymlinks: Boolean): FileAcl

    fun setAcl(path: Path, acl: FileAcl, followSymlinks: Boolean)

    fun listExtendedAttributes(path: Path, followSymlinks: Boolean): List<ExtendedAttributeName>

    fun readExtendedAttribute(path: Path, name: ExtendedAttributeName, followSymlinks: Boolean): ByteArray?

    fun writeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        value: ByteArray,
        mode: ExtendedAttributeWriteMode,
        followSymlinks: Boolean,
    )

    fun removeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        ignoreMissing: Boolean,
        followSymlinks: Boolean,
    )

    fun readWindowsSecurityDescriptor(path: Path, followSymlinks: Boolean): WindowsSecurityDescriptor

    fun setWindowsSecurityDescriptor(
        path: Path,
        descriptor: WindowsSecurityDescriptor,
        followSymlinks: Boolean,
    )

    fun setPosixFileFlags(path: Path, flags: PosixFileFlags, followSymlinks: Boolean)

    fun createDirectory(path: Path, creationAttributes: CreationAttributes)

    fun listEach(path: Path, emit: (Path) -> Unit)

    fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path

    fun createTempDirectory(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path

    fun createSymbolicLink(link: Path, target: Path, targetIsDirectory: Boolean?)

    fun readLinkInfo(path: Path): LinkInfo

    fun readLink(path: Path): Path

    fun createHardLink(link: Path, existing: Path)

    fun createLinkFromInfo(link: Path, info: LinkInfo)

    fun copyFileMetadata(
        source: Path,
        target: Path,
        followSourceSymlinks: Boolean,
        followTargetSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile

    fun copyFileMetadataToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle?,
        target: Path,
        targetHandle: WritableFileHandle,
        followSourceSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile?

    fun cloneFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): Boolean

    fun fastCopyFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): CopyResult?

    fun sparseCopyFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
        bufferSize: Int,
    ): CopyResult?

    fun move(source: Path, target: Path, replaceExisting: Boolean, atomic: Boolean)

    fun syncDirectory(path: Path)

    fun deleteLeaf(path: Path, ignoreMissing: Boolean)
}

internal enum class MissingPathPolicy {
    NONE,
    LEAF_ONLY,
    TAIL_ALLOWED,
}

internal fun validateNoSymlinksInPath(
    path: Path,
    missingPathPolicy: MissingPathPolicy,
    operation: OperationTag,
    stat: (Path, Boolean) -> FileMetadata = Filesystem::stat,
) {
    val normalized = normalizeNofollowPath(path)
    val components = pathWithParents(normalized)
    val lastIndex = components.lastIndex

    components.forEachIndexed { index, current ->
        val metadata = stat(current, false)
        val isLeaf = index == lastIndex
        if (!metadata.exists) {
            when {
                missingPathPolicy == MissingPathPolicy.TAIL_ALLOWED -> return
                missingPathPolicy == MissingPathPolicy.LEAF_ONLY && isLeaf -> return
                else ->
                    throw FilesystemException(
                        "Path does not exist: $current",
                        path = current,
                        code = FilesystemErrorCode.NOT_FOUND,
                        operation = operation,
                    )
            }
        }
        if (metadata.isSymbolicLink) {
            throw FilesystemException(
                "Path contains symbolic link component: $current",
                path = current,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = operation,
            )
        }
        if (!isLeaf && !metadata.isDirectory) {
            throw FilesystemException(
                "Path component is not a directory: $current",
                path = current,
                code = FilesystemErrorCode.NOT_DIRECTORY,
                operation = operation,
            )
        }
    }
}

internal fun preparedPathForPathApi(
    path: Path,
    symlinkPolicy: LookupSymlinkPolicy,
    operation: OperationTag,
    stat: (Path) -> FileMetadata = ::statNoFollowForPathPolicyValidation,
): Path {
    if (symlinkPolicy.rejectsAnyInPath) {
        validateNoSymlinksInResolvedPrefix(path, operation, stat)
    }
    return effectivePathForSymlinkPolicy(path, symlinkPolicy)
}

internal fun preparedPathForEntryApi(
    path: Path,
    symlinkPolicy: EntryPathSymlinkPolicy,
    operation: OperationTag,
    missingPathPolicy: MissingPathPolicy = MissingPathPolicy.NONE,
    stat: (Path, Boolean) -> FileMetadata = Filesystem::stat,
): Path {
    if (symlinkPolicy.rejectsAnyInPath) {
        validateNoSymlinksInPath(path, missingPathPolicy, operation, stat)
    }
    return normalizeNofollowPath(path)
}

internal fun validateNoSymlinksInResolvedPrefix(
    path: Path,
    operation: OperationTag,
    stat: (Path) -> FileMetadata = ::statNoFollowForPathPolicyValidation,
) {
    val normalized = normalizeNofollowPath(path)
    val components = pathWithParents(normalized)
    val lastIndex = components.lastIndex

    components.forEachIndexed { index, current ->
        val metadata = stat(current)
        if (!metadata.exists) {
            return
        }
        if (metadata.isSymbolicLink) {
            throw FilesystemException(
                "Path contains symbolic link component: $current",
                path = current,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = operation,
            )
        }
        if (index != lastIndex && !metadata.isDirectory) {
            return
        }
    }
}

private fun statNoFollowForPathPolicyValidation(path: Path): FileMetadata =
    PlatformFilesystem.stat(normalizeNofollowPath(path), followSymlinks = false)

internal fun retryWindowsSymbolicLinkCreateWithoutUnprivilegedFlag(
    preferredFlags: UInt,
    fallbackFlags: UInt,
    create: (UInt) -> UInt?,
    shouldRetryWithoutUnprivilegedFlag: (UInt) -> Boolean,
): UInt? {
    val initialError = create(preferredFlags) ?: return null
    if (!shouldRetryWithoutUnprivilegedFlag(initialError)) {
        return initialError
    }
    return create(fallbackFlags)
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

internal fun requireDirectoryEntryName(
    name: Path,
    label: String = "name",
): String {
    val raw = name.toString()
    require(raw.isNotEmpty()) {
        "$label must not be empty"
    }
    require(raw != "." && raw != "..") {
        "$label must not be . or .., got $raw"
    }
    require(!containsPathSeparator(raw)) {
        "$label must be a single directory entry name, got $raw"
    }
    require(pathRootLength(raw) == 0) {
        "$label must be relative and not drive-prefixed, UNC, or absolute, got $raw"
    }
    return raw
}

private val ResolutionPolicy.leafSymlinkPolicy: LookupSymlinkPolicy
    get() =
        when (this) {
            ResolutionPolicy.Follow -> LookupSymlinkPolicy.Follow
            ResolutionPolicy.NoFollowFinal,
            ResolutionPolicy.RejectAnyInPath,
            -> LookupSymlinkPolicy.NoFollowFinal
        }

private fun LookupSymlinkPolicy.toResolutionPolicy(): ResolutionPolicy =
    when {
        rejectsAnyInPath -> ResolutionPolicy.RejectAnyInPath
        followsFinalComponent -> ResolutionPolicy.Follow
        else -> ResolutionPolicy.NoFollowFinal
    }

private val ResolutionPolicy.intermediateDirectorySymlinkPolicy: LookupSymlinkPolicy
    get() =
        when (this) {
            ResolutionPolicy.Follow,
            ResolutionPolicy.NoFollowFinal,
            -> LookupSymlinkPolicy.Follow
            ResolutionPolicy.RejectAnyInPath -> LookupSymlinkPolicy.NoFollowFinal
        }

private fun parseRelativePath(path: String): RelativePath {
    val normalized = trimTrailingSeparators(path)
    if (normalized.isEmpty()) {
        return RelativePath.EMPTY
    }
    require(pathRootLength(normalized) == 0) {
        "path must be relative and not drive-prefixed, UNC, or absolute, got $path"
    }
    val segments = splitPathSegments(normalized)
    require(segments.all { it.isNotEmpty() }) {
        "path must not contain empty segments, got $path"
    }
    segments.forEachIndexed { index, segment ->
        require(segment != "." && segment != "..") {
            "path must not contain . or .. segments, got $path at index $index"
        }
        require(pathRootLength(segment) == 0) {
            "path segments must not be drive-prefixed, UNC, or absolute, got $segment"
        }
    }
    return RelativePath.fromSegments(segments)
}

internal fun directoryEntryPath(
    directory: Path,
    name: Path,
): Path = childOf(directory, requireDirectoryEntryName(name))

internal fun directoryEntryPath(
    directory: Path,
    name: EntryName,
): Path = childOf(directory, name.toString())

internal fun requirePositiveLength(length: Long) {
    require(length > 0L) {
        "length must be > 0, got $length"
    }
}

private const val LIFECYCLE_OPEN = 0
private const val LIFECYCLE_CLOSED = 1

internal class AtomicLifecycleState {
    private val state = AtomicInt(LIFECYCLE_OPEN)

    val isClosed: Boolean
        get() = state.load() == LIFECYCLE_CLOSED

    fun checkOpen(
        path: Path,
        label: String,
    ) {
        if (isClosed) {
            throw FilesystemException(
                "$label is already closed for $path",
                path = path,
                code = FilesystemErrorCode.IO,
                operation = "closed",
            )
        }
    }

    fun close(): Boolean = state.compareAndSet(LIFECYCLE_OPEN, LIFECYCLE_CLOSED)
}

internal class MemoryMapLifecycleState {
    private val state = AtomicLifecycleState()

    fun checkOpen(
        path: Path,
        label: String = "Mapped region",
    ) = state.checkOpen(path, label)

    fun close(): Boolean = state.close()
}

internal class EmptyMemoryMappedRegion(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
) : MemoryMappedRegion {
    private val lifecycle = MemoryMapLifecycleState()

    override val length: Long = 0L

    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path)
        requireOffset(offset)
        requireSlice(destination.size, destinationOffset, byteCount)
        return 0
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
        return 0
    }

    override fun window(
        offset: Long,
        length: Long,
    ): MemoryMappedWindow {
        lifecycle.checkOpen(path)
        val windowLength = mappedWindowLength(this.length, offset, length)
        return EmptyMemoryMappedWindow(
            path = path,
            mode = mode,
            offset = this.offset + offset,
            length = windowLength,
            lifecycle = lifecycle,
        )
    }

    override fun sync() {
        lifecycle.checkOpen(path)
    }

    override fun close() {
        lifecycle.close()
    }
}

internal class EmptyMemoryMappedWindow(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedWindow {
    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path, "Mapped window")
        requireWindowOffset(length, offset)
        error("Unreachable")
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
        return 0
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
        return 0
    }
}

internal class HandleLifecycleState {
    private val state = AtomicLifecycleState()

    val isClosed: Boolean
        get() = state.isClosed

    fun checkOpen(
        path: Path,
        label: String = "File handle",
    ) = state.checkOpen(path, label)

    fun close(): Boolean = state.close()
}

internal inline fun closeHandleFailClosed(
    lifecycle: HandleLifecycleState,
    closeAction: () -> Unit,
) {
    if (!lifecycle.close()) {
        return
    }
    closeAction()
}

internal fun checkedRangeEnd(
    offset: Long,
    length: Long,
    label: String = "range",
): Long {
    requireOffset(offset)
    requirePositiveLength(length)
    require(offset <= Long.MAX_VALUE - length) {
        "$label offset=$offset length=$length overflows Long"
    }
    return offset + length
}

internal fun requireExactRead(
    path: Path,
    operation: OperationTag,
    offset: Long,
    expected: Int,
    actual: Int,
) {
    if (actual != expected) {
        throw FilesystemException(
            "Short read for $path at offset $offset: expected $expected bytes, got $actual",
            path = path,
            code = FilesystemErrorCode.IO,
            operation = operation,
        )
    }
}

internal fun prepareFileMapping(
    handle: FileHandle,
    offset: Long,
    length: Long,
    mode: MemoryMapMode,
): Long {
    val endExclusive = checkedRangeEnd(offset, length, "mapped range")
    val currentSize = handle.size()
    when (mode) {
        MemoryMapMode.READ_ONLY,
        MemoryMapMode.PRIVATE,
            -> require(endExclusive <= currentSize) {
                "mapped range offset=$offset length=$length extends past EOF for ${handle.path} with size $currentSize"
            }

        MemoryMapMode.READ_WRITE ->
            if (endExclusive > currentSize) {
                handle.truncate(endExclusive)
            }
    }
    return endExclusive
}

internal fun emptyFileMappingOrNull(
    handle: FileHandle,
    offset: Long,
    length: Long,
    mode: MemoryMapMode,
): MemoryMappedRegion? {
    requireOffset(offset)
    requireLength(length)
    if (length != 0L) {
        return null
    }

    val currentSize = handle.size()
    when (mode) {
        MemoryMapMode.READ_ONLY,
        MemoryMapMode.PRIVATE,
            -> require(offset <= currentSize) {
                "mapped range offset=$offset length=$length extends past EOF for ${handle.path} with size $currentSize"
            }

        MemoryMapMode.READ_WRITE ->
            if (offset > currentSize) {
                handle.truncate(offset)
            }
    }

    return EmptyMemoryMappedRegion(
        path = handle.path,
        mode = mode,
        offset = offset,
    )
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

private fun StringBuilder.appendHexByte(value: Byte) {
    val unsigned = value.toInt() and 0xff
    append(HEX_DIGITS[unsigned ushr 4])
    append(HEX_DIGITS[unsigned and 0x0f])
}

private fun isHexDigitChar(value: Char): Boolean =
    (value in '0'..'9') || (value in 'a'..'f') || (value in 'A'..'F')

private fun hexDigitValue(value: Char): Int =
    when (value) {
        in '0'..'9' -> value.code - '0'.code
        in 'a'..'f' -> value.code - 'a'.code + 10
        in 'A'..'F' -> value.code - 'A'.code + 10
        else -> throw IllegalArgumentException("Invalid hexadecimal digit: $value")
    }

private const val HEX_DIGITS: String = "0123456789abcdef"

internal fun fileNameOf(path: Path): String {
    val normalized = trimTrailingSeparators(path.toString())
    return fileNameOfPathString(normalized)
}

internal fun fileNameOfPathString(path: String): String {
    val normalized = trimTrailingSeparators(path)
    if (normalized.isEmpty()) return ""
    val rootLength = pathRootLength(normalized)
    if (normalized.length == rootLength) return ""
    val separatorIndex = lastSeparatorIndex(normalized)
    return if (separatorIndex < rootLength) normalized.substring(rootLength) else normalized.substring(separatorIndex + 1)
}

internal fun parentOf(path: Path): Path? {
    return parentPathString(path.toString())?.let(::Path)
}

internal fun parentPathString(path: String): String? {
    val normalized = trimTrailingSeparators(path)
    if (normalized.isEmpty()) return null
    val rootLength = pathRootLength(normalized)
    if (normalized.length == rootLength) return null

    val separatorIndex = lastSeparatorIndex(normalized)
    if (separatorIndex < rootLength) {
        return if (rootLength == 0) null else normalized.substring(0, rootLength)
    }
    return normalized.substring(0, separatorIndex)
}

internal fun defaultReplaceParent(target: Path): Path = parentOf(target) ?: Path(".")

internal fun defaultReplaceParentPathString(target: String): String = parentPathString(target) ?: "."

internal fun defaultReplaceTempPrefix(
    target: Path,
    explicitPrefix: String?,
): String = explicitPrefix ?: ".${fileNameOf(target).ifEmpty { "replace" }}."

internal fun defaultReplaceTempPrefixPathString(
    target: String,
    explicitPrefix: String?,
): String = explicitPrefix ?: ".${fileNameOfPathString(target).ifEmpty { "replace" }}."

internal fun effectivePathForFollowPolicy(
    path: Path,
    followSymlinks: Boolean,
): Path = effectivePathForSymlinkPolicy(path, lookupSymlinkPolicy(followSymlinks))

internal fun effectivePathForSymlinkPolicy(
    path: Path,
    symlinkPolicy: LookupSymlinkPolicy,
): Path =
    if (symlinkPolicy.followsFinalComponent) {
        path
    } else {
        normalizeNofollowPath(path)
    }

internal fun normalizeNofollowPath(path: Path): Path {
    val normalized = normalizeNofollowPathString(path.toString())
    return if (normalized == path.toString()) {
        path
    } else {
        Path(normalized)
    }
}

internal fun normalizeNofollowPathString(path: String): String {
    var normalized = trimTrailingSeparators(path)
    while (normalized != "." && normalized != "..") {
        if (normalized.isEmpty()) {
            return normalized
        }
        val rootLength = pathRootLength(normalized)
        val separatorIndex = lastSeparatorIndex(normalized)
        val segmentStart = if (separatorIndex < rootLength) rootLength else separatorIndex + 1
        if (segmentStart >= normalized.length || normalized.substring(segmentStart) != ".") {
            return normalized
        }
        normalized =
            if (segmentStart == rootLength && rootLength > 0) {
                normalized.substring(0, rootLength)
            } else {
                normalized.substring(0, segmentStart - 1)
            }
        normalized = if (normalized.isEmpty()) "." else trimTrailingSeparators(normalized)
    }
    return normalized
}

internal fun isDangerousRecursiveDeletePath(path: Path): Boolean = isDangerousRecursiveDeletePathString(path.toString())

internal fun isDangerousRecursiveDeletePathString(path: String): Boolean {
    val normalized = normalizeNofollowPathString(path)
    if (normalized == "." || normalized == "..") {
        return true
    }
    if (normalized.isEmpty()) {
        return false
    }
    val rootLength = pathRootLength(normalized)
    return rootLength > 0 && normalized.length == rootLength
}

internal data class RootOpenPlan(
    val basePath: Path,
    val relativePath: RelativePath,
)

private fun openRootHandle(
    path: Path,
    resolutionPolicy: ResolutionPolicy,
    openDirectory: (Path, Boolean) -> DirectoryHandle,
): RootHandle {
    val plan = rootOpenPlan(path)
    val baseHandle = openDirectory(plan.basePath, true)
    if (plan.relativePath.isEmpty) {
        return baseHandle.asRoot()
    }
    return try {
        DirectoryRootHandle(baseHandle).openDirectory(plan.relativePath, resolutionPolicy)
    } finally {
        baseHandle.close()
    }
}

internal fun rootOpenPlan(path: Path): RootOpenPlan {
    val raw = trimTrailingSeparators(path.toString())
    if (raw.isEmpty() || raw == ".") {
        return RootOpenPlan(
            basePath = Path("."),
            relativePath = RelativePath.EMPTY,
        )
    }
    val rootLength = pathRootLength(raw)
    if (isLexicallyAbsolutePath(raw)) {
        val base = raw.substring(0, rootLength)
        val relative = trimLeadingPathSeparators(raw.substring(rootLength))
        return RootOpenPlan(
            basePath = Path(base),
            relativePath = relativePathFromFilesystemInput(relative),
        )
    }
    return RootOpenPlan(
        basePath = Path("."),
        relativePath = relativePathFromFilesystemInput(raw),
    )
}

private fun relativePathFromFilesystemInput(path: String): RelativePath {
    val normalized = trimTrailingSeparators(path)
    if (normalized.isEmpty()) {
        return RelativePath.EMPTY
    }
    require(pathRootLength(normalized) == 0) {
        "path must be relative and not drive-prefixed, UNC, or absolute, got $path"
    }
    val segments = splitPathSegments(normalized).filter { it.isNotEmpty() }
    segments.forEachIndexed { index, segment ->
        require(segment != "." && segment != "..") {
            "path must not contain . or .. segments, got $path at index $index"
        }
        require(pathRootLength(segment) == 0) {
            "path segments must not be drive-prefixed, UNC, or absolute, got $segment"
        }
    }
    return RelativePath.fromSegments(segments)
}

private fun trimLeadingPathSeparators(path: String): String {
    if (path.isEmpty()) {
        return path
    }
    val style = platformLexicalPathStyle()
    var start = 0
    while (start < path.length && isPathSeparator(path[start], style)) {
        start++
    }
    return path.substring(start)
}

private fun isLexicallyAbsolutePath(path: String): Boolean {
    if (path.isEmpty()) {
        return false
    }
    return when (val style = platformLexicalPathStyle()) {
        LexicalPathStyle.POSIX -> isPathSeparator(path[0], style)
        LexicalPathStyle.WINDOWS -> {
            if (isWindowsDevicePrefix(path)) {
                val prefixLength = 4
                (
                    path.length >= prefixLength + 4 &&
                        path.regionMatches(prefixLength, "UNC", 0, 3, ignoreCase = true) &&
                        isPathSeparator(path[prefixLength + 3], style)
                ) ||
                    (
                        path.length >= prefixLength + 3 &&
                            path[prefixLength + 1] == ':' &&
                            isPathSeparator(path[prefixLength + 2], style)
                    )
            } else {
                (path.length >= 3 && path[1] == ':' && isPathSeparator(path[2], style)) ||
                    (path.length >= 2 && isWindowsUncPrefix(path))
            }
        }
    }
}

internal fun childOf(
    parent: Path,
    child: String,
): Path {
    val base = parent.toString()
    val style = platformLexicalPathStyle()
    if (base.isEmpty() || endsWithPathSeparator(base, style)) {
        return Path(base + child)
    }
    if (style == LexicalPathStyle.WINDOWS && pathRootLength(base) == 2 && base.length == 2 && base[1] == ':') {
        return Path(base + child)
    }
    return Path(base + preferredSeparator(style) + child)
}

private fun trimTrailingSeparators(path: String): String {
    if (path.isEmpty()) {
        return path
    }
    val style = platformLexicalPathStyle()
    val rootLength = pathRootLength(path)
    var end = path.length
    while (end > rootLength && isPathSeparator(path[end - 1], style)) {
        end--
    }
    return path.substring(0, end)
}

private fun pathRootLength(path: String): Int {
    if (path.isEmpty()) return 0
    return when (val style = platformLexicalPathStyle()) {
        LexicalPathStyle.POSIX -> if (isPathSeparator(path[0], style)) 1 else 0
        LexicalPathStyle.WINDOWS -> {
            if (path.length >= 4 && isWindowsDevicePrefix(path)) {
                val prefixLength = 4
                if (path.length >= prefixLength + 4 &&
                    path.regionMatches(prefixLength, "UNC", 0, 3, ignoreCase = true) &&
                    isPathSeparator(path[prefixLength + 3], style)
                ) {
                    return uncRootLength(path, prefixLength + 4)
                }
                if (path.length >= prefixLength + 3 &&
                    path[prefixLength + 1] == ':' &&
                    isPathSeparator(path[prefixLength + 2], style)
                ) {
                    return prefixLength + 3
                }
            }
            if (path.length >= 3 && path[1] == ':' && isPathSeparator(path[2], style)) {
                return 3
            }
            if (path.length >= 2 && path[1] == ':') {
                return 2
            }
            if (path.length >= 2 && isWindowsUncPrefix(path)) {
                return uncRootLength(path, 2)
            }
            if (isPathSeparator(path[0], style)) 1 else 0
        }
    }
}

private fun uncRootLength(
    path: String,
    start: Int,
): Int {
    val style = LexicalPathStyle.WINDOWS
    var index = start
    while (index < path.length && isPathSeparator(path[index], style)) {
        index++
    }
    while (index < path.length && !isPathSeparator(path[index], style)) {
        index++
    }
    if (index >= path.length) {
        return path.length
    }
    while (index < path.length && isPathSeparator(path[index], style)) {
        index++
    }
    while (index < path.length && !isPathSeparator(path[index], style)) {
        index++
    }
    return index
}

private fun isWindowsDevicePrefix(path: String): Boolean =
    (path.startsWith("\\\\?\\") || path.startsWith("//?/") || path.startsWith("\\\\.\\") || path.startsWith("//./"))

private fun isWindowsUncPrefix(path: String): Boolean =
    (path[0] == '\\' || path[0] == '/') && (path[1] == '\\' || path[1] == '/')

private fun isPathSeparator(
    value: Char,
    style: LexicalPathStyle,
): Boolean =
    when (style) {
        LexicalPathStyle.POSIX -> value == '/'
        LexicalPathStyle.WINDOWS -> value == '/' || value == '\\'
    }

private fun lastSeparatorIndex(path: String): Int =
    when (platformLexicalPathStyle()) {
        LexicalPathStyle.POSIX -> path.lastIndexOf('/')
        LexicalPathStyle.WINDOWS -> maxOf(path.lastIndexOf('/'), path.lastIndexOf('\\'))
    }

private fun containsPathSeparator(path: String): Boolean =
    when (platformLexicalPathStyle()) {
        LexicalPathStyle.POSIX -> path.indexOf('/') >= 0
        LexicalPathStyle.WINDOWS -> path.indexOf('/') >= 0 || path.indexOf('\\') >= 0
    }

private fun splitPathSegments(path: String): List<String> =
    when (platformLexicalPathStyle()) {
        LexicalPathStyle.POSIX -> path.split('/')
        LexicalPathStyle.WINDOWS -> path.split('/', '\\')
    }

private fun endsWithPathSeparator(
    path: String,
    style: LexicalPathStyle,
): Boolean =
    path.isNotEmpty() && isPathSeparator(path[path.lastIndex], style)

private fun preferredSeparator(style: LexicalPathStyle): Char =
    when (style) {
        LexicalPathStyle.POSIX -> '/'
        LexicalPathStyle.WINDOWS -> '\\'
    }

private fun createDirectoriesImpl(
    path: Path,
    creationAttributes: CreationAttributes,
    symlinkPolicy: EntryPathSymlinkPolicy,
) {
    val preparedPath =
        preparedPathForEntryApi(path, symlinkPolicy, FilesystemOperation.MKDIR.tag("mkdirs"), MissingPathPolicy.TAIL_ALLOWED)
    pathWithParents(preparedPath)
        .forEach { current ->
            val currentPolicy =
                if (current == preparedPath) {
                    lookupPolicyForEntryPath(symlinkPolicy)
                } else {
                    LookupSymlinkPolicy.Follow
                }
            val metadata = Filesystem.stat(current, symlinkPolicy = currentPolicy)
            when {
                metadata.isDirectory -> Unit
                metadata.exists ->
                    throw FilesystemException(
                        "Path already exists and is not a directory: $current",
                        path = current,
                        code = FilesystemErrorCode.ALREADY_EXISTS,
                    )
                else -> Filesystem.createDirectory(current, creationAttributes, EntryPathSymlinkPolicy.NoFollowFinal)
            }
        }
}

private fun ensureParentDirectoriesForLookupPath(
    path: Path,
    creationAttributes: CreationAttributes,
    symlinkPolicy: LookupSymlinkPolicy,
    operation: OperationTag,
) {
    if (symlinkPolicy.rejectsAnyInPath) {
        validateNoSymlinksInPath(
            path = path,
            missingPathPolicy = MissingPathPolicy.TAIL_ALLOWED,
            operation = operation,
        )
    }
    val parent = parentOf(path) ?: return
    if (!symlinkPolicy.followsFinalComponent) {
        Filesystem.createDirectories(
            path = parent,
            creationAttributes = creationAttributes,
            symlinkPolicy = entryPathSymlinkPolicy(symlinkPolicy.rejectsAnyInPath),
        )
        return
    }
    pathWithParents(parent).forEach { current ->
        val metadata = Filesystem.stat(current, symlinkPolicy = LookupSymlinkPolicy.Follow)
        when {
            metadata.isDirectory -> Unit
            metadata.exists ->
                throw FilesystemException(
                    "Path already exists and is not a directory: $current",
                    path = current,
                    code = FilesystemErrorCode.ALREADY_EXISTS,
                    operation = operation,
                )
            else -> Filesystem.createDirectory(current, creationAttributes, EntryPathSymlinkPolicy.NoFollowFinal)
        }
    }
}

private fun listEachImpl(
    path: Path,
    options: ListOptions,
    visitor: (Path) -> Unit,
) {
    val listingPath = preparedPathForPathApi(path, options.symlinkPolicy, operation = FilesystemOperation.LIST.tag())
    val metadata = Filesystem.stat(listingPath, followSymlinks = options.followSymlinks)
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
    PlatformFilesystem.listEach(listingPath, visitor)
}

private fun listEntriesEachImpl(
    path: Path,
    options: ListOptions,
    visitor: (DirectoryEntry) -> Unit,
) {
    val listingPath = preparedPathForPathApi(path, options.symlinkPolicy, operation = FilesystemOperation.LIST.tag())
    val metadata = Filesystem.stat(listingPath, followSymlinks = options.followSymlinks)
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

    PlatformFilesystem.openDirectory(listingPath, options.followSymlinks).use { directory ->
        directory.listEntriesEach(visitor)
    }
}

private fun deleteImpl(
    path: Path,
    options: DeleteOptions,
) {
    validateRecursiveDeleteTarget(path, options)
    val targetPath =
        preparedPathForPathApi(
            path,
            lookupSymlinkPolicy(
                followSymlinks = options.symlinkPolicy.followsFinalComponent,
                rejectAnyInPath = options.symlinkPolicy.rejectsAnyInPath,
            ),
            operation = FilesystemOperation.DELETE.tag(),
        )
    val targetMetadataNoFollow = Filesystem.stat(targetPath, followSymlinks = false)
    if (!targetMetadataNoFollow.exists) {
        if (options.ignoreMissing) {
            return
        }
        throw FilesystemException(
            "Path does not exist: $path",
            path = path,
            code = FilesystemErrorCode.NOT_FOUND,
        )
    }
    val targetMetadataFollowed =
        if (options.symlinkPolicy.followsFinalComponent) {
            Filesystem.stat(targetPath, followSymlinks = true)
        } else {
            targetMetadataNoFollow
        }

    if (options.recursive && targetMetadataFollowed.isDirectory) {
        validateRecursiveDeleteTraversal(targetPath, options)
        val visitedDirectories =
            if (options.symlinkPolicy.followsFinalComponent) {
                HashSet<FileIdentity>()
            } else {
                null
            }
        val pending = ArrayDeque<Pair<Path, Boolean>>()
        pending.addLast(targetPath to false)

        while (pending.isNotEmpty()) {
            val (current, entered) = pending.removeLast()
            val currentMetadataNoFollow = Filesystem.stat(current, followSymlinks = false)
            if (!currentMetadataNoFollow.exists) {
                continue
            }
            val currentMetadataFollowed =
                if (options.symlinkPolicy.followsFinalComponent) {
                    Filesystem.stat(current, followSymlinks = true)
                } else {
                    currentMetadataNoFollow
                }

            if (!entered && currentMetadataFollowed.isDirectory) {
                rejectRecursiveDeleteDirectorySymlinkTraversal(
                    path = current,
                    noFollowMetadata = currentMetadataNoFollow,
                    followedMetadata = currentMetadataFollowed,
                    options = options,
                )
                if (visitedDirectories != null) {
                    val identity = currentMetadataFollowed.fileIdentity
                    if (identity != null && !visitedDirectories.add(identity)) {
                        PlatformFilesystem.deleteLeaf(current, ignoreMissing = false)
                        continue
                    }
                }
                pending.addLast(current to true)
                Filesystem.listEach(
                    current,
                    ListOptions(
                        lookupSymlinkPolicy(
                            followSymlinks = options.symlinkPolicy.followsFinalComponent,
                            rejectAnyInPath = options.symlinkPolicy.rejectsAnyInPath,
                        ),
                    ),
                ) { child ->
                    pending.addLast(child to false)
                }
                continue
            }

            PlatformFilesystem.deleteLeaf(current, ignoreMissing = false)
        }
        return
    }

    PlatformFilesystem.deleteLeaf(targetPath, ignoreMissing = false)
}

private fun validateRecursiveDeleteTraversal(
    targetPath: Path,
    options: DeleteOptions,
) {
    if (!options.recursive || !options.symlinkPolicy.followsFinalComponent) {
        return
    }
    val visitedDirectories = HashSet<FileIdentity>()
    val pending = ArrayDeque<Path>()
    pending.addLast(targetPath)

    while (pending.isNotEmpty()) {
        val current = pending.removeLast()
        val currentMetadataNoFollow = Filesystem.stat(current, followSymlinks = false)
        if (!currentMetadataNoFollow.exists) {
            continue
        }
        val currentMetadataFollowed = Filesystem.stat(current, followSymlinks = true)
        rejectRecursiveDeleteDirectorySymlinkTraversal(
            path = current,
            noFollowMetadata = currentMetadataNoFollow,
            followedMetadata = currentMetadataFollowed,
            options = options,
        )
        if (!currentMetadataFollowed.isDirectory) {
            continue
        }
        val identity = currentMetadataFollowed.fileIdentity
        if (identity != null && !visitedDirectories.add(identity)) {
            continue
        }
        Filesystem.listEach(
            current,
            ListOptions(
                lookupSymlinkPolicy(
                    followSymlinks = options.symlinkPolicy.followsFinalComponent,
                    rejectAnyInPath = options.symlinkPolicy.rejectsAnyInPath,
                ),
            ),
        ) { child ->
            pending.addLast(child)
        }
    }
}

private fun rejectRecursiveDeleteDirectorySymlinkTraversal(
    path: Path,
    noFollowMetadata: FileMetadata,
    followedMetadata: FileMetadata,
    options: DeleteOptions,
) {
    if (!options.recursive || !options.symlinkPolicy.followsFinalComponent) {
        return
    }
    if (!noFollowMetadata.isSymbolicLink || !followedMetadata.isDirectory) {
        return
    }
    throw FilesystemException(
        message =
            "Recursive delete with DeleteSymlinkPolicy.Follow refuses directory symlink: $path. " +
                "Delete the link with DeleteSymlinkPolicy.NoFollowFinal or target the referent directory explicitly.",
        path = path,
        code = FilesystemErrorCode.INVALID_ARGUMENT,
        operationKind = FilesystemOperation.DELETE,
        operationDetail = "delete",
    )
}

private fun validateRecursiveDeleteTarget(
    path: Path,
    options: DeleteOptions,
) {
    if (!options.recursive || options.allowDeleteRoot) {
        return
    }
    if (!isDangerousRecursiveDeletePath(path)) {
        return
    }
    throw FilesystemException(
        "Refusing recursive delete of root-like path without allowDeleteRoot=true: $path",
        path = path,
        code = FilesystemErrorCode.INVALID_ARGUMENT,
        operation = "delete",
    )
}

private fun readUpToAtImpl(
    handle: ReadableFileHandle,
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
    handle: WritableFileHandle,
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

private fun readMappedUpToAtImpl(
    region: ReadableMemoryMappedRegion,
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

private fun isRootPath(path: Path): Boolean {
    val normalized = trimTrailingSeparators(path.toString())
    return normalized.isNotEmpty() && normalized.length == pathRootLength(normalized)
}

private fun walkSequenceImpl(
    path: Path,
    options: TraversalOptions,
): Sequence<Path> = walkEntriesSequenceImpl(path, options).map { it.path }

private fun walkEntriesSequenceImpl(
    path: Path,
    options: TraversalOptions,
): Sequence<WalkEntry> =
    sequence {
        val rootPath = preparedPathForPathApi(path, options.symlinkPolicy, operation = FilesystemOperation.WALK.tag())
        val root = Filesystem.stat(rootPath, followSymlinks = options.followSymlinks)
        if (!root.exists) {
            return@sequence
        }

        val visitedDirectories =
            if (options.followSymlinks) {
                HashSet<FileIdentity>()
            } else {
                null
            }
        val pending = ArrayDeque<Pair<Path, Int>>()
        pending.addLast(rootPath to 0)

        while (pending.isNotEmpty()) {
            val (current, depth) = pending.removeLast()
            val metadata = Filesystem.stat(current, followSymlinks = options.followSymlinks)
            yield(WalkEntry(path = current, depth = depth, metadata = metadata))

            if (depth >= options.maxDepth) {
                continue
            }

            if (metadata.isDirectory) {
                if (visitedDirectories != null) {
                    val identity = metadata.fileIdentity
                    if (identity != null && !visitedDirectories.add(identity)) {
                        continue
                    }
                }
                Filesystem.list(current, ListOptions(options.symlinkPolicy))
                    .asReversed()
                    .forEach { child -> pending.addLast(child to (depth + 1)) }
            }
        }
    }
