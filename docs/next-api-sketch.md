# Next API Sketch

This document sketches the next round of filesystem API additions after the
readable/writable handle split.

Status:
- design sketch only
- not implemented yet
- intended to keep traversal, delete, and durability semantics aligned

## Goals

- make symlink handling explicit instead of implicit
- expose a durable directory-creation path
- cover the next obvious convenience operations
- leave room for later metadata-preserving replace and copy semantics

## 1. Shared Traversal Policy

Traversal and recursive delete should use the same policy type so semantics do
not drift.

```kotlin
data class TraversalOptions(
    val followSymlinks: Boolean = false,
    val visitRoot: Boolean = true,
    val maxDepth: Int = Int.MAX_VALUE,
    val cycleHandling: CycleHandling = CycleHandling.ERROR,
)

enum class CycleHandling {
    ERROR,
    SKIP_RECURSION,
}
```

Semantics:
- `followSymlinks = false`: symlink entries are yielded as entries, but not traversed
- `followSymlinks = true`: symlinked directories may be traversed
- `maxDepth = 0`: only the root is visited if `visitRoot = true`
- `cycleHandling = ERROR`: fail on a detected cycle
- `cycleHandling = SKIP_RECURSION`: keep the entry, but do not recurse into it

Cycle detection should be best-effort and platform-aware:
- JVM: use `fileKey()` when available, else normalized real path
- POSIX: prefer `(dev, inode)`
- Windows native: prefer volume serial + file index

## 2. Traversal API

```kotlin
object Filesystem {
    fun walkSequence(
        path: Path,
        options: TraversalOptions = TraversalOptions(),
    ): Sequence<Path>

    fun walk(
        path: Path,
        options: TraversalOptions = TraversalOptions(),
    ): List<Path> = walkSequence(path, options).toList()
}
```

Notes:
- keep current preorder traversal unless there is a strong reason to change it
- root missing should still yield an empty sequence rather than throw

## 3. Recursive Delete Policy

`delete(recursive = true)` should stop depending on hidden nofollow behavior.

```kotlin
data class DeleteOptions(
    val recursive: Boolean = false,
    val ignoreMissing: Boolean = true,
    val traversal: TraversalOptions = TraversalOptions(),
)

object Filesystem {
    fun delete(
        path: Path,
        options: DeleteOptions = DeleteOptions(),
    )
}
```

Semantics:
- non-recursive delete still deletes exactly one entry
- recursive delete should default to `followSymlinks = false`
- when `followSymlinks = false`, deleting a directory symlink deletes the link, never its target

Compatibility note:
- keep the existing overload as a forwarding convenience only if compatibility is desired
- otherwise replace it outright

## 4. List Policy

`list()` is less dangerous than walk/delete, but it still benefits from explicit link semantics.

```kotlin
data class ListOptions(
    val followSymlinks: Boolean = true,
)

object Filesystem {
    fun list(
        path: Path,
        options: ListOptions = ListOptions(),
    ): List<Path>
}
```

Recommended behavior:
- `followSymlinks = true` means a directory symlink can be listed as a directory
- `followSymlinks = false` means a directory symlink is rejected with `NOT_DIRECTORY`

## 5. Durable Directory Creation

This should be an explicit API, not a hidden side effect of `createDirectories()`.

```kotlin
data class DirectoryCreateOptions(
    val createParents: Boolean = true,
    val syncParents: Boolean = false,
)

data class CreatedDirectoryChain(
    val created: List<Path>,
)

object Filesystem {
    fun createDirectory(
        path: Path,
        options: DirectoryCreateOptions = DirectoryCreateOptions(createParents = false),
    ): CreatedDirectoryChain

    fun createDirectories(
        path: Path,
        options: DirectoryCreateOptions = DirectoryCreateOptions(),
    ): CreatedDirectoryChain
}
```

Semantics:
- return the directories that were actually created
- when `syncParents = true`, sync the created chain top-down
- if the platform cannot honestly sync directories, either:
  - throw when `syncParents = true`, or
  - add a separate `DurabilityRequirement` flag if you want downgrade behavior

Recommended first cut:
- no downgrade flag
- if durable creation is requested and unsupported, throw `UNSUPPORTED`

