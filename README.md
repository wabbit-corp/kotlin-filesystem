# kotlin-filesystem

`kotlin-filesystem` is a Kotlin Multiplatform library for durable local filesystem work where
positional IO matters more than stream-style APIs.

Public entry points:

- `FileSystem` is the main abstraction for provider-backed implementations.
- `LocalFileSystem` is the default platform implementation.
- `Filesystem` remains as the source-compatible singleton facade over `LocalFileSystem`.
- `DirectoryHandle` is the new relative-entry layer for directory-scoped work.
- `RootHandle` plus `RelativePath` is the multi-segment rooted capability layer.

Current feature set:

- `pread`/`pwrite` style reads and writes with `Long` offsets
- file sizing, truncation, and metadata queries
- rich `FileMetadata` with timestamps, change time, POSIX mode bits, DOS attributes, owner/group hints, link count, weak file identity, structured POSIX/Windows file IDs where available, allocation hints, and weak change stamps
- weak file stamps and best-effort same-file detection
- temp file and temp directory creation
- open/create options that can refuse final-path symlink traversal, plus whole-path symlink rejection helpers; Linux path-based file/directory/atomic-append opens additionally try kernel-enforced `openat2` resolution when available, with best-effort fallback elsewhere
- convenience whole-file helpers for `readAllBytes`, `writeAllBytes`, append, atomic append, and copy
- `copyResult(...)`, sparse-aware `copySparseResult(...)`, and best-effort `cloneOrCopyResult(...)` helpers with `CopyResult` reporting
- first-class `copyTree(...)`, `syncTree(...)`, and `replaceTree(...)` helpers with `TreeTransferOptions` / `TreeTransferResult` reporting
- crash-safe temp-file replace with atomic rename where supported; Linux now prefers unnamed `O_TMPFILE` staging when the running kernel and filesystem allow it
- file sync, data sync, and directory sync with explicit capability reporting
- public metadata mutation for timestamps, POSIX mode bits, and DOS attributes
- replace durability reporting that distinguishes full crash durability from platforms without parent-directory durability
- directory creation, streaming and materialized listing helpers, rich `DirectoryEntry` / `WalkEntry` enumeration models, lazy walks, and streaming recursive delete
- `DirectoryHandle` APIs for single-entry relative open/stat/list/create/delete/move/link/readlink/sync operations
- `RootHandle` APIs for multi-segment rooted open/stat/list and nested directory traversal with explicit resolution policy
- POSIX raw-name APIs for byte-true directory traversal when filenames are not valid Unicode
- symbolic-link and hard-link APIs
- `mmap` regions plus whole-file helpers and common binary view APIs for bytes, `U16`, `U32`, `U64`, and copied byte ranges
- explicit preallocation, advisory range locking, and sparse hole punching where supported
- platform interop for importing and exporting `FileChannel`, POSIX file descriptor, and Windows `HANDLE` backed file handles, with explicit borrow-versus-adopt ownership
- compression intentionally kept out of this library; pair it with a separate codec module

Current target set:

- JVM
- Android
- Linux x64
- Windows x64 (`mingwX64`)
- macOS x64 and arm64
- iOS arm64 and simulator arm64

## Platform Notes

Use `Filesystem.capabilities()` to branch on platform-specific durability and storage features.

`atomicReplace(...)` and `atomicReplaceBytes(...)` may throw after the replacement move has already
succeeded. For example, a later file or directory sync can fail after the target has already been
updated. An exception from those APIs does not imply that the old target survived.

Those APIs now always try the strongest replace move the backend might support. If
`Filesystem.capabilities().atomicReplace` is `GUARANTEED` or `BEST_EFFORT`, the library attempts
an atomic move first. `ReplaceOptions.atomicMoveFallback` then controls what happens if the runtime
rejects that atomic move for the current path or filesystem:

- `FALLBACK_TO_NON_ATOMIC` retries as a plain replace move
- `FAIL` surfaces the atomic-move failure instead of falling back

`ReplaceOptions` also has execution requirements for callers that want the API to enforce their
minimum bar instead of inspecting capabilities out-of-band:

- `requireAtomicMoveAttempt = true` fails before any side effects if the backend cannot even try an atomic rename
- `requireDirectorySyncAvailability = true` fails before any side effects if directory sync is unavailable
- `minimumReplaceDurability = ReplaceDurability.FULLY_DURABLE` fails before any side effects unless the backend can honestly provide fully durable replace semantics

