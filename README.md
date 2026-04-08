# kotlin-filesystem

`kotlin-filesystem` is a Kotlin Multiplatform library for durable local filesystem work where
positional IO matters more than stream-style APIs.

Current feature set:

- `pread`/`pwrite` style reads and writes with `Long` offsets
- file sizing, truncation, and metadata queries
- crash-safe temp-file replace with atomic rename where supported
- file sync, data sync, and directory sync with explicit capability reporting
- replace durability reporting that distinguishes full crash durability from platforms without parent-directory durability
- directory creation, listing, lazy walks, and recursive delete helpers
- `mmap` regions plus common binary view APIs for bytes, `U16`, `U32`, `U64`, and copied byte ranges
- explicit preallocation, advisory range locking, and sparse hole punching where supported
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

- Linux is the strongest durability target today:
  - real `fdatasync`
  - directory sync
  - `statx`-backed creation timestamps where available
  - sparse hole punching
- Native Windows reports directory sync as unsupported. `atomicReplace` is available there, but `replaceDurability` is `NO_DIRECTORY_DURABILITY` because native replace cannot be paired with an honest parent-directory sync.
- Native Windows `SyncMode.DATA` uses `NtFlushBuffersFileEx(FLUSH_FLAGS_FILE_DATA_ONLY)` when available and can be disabled with `KOTLIN_FILESYSTEM_WINDOWS_DISABLE_NT_DATA_SYNC=1`. It still does not imply POSIX-style directory durability.
- Apple `SyncMode.DATA` is best-effort and currently maps to `fsync`. Full sync uses `F_FULLFSYNC`.
- JVM and Android use Java/NIO for the main backend. `SyncMode.DATA` and preallocation are emulated there. Unix-hosted JVM reports `replaceDurability = FULLY_DURABLE`; Windows-hosted JVM and Android report `replaceDurability = NO_DIRECTORY_DURABILITY`.
- `mmap` is segmented across JVM, POSIX, and Windows backends, so large mapped regions are no longer limited to a single 2 GiB view.
- The common mmap API is binary-oriented and cross-platform, but truly direct zero-copy escape hatches remain platform-specific:
  - `asByteBuffer()` on JVM
  - `pointer()` on native backends
- Sparse hole punching is currently supported on Linux and Windows, unsupported on Apple and JVM/Android.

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