## 6. Temporary Directory Support

```kotlin
object Filesystem {
    fun createTempDirectory(
        parent: Path,
        prefix: String = ".tmp-",
    ): Path
}
```

Semantics:
- create exactly one new directory
- fail if the generated candidate already exists and retry internally
- do not silently create parents

## 7. Symlink Operations

These belong with explicit traversal policy.

```kotlin
object Filesystem {
    fun readLink(path: Path): Path

    fun createSymlink(
        link: Path,
        target: Path,
        replaceExisting: Boolean = false,
    )
}
```

Semantics:
- `readLink()` returns the raw stored target, not a resolved absolute path
- `createSymlink(..., replaceExisting = true)` should replace an existing link atomically where possible
- if the target platform needs elevated privileges or developer mode for symlink creation, surface that as `ACCESS_DENIED` or `UNSUPPORTED`, not a silent fallback

Possible later addition:

```kotlin
fun createDirectorySymlink(
    link: Path,
    target: Path,
    replaceExisting: Boolean = false,
)
```

Only add that if Windows needs the distinction in the public API.

## 8. Append Mode

Append needs to be explicit because it changes write semantics.

```kotlin
data class OpenOptions(
    val read: Boolean = false,
    val write: Boolean = false,
    val create: Boolean = false,
    val createNew: Boolean = false,
    val truncateExisting: Boolean = false,
    val append: Boolean = false,
)

object Filesystem {
    fun openAppend(
        path: Path,
        create: Boolean = true,
        createNew: Boolean = false,
    ): FileHandle
}
```

Semantics:
- `append = true` requires `write = true`
- `append = true` conflicts with positional writes if you want strong semantics

Recommended first cut:
- keep `writeAt()` available, but document that append handles only guarantee append semantics for normal sequential writes

Cleaner long-term option:
- add `AppendFileHandle` later if this proves too loose

## 9. Metadata-Preserving Replace

This needs a narrower model than “preserve everything”.

```kotlin
data class ReplaceMetadataPolicy(
    val preserveModeBits: Boolean = false,
    val preserveOwnership: Boolean = false,
    val preserveTimestamps: Boolean = false,
    val preserveExtendedAttributes: Boolean = false,
)

data class ReplaceOptions(
    val createParentDirectories: Boolean = true,
    val syncFile: Boolean = true,
    val syncDirectory: Boolean = true,
    val fileSyncMode: SyncMode = SyncMode.FULL,
    val tempPrefix: String? = null,
    val tempSuffix: String = ".tmp",
    val metadataPolicy: ReplaceMetadataPolicy = ReplaceMetadataPolicy(),
)
```

Recommended first cut:
- implement `preserveModeBits` first
- leave ownership, ACL, and xattr preservation unsupported until each backend is explicit

If a requested preservation mode is unsupported:
- either throw `UNSUPPORTED`
- or preserve only what is possible and return a result object

Recommended first cut:
- throw `UNSUPPORTED`

## 10. Copy

Copy is useful, but should not overload the replace path.

```kotlin
data class CopyOptions(
    val replaceExisting: Boolean = false,
    val copyMetadata: Boolean = false,
    val followSymlinks: Boolean = true,
)

object Filesystem {
    fun copy(
        source: Path,
        target: Path,
        options: CopyOptions = CopyOptions(),
    )
}
```

Recommended first cut:
- regular files only
- symlink behavior explicit through `followSymlinks`
- recursive copy can come later if needed

## Recommended Implementation Order

1. `TraversalOptions`, `walkSequence`, `walk`, and `DeleteOptions`
2. durable directory creation
3. `createTempDirectory`
4. `readLink` and `createSymlink`
5. append mode
6. metadata-preserving replace
7. `copy`

## Tests To Add With These APIs

- traversal with `followSymlinks = false` on directory symlinks
- traversal with `followSymlinks = true` plus cycle detection
- recursive delete with both symlink policies
- durable directory creation syncing exactly the created chain
- `createTempDirectory` collision retry behavior
- dangling symlink `list` / `walk` semantics
- append mode correctness under interleaved writes
- metadata-preserving replace mode-bit preservation on JVM and POSIX