Use `requireAtomicMoveAttempt = true` with `atomicMoveFallback = FALLBACK_TO_NON_ATOMIC` when
“attempt atomic first, but fallback is acceptable after a real attempt” is the desired policy.
Use `atomicMoveFallback = FAIL` when the caller requires actual atomic-move success rather than
just an attempt.

Use `atomicReplaceResult(...)` or `atomicReplaceBytesResult(...)` when the caller needs to know
which path actually completed. The returned `AtomicReplaceResult` reports whether the final move
was `AtomicReplaceOutcome.Atomic`, `AtomicReplaceOutcome.NonAtomicFallback`, or
`AtomicReplaceOutcome.NonAtomicDirect`, and also reports the requested-vs-applied metadata
preservation outcome for the temp-file replay phase.

The primary `atomicReplace(...)` writer overload is now handle-only. The older `(handle, tempPath)`
overload still exists for compatibility, but that `tempPath` is advisory only and may not name a
visible filesystem entry. On Linux, unnamed `O_TMPFILE` staging means the replacement inode can
stay out of the directory namespace until the final publish step.

`ReplaceOptions.targetPathPolicy` is the symlink-sensitive replace knob. The default
`REPLACE_PATH_ENTRY` matches actual rename/replace semantics: the library replaces the target
pathname entry itself and does not “follow the final symlink.” Use `REJECT_ANY_IN_PATH` if you
want a best-effort preflight rejection of symlinks while resolving the target path. The older
`targetSymlinkPolicy` compatibility field is deprecated because replace never had a meaningful
follow-vs-nofollow final-component distinction.

By default, `atomicReplace(...)` also does a best-effort permission-preservation pass when the
target already exists. That keeps basic mode bits such as executability from being reset to temp
file defaults on POSIX filesystems. The richer `ReplaceOptions.metadataPreservation` profile now
lets you request specific metadata categories such as POSIX mode, DOS attrs, modified/access
timestamps, and creation time. The older `preservePermissions` / `preserveTimestamps` booleans are
still supported as compatibility shims and map to `MetadataPreservationProfile.PERMISSIONS` and
`MetadataPreservationProfile.LEGACY_TIMESTAMPS`.

`writeAllBytes(...)` and the simple append helpers are convenience operations. They do not provide
crash-safe replace semantics. Use `openAtomicAppend(...)` or `appendBytesAtomically(...)` when you
need provider-backed append semantics instead of “compute EOF in user code.”

`copy(...)` now has a `CopyOptions(...)` overload for best-effort metadata preservation via
`metadataPreservation`, plus whole-path symlink rejection on source and target paths. Use
`copyResult(...)` when the caller needs structured reporting about which requested preservation
aspects were actually applied. The current implementation can preserve POSIX mode bits, the common
DOS attribute set, modified/access timestamps, and creation time where the backend can actually set
them.

Single-entry relative directory operations now use `EntryName` instead of raw `Path` values.
That keeps `DirectoryHandle` / `RootHandle` leaf names distinct from full filesystem paths and
matches the actual contract the APIs were already enforcing.

`copyResult(...)`, `copySparseResult(...)`, and `cloneOrCopyResult(...)` return a `CopyResult` that
reports whether the data path was:

- `BUFFERED` for a plain byte copy
- `FAST_COPY` for an in-kernel or provider-level bulk copy path
- `SPARSE_AWARE` for a zero-run-skipping sparse-aware copy
- `CLONE` for a real clone/reflink fast path
- `SYMLINK` when `SymlinkPolicy.CopyLinkItself` recreated a symbolic-link entry

`copyTree(...)`, `syncTree(...)`, and `replaceTree(...)` build on the same leaf-copy semantics for
whole trees:

- `copyTree(...)` copies a file or directory root to the target path entry
- `syncTree(...)` always replaces conflicting entries but keeps target-only entries
- `replaceTree(...)` mirrors the source tree and deletes target-only entries

Those tree operations are deliberately not atomic or crash-safe. They are higher-level structural
helpers over `copy(...)`, directory creation, and recursive delete, not multi-entry transactions.
The default tree-source symlink policy is `SymlinkPolicy.CopyLinkItself`, so symlinked files and
directories are copied as link entries unless the caller explicitly opts into following them.

`copyResult(...)` now tries a backend fast-copy path before falling back to the buffered loop:

- JVM / Android use `FileChannel.transferTo(...)`
- Linux native tries `copy_file_range(...)`, then `sendfile(...)`
- Apple native uses `fcopyfile(..., COPYFILE_DATA)`

`cloneOrCopy(...)` now attempts a real clone/reflink first where the backend can do it, then falls
back to the fast-copy path above, then to the sparse-aware path. Linux native uses `FICLONE` when
the mounted filesystem accepts it. Apple native uses `fcopyfile(..., COPYFILE_CLONE_FORCE)` for a
best-effort CoW clone attempt.

