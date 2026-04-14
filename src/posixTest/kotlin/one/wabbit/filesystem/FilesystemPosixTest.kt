@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.io.files.Path
import kotlin.time.Instant
import platform.posix.EBADF
import platform.posix.EACCES
import platform.posix.EAGAIN
import platform.posix.EIO
import platform.posix.EINTR
import platform.posix.ENOENT
import platform.posix.FD_CLOEXEC
import platform.posix.F_GETFD
import platform.posix.F_GETFL
import platform.posix.F_SETLK
import platform.posix.F_SETFL
import platform.posix.F_UNLCK
import platform.posix.F_WRLCK
import platform.posix.O_APPEND
import platform.posix.O_NONBLOCK
import platform.posix.O_RDWR
import platform.posix.O_WRONLY
import platform.posix.SEEK_SET
import platform.posix._exit
import platform.posix.close as posixClose
import platform.posix.dup2
import platform.posix.errno
import platform.posix.execv
import platform.posix.fcntl
import platform.posix.fork
import platform.posix.getenv
import platform.posix.memcpy
import platform.posix.mkfifo
import platform.posix.open
import platform.posix.pipe
import platform.posix.read
import platform.posix.symlink
import platform.posix.usleep
import platform.posix.waitpid
import platform.posix.write

private fun entryName(value: String): EntryName = EntryName.parse(value)

private fun isCaseInsensitiveDirectory(path: Path): Boolean {
    val token = "CaseProbe-${Random.nextInt().toUInt().toString(16)}"
    val probe = childOf(path, "$token.tmp")
    val alias = childOf(path, "${token.lowercase()}.tmp")
    Filesystem.atomicReplaceBytes(probe, byteArrayOf(1))
    return try {
        probe != alias && Filesystem.exists(alias, followSymlinks = false)
    } finally {
        Filesystem.delete(probe, recursive = false, ignoreMissing = true)
        if (alias != probe) {
            Filesystem.delete(alias, recursive = false, ignoreMissing = true)
        }
    }
}

class FilesystemPosixTest {
    @Test
    fun retryPosixIntCallRetriesEintrUntilSuccess() {
        val scriptedErrnos = ArrayDeque(listOf(EINTR, EINTR, 0))
        var calls = 0

        val result =
            retryPosixIntCall(errnoProvider = { scriptedErrnos.removeFirst() }) {
                calls += 1
                if (calls < 3) -1 else 17
            }

        assertEquals(17, result)
        assertEquals(3, calls)
    }

    @Test
    fun retryPosixSsizeCallStopsAfterNonEintrFailure() {
        val scriptedErrnos = ArrayDeque(listOf(EINTR, EIO))
        var calls = 0

        val result =
            retryPosixSsizeCall(errnoProvider = { scriptedErrnos.removeFirst() }) {
                calls += 1
                -1L
            }

        assertEquals(-1L, result)
        assertEquals(2, calls)
    }

    @Test
    fun posixModeBitsClassifySpecialEntryKinds() {
        assertEquals(EntryType.FIFO, entryTypeOfPosixModeBits(POSIX_MODE_FIFO))
        assertEquals(EntryType.SOCKET, entryTypeOfPosixModeBits(POSIX_MODE_SOCKET))
        assertEquals(EntryType.BLOCK_DEVICE, entryTypeOfPosixModeBits(POSIX_MODE_BLOCK_DEVICE))
        assertEquals(EntryType.CHARACTER_DEVICE, entryTypeOfPosixModeBits(POSIX_MODE_CHARACTER_DEVICE))
        assertEquals(EntryType.FILE, entryTypeOfPosixModeBits(POSIX_MODE_FILE))
        assertEquals(EntryType.DIRECTORY, entryTypeOfPosixModeBits(POSIX_MODE_DIRECTORY))
        assertEquals(EntryType.SYMLINK, entryTypeOfPosixModeBits(POSIX_MODE_SYMLINK))
    }