`stat(...)` now exposes a larger common metadata shape:

- `FileMetadata.permissions` for POSIX mode bits where the backend can read them
- `FileMetadata.dosAttributes` for DOS read-only/hidden/system/archive flags where available
- `FileMetadata.owner` and `FileMetadata.group` as read-only best-effort identity hints, with
  typed ids such as `Uid`, `Gid`, and `Sid` instead of naked integers
- `FileMetadata.linkCount` and `FileMetadata.changedAt` where the backend can report them
- `FileMetadata.timestamps` as a grouped view over created/modified/accessed/changed time
- `FileMetadata.fileIdentity.objectId` for structured POSIX device/inode and Windows volume/file-id
  pairs where the backend can expose them. Native Windows now carries a typed `WindowsFileId`
  instead of a re-parsed hex string.
- `FileMetadata.allocation` for allocated-size/block-count and sparse/compressed hints where the backend can expose them
- `FileMetadata.posixFileFlags` on Apple platforms
- `FileMetadata.windowsReparseMetadata` on native Windows

`CreationAttributes.windowsSecurityDescriptor` is an immutable value object. It now defensive-copies
its self-relative bytes and uses content-based equality/hash semantics instead of exposing a mutable
`ByteArray` directly.

`statResult(...)` is the honest lookup-result API. It returns a sealed `StatResult`:

- `StatResult.Found(metadata)` when the path resolves to an existing entry
- `StatResult.Missing(path)` when the path does not resolve to an entry under the requested symlink policy

Public mutation is intentionally narrower than inspection:

- `setTimestamps(...)` is available on all backends, but support for individual fields is backend-dependent
- `setPosixPermissions(...)` is supported on POSIX and JVM/Android providers with a POSIX view
- `setDosAttributes(...)` is supported on Windows and JVM/Android providers with a DOS view
- `CopyResult.metadataPreservation` and `AtomicReplaceResult.metadataPreservation` report which requested preservation aspects were actually applied instead of silently implying success
- advanced preservation categories such as owner/group, ACLs, security descriptors, xattrs,
  file flags, and Windows reparse metadata are now expressible in the API but remain
  backend-dependent future work

`FilesystemException.platformError` is now a sealed platform-specific ADT rather than a
domain-plus-nullables bag:

- `FilesystemPlatformError.PosixErrno`
- `FilesystemPlatformError.WindowsWin32`
- `FilesystemPlatformError.JvmExceptionType`
- `FilesystemException.operationKind` is now stored directly by backends and helpers for
  programmatic branching, while `operationDetail` retains the human/backend label. The old
  `operation` string remains as a deprecated compatibility alias.

- `listEach(...)` is the low-level directory enumeration primitive. It streams unsorted entries
  through a callback and avoids materializing large directories just to iterate them once.
- `listEntriesEach(...)` is the richer directory-enumeration primitive. It yields relative
  `DirectoryEntry` names plus the resolved child `path`, and best-effort `typeHint`,
  `fileIdentity`, and cached `metadata` when the backend can expose them cheaply during
  enumeration.
- `list(...)` is a materialized convenience that preserves backend enumeration order, which is not
  specified across platforms or filesystems.
- `listSorted(...)` is the deterministic helper for callers and tests that want lexical ordering.
- `listEntries(...)` and `listEntriesSorted(...)` are the materialized convenience forms for
  `DirectoryEntry` enumeration. Entry names are always relative single-segment names, and
  library-produced entries also carry the resolved full child path.
- `walkEntriesSequence(...)` and `walkEntries(...)` are the rich traversal forms. They return
  `WalkEntry(path, depth, metadata)` so callers do not have to re-stat every visited node just to
  learn its type, identity, or traversal depth.
- `DirectoryHandle` accepts `EntryName` values only: no separators, no roots, and no `.` / `..`.
  Deeper traversal is explicit by opening child directories one level at a time.
- `DirectoryEntry.name`, `DirectoryHandle.list*()`, and `RootHandle.list*()` also use `EntryName`
  so single-segment names are no longer confused with full paths.
- `RelativePath` is the canonical multi-segment rooted path type. It rejects absolute paths,
  drive prefixes, UNC paths, empty segments, and `.` / `..` traversal.
- `Filesystem.openRoot(...)` and `DirectoryHandle.asRoot()` build a `RootHandle` for multi-segment
  relative traversal rooted at an already-open directory capability.
- `PosixRawDirectoryHandle.listRawEntriesEach(...)` and `listRawEntries(...)` are the byte-true
  POSIX variants. They preserve `PosixRawName` / `PosixRawPath` alongside the common
  `DirectoryEntry` view for filenames that are not valid Unicode.
- POSIX-native targets now also expose a raw-name layer through `PosixRawDirectoryHandle`:
  - open a normal anchor directory with `Filesystem.openDirectory(...)` and call `requirePosixRawDirectoryHandle()`
  - or call the POSIX-only convenience `Filesystem.openPosixRawDirectory(...)`
  - use `PosixRawName` for single directory entries and `PosixRawPath` / `readRawLink(...)` for byte-true symlink targets
  - raw entry operations are backed by `openat`/`fstatat`/`mkdirat`/`unlinkat`/`renameat`/`linkat`/`symlinkat`/`readlinkat` wrappers so invalid UTF-8 names do not get lossy string-decoded on the way in or out
- `createDirectory(...)` is strict single-level creation and now fails with `ALREADY_EXISTS` if the
  path already exists. Use `createDirectories(...)` for idempotent parent creation.
- Recursive `delete(...)` uses explicit post-order traversal instead of `walk(...).toList().reversed()`,
  so large trees are deleted without first materializing the full descendant set in memory.

- Linux is the strongest durability target today:
  - real `fdatasync`
  - directory sync
  - `statx`-backed creation timestamps where available
  - `FICLONE`-backed clone/reflink attempts in `cloneOrCopy(...)` when the mounted filesystem supports them
  - `copy_file_range(...)` / `sendfile(...)` fast-copy fallbacks for `copyResult(...)`
  - unnamed `O_TMPFILE` staging for `atomicReplace(...)` when the mounted filesystem supports it, with late `linkat(...)` publication
  - sparse hole punching
- Native Windows reports directory sync as unsupported. `atomicReplace` is available there, but `replaceDurability` is `NO_DIRECTORY_DURABILITY` because native replace cannot be paired with an honest parent-directory sync.
- Native Windows and Windows-hosted JVM still attempt atomic replace moves first when the runtime
  offers them, but durability remains weaker there because successful replacement cannot be paired
  with honest parent-directory sync.
- Native Windows and Windows-hosted JVM preserve the common DOS attribute set during copy/replace
  when requested, but they still do not promise full ACL or security-descriptor cloning.
- Native Windows `SyncMode.DATA` uses `NtFlushBuffersFileEx(FLUSH_FLAGS_FILE_DATA_ONLY)` when available and can be disabled with `KOTLIN_FILESYSTEM_WINDOWS_DISABLE_NT_DATA_SYNC=1`. It still does not imply POSIX-style directory durability.
- Apple `SyncMode.DATA` is best-effort and currently maps to `fsync`. Full sync uses `F_FULLFSYNC`.
- Apple native uses `fcopyfile(...)` for fast data copies and clone attempts where the filesystem supports them.
- JVM and Android use Java/NIO for the main backend. `SyncMode.DATA` and preallocation are emulated there. Unix-hosted JVM reports `replaceDurability = FULLY_DURABLE`; Windows-hosted JVM and Android report `replaceDurability = NO_DIRECTORY_DURABILITY`.
- `Filesystem.capabilities()` is a backend-wide guarantee summary, not a per-path probe. Capability values now mean `GUARANTEED`, `BEST_EFFORT`, or `UNAVAILABLE`. The old `CapabilitySupport.SUPPORTED`, `EMULATED`, and `UNSUPPORTED` names remain as deprecated aliases for compatibility.
- `noReplaceMove` reports whether `move(..., replaceExisting = false)` is backed by a real no-clobber primitive on that backend.
- `atomicAppend` reports whether append-only handles are backed by a real append mode or an emulated/provider-level path.
- `noSymlinkPathResolution` reports whether whole-path symlink rejection is enforced natively or by a best-effort preflight walk.
- JVM-like `memoryMap` capability is downgraded to `BEST_EFFORT` when deterministic mapped-buffer cleanup is not available through `sun.misc.Unsafe.invokeCleaner`. Mapping still works, but prompt unmap becomes best-effort.
- `mmap` is segmented across JVM, POSIX, and Windows backends, so large mapped regions are no longer limited to a single 2 GiB view.
- The common mmap API is binary-oriented and cross-platform, but truly direct zero-copy escape hatches remain platform-specific:
  - `asByteBuffer()` on JVM
  - `pointer()` on native backends