    @Test
    fun statClassifiesFifoAsSpecialFile() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-stat-fifo-")
        try {
            val fifo = childOf(tempDir, "pipe")
            check(mkfifo(fifo.toString(), 0x180.convert()) == 0) { "mkfifo failed for $fifo" }

            val metadata = Filesystem.stat(fifo, followSymlinks = false)

            assertEquals(EntryType.FIFO, metadata.type)
            assertTrue(metadata.isFifo)
            assertTrue(metadata.isSpecialFile)
            assertNull(metadata.size)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun errnoExceptionExposesStructuredDiagnostics() {
        val error = errnoException("open", Path("/tmp/missing"), explicitErrno = ENOENT)

        assertEquals(FilesystemErrorCode.NOT_FOUND, error.code)
        assertEquals(FilesystemOperation.OPEN, error.operationKind)
        assertEquals("open", error.operationDetail)
        val platform = assertNotNull(error.platformError)
        assertTrue(platform is FilesystemPlatformError.PosixErrno)
        assertEquals(FilesystemPlatformErrorDomain.POSIX_ERRNO, platform.domain)
        assertEquals(ENOENT.toLong(), platform.rawCode)
        assertTrue(error.isNameResolutionLike)
        assertFalse(error.isPermissionLike)
        assertFalse(error.isRetryable)
    }

    @Test
    fun posixTempDirectoryPathTreatsEmptyTmpdirAsUnset() {
        assertEquals(Path("/tmp"), posixTempDirectoryPath(null))
        assertEquals(Path("/tmp"), posixTempDirectoryPath(""))
        assertEquals(Path("/var/tmp"), posixTempDirectoryPath("/var/tmp"))
    }

    @Test
    fun errnoExceptionPreservesExplicitTypedOperationKind() {
        val error =
            errnoException(
                "getrandom",
                Path("/dev/urandom"),
                explicitErrno = EIO,
                operationKind = FilesystemOperation.GETRANDOM,
            )

        assertEquals(FilesystemOperation.GETRANDOM, error.operationKind)
        assertEquals("getrandom", error.operationDetail)
    }

    @Test
    fun listDoesNotTreatReaddirErrorsAsEof() {
        val path = Path("/tmp/list-error")
        val scriptedNames = ArrayDeque(listOf(".", "..", "r.0.0.mca", null))
        var scriptedErrno = 0
        val emitted = mutableListOf<Path>()

        val error =
            assertFailsWith<FilesystemException> {
                forEachDirectoryEntry(
                    path = path,
                    directory = Unit,
                    readEntryName = {
                        val next = scriptedNames.removeFirst()
                        if (next == null) {
                            scriptedErrno = EIO
                        }
                        next
                    },
                    errnoProvider = { scriptedErrno },
                    emit = emitted::add,
                )
            }

        assertEquals(listOf(childOf(path, "r.0.0.mca")), emitted)
        assertEquals(FilesystemErrorCode.IO, error.code)
        assertEquals(FilesystemOperation.LIST, error.operationKind)
        assertEquals(path, error.path)
    }

    @Test
    fun rawDirectoryEntriesExposeRawNamesAndFullPaths() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-raw-entries-")
        try {
            val regionDir = childOf(tempDir, "region")
            val nestedDir = childOf(regionDir, "nested")
            val file = childOf(regionDir, "r.0.0.mca")
            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(file, "payload".encodeToByteArray())

            Filesystem.openPosixRawDirectory(regionDir).use { directory ->
                val entries = directory.listRawEntriesSorted()

                assertEquals(
                    listOf(PosixRawName.utf8("nested"), PosixRawName.utf8("r.0.0.mca")),
                    entries.map { it.rawName },
                )
                assertEquals(
                    listOf(entryName("nested"), entryName("r.0.0.mca")),
                    entries.map { it.name },
                )
                assertEquals(
                    listOf(nestedDir, file),
                    entries.map { assertNotNull(it.path) },
                )
                assertEquals(
                    listOf(
                        directory.rawPath.resolve(PosixRawName.utf8("nested")),
                        directory.rawPath.resolve(PosixRawName.utf8("r.0.0.mca")),
                    ),
                    entries.map { it.rawPath },
                )
                assertEquals(
                    listOf(EntryType.DIRECTORY, EntryType.FILE),
                    entries.map { it.typeHint },
                )
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun moveWithoutReplaceLeavesTargetAndSourceWhenTargetExists() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-move-")
        try {
            val source = childOf(tempDir, "source.tmp")
            val target = childOf(tempDir, "target.tmp")
            Filesystem.atomicReplaceBytes(source, "source-data".encodeToByteArray())
            Filesystem.atomicReplaceBytes(target, "target-data".encodeToByteArray())

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.move(source, target, replaceExisting = false, atomic = true)
                }
            assertEquals(FilesystemErrorCode.ALREADY_EXISTS, error.code)
            assertEquals(source, error.path)
            assertEquals(target, error.targetPath)
            assertTrue(error.message.orEmpty().contains(source.toString()))
            assertTrue(error.message.orEmpty().contains(target.toString()))

            Filesystem.openReadOnly(source).use { handle ->
                val bytes = ByteArray("source-data".length)
                assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                assertEquals("source-data", bytes.decodeToString())
            }

            Filesystem.openReadOnly(target).use { handle ->
                val bytes = ByteArray("target-data".length)
                assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                assertEquals("target-data", bytes.decodeToString())
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyPreservesTimestampsFromFollowedSourceSymlink() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-copy-link-meta-")
        try {
            val source = childOf(tempDir, "source.bin")
            val sourceLink = childOf(tempDir, "source-link.bin")
            val target = childOf(tempDir, "target.bin")
            val expectedModifiedAt = Instant.fromEpochMilliseconds(1_700_000_333_000L)

            Filesystem.atomicReplaceBytes(source, "copy-through-link".encodeToByteArray())
            setPosixFileTimes(source, expectedModifiedAt)
            check(symlink(source.toString(), sourceLink.toString()) == 0) { "symlink creation failed for $sourceLink" }

            Filesystem.copy(
                source = sourceLink,
                target = target,
                options =
                    CopyOptions(
                        metadataPreservation = MetadataPreservationProfile.TIMESTAMPS,
                        sourceSymlinkPolicy = SymlinkPolicy.Follow,
                    ),
            )

            assertEquals("copy-through-link", Filesystem.readAllBytes(target).decodeToString())
            assertEquals(expectedModifiedAt, assertNotNull(Filesystem.stat(target).modifiedAt))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun sparseAwareCopyPreservesLogicalBytes() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-copy-sparse-")
        try {
            val source = childOf(tempDir, "source.bin")
            val target = childOf(tempDir, "target.bin")
            val payload = byteArrayOf(0, 0, 0, 0, 21, 22, 23, 0, 0, 24)

            Filesystem.writeAllBytes(source, payload)

            val result = Filesystem.copySparseResult(source, target)

            assertEquals(CopyMethod.SPARSE_AWARE, result.method)
            assertEquals(payload.size.toLong(), result.bytesCopied)
            assertContentEquals(payload, Filesystem.readAllBytes(target))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyResultUsesFastCopyBackend() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-fast-copy-")
        try {
            val source = childOf(tempDir, "source.bin")
            val target = childOf(tempDir, "target.bin")
            val payload = ByteArray(256 * 1024) { index -> (index and 0x5F).toByte() }

            Filesystem.writeAllBytes(source, payload)

            val result = Filesystem.copyResult(source, target, CopyOptions())

            assertEquals(CopyMethod.FAST_COPY, result.method)
            assertEquals(payload.size.toLong(), result.bytesCopied)
            assertContentEquals(payload, Filesystem.readAllBytes(target))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyRejectsFifoSourcesBeforeStreaming() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-copy-fifo-")
        try {
            val source = childOf(tempDir, "source.fifo")
            val target = childOf(tempDir, "target.bin")
            check(mkfifo(source.toString(), 0x180.convert()) == 0) { "mkfifo failed for $source" }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.copy(source, target)
                }

            assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
            assertEquals(FilesystemOperation.COPY, error.operationKind)
            assertEquals(source, error.path)
            assertEquals(target, error.targetPath)
            assertFalse(Filesystem.exists(target))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyRejectsFifoTargetsBeforeWriting() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-copy-target-fifo-")
        try {
            val source = childOf(tempDir, "source.bin")
            val target = childOf(tempDir, "target.fifo")
            Filesystem.writeAllBytes(source, "region".encodeToByteArray())
            check(mkfifo(target.toString(), 0x180.convert()) == 0) { "mkfifo failed for $target" }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.copy(source, target)
                }

            assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
            assertEquals(FilesystemOperation.COPY, error.operationKind)
            assertEquals(source, error.path)
            assertEquals(target, error.targetPath)
            assertEquals("region", Filesystem.readAllBytes(source).decodeToString())
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyCanStreamIntoFifoTargetWhenSpecialFilePolicyExplicit() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-copy-target-fifo-explicit-")
        var readerFd = -1
        try {
            val source = childOf(tempDir, "source.bin")
            val target = childOf(tempDir, "target.fifo")
            val payload = "region".encodeToByteArray()
            Filesystem.writeAllBytes(source, payload)
            check(mkfifo(target.toString(), 0x180.convert()) == 0) { "mkfifo failed for $target" }

            readerFd = open(target.toString(), O_NONBLOCK or O_RDWR)
            check(readerFd >= 0) { "open failed for $target" }

            val copied =
                Filesystem.copy(
                    source = source,
                    target = target,
                    options =
                        CopyOptions(
                            replaceExisting = true,
                            specialFilePolicy = SpecialFilePolicy.STREAM_IF_EXPLICIT,
                        ),
                )

            assertEquals(payload.size.toLong(), copied)
            val received = ByteArray(payload.size)
            val count =
                received.usePinned {
                    read(readerFd, it.addressOf(0), received.size.convert())
                }
            assertEquals(payload.size.toLong(), count)
            assertContentEquals(payload, received)
        } finally {
            if (readerFd >= 0) {
                posixClose(readerFd)
            }
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyTreeRejectsFifoLeavesBeforeStreaming() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-copy-tree-fifo-leaf-")
        try {
            val source = childOf(tempDir, "source")
            val target = childOf(tempDir, "target")
            val fifo = childOf(source, "pipe")
            Filesystem.createDirectories(source)
            check(mkfifo(fifo.toString(), 0x180.convert()) == 0) { "mkfifo failed for $fifo" }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.copyTree(source, target)
                }

            assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
            assertEquals(FilesystemOperation.COPY_TREE, error.operationKind)
            assertEquals(fifo, error.path)
            assertEquals(childOf(target, "pipe"), error.targetPath)
            assertTrue(Filesystem.stat(target).isDirectory)
            assertFalse(Filesystem.exists(childOf(target, "pipe")))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyTreeRejectsFifoRootsBeforeCreatingTargetState() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-copy-tree-fifo-root-")
        try {
            val source = childOf(tempDir, "source.fifo")
            val target = childOf(tempDir, "target")
            check(mkfifo(source.toString(), 0x180.convert()) == 0) { "mkfifo failed for $source" }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.copyTree(source, target)
                }

            assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
            assertEquals(FilesystemOperation.COPY_TREE, error.operationKind)
            assertEquals(source, error.path)
            assertEquals(target, error.targetPath)
            assertFalse(Filesystem.exists(target))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun replaceTreePreservesDirectoryMetadataAndCountsDirectoryEntries() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-replace-tree-directory-metadata-")
        try {
            val source = childOf(tempDir, "source")
            val sourceNested = childOf(source, "nested")
            val target = childOf(tempDir, "target")
            val targetNested = childOf(target, "nested")
            val sourceRootModifiedAt = Instant.fromEpochMilliseconds(1_700_002_333_000L)
            val sourceNestedModifiedAt = Instant.fromEpochMilliseconds(1_700_002_444_000L)

            Filesystem.createDirectories(sourceNested)
            Filesystem.createDirectories(targetNested)
            Filesystem.writeAllBytes(childOf(sourceNested, "fresh.txt"), "fresh".encodeToByteArray())
            Filesystem.writeAllBytes(childOf(targetNested, "fresh.txt"), "stale".encodeToByteArray())
            Filesystem.writeAllBytes(childOf(target, "extra.txt"), "extra".encodeToByteArray())
            Filesystem.setTimestamps(sourceNested, FileTimestampUpdate(modifiedAt = sourceNestedModifiedAt))
            Filesystem.setTimestamps(source, FileTimestampUpdate(modifiedAt = sourceRootModifiedAt))

            val result =
                Filesystem.replaceTree(
                    source,
                    target,
                    TreeTransferOptions(
                        metadataPreservation =
                            MetadataPreservationProfile(
                                MetadataPreservationAspect.LAST_MODIFIED_TIME,
                            ),
                    ),
                )

            assertEquals("fresh", Filesystem.readAllBytes(childOf(targetNested, "fresh.txt")).decodeToString())
            assertFalse(Filesystem.exists(childOf(target, "extra.txt")))
            assertEquals(sourceRootModifiedAt, Filesystem.stat(target).modifiedAt)
            assertEquals(sourceNestedModifiedAt, Filesystem.stat(targetNested).modifiedAt)
            assertEquals(3L, result.metadataRequestedEntries)
            assertEquals(3L, result.metadataFullyAppliedEntries)
            assertEquals(0L, result.metadataPartiallyAppliedEntries)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun replaceTreeKeepsCaseOnlyMatchingTargetFilesOnCaseInsensitiveFilesystems() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-replace-tree-case-file-")
        try {
            if (!isCaseInsensitiveDirectory(tempDir)) {
                return
            }

            val source = childOf(tempDir, "source")
            val target = childOf(tempDir, "target")
            Filesystem.createDirectories(source)
            Filesystem.createDirectories(target)
            Filesystem.atomicReplaceBytes(childOf(source, "foo.txt"), "new".encodeToByteArray())
            Filesystem.atomicReplaceBytes(childOf(target, "Foo.txt"), "old".encodeToByteArray())

            val result = Filesystem.replaceTree(source, target)

            val targetEntries = Filesystem.list(target).map(::fileNameOf)
            assertEquals(1, targetEntries.size)
            assertTrue(targetEntries.single().equals("foo.txt", ignoreCase = true))
            assertContentEquals(
                "new".encodeToByteArray(),
                Filesystem.readAllBytes(childOf(target, targetEntries.single())),
            )
            assertEquals(0L, result.entriesDeleted)
            assertEquals(1L, result.entriesReplaced)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun atomicReplaceCanPreserveExistingTimestampsWithoutPermissionCopy() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-replace-timestamps-")
        try {
            val target = childOf(tempDir, "region.bin")
            val expectedModifiedAt = Instant.fromEpochMilliseconds(1_700_000_444_000L)

            Filesystem.atomicReplaceBytes(target, "old".encodeToByteArray())
            setPosixFileTimes(target, expectedModifiedAt)

            Filesystem.atomicReplace(
                target = target,
                options =
                    ReplaceOptions(
                        metadataPreservation = MetadataPreservationProfile.TIMESTAMPS,
                    ),
            ) { handle ->
                val bytes = "new".encodeToByteArray()
                handle.writeFullyAt(0L, bytes)
                handle.truncate(bytes.size.toLong())
            }

            assertEquals("new", Filesystem.readAllBytes(target).decodeToString())
            assertEquals(expectedModifiedAt, assertNotNull(Filesystem.stat(target).modifiedAt))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun createPathsCanApplyRequestedPosixPermissions() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-create-permissions-")
        try {
            val file = childOf(tempDir, "region.bin")
            val directory = childOf(tempDir, "region")
            val tempFile =
                Filesystem.createTempFile(
                    directory = tempDir,
                    prefix = "temp-region-",
                    suffix = ".tmp",
                    creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x180)),
                )
            val tempDirectory =
                Filesystem.createTempDirectory(
                    directory = tempDir,
                    prefix = "temp-dimension-",
                    creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x1C0)),
                )

            Filesystem.openWriteOnly(
                path = file,
                createNew = true,
                creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x180)),
            ).use { handle ->
                handle.writeAllBytes("payload".encodeToByteArray())
            }
            Filesystem.createDirectory(
                directory,
                creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x1C0)),
            )

            assertEquals(0x180, assertNotNull(Filesystem.stat(file).permissions).modeBits and 0x1FF)
            assertEquals(0x1C0, assertNotNull(Filesystem.stat(directory).permissions).modeBits and 0x1FF)
            assertEquals(0x180, assertNotNull(Filesystem.stat(tempFile).permissions).modeBits and 0x1FF)
            assertEquals(0x1C0, assertNotNull(Filesystem.stat(tempDirectory).permissions).modeBits and 0x1FF)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun atomicReplaceCanApplyRequestedTempPosixPermissionsForNewTargets() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-replace-create-permissions-")
        try {
            val target = childOf(tempDir, "region.bin")

            Filesystem.atomicReplace(
                target = target,
                options =
                    ReplaceOptions(
                        metadataPreservation = MetadataPreservationProfile.NONE,
                        tempCreationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x180)),
                    ),
            ) { handle ->
                handle.writeAllBytes("payload".encodeToByteArray())
            }

            assertEquals(0x180, assertNotNull(Filesystem.stat(target).permissions).modeBits and 0x1FF)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun preallocateSyncAndCapabilitiesWork() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-")
        try {
            val file = childOf(tempDir, "r.0.0.mca")
            val capabilities = Filesystem.capabilities()

            assertTrue(capabilities.memoryMap != CapabilityGuarantee.UNAVAILABLE)
            assertTrue(capabilities.rangeLocks != CapabilityGuarantee.UNAVAILABLE)
            assertTrue(capabilities.directMappedViews != CapabilityGuarantee.UNAVAILABLE)

            Filesystem.openReadWrite(file, create = true).use { handle ->
                val result = handle.preallocate(32_768L)
                assertTrue(result == PreallocationResult.PREALLOCATED || result == PreallocationResult.RESIZED_ONLY)
                assertEquals(32_768L, handle.size())

                handle.writeFullyAt(0L, "sync-check".encodeToByteArray())
                handle.sync(SyncMode.DATA)
                handle.sync(SyncMode.FULL)
            }

            Filesystem.syncDirectory(tempDir)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun directoryMetadataOmitsFilesystemSpecificSize() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-dir-metadata-")
        try {
            val directory = childOf(tempDir, "region")
            Filesystem.createDirectories(directory)

            val metadata = Filesystem.stat(directory)

            assertTrue(metadata.isDirectory)
            assertEquals(null, metadata.size)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun metadataPreservationCapabilitiesDescribeNativePosixAspects() {
        val capabilities = Filesystem.metadataPreservationCapabilities()

        assertEquals(CapabilityGuarantee.GUARANTEED, capabilities[MetadataPreservationAspect.POSIX_MODE])
        assertEquals(CapabilityGuarantee.BEST_EFFORT, capabilities[MetadataPreservationAspect.OWNER])
        assertEquals(CapabilityGuarantee.BEST_EFFORT, capabilities[MetadataPreservationAspect.GROUP])
        assertEquals(CapabilityGuarantee.GUARANTEED, capabilities[MetadataPreservationAspect.LAST_MODIFIED_TIME])
        assertEquals(CapabilityGuarantee.GUARANTEED, capabilities[MetadataPreservationAspect.LAST_ACCESSED_TIME])
        assertEquals(CapabilityGuarantee.UNAVAILABLE, capabilities[MetadataPreservationAspect.ACL])
        assertTrue(MetadataPreservationAspect.POSIX_MODE in capabilities.guaranteed)
        assertTrue(MetadataPreservationAspect.OWNER in capabilities.available)
        assertFalse(MetadataPreservationAspect.SECURITY_DESCRIPTOR in capabilities.available)
    }

    @Test
    fun nofollowStatTreatsTrailingSeparatorSymlinkAsSymlink() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-symlink-stat-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val link = childOf(tempDir, "region-link")
            Filesystem.createDirectories(targetDir)
            check(symlink(targetDir.toString(), link.toString()) == 0) { "symlink creation failed for $link" }

            val noFollow = Filesystem.stat(Path("${link.toString()}/"), followSymlinks = false)
            val follow = Filesystem.stat(Path("${link.toString()}/"), followSymlinks = true)

            assertTrue(noFollow.isSymbolicLink)
            assertNull(noFollow.size)
            assertTrue(follow.isDirectory)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun openReadOnlyWithoutFollowingSymlinksRejectsFinalSymlink() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-open-nofollow-")
        try {
            val target = childOf(tempDir, "target.bin")
            val link = childOf(tempDir, "target-link.bin")
            Filesystem.atomicReplaceBytes(target, "target".encodeToByteArray())
            check(symlink(target.toString(), link.toString()) == 0) { "symlink creation failed for $link" }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openReadOnly(link, followSymlinks = false)
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertEquals(FilesystemOperation.OPEN, error.operationKind)
            assertEquals(link, error.path)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun directoryHandleUsesRelativeEntriesAndChildOps() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-dir-handle-")
        try {
            val regionDir = childOf(tempDir, "region")
            val nestedDir = childOf(regionDir, "nested")
            val regionFile = childOf(regionDir, "r.0.0.mca")
            val nestedFile = childOf(nestedDir, "r.0.1.mca")
            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(regionFile, "region-0".encodeToByteArray())
            Filesystem.atomicReplaceBytes(nestedFile, "region-1".encodeToByteArray())

            Filesystem.openDirectory(regionDir).use { directory ->
                assertEquals(listOf(entryName("nested"), entryName("r.0.0.mca")), directory.listSorted())
                assertTrue(directory.stat(entryName("r.0.0.mca")).isRegularFile)

                directory.openReadOnly(entryName("r.0.0.mca")).use { handle ->
                    val bytes = ByteArray("region-0".length)
                    assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                    assertEquals("region-0", bytes.decodeToString())
                }

                directory.openDirectory(entryName("nested")).use { nested ->
                    assertEquals(listOf(entryName("r.0.1.mca")), nested.listSorted())
                    nested.openReadOnly(entryName("r.0.1.mca")).use { handle ->
                        val bytes = ByteArray("region-1".length)
                        assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                        assertEquals("region-1", bytes.decodeToString())
                    }
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun directoryHandleListMethodsCanBeRepeated() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-dir-repeat-")
        try {
            val regionDir = childOf(tempDir, "region")
            val nestedDir = childOf(regionDir, "nested")
            val regionFile = childOf(regionDir, "r.0.0.mca")
            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(regionFile, "region-0".encodeToByteArray())

            Filesystem.openDirectory(regionDir).use { directory ->
                val expected = listOf(entryName("nested"), entryName("r.0.0.mca"))
                assertEquals(expected, directory.listSorted())
                assertEquals(expected, directory.listSorted())
                assertEquals(expected.toSet(), directory.list().toSet())
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun directoryEntryApisExposeRelativeNamesAndBestEffortTypeHints() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-dir-entries-")
        try {
            val regionDir = childOf(tempDir, "region")
            val nestedDir = childOf(regionDir, "nested")
            val regionFile = childOf(regionDir, "r.0.0.mca")
            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(regionFile, "region-0".encodeToByteArray())

            val listed = Filesystem.listEntries(regionDir)
            assertEquals(setOf(entryName("nested"), entryName("r.0.0.mca")), listed.map { it.name }.toSet())
            listed.single { it.name == entryName("nested") }.typeHint?.let { assertEquals(EntryType.DIRECTORY, it) }
            listed.single { it.name == entryName("r.0.0.mca") }.typeHint?.let { assertEquals(EntryType.FILE, it) }
            assertEquals(
                listOf("nested", "r.0.0.mca"),
                Filesystem.listEntriesSorted(regionDir).map { it.name.toString() },
            )

            Filesystem.openDirectory(regionDir).use { directory ->
                val streamed = mutableListOf<DirectoryEntry>()
                directory.listEntriesEach(streamed::add)
                assertEquals(setOf(entryName("nested"), entryName("r.0.0.mca")), streamed.map { it.name }.toSet())
                streamed.single { it.name == entryName("nested") }.typeHint?.let { assertEquals(EntryType.DIRECTORY, it) }
                streamed.single { it.name == entryName("r.0.0.mca") }.typeHint?.let { assertEquals(EntryType.FILE, it) }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun openDirectoryWithoutFollowingSymlinksRejectsFinalSymlink() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-open-dir-nofollow-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val link = childOf(tempDir, "region-link")
            Filesystem.createDirectories(targetDir)
            check(symlink(targetDir.toString(), link.toString()) == 0) { "symlink creation failed for $link" }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openDirectory(link, followSymlinks = false)
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertEquals(FilesystemOperation.OPEN_DIRECTORY, error.operationKind)
            assertEquals(link, error.path)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rootHandleTraversesMultiSegmentRelativePaths() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-root-handle-")
        try {
            val regionDir = childOf(tempDir, "region")
            val nestedDir = childOf(regionDir, "nested")
            val regionFile = childOf(regionDir, "r.0.0.mca")
            val nestedFile = childOf(nestedDir, "r.0.1.mca")
            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(regionFile, "region-0".encodeToByteArray())
            Filesystem.atomicReplaceBytes(nestedFile, "region-1".encodeToByteArray())

            Filesystem.openRoot(tempDir).use { root ->
                assertEquals(DirectoryHandleSemantics.ANCHORED, root.semantics)
                assertEquals(listOf(entryName("region")), root.listSorted())
                assertTrue(root.stat(RelativePath.parse("region/r.0.0.mca")).isRegularFile)

                root.openReadOnly(RelativePath.parse("region/r.0.0.mca")).use { handle ->
                    val bytes = ByteArray("region-0".length)
                    assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                    assertEquals("region-0", bytes.decodeToString())
                }

                root.openDirectory(RelativePath.parse("region/nested")).use { nested ->
                    assertEquals(listOf(entryName("r.0.1.mca")), nested.listSorted())
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun anchoredRootHandleRelativeMutationOpsStayAnchoredAfterRename() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-root-mutations-")
        try {
            val sourceDir = childOf(tempDir, "source")
            val targetDir = childOf(tempDir, "target")
            val renamedSourceDir = childOf(tempDir, "source-old")
            val renamedTargetDir = childOf(tempDir, "target-old")
            val replacementSourceFile = childOf(sourceDir, "replacement.bin")
            val replacementTargetFile = childOf(targetDir, "replacement-target.bin")
            Filesystem.createDirectories(sourceDir)
            Filesystem.createDirectories(targetDir)
            Filesystem.atomicReplaceBytes(childOf(sourceDir, "source.bin"), "original".encodeToByteArray())

            Filesystem.openRoot(sourceDir).use { sourceRoot ->
                Filesystem.openRoot(targetDir).use { targetRoot ->
                    Filesystem.move(sourceDir, renamedSourceDir, replaceExisting = false, atomic = false)
                    Filesystem.move(targetDir, renamedTargetDir, replaceExisting = false, atomic = false)
                    Filesystem.createDirectories(sourceDir)
                    Filesystem.createDirectories(targetDir)
                    Filesystem.atomicReplaceBytes(replacementSourceFile, "replacement-source".encodeToByteArray())
                    Filesystem.atomicReplaceBytes(replacementTargetFile, "replacement-target".encodeToByteArray())

                    sourceRoot.createDirectories(RelativePath.parse("nested/inner"))
                    sourceRoot.createDirectory(RelativePath.parse("nested/extra"))
                    sourceRoot.createSymbolicLink(RelativePath.parse("source-link"), Path("source.bin"))
                    assertEquals(Path("source.bin"), sourceRoot.readLink(RelativePath.parse("source-link")))

                    sourceRoot.createHardLink(
                        RelativePath.parse("source-hard.bin"),
                        sourceRoot,
                        RelativePath.parse("source.bin"),
                    )
                    sourceRoot.move(
                        RelativePath.parse("source.bin"),
                        targetRoot,
                        RelativePath.parse("moved.bin"),
                        replaceExisting = false,
                        atomic = false,
                    )
                    sourceRoot.delete(RelativePath.parse("source-link"))
                }
            }

            assertFalse(Filesystem.exists(childOf(renamedSourceDir, "source.bin")))
            assertFalse(Filesystem.exists(childOf(renamedSourceDir, "source-link")))
            assertTrue(Filesystem.exists(childOf(renamedSourceDir, "source-hard.bin")))
            assertEquals("original", Filesystem.readAllBytes(childOf(renamedSourceDir, "source-hard.bin")).decodeToString())
            assertEquals("original", Filesystem.readAllBytes(childOf(renamedTargetDir, "moved.bin")).decodeToString())
            assertTrue(Filesystem.exists(childOf(renamedSourceDir, "nested/inner")))
            assertTrue(Filesystem.exists(childOf(renamedSourceDir, "nested/extra")))
            assertEquals("replacement-source", Filesystem.readAllBytes(replacementSourceFile).decodeToString())
            assertEquals("replacement-target", Filesystem.readAllBytes(replacementTargetFile).decodeToString())
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun anchoredDirectoryHandleContinuesToAddressTheOpenedDirectoryAfterRename() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-dir-rename-")
        try {
            val regionDir = childOf(tempDir, "region")
            val renamedDir = childOf(tempDir, "region-old")
            val regionFile = childOf(regionDir, "r.0.0.mca")
            val replacementFile = childOf(regionDir, "replacement.mca")
            Filesystem.createDirectories(regionDir)
            Filesystem.atomicReplaceBytes(regionFile, "original".encodeToByteArray())

            Filesystem.openDirectory(regionDir).use { directory ->
                Filesystem.move(regionDir, renamedDir, replaceExisting = false, atomic = false)
                Filesystem.createDirectories(regionDir)
                Filesystem.atomicReplaceBytes(replacementFile, "replacement".encodeToByteArray())

                assertEquals(listOf(entryName("r.0.0.mca")), directory.listSorted())
                directory.openReadOnly(entryName("r.0.0.mca")).use { handle ->
                    val bytes = ByteArray("original".length)
                    assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                    assertEquals("original", bytes.decodeToString())
                }
            }

            assertTrue(Filesystem.exists(childOf(renamedDir, "r.0.0.mca")))
            assertTrue(Filesystem.exists(replacementFile))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun anchoredDirectoryHandleRelativeDeleteMoveAndLinkOpsStayAnchoredAfterRename() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-dir-relative-ops-")
        try {
            val sourceDir = childOf(tempDir, "source")
            val targetDir = childOf(tempDir, "target")
            val renamedSourceDir = childOf(tempDir, "source-old")
            val renamedTargetDir = childOf(tempDir, "target-old")
            val sourceFile = childOf(sourceDir, "source.bin")
            val replacementSourceFile = childOf(sourceDir, "replacement.bin")
            val replacementTargetFile = childOf(targetDir, "replacement-target.bin")
            Filesystem.createDirectories(sourceDir)
            Filesystem.createDirectories(targetDir)
            Filesystem.atomicReplaceBytes(sourceFile, "original".encodeToByteArray())

            Filesystem.openDirectory(sourceDir).use { sourceHandle ->
                Filesystem.openDirectory(targetDir).use { targetHandle ->
                    Filesystem.move(sourceDir, renamedSourceDir, replaceExisting = false, atomic = false)
                    Filesystem.move(targetDir, renamedTargetDir, replaceExisting = false, atomic = false)
                    Filesystem.createDirectories(sourceDir)
                    Filesystem.createDirectories(targetDir)
                    Filesystem.atomicReplaceBytes(replacementSourceFile, "replacement-source".encodeToByteArray())
                    Filesystem.atomicReplaceBytes(replacementTargetFile, "replacement-target".encodeToByteArray())

                    sourceHandle.createSymbolicLink(entryName("source-link"), Path("source.bin"))
                    assertEquals(Path("source.bin"), sourceHandle.readLink(entryName("source-link")))

                    sourceHandle.createHardLink(
                        name = entryName("source-hard.bin"),
                        existingDirectory = sourceHandle,
                        existingName = entryName("source.bin"),
                    )

                    sourceHandle.move(
                        name = entryName("source.bin"),
                        targetDirectory = targetHandle,
                        targetName = entryName("moved.bin"),
                        replaceExisting = false,
                        atomic = false,
                    )

                    sourceHandle.delete(entryName("source-link"))
                }
            }

            assertFalse(Filesystem.exists(childOf(renamedSourceDir, "source.bin")))
            assertFalse(Filesystem.exists(childOf(renamedSourceDir, "source-link")))
            assertTrue(Filesystem.exists(childOf(renamedSourceDir, "source-hard.bin")))
            assertEquals("original", Filesystem.readAllBytes(childOf(renamedSourceDir, "source-hard.bin")).decodeToString())
            assertEquals("original", Filesystem.readAllBytes(childOf(renamedTargetDir, "moved.bin")).decodeToString())
            assertEquals("replacement-source", Filesystem.readAllBytes(replacementSourceFile).decodeToString())
            assertEquals("replacement-target", Filesystem.readAllBytes(replacementTargetFile).decodeToString())
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun posixOpenPathsSetCloseOnExecOnReturnedDescriptors() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-cloexec-")
        try {
            val regionDir = childOf(tempDir, "region")
            val nestedDir = childOf(regionDir, "nested")
            val regionFile = childOf(regionDir, "r.0.0.mca")
            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(regionFile, "region-0".encodeToByteArray())

            Filesystem.openReadWrite(regionFile).use { handle ->
                assertFdHasCloseOnExec(handle.requirePosixFileDescriptor())
            }
            Filesystem.openAtomicAppend(regionFile).use { handle ->
                assertFdHasCloseOnExec(handle.requirePosixFileDescriptor())
            }
            Filesystem.openPosixRawReadOnly(PosixRawPath.utf8(regionFile.toString())).use { handle ->
                assertFdHasCloseOnExec(handle.requirePosixFileDescriptor())
            }

            Filesystem.openDirectory(regionDir).use { directory ->
                assertFdHasCloseOnExec(directory.requirePosixDirectoryDescriptor())

                directory.openReadOnly(entryName("r.0.0.mca")).use { handle ->
                    assertFdHasCloseOnExec(handle.requirePosixFileDescriptor())
                }
                directory.openDirectory(entryName("nested")).use { nested ->
                    assertFdHasCloseOnExec(nested.requirePosixDirectoryDescriptor())
                }
            }

            Filesystem.openPosixRawDirectory(PosixRawPath.utf8(regionDir.toString())).use { directory ->
                assertFdHasCloseOnExec(directory.requirePosixDirectoryDescriptor())
            }

            PlatformFilesystem.createAtomicReplaceTempFile(tempDir, "swap-", ".tmp", CreationAttributes.NONE).use { tempFile ->
                assertFdHasCloseOnExec(tempFile.requirePosixFileDescriptor())
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun posixOpenPathsDoNotLeakDescriptorsAcrossExec() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-exec-cloexec-")
        try {
            val regionDir = childOf(tempDir, "region")
            val nestedDir = childOf(regionDir, "nested")
            val regionFile = childOf(regionDir, "r.0.0.mca")
            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(regionFile, "region-0".encodeToByteArray())

            Filesystem.openReadWrite(regionFile).use { handle ->
                assertFdClosedAcrossExec(handle.requirePosixFileDescriptor(), regionFile)
            }
            Filesystem.openAtomicAppend(regionFile).use { handle ->
                assertFdClosedAcrossExec(handle.requirePosixFileDescriptor(), regionFile)
            }
            Filesystem.openPosixRawReadOnly(PosixRawPath.utf8(regionFile.toString())).use { handle ->
                assertFdClosedAcrossExec(handle.requirePosixFileDescriptor(), regionFile)
            }

            Filesystem.openDirectory(regionDir).use { directory ->
                assertFdClosedAcrossExec(directory.requirePosixDirectoryDescriptor(), regionDir)

                directory.openReadOnly(entryName("r.0.0.mca")).use { handle ->
                    assertFdClosedAcrossExec(handle.requirePosixFileDescriptor(), regionFile)
                }
                directory.openDirectory(entryName("nested")).use { nested ->
                    assertFdClosedAcrossExec(nested.requirePosixDirectoryDescriptor(), nestedDir)
                }
            }

            Filesystem.openPosixRawDirectory(PosixRawPath.utf8(regionDir.toString())).use { directory ->
                assertFdClosedAcrossExec(directory.requirePosixDirectoryDescriptor(), regionDir)
            }

            PlatformFilesystem.createAtomicReplaceTempFile(tempDir, "swap-", ".tmp", CreationAttributes.NONE).use { tempFile ->
                assertFdClosedAcrossExec(tempFile.requirePosixFileDescriptor(), tempFile.path)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun openDirectoryRejectsFifoWithoutReaderOpenSemantics() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-open-dir-fifo-")
        val resultPipe = createPipePair()
        val startedPipe = createPipePair()
        var writerFd = -1
        var childPid = -1
        try {
            val fifo = childOf(tempDir, "fifo")
            check(mkfifo(fifo.toString(), 0x180.convert()) == 0) { "mkfifo failed for $fifo" }

            childPid = fork()
            check(childPid >= 0) { "fork failed" }

            if (childPid == 0) {
                posixClose(resultPipe[0])
                posixClose(startedPipe[0])
                writePipeByte(startedPipe[1], 1)
                val result =
                    try {
                        Filesystem.openDirectory(fifo).use { error("openDirectory should reject FIFOs") }
                        3.toByte()
                    } catch (error: FilesystemException) {
                        if (error.code == FilesystemErrorCode.NOT_DIRECTORY) 1 else 2
                    }
                writePipeByte(resultPipe[1], result)
                posixClose(resultPipe[1])
                posixClose(startedPipe[1])
                _exit(0)
            }

            posixClose(resultPipe[1])
            posixClose(startedPipe[1])
            readPipeByte(startedPipe[0])
            setNonBlocking(resultPipe[0])
            val immediate =
                pollPipeByteNonBlocking(
                    fd = resultPipe[0],
                    attempts = 20,
                    sleepMicros = 10_000u,
                )
            if (immediate == null) {
                writerFd = open(fifo.toString(), O_WRONLY or O_NONBLOCK)
                check(writerFd >= 0) { "fifo writer open failed for $fifo" }
            }
            val eventual = immediate ?: readPipeByte(resultPipe[0])

            assertEquals(1.toByte(), eventual)
            assertNotNull(immediate, "openDirectory(fifo) blocked instead of failing immediately")
        } finally {
            if (writerFd >= 0) {
                posixClose(writerFd)
            }
            posixClose(resultPipe[0])
            posixClose(startedPipe[0])
            if (childPid > 0) {
                waitForChildExit(childPid, Path("open-directory-fifo-child"))
            }
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun tempApisCreateEntriesWithRequestedAffixes() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-temp-affixes-")
        try {
            val file = Filesystem.createTempFile(tempDir, prefix = "region-", suffix = ".tmp")
            val directory = Filesystem.createTempDirectory(tempDir, prefix = "dimension-", suffix = ".cache")

            assertTrue(Filesystem.stat(file).isRegularFile)
            assertTrue(Filesystem.stat(directory).isDirectory)
            assertTrue(fileNameOf(file).startsWith("region-"))
            assertTrue(fileNameOf(file).endsWith(".tmp"))
            assertTrue(fileNameOf(directory).startsWith("dimension-"))
            assertTrue(fileNameOf(directory).endsWith(".cache"))

            PlatformFilesystem.createAtomicReplaceTempFile(tempDir, "swap-", ".tmp", CreationAttributes.NONE).use { tempFile ->
                assertTrue(fileNameOf(tempFile.path).startsWith("swap-"))
                assertTrue(fileNameOf(tempFile.path).endsWith(".tmp"))
                assertFdHasCloseOnExec(tempFile.requirePosixFileDescriptor())
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun importedPosixDescriptorsRespectBorrowedAndAdoptedOwnership() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-import-fd-")
        var borrowedFd = -1
        var adoptedFd = -1
        try {
            val file = childOf(tempDir, "region.bin")
            Filesystem.writeAllBytes(file, "seed".encodeToByteArray())

            borrowedFd = open(file.toString(), O_RDWR)
            check(borrowedFd >= 0) { "open failed for $file" }
            Filesystem.importPosixFileDescriptor(file, borrowedFd, HandleImportOwnership.BORROW).use { handle ->
                assertEquals(borrowedFd, handle.borrowPosixFileDescriptor())
                val payload = "borrowed-fd".encodeToByteArray()
                assertEquals(payload.size, handle.writeFullyAt(0L, payload))
                handle.truncate(payload.size.toLong())
            }
            assertFdIsOpen(borrowedFd)
            assertEquals("borrowed-fd", Filesystem.readAllBytes(file).decodeToString())
            posixClose(borrowedFd)
            borrowedFd = -1

            adoptedFd = open(file.toString(), O_RDWR)
            check(adoptedFd >= 0) { "open failed for $file" }
            Filesystem.importPosixFileDescriptor(file, adoptedFd, HandleImportOwnership.TAKE_OWNERSHIP).use { handle ->
                val payload = "adopted-fd".encodeToByteArray()
                assertEquals(payload.size, handle.writeFullyAt(0L, payload))
                handle.truncate(payload.size.toLong())
            }
            assertFdClosed(adoptedFd)
            adoptedFd = -1
            assertEquals("adopted-fd", Filesystem.readAllBytes(file).decodeToString())
        } finally {
            if (borrowedFd >= 0) {
                posixClose(borrowedFd)
            }
            if (adoptedFd >= 0) {
                posixClose(adoptedFd)
            }
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun importedAtomicAppendDescriptorsRequireOAppend() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-import-append-fd-")
        var plainFd = -1
        var appendFd = -1
        try {
            val file = childOf(tempDir, "region.bin")
            Filesystem.writeAllBytes(file, "seed".encodeToByteArray())

            plainFd = open(file.toString(), O_WRONLY)
            check(plainFd >= 0) { "open failed for $file" }
            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.importPosixAtomicAppendFileDescriptor(
                        file,
                        plainFd,
                        HandleImportOwnership.BORROW,
                    )
                }
            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertEquals(FilesystemOperation.POSIX_FILE_DESCRIPTOR, error.operationKind)
            assertEquals(file, error.path)
            assertTrue(error.message.orEmpty().contains("O_APPEND"))
            assertFdIsOpen(plainFd)
            posixClose(plainFd)
            plainFd = -1

            appendFd = open(file.toString(), O_WRONLY or O_APPEND)
            check(appendFd >= 0) { "open failed for $file" }
            Filesystem.importPosixAtomicAppendFileDescriptor(
                file,
                appendFd,
                HandleImportOwnership.BORROW,
            ).use { handle ->
                assertEquals(3, handle.append("::+".encodeToByteArray()))
            }
            assertFdIsOpen(appendFd)
            posixClose(appendFd)
            appendFd = -1
            assertEquals("seed::+", Filesystem.readAllBytes(file).decodeToString())
        } finally {
            if (plainFd >= 0) {
                posixClose(plainFd)
            }
            if (appendFd >= 0) {
                posixClose(appendFd)
            }
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun exportedPosixDescriptorsSupportBorrowAndDuplicateSemantics() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-export-fd-")
        var borrowedFd = -1
        var duplicatedFd = -1
        try {
            val file = childOf(tempDir, "region.bin")
            val payload = "exported-fd".encodeToByteArray()

            Filesystem.openReadWrite(file, create = true).use { handle ->
                borrowedFd = handle.borrowPosixFileDescriptor()
                duplicatedFd = handle.duplicatePosixFileDescriptor()

                assertEquals(handle.requirePosixFileDescriptor(), borrowedFd)
                assertTrue(duplicatedFd != borrowedFd)
                assertFdHasCloseOnExec(duplicatedFd)
                assertEquals(payload.size, handle.writeFullyAt(0L, payload))
                handle.truncate(payload.size.toLong())
            }

            assertFdClosed(borrowedFd)
            borrowedFd = -1

            Filesystem.importPosixReadableFileDescriptor(file, duplicatedFd, HandleImportOwnership.BORROW).use { handle ->
                val readBack = ByteArray(payload.size)
                assertEquals(readBack.size, handle.readUpToAt(0L, readBack))
                assertContentEquals(payload, readBack)
            }
            posixClose(duplicatedFd)
            duplicatedFd = -1
        } finally {
            if (borrowedFd >= 0) {
                posixClose(borrowedFd)
            }
            if (duplicatedFd >= 0) {
                posixClose(duplicatedFd)
            }
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun recursiveDeleteOnTrailingSeparatorSymlinkDoesNotTraverseTargetDirectory() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-symlink-delete-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val targetFile = childOf(targetDir, "r.0.0.mca")
            val link = childOf(tempDir, "region-link")
            Filesystem.createDirectories(targetDir)
            Filesystem.atomicReplaceBytes(targetFile, "target-stays".encodeToByteArray())
            check(symlink(targetDir.toString(), link.toString()) == 0) { "symlink creation failed for $link" }

            Filesystem.delete(Path("${link.toString()}/"), recursive = true, ignoreMissing = false)

            assertTrue(Filesystem.stat(targetDir).isDirectory)
            assertTrue(Filesystem.stat(targetFile).isRegularFile)
            assertTrue(!Filesystem.stat(link, followSymlinks = false).exists)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun walkSequenceOnTrailingSeparatorSymlinkDoesNotTraverseTargetDirectory() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-symlink-walk-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val targetFile = childOf(targetDir, "r.0.0.mca")
            val link = childOf(tempDir, "region-link")
            Filesystem.createDirectories(targetDir)
            Filesystem.atomicReplaceBytes(targetFile, "target-stays".encodeToByteArray())
            check(symlink(targetDir.toString(), link.toString()) == 0) { "symlink creation failed for $link" }

            val walked = Filesystem.walkSequence(Path("${link.toString()}/")).map { it.toString() }.toList()

            assertEquals(listOf(link.toString()), walked)
            assertTrue(Filesystem.stat(targetFile).isRegularFile)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun walkSequenceCanFollowDirectorySymlinksWhenRequested() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-symlink-follow-walk-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val targetFile = childOf(targetDir, "r.0.0.mca")
            val link = childOf(tempDir, "region-link")
            Filesystem.createDirectories(targetDir)
            Filesystem.atomicReplaceBytes(targetFile, "target-child".encodeToByteArray())
            check(symlink(targetDir.toString(), link.toString()) == 0) { "symlink creation failed for $link" }

            val walked =
                Filesystem
                    .walkSequence(link, TraversalOptions(followSymlinks = true))
                    .map { it.toString() }
                    .toList()

            assertEquals(
                listOf(
                    link.toString(),
                    childOf(link, "r.0.0.mca").toString(),
                ),
                walked,
            )
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun recursiveDeleteRejectsDirectorySymlinkRootsWhenFollowIsRequested() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-symlink-follow-delete-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val targetFile = childOf(targetDir, "r.0.0.mca")
            val link = childOf(tempDir, "region-link")
            Filesystem.createDirectories(targetDir)
            Filesystem.atomicReplaceBytes(targetFile, "target-child".encodeToByteArray())
            check(symlink(targetDir.toString(), link.toString()) == 0) { "symlink creation failed for $link" }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.delete(
                        link,
                        DeleteOptions(
                            recursive = true,
                            ignoreMissing = false,
                            symlinkPolicy = DeleteSymlinkPolicy.Follow,
                        ),
                    )
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertTrue(Filesystem.stat(targetDir).isDirectory)
            assertTrue(Filesystem.stat(targetFile).isRegularFile)
            assertTrue(Filesystem.stat(link, followSymlinks = false).isSymbolicLink)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun danglingSymlinkExistsDiffersFromFollowedStat() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-symlink-dangling-")
        try {
            val target = childOf(tempDir, "missing-target")
            val link = childOf(tempDir, "dangling-link")
            check(symlink(target.toString(), link.toString()) == 0) { "symlink creation failed for $link" }

            assertTrue(Filesystem.exists(link))
            assertTrue(Filesystem.stat(link, followSymlinks = false).isSymbolicLink)
            assertEquals(EntryType.MISSING, Filesystem.stat(link, followSymlinks = true).type)
            assertEquals(StatResult.Missing(link), Filesystem.statResult(link, followSymlinks = true))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun syncDirectoryRejectsRegularFiles() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-sync-file-")
        try {
            val file = childOf(tempDir, "r.0.0.mca")
            Filesystem.atomicReplaceBytes(file, "not-a-directory".encodeToByteArray())

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.syncDirectory(file)
                }

            assertEquals(FilesystemErrorCode.NOT_DIRECTORY, error.code)
            assertEquals(FilesystemOperation.SYNC_DIRECTORY, error.operationKind)
            assertEquals(file, error.path)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rangeLocksAndMappedPointersExposeDirectAccess() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-map-")
        try {
            val file = childOf(tempDir, "r.2.-3.mca")
            val payload = "native-pointer-payload".repeat(16).encodeToByteArray()

            Filesystem.openReadWrite(file, create = true).use { first ->
                first.preallocate(16_384L)

                Filesystem.openReadWrite(file).use { second ->
                    first.lock(LockKind.EXCLUSIVE, offset = 4_096L, length = 4_096L).use {
                        // POSIX fcntl locks are process-scoped, so a second handle in the same
                        // process may reacquire the same range.
                        assertNotNull(second.tryLock(LockKind.EXCLUSIVE, offset = 4_096L, length = 4_096L)).use { nested ->
                            assertEquals(4_096L, nested.offset)
                            assertEquals(4_096L, nested.length)
                        }
                    }
                }

                first.mapReadWrite(offset = 4_096L, length = 8_192L).use { region ->
                    val pointer = region.pointer(128L)
                    payload.usePinned { pinned ->
                        memcpy(pointer, pinned.addressOf(0), payload.size.convert())
                    }
                    region.sync()

                    val window = region.window(offset = 128L, length = payload.size.toLong())
                    val roundTrip = ByteArray(payload.size)
                    assertEquals(payload.size, window.readInto(roundTrip))
                    assertContentEquals(payload, roundTrip)
                }
            }

            Filesystem.openReadOnly(file).use { handle ->
                val readBack = ByteArray(payload.size)
                assertEquals(payload.size, handle.readUpToAt(4_096L + 128L, readBack))
                assertContentEquals(payload, readBack)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun releasingPosixLockAfterHandleCloseIsIgnored() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-lock-close-order-")
        try {
            val file = childOf(tempDir, "r.2.-3-close.mca")
            val handle = Filesystem.openReadWrite(file, create = true)
            val lock = handle.lock(LockKind.EXCLUSIVE, offset = 0L, length = 4_096L)

            handle.close()
            lock.release()

            Filesystem.openReadWrite(file).use { reopened ->
                assertNotNull(reopened.tryLock(LockKind.EXCLUSIVE, offset = 0L, length = 4_096L)).use { reacquired ->
                    assertEquals(0L, reacquired.offset)
                    assertEquals(4_096L, reacquired.length)
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun mappedWindowsBecomeInvalidAfterRegionClose() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-map-lifecycle-")
        try {
            val file = childOf(tempDir, "r.2.-4.mca")

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(8_192L)
                val region = handle.mapReadWrite(offset = 0L, length = 4_096L)
                val window = region.window(offset = 128L, length = 64L)
                region.close()

                val regionReadError = assertFailsWith<FilesystemException> { region.getByte(0L) }
                assertEquals(FilesystemErrorCode.IO, regionReadError.code)
                assertEquals(FilesystemOperation.CLOSED, regionReadError.operationKind)

                val windowReadError = assertFailsWith<FilesystemException> { window.getByte(0L) }
                assertEquals(FilesystemErrorCode.IO, windowReadError.code)
                assertEquals(FilesystemOperation.CLOSED, windowReadError.operationKind)

                val regionPointerError = assertFailsWith<FilesystemException> { region.pointer(0L) }
                assertEquals(FilesystemErrorCode.IO, regionPointerError.code)
                assertEquals(FilesystemOperation.CLOSED, regionPointerError.operationKind)

                val windowPointerError = assertFailsWith<FilesystemException> { window.pointer(0L) }
                assertEquals(FilesystemErrorCode.IO, windowPointerError.code)
                assertEquals(FilesystemOperation.CLOSED, windowPointerError.operationKind)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun mapRejectsReadOnlyPastEofRejectsPrivatePastEofAndGrowsReadWrite() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-map-contract-")
        try {
            val file = childOf(tempDir, "r.3.-4.mca")

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.writeFullyAt(0L, ByteArray(1_024) { 0x11 })
                handle.truncate(1_024L)

                val readOnlyError =
                    assertFailsWith<IllegalArgumentException> {
                        handle.mapReadOnly(offset = 512L, length = 1_024L)
                    }
                assertTrue(readOnlyError.message?.contains("extends past EOF") == true)

                val privateError =
                    assertFailsWith<IllegalArgumentException> {
                        handle.mapPrivate(offset = 512L, length = 1_024L)
                    }
                assertTrue(privateError.message?.contains("extends past EOF") == true)

                handle.mapReadWrite(offset = 512L, length = 1_024L).use { region ->
                    assertEquals(1_536L, handle.size())
                    region.setByte(900L, 0x2a)
                    region.sync()
                }

                val grownByte = ByteArray(1)
                assertEquals(1, handle.readUpToAt(1_412L, grownByte))
                assertEquals(0x2a.toByte(), grownByte[0])

                val overflowError =
                    assertFailsWith<IllegalArgumentException> {
                        handle.mapReadOnly(offset = Long.MAX_VALUE - 4L, length = 8L)
                    }
                assertTrue(overflowError.message?.contains("overflows Long") == true)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rangeLocksBlockOtherProcesses() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-lock-process-")
        try {
            val file = childOf(tempDir, "r.7.-8.mca")

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(8_192L)

                val lock = handle.lock(LockKind.EXCLUSIVE, offset = 4_096L, length = 4_096L)
                try {
                    val childToParent = createPipePair()
                    val parentToChild = createPipePair()
                    val pid = fork()
                    when {
                        pid < 0 -> {
                            closePipePair(childToParent)
                            closePipePair(parentToChild)
                            throw FilesystemException(
                                "fork failed for $file",
                                path = file,
                                code = FilesystemErrorCode.IO,
                                operation = "fork-test-child",
                            )
                        }

                        pid == 0 -> {
                            posixClose(childToParent[0])
                            posixClose(parentToChild[1])
                            runCrossProcessLockChild(
                                file = file,
                                reportFd = childToParent[1],
                                releaseSignalFd = parentToChild[0],
                            )
                        }

                        else -> {
                            posixClose(childToParent[1])
                            posixClose(parentToChild[0])
                            try {
                                assertEquals('B'.code.toByte(), readPipeByte(childToParent[0]))
                                lock.release()
                                writePipeByte(parentToChild[1], 'R'.code.toByte())
                                assertEquals('A'.code.toByte(), readPipeByte(childToParent[0]))
                                waitForChildExit(pid, file)
                            } finally {
                                posixClose(childToParent[0])
                                posixClose(parentToChild[1])
                            }
                        }
                    }
                } finally {
                    runCatching { lock.release() }
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun holePunchIsExplicitWhenAvailable() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-hole-")
        try {
            val file = childOf(tempDir, "r.12.-4.mca")
            val payload = ByteArray(4_096) { 0x5a.toByte() }

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)
                handle.writeFullyAt(4_096L, payload)

                when (handle.punchHole(5_120L, 1_024L)) {
                    HolePunchResult.PUNCHED -> {
                        val readBack = ByteArray(1_024)
                        assertEquals(readBack.size, handle.readUpToAt(5_120L, readBack))
                        assertContentEquals(ByteArray(readBack.size), readBack)
                    }
                    HolePunchResult.UNSUPPORTED -> assertFalse(Filesystem.capabilities().holePunching.isGuaranteed)
                    HolePunchResult.ZEROED_ONLY -> {
                        val readBack = ByteArray(1_024)
                        assertEquals(readBack.size, handle.readUpToAt(5_120L, readBack))
                        assertContentEquals(ByteArray(readBack.size), readBack)
                    }
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun statExposesRichPosixMetadata() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-metadata-")
        try {
            val file = childOf(tempDir, "region.bin")
            Filesystem.atomicReplaceBytes(file, "metadata".encodeToByteArray())

            val metadata = Filesystem.stat(file)

            assertTrue(metadata.isRegularFile)
            assertNotNull(metadata.modifiedAt)
            assertEquals(metadata.changedAt, metadata.timestamps.changedAt)
            assertNotNull(metadata.permissions)
            assertTrue(assertNotNull(metadata.permissions).ownerRead)
            assertNotNull(metadata.owner)
            assertNotNull(metadata.group)
            assertNotNull(metadata.linkCount)
            assertTrue(assertNotNull(metadata.linkCount) >= 1L)
            assertNotNull(metadata.changedAt)
            assertTrue(assertNotNull(metadata.fileIdentity?.objectId) is PosixFileObjectId)
            assertNotNull(metadata.allocation)
            assertNotNull(assertNotNull(metadata.allocation).allocatedSize)
            assertNotNull(assertNotNull(metadata.allocation).blockCount)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun setOwnerAndGroupCanReapplyExistingPosixIdentity() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-owner-group-")
        try {
            val file = childOf(tempDir, "region.bin")
            Filesystem.atomicReplaceBytes(file, "metadata".encodeToByteArray())

            val owner = assertNotNull(Filesystem.owner(file))
            val group = assertNotNull(Filesystem.group(file))

            Filesystem.setOwner(file, owner)
            Filesystem.setGroup(file, group)

            assertEquals(owner, Filesystem.owner(file))
            assertEquals(group, Filesystem.group(file))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun setTimestampsAndPermissionsUpdatePosixMetadata() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-metadata-setters-")
        try {
            val file = childOf(tempDir, "region.bin")
            val expectedModifiedAt = Instant.fromEpochMilliseconds(1_700_000_666_000L)
            val expectedAccessedAt = Instant.fromEpochMilliseconds(1_700_000_777_000L)

            Filesystem.atomicReplaceBytes(file, "metadata".encodeToByteArray())
            Filesystem.setTimestamps(
                file,
                FileTimestampUpdate(
                    modifiedAt = expectedModifiedAt,
                    accessedAt = expectedAccessedAt,
                ),
            )
            Filesystem.setPosixPermissions(file, PosixPermissions(0x1A0))

            val metadata = Filesystem.stat(file)

            assertEquals(expectedModifiedAt, metadata.modifiedAt)
            assertEquals(expectedAccessedAt, metadata.accessedAt)
            assertEquals(0x1A0, assertNotNull(metadata.permissions).modeBits and 0x1FF)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun setTimestampsAllowsPartialPosixUpdates() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-partial-timestamps-")
        try {
            val file = childOf(tempDir, "region.bin")
            val initialModifiedAt = Instant.fromEpochSeconds(1_700_000_666L, 123_456_789L)
            val initialAccessedAt = Instant.fromEpochSeconds(1_700_000_777L, 987_654_321L)
            val updatedModifiedAt = Instant.fromEpochSeconds(1_700_000_888L, 222_333_444L)
            val updatedAccessedAt = Instant.fromEpochSeconds(1_700_000_999L, 444_333_222L)

            Filesystem.atomicReplaceBytes(file, "metadata".encodeToByteArray())
            Filesystem.setTimestamps(
                file,
                FileTimestampUpdate(
                    modifiedAt = initialModifiedAt,
                    accessedAt = initialAccessedAt,
                ),
            )

            Filesystem.setTimestamps(file, FileTimestampUpdate(modifiedAt = updatedModifiedAt))

            val afterModifiedOnly = Filesystem.stat(file)
            assertEquals(updatedModifiedAt, afterModifiedOnly.modifiedAt)
            assertEquals(initialAccessedAt, afterModifiedOnly.accessedAt)

            Filesystem.setTimestamps(file, FileTimestampUpdate(accessedAt = updatedAccessedAt))

            val afterAccessOnly = Filesystem.stat(file)
            assertEquals(updatedModifiedAt, afterAccessOnly.modifiedAt)
            assertEquals(updatedAccessedAt, afterAccessOnly.accessedAt)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun segmentedMappingsExposeCrossChunkWindowsAndPointers() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-segmented-")
        try {
            val file = childOf(tempDir, "r.13.14.mca")
            val payload = "segmented-posix-window".repeat(8).encodeToByteArray()
            val directPayload = "posix-second-segment".encodeToByteArray()
            val maxSegmentLength = posixCompositeSegmentLengthForTesting()
            val regionLength = maxSegmentLength * 3
            val windowOffset = maxSegmentLength - 196L
            val windowLength = 640L
            val payloadOffset = windowOffset + 32L
            val lastOffset = windowOffset + windowLength - 1L
            val directOffset = maxSegmentLength + 128L
            val typedWindowOffset = (maxSegmentLength * 2) - 8L
            val typedRegionOffset = maxSegmentLength * 2

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(regionLength)

                mapPosixForTesting(
                    handle = handle,
                    offset = 0L,
                    length = regionLength,
                    mode = MemoryMapMode.READ_WRITE,
                    maxSegmentLength = maxSegmentLength,
                ).use { region ->
                    val window = region.window(offset = windowOffset, length = windowLength)
                    window[0] = 0x31
                    assertEquals(0x31.toByte(), window[0])
                    assertEquals(payload.size, window.writeFrom(payload, destinationOffset = 32))
                    window[window.length.toInt() - 1] = 0x32

                    val typedWindow = region.window(offset = typedWindowOffset, length = 16L)
                    typedWindow.putU32Le(2L, 0x0a0b0c0du)
                    assertEquals(0x0a0b0c0du, typedWindow.getU32Le(2L))
                    assertContentEquals(
                        byteArrayOf(0x0d, 0x0c, 0x0b, 0x0a),
                        typedWindow.readBytes(2L, 4),
                    )

                    region.putU16Be(typedRegionOffset + 8L, 0x3344u)
                    assertEquals(0x3344u, region.getU16Be(typedRegionOffset + 8L))
                    assertContentEquals(byteArrayOf(0x33, 0x44), region.readBytes(typedRegionOffset + 8L, 2))

                    region.putU64Le(typedRegionOffset + 16L, 0x0102030405060708uL)
                    assertEquals(0x0102030405060708uL, region.getU64Le(typedRegionOffset + 16L))

                    directPayload.usePinned { pinned ->
                        memcpy(region.pointer(directOffset), pinned.addressOf(0), directPayload.size.convert())
                    }
                    region.sync()
                }
            }

            Filesystem.openReadOnly(file).use { handle ->
                val first = ByteArray(1)
                assertEquals(1, handle.readUpToAt(windowOffset, first))
                assertEquals(0x31.toByte(), first[0])

                val payloadRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readUpToAt(payloadOffset, payloadRead))
                assertContentEquals(payload, payloadRead)

                val last = ByteArray(1)
                assertEquals(1, handle.readUpToAt(lastOffset, last))
                assertEquals(0x32.toByte(), last[0])

                val directRead = ByteArray(directPayload.size)
                assertEquals(directPayload.size, handle.readUpToAt(directOffset, directRead))
                assertContentEquals(directPayload, directRead)

                val typedRead = ByteArray(4)
                assertEquals(typedRead.size, handle.readUpToAt(typedWindowOffset + 2L, typedRead))
                assertContentEquals(byteArrayOf(0x0d, 0x0c, 0x0b, 0x0a), typedRead)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }
}

private fun runCrossProcessLockChild(
    file: Path,
    reportFd: Int,
    releaseSignalFd: Int,
): Nothing {
    val fd = open(file.toString(), O_RDWR, 0)
    if (fd < 0) {
        writePipeByte(reportFd, 'E'.code.toByte())
        _exit(1)
    }

    val blocked = !tryAcquireExclusiveProcessLock(fd, offset = 4_096L, length = 4_096L)
    writePipeByte(reportFd, if (blocked) 'B'.code.toByte() else 'E'.code.toByte())

    val signal = ByteArray(1)
    signal.usePinned {
        if (read(releaseSignalFd, it.addressOf(0), 1u) != 1L) {
            posixClose(fd)
            _exit(1)
        }
    }

    val acquiredAfterRelease = tryAcquireExclusiveProcessLock(fd, offset = 4_096L, length = 4_096L)
    if (acquiredAfterRelease) {
        unlockProcessLock(fd, offset = 4_096L, length = 4_096L)
    }
    writePipeByte(reportFd, if (acquiredAfterRelease) 'A'.code.toByte() else 'F'.code.toByte())

    posixClose(fd)
    _exit(if (blocked && acquiredAfterRelease) 0 else 1)
    error("unreachable")
}

private fun tryAcquireExclusiveProcessLock(
    fd: Int,
    offset: Long,
    length: Long,
): Boolean =
    memScoped {
        val lock = alloc<platform.posix.flock>()
        lock.l_type = F_WRLCK.convert()
        lock.l_whence = SEEK_SET.convert()
        lock.l_start = offset.convert()
        lock.l_len = length.convert()
        val rc = fcntl(fd, F_SETLK, lock.ptr)
        if (rc == 0) {
            return@memScoped true
        }
        if (errno == EACCES || errno == EAGAIN) {
            return@memScoped false
        }
        throw FilesystemException(
            "fcntl-lock failed",
            code = FilesystemErrorCode.IO,
            operation = "fcntl-lock-test",
        )
    }

private fun unlockProcessLock(
    fd: Int,
    offset: Long,
    length: Long,
) {
    memScoped {
        val lock = alloc<platform.posix.flock>()
        lock.l_type = F_UNLCK.convert()
        lock.l_whence = SEEK_SET.convert()
        lock.l_start = offset.convert()
        lock.l_len = length.convert()
        if (fcntl(fd, F_SETLK, lock.ptr) != 0) {
            throw FilesystemException(
                "fcntl-unlock failed",
                code = FilesystemErrorCode.IO,
                operation = "fcntl-unlock-test",
            )
        }
    }
}

private fun createPipePair(): IntArray {
    val fds = IntArray(2)
    fds.usePinned {
        if (pipe(it.addressOf(0).reinterpret()) != 0) {
            throw FilesystemException(
                "pipe failed",
                code = FilesystemErrorCode.IO,
                operation = "pipe-test",
            )
        }
    }
    return fds
}

private fun closePipePair(pipe: IntArray) {
    posixClose(pipe[0])
    posixClose(pipe[1])
}

private fun readPipeByte(fd: Int): Byte {
    val buffer = ByteArray(1)
    val count =
        buffer.usePinned {
            read(fd, it.addressOf(0), 1u)
        }
    if (count != 1L) {
        throw FilesystemException(
            "Failed to read synchronization byte from pipe",
            code = FilesystemErrorCode.IO,
            operation = "pipe-read-test",
        )
    }
    return buffer[0]
}

private fun writePipeByte(
    fd: Int,
    value: Byte,
) {
    val buffer = byteArrayOf(value)
    val count =
        buffer.usePinned {
            write(fd, it.addressOf(0), 1u)
        }
    if (count != 1L) {
        throw FilesystemException(
            "Failed to write synchronization byte to pipe",
            code = FilesystemErrorCode.IO,
            operation = "pipe-write-test",
        )
    }
}

private fun assertFdHasCloseOnExec(fd: Int) {
    val flags = fcntl(fd, F_GETFD)
    if (flags < 0) {
        throw FilesystemException(
            "fcntl(F_GETFD) failed for descriptor $fd",
            code = FilesystemErrorCode.IO,
            operation = "fcntl-getfd-test",
        )
    }
    assertTrue(flags and FD_CLOEXEC != 0, "descriptor $fd is missing FD_CLOEXEC")
}

private fun assertFdIsOpen(fd: Int) {
    val flags = fcntl(fd, F_GETFD)
    if (flags < 0) {
        throw FilesystemException(
            "Descriptor $fd is unexpectedly closed",
            code = FilesystemErrorCode.IO,
            operation = "fcntl-getfd-test",
        )
    }
}

private fun assertFdClosed(fd: Int) {
    val flags = fcntl(fd, F_GETFD)
    assertEquals(-1, flags, "descriptor $fd should be closed")
    assertEquals(EBADF, errno, "descriptor $fd should fail with EBADF")
}

private fun assertFdClosedAcrossExec(
    fd: Int,
    file: Path,
) {
    val reportPipe = createPipePair()
    val pid = fork()
    when {
        pid < 0 -> {
            closePipePair(reportPipe)
            throw FilesystemException(
                "fork failed for $file",
                path = file,
                code = FilesystemErrorCode.IO,
                operation = "fork-test-exec",
            )
        }

        pid == 0 -> {
            posixClose(reportPipe[0])
            if (dup2(reportPipe[1], 1) < 0) {
                _exit(1)
            }
            posixClose(reportPipe[1])

            memScoped {
                val shellArg = "sh".encodeToByteArray().toCString(this)
                val commandArg = "-c".encodeToByteArray().toCString(this)
                val script = "if [ -e /dev/fd/$fd ]; then printf O; else printf C; fi".encodeToByteArray().toCString(this)
                val argv = allocArray<CPointerVar<ByteVar>>(4)
                argv[0] = shellArg
                argv[1] = commandArg
                argv[2] = script
                argv[3] = null
                execv("/bin/sh", argv)
            }
            writePipeByte(1, 'E'.code.toByte())
            _exit(127)
        }

        else -> {
            posixClose(reportPipe[1])
            try {
                assertEquals('C'.code.toByte(), readPipeByte(reportPipe[0]), "descriptor $fd leaked across exec for $file")
                waitForChildExit(pid, file)
            } finally {
                posixClose(reportPipe[0])
            }
        }
    }
}

private fun setNonBlocking(fd: Int) {
    val currentFlags = fcntl(fd, F_GETFL)
    if (currentFlags < 0) {
        throw FilesystemException(
            "fcntl(F_GETFL) failed for descriptor $fd",
            code = FilesystemErrorCode.IO,
            operation = "fcntl-getfl-test",
        )
    }
    if (fcntl(fd, F_SETFL, currentFlags or O_NONBLOCK) != 0) {
        throw FilesystemException(
            "fcntl(F_SETFL) failed for descriptor $fd",
            code = FilesystemErrorCode.IO,
            operation = "fcntl-setfl-test",
        )
    }
}

private fun tryReadPipeByteNonBlocking(fd: Int): Byte? {
    val buffer = ByteArray(1)
    val count =
        buffer.usePinned {
            read(fd, it.addressOf(0), 1u)
        }
    if (count == 1L) {
        return buffer[0]
    }
    if (count == -1L && errno == EAGAIN) {
        return null
    }
    throw FilesystemException(
        "Unexpected non-blocking pipe read result $count",
        code = FilesystemErrorCode.IO,
        operation = "pipe-read-nonblocking-test",
    )
}

private fun pollPipeByteNonBlocking(
    fd: Int,
    attempts: Int,
    sleepMicros: UInt,
): Byte? {
    repeat(attempts) { attempt ->
        tryReadPipeByteNonBlocking(fd)?.let { return it }
        if (attempt + 1 < attempts) {
            usleep(sleepMicros)
        }
    }
    return null
}

private fun waitForChildExit(
    pid: Int,
    file: Path,
) {
    memScoped {
        val status = alloc<IntVar>()
        if (waitpid(pid, status.ptr, 0) < 0) {
            throw FilesystemException(
                "waitpid failed for $file",
                path = file,
                code = FilesystemErrorCode.IO,
                operation = "waitpid-test",
            )
        }
    }
}

private fun ByteArray.toCString(scope: kotlinx.cinterop.MemScope) =
    scope.allocArray<ByteVar>(size + 1).also { buffer ->
        for (index in indices) {
            buffer[index] = this[index]
        }
        buffer[size] = 0
    }

private fun createTempDirectory(prefix: String): Path {
    val base = getenv("TMPDIR")?.toKString()?.ifEmpty { "/tmp" } ?: "/tmp"
    repeat(128) {
        val candidate = Path("$base/$prefix${Random.nextLong().toULong().toString(16).padStart(16, '0')}")
        try {
            Filesystem.createDirectory(candidate)
            return candidate
        } catch (e: FilesystemException) {
            if (e.code != FilesystemErrorCode.ALREADY_EXISTS) {
                throw e
            }
        }
    }

    throw FilesystemException(
        "Failed to create a unique temp directory under $base",
        path = Path(base),
        code = FilesystemErrorCode.IO,
        operation = "create-temp-directory",
    )
}

internal expect fun setPosixFileTimes(
    path: Path,
    instant: Instant,
) 