- JVM and Android report `directMappedViews = BEST_EFFORT`, not `GUARANTEED`, because segmented mappings only expose direct `ByteBuffer` views for slices that fit within a single mapped segment. Other slices fall back to the common copied-window path.
- Sparse hole punching is currently `BEST_EFFORT` on Linux and Windows, `UNAVAILABLE` on Apple and JVM/Android.
- Sparse-aware copy works on every backend because it can fall back to skipping all-zero writes and
  truncating the destination to the source's logical length. Hole punching is then used as an
  extra deallocation pass where the backend supports it.
- `FileMetadata.fileIdentity` is an opaque best-effort same-file hint, not a content hash or durable serialized identity. Use `Filesystem.sameFile(...)` for pairwise comparison and `FileStamp` only as a cheap maybe-changed hint.
- Path-based APIs now use explicit `SymlinkPolicy` values instead of overloading booleans with multiple meanings:
  - `SymlinkPolicy.Follow`
  - `SymlinkPolicy.NoFollowFinal`
  - `SymlinkPolicy.RejectAnyInPath`
  - `SymlinkPolicy.CopyLinkItself` for copy sources
- Public path-inspection and traversal defaults remain conservative: `exists`, `stat`, `list`, `walk`, and recursive `delete` default to `SymlinkPolicy.NoFollowFinal`. Open and same-file helpers still default to `SymlinkPolicy.Follow`.
- `SymlinkPolicy.NoFollowFinal` is still a final-path-component-only policy for the regular APIs. `SymlinkPolicy.RejectAnyInPath` adds whole-path rejection on top: most backends still enforce that with the same best-effort user-space preflight as `requireNoSymlinksInPath(...)` and the `open*BestEffortNoSymlinks(...)` helpers, while Linux path-based `open`, `openDirectory`, and `openAtomicAppend` additionally try kernel-enforced `openat2` resolution when the running kernel supports it. Capability still reports `noSymlinkPathResolution = BEST_EFFORT` because older kernels and non-Linux backends fall back to the user-space path walk.
- `RootHandle` is the real multi-segment capability traversal layer:
  - JVM uses `SecureDirectoryStream` when the provider exposes it and otherwise degrades to verified-path fallback semantics.
  - Native POSIX routes rooted child stat/open/create work through handle-relative `openat`/`fstatat`/`mkdirat` operations, including the raw-name POSIX escape hatch for non-Unicode filenames.
  - Native Windows currently exposes rooted traversal with `VERIFIED_PATH_FALLBACK` semantics; the root is guarded against obvious retargeting, but child operations are still path-reopened until NT root-directory-relative opens are added.
- `DirectoryHandle` mutation is strongest on native POSIX, where relative delete/move/link/readlink are anchored to the opened directory fd. JVM secure-directory handles can do anchored relative delete and replace-existing move through `SecureDirectoryStream`, but the JDK does not expose anchored hard-link, symlink-creation, or readlink primitives, so those remain unavailable on anchored JVM handles and only work on verified-path fallback handles.
- `ResolutionPolicy.RejectAnyInPath` on `RootHandle` is the honest whole-path symlink knob. On
  anchored backends it rejects symlinks segment-by-segment during rooted traversal instead of doing
  a separate user-space preflight walk.
- Native Windows file identity now prefers `GetFileInformationByHandleEx(FileIdInfo)` and falls back to legacy handle indexes when the newer query is unavailable.
- `CopyOptions(sourceSymlinkPolicy = SymlinkPolicy.CopyLinkItself)` now copies the link entry itself instead of treating “no follow” as a path that usually fails at open time.
- JVM/Android, POSIX, and native Windows all implement `createSymbolicLink(...)`, `readLink(...)`, and `createHardLink(...)`. Native Windows `readLink(...)` supports symbolic links and junctions by reading the underlying reparse-point target.
- Handle interop is intentionally explicit:
  - JVM/Android can import and borrow `FileChannel` instances, but standard Java does not expose a truthful duplicate operation, so `duplicateFileChannel()` reports `UNSUPPORTED`.
  - POSIX-native targets can import adopted or borrowed fds, return the borrowed fd for low-level interop, and duplicate with `dup`.
  - Native Windows can import adopted or borrowed `HANDLE`s, return the borrowed handle, and duplicate it with `DuplicateHandle`.

## Verification

The project is set up to verify:

- JVM tests
- native runtime tests on Linux, macOS, and Windows
- Android compile smoke checks
- iOS compile smoke checks

Typical CI coverage is:

- Linux: `jvmTest`, `linuxX64Test`, `compileAndroidMain`
- macOS: native macOS test on host arch, plus compile checks for both macOS targets and both iOS targets
- Windows: `jvmTest`, `mingwX64Test`
