package one.wabbit.filesystem

import java.nio.MappedByteBuffer
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.io.files.Path

class FilesystemJvmTest {
    @Test
    fun positionalIoUsesLongOffsetsAndTruncate() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-io-")
        try {
            val file = Path(tempDir.resolve("region").resolve("r.0.0.mca").toString())
            Filesystem.createDirectories(Path(tempDir.resolve("region").toString()))

            Filesystem.openReadWrite(file, create = true).use { handle ->
                val header = ByteArray(4096) { (it and 0xff).toByte() }
                val payload = "region-payload".repeat(64).encodeToByteArray()

                assertEquals(header.size, handle.writeFullyAt(0L, header))
                assertEquals(payload.size, handle.writeFullyAt(8192L, payload))
                assertEquals(8192L + payload.size, handle.size())

                val headerRead = ByteArray(header.size)
                val payloadRead = ByteArray(payload.size)

                assertEquals(header.size, handle.readFullyAt(0L, headerRead))
                assertEquals(payload.size, handle.readFullyAt(8192L, payloadRead))
                assertContentEquals(header, headerRead)
                assertContentEquals(payload, payloadRead)

                handle.truncate(4096L)
                assertEquals(4096L, handle.size())
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun atomicReplaceCreatesParentsAndReplacesContent() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-")
        try {
            val target =
                Path(
                    tempDir
                        .resolve("DIM0")
                        .resolve("region")
                        .resolve("r.1.-2.mca")
                        .toString(),
                )

            Filesystem.atomicReplaceBytes(target, "v1".encodeToByteArray())
            assertEquals("v1", Files.readString(tempDir.resolve("DIM0").resolve("region").resolve("r.1.-2.mca")))

            Filesystem.atomicReplace(target) { handle, _ ->
                val bytes = "v2-updated".encodeToByteArray()
                handle.writeFullyAt(0L, bytes)
                handle.truncate(bytes.size.toLong())
            }

            assertEquals("v2-updated", Files.readString(tempDir.resolve("DIM0").resolve("region").resolve("r.1.-2.mca")))

            val metadata = Filesystem.stat(target)
            assertTrue(metadata.exists)
            assertTrue(metadata.isRegularFile)
            assertEquals("v2-updated".length.toLong(), metadata.size)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun windowsDriveRootsKeepAbsoluteParents() {
        assertEquals("C:\\", parentOf(Path("C:\\foo"))?.toString())
        assertEquals("C:\\foo", parentOf(Path("C:\\foo\\bar"))?.toString())
        assertNull(parentOf(Path("C:\\")))
        assertEquals("", fileNameOf(Path("C:\\")))
    }

    @Test
    fun uncShareRootsDoNotCollapsePastShareBoundary() {
        val shareRoot = Path("\\\\server\\share")
        val shareRootWithSeparator = Path("\\\\server\\share\\")
        assertEquals("\\\\server\\share", parentOf(Path("\\\\server\\share\\region"))?.toString())
        assertEquals("\\\\server\\share\\region", parentOf(Path("\\\\server\\share\\region\\r.0.0.mca"))?.toString())
        assertNull(parentOf(shareRoot))
        assertNull(parentOf(shareRootWithSeparator))
        assertEquals("", fileNameOf(shareRoot))
        assertEquals("", fileNameOf(shareRootWithSeparator))
    }

    @Test
    fun posixDoubleSlashPathsDoNotCollapseIntoUncRoots() {
        assertEquals("//tmp", parentPathString("//tmp/foo"))
        assertEquals("foo", fileNameOfPathString("//tmp/foo"))
        assertEquals("/", parentPathString("//tmp"))
        assertEquals("tmp", fileNameOfPathString("//tmp"))
    }

    @Test
    fun posixBackslashesRemainLiteralPathCharacters() {
        assertNull(parentPathString("region\\name"))
        assertEquals("region\\name", fileNameOfPathString("region\\name"))
        assertEquals("/tmp", parentPathString("/tmp/region\\name"))
        assertEquals("region\\name", fileNameOfPathString("/tmp/region\\name"))
        assertEquals("region\\name/child", childOf(Path("region\\name"), "child").toString())
    }

    @Test
    fun windowsStylePathsPreserveBackslashJoinsAndDriveRelativePrefixes() {
        assertEquals("C:\\tmp\\child", childOf(Path("C:\\tmp"), "child").toString())
        assertEquals("\\\\server\\share\\child", childOf(Path("\\\\server\\share"), "child").toString())
        assertEquals("C:", parentPathString("C:foo"))
        assertEquals("foo", fileNameOfPathString("C:foo"))
        assertEquals(".foo.", defaultReplaceTempPrefixPathString("C:foo", explicitPrefix = null))
    }

    @Test
    fun directoryOpsListAndWalkRegionTree() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-tree-")
        try {
            val dimension = Path(tempDir.resolve("dimensions").resolve("minecraft").toString())
            val regionDir = Path(tempDir.resolve("dimensions").resolve("minecraft").resolve("region").toString())
            val regionFile = Path(tempDir.resolve("dimensions").resolve("minecraft").resolve("region").resolve("r.0.0.mca").toString())

            Filesystem.createDirectories(regionDir)
            Filesystem.atomicReplaceBytes(regionFile, "hello-region".encodeToByteArray())

            val listed = Filesystem.list(regionDir).map { it.toString() }
            assertEquals(listOf(regionFile.toString()), listed)

            val walkedSequence = Filesystem.walkSequence(dimension).map { it.toString() }.toList()
            val walked = Filesystem.walk(dimension).map { it.toString() }.toSet()
            assertEquals(dimension.toString(), walkedSequence.first())
            assertEquals(regionFile.toString(), walkedSequence.last())
            assertTrue(dimension.toString() in walked)
            assertTrue(regionDir.toString() in walked)
            assertTrue(regionFile.toString() in walked)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun statAndExistsTreatNotDirectoryPathsAsMissing() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-enotdir-")
        try {
            val file = tempDir.resolve("level.dat")
            Files.writeString(file, "root-file")
            val child = Path(file.resolve("child").toString())

            val metadata = Filesystem.stat(child)

            assertFalse(metadata.exists)
            assertEquals(EntryType.MISSING, metadata.type)
            assertFalse(Filesystem.exists(child))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun danglingSymlinkExistsDiffersFromFollowedStat() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-dangling-symlink-")
        try {
            val target = tempDir.resolve("missing-target.dat")
            val link = tempDir.resolve("dangling-link.dat")
            try {
                Files.createSymbolicLink(link, target.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: java.nio.file.FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val linkPath = Path(link.toString())
            assertTrue(Filesystem.exists(linkPath))
            assertTrue(Filesystem.stat(linkPath, followSymlinks = false).isSymbolicLink)
            assertEquals(EntryType.MISSING, Filesystem.stat(linkPath, followSymlinks = true).type)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun openOptionsRejectReadOnlyCreateCombinations() {
        val createError =
            assertFailsWith<IllegalArgumentException> {
                OpenOptions(read = true, write = false, create = true)
            }
        assertEquals("create and createNew require write access.", createError.message)

        val createNewError =
            assertFailsWith<IllegalArgumentException> {
                OpenOptions(read = true, write = false, createNew = true)
            }
        assertEquals("create and createNew require write access.", createNewError.message)
    }

    @Test
    fun atomicMoveNotSupportedIsUnsupportedUnlessReasonLooksCrossDevice() {
        val providerUnsupported =
            AtomicMoveNotSupportedException(
                "/tmp/source.tmp",
                "/tmp/target.tmp",
                "Atomic move between providers is not supported",
            )
        val crossDevice =
            AtomicMoveNotSupportedException(
                "/tmp/source.tmp",
                "/mnt/other/target.tmp",
                "Invalid cross-device link",
            )

        assertEquals(FilesystemErrorCode.UNSUPPORTED, jvmFilesystemErrorCode(providerUnsupported))
        assertEquals(FilesystemErrorCode.CROSS_DEVICE, jvmFilesystemErrorCode(crossDevice))
    }

    @Test
    fun fullyReadAndWriteLoopAcrossPartialFileOps() {
        val handle = ChunkedTestFileHandle(chunkSize = 3, initialBytes = "abcdefghi".encodeToByteArray())

        val readBuffer = ByteArray(9)
        assertEquals(readBuffer.size, handle.readFullyAt(0L, readBuffer))
        assertEquals("abcdefghi", readBuffer.decodeToString())
        assertTrue(handle.readCalls > 1)

        val payload = "123456789".encodeToByteArray()
        assertEquals(payload.size, handle.writeFullyAt(0L, payload))
        assertEquals("123456789", handle.snapshot().decodeToString())
        assertTrue(handle.writeCalls > 1)
    }

    @Test
    fun fullyReadAndWriteLoopAcrossPartialMappedOps() {
        val region = ChunkedTestMappedRegion(chunkSize = 4, initialBytes = "abcdefghijkl".encodeToByteArray())

        val readBuffer = ByteArray(12)
        assertEquals(readBuffer.size, region.readFullyAt(0L, readBuffer))
        assertEquals("abcdefghijkl", readBuffer.decodeToString())
        assertTrue(region.readCalls > 1)

        val payload = "mnopqrstuvwx".encodeToByteArray()
        assertEquals(payload.size, region.writeFullyAt(0L, payload))
        assertEquals("mnopqrstuvwx", region.snapshot().decodeToString())
        assertTrue(region.writeCalls > 1)
    }

    @Test
    fun preallocateExtendsFileWithoutShrinking() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-preallocate-")
        try {
            val file = Path(tempDir.resolve("r.2.3.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { handle ->
                assertEquals(PreallocationResult.RESIZED_ONLY, handle.preallocate(32_768L))
                assertEquals(32_768L, handle.size())
                assertEquals(PreallocationResult.UNCHANGED, handle.preallocate(4_096L))
                assertEquals(32_768L, handle.size())
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun preallocateOnClosedHandleThrowsStructuredFilesystemException() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-preallocate-closed-")
        try {
            val file = Path(tempDir.resolve("r.7.8.mca").toString())
            val handle = Filesystem.openReadWrite(file, create = true)
            handle.close()

            val error =
                assertFailsWith<FilesystemException> {
                    handle.preallocate(4_096L)
                }

            assertEquals(FilesystemErrorCode.IO, error.code)
            assertEquals("preallocate", error.operation)
            assertEquals(file, error.path)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun useHelpersPreservePrimaryFailuresAndSuppressCleanupFailures() {
        val fileError =
            assertFailsWith<IllegalStateException> {
                TestFailureFileHandle(closeFailureMessage = "file-close-failure").use {
                    throw IllegalStateException("file-body-failure")
                }
            }
        assertEquals("file-body-failure", fileError.message)
        assertEquals(listOf("file-close-failure"), fileError.suppressedExceptions.map { it.message })

        val lockError =
            assertFailsWith<IllegalStateException> {
                TestFailureRangeLock(closeFailureMessage = "lock-close-failure").use {
                    throw IllegalStateException("lock-body-failure")
                }
            }
        assertEquals("lock-body-failure", lockError.message)
        assertEquals(listOf("lock-close-failure"), lockError.suppressedExceptions.map { it.message })

        val regionError =
            assertFailsWith<IllegalStateException> {
                TestFailureMappedRegion(closeFailureMessage = "region-close-failure").use {
                    throw IllegalStateException("region-body-failure")
                }
            }
        assertEquals("region-body-failure", regionError.message)
        assertEquals(listOf("region-close-failure"), regionError.suppressedExceptions.map { it.message })
    }

    @Test
    fun atomicReplacePreservesWriterFailureAndSuppressesCleanupFailures() {
        val writerError =
            assertFailsWith<IllegalStateException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.0.mca"),
                    options = ReplaceOptions(),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilitySupport.SUPPORTED,
                            fullSync = CapabilitySupport.SUPPORTED,
                            directorySync = CapabilitySupport.SUPPORTED,
                            atomicReplace = CapabilitySupport.SUPPORTED,
                            replaceDurability = ReplaceDurability.FULLY_DURABLE,
                            preallocation = CapabilitySupport.UNSUPPORTED,
                            holePunching = CapabilitySupport.UNSUPPORTED,
                            rangeLocks = CapabilitySupport.UNSUPPORTED,
                            memoryMap = CapabilitySupport.UNSUPPORTED,
                            directMappedViews = CapabilitySupport.UNSUPPORTED,
                            creationTimestamp = CapabilitySupport.UNSUPPORTED,
                        )
                    },
                    createDirectories = {},
                    createTempFile = { _, _, _ -> Path("/tmp/replace.tmp") },
                    open = { _, _ -> TestFailureFileHandle(closeFailureMessage = "close-failure") },
                    move = { _, _, _, _ -> error("move should not run after writer failure") },
                    syncDirectory = { error("syncDirectory should not run after writer failure") },
                    delete = { _, _, _ -> throw IllegalStateException("delete-failure") },
                ) { _, _ ->
                    throw IllegalStateException("writer-failure")
                }
            }

        assertEquals("writer-failure", writerError.message)
        assertEquals(listOf("close-failure", "delete-failure"), writerError.suppressedExceptions.map { it.message })
    }

    @Test
    fun atomicReplacePreservesSyncFailureAndSuppressesCleanupFailures() {
        val syncError =
            assertFailsWith<IllegalStateException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.1.mca"),
                    options = ReplaceOptions(syncFile = true, syncDirectory = false),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilitySupport.SUPPORTED,
                            fullSync = CapabilitySupport.SUPPORTED,
                            directorySync = CapabilitySupport.SUPPORTED,
                            atomicReplace = CapabilitySupport.SUPPORTED,
                            replaceDurability = ReplaceDurability.FULLY_DURABLE,
                            preallocation = CapabilitySupport.UNSUPPORTED,
                            holePunching = CapabilitySupport.UNSUPPORTED,
                            rangeLocks = CapabilitySupport.UNSUPPORTED,
                            memoryMap = CapabilitySupport.UNSUPPORTED,
                            directMappedViews = CapabilitySupport.UNSUPPORTED,
                            creationTimestamp = CapabilitySupport.UNSUPPORTED,
                        )
                    },
                    createDirectories = {},
                    createTempFile = { _, _, _ -> Path("/tmp/replace-sync.tmp") },
                    open = { _, _ ->
                        TestFailureFileHandle(
                            syncFailureMessage = "sync-failure",
                            closeFailureMessage = "close-failure",
                        )
                    },
                    move = { _, _, _, _ -> error("move should not run after sync failure") },
                    syncDirectory = { error("syncDirectory should not run after sync failure") },
                    delete = { _, _, _ -> throw IllegalStateException("delete-failure") },
                ) { _, _ -> }
            }

        assertEquals("sync-failure", syncError.message)
        assertEquals(listOf("close-failure", "delete-failure"), syncError.suppressedExceptions.map { it.message })
    }

    @Test
    fun atomicReplaceSyncsCreatedParentChainTopDown() {
        val syncCalls = mutableListOf<Path>()

        atomicReplaceImpl(
            target = Path("/existing/new-parent/region/r.0.3.mca"),
            options = ReplaceOptions(syncFile = false, syncDirectory = true, createParentDirectories = true),
            capabilities = {
                FilesystemCapabilities(
                    dataOnlySync = CapabilitySupport.SUPPORTED,
                    fullSync = CapabilitySupport.SUPPORTED,
                    directorySync = CapabilitySupport.SUPPORTED,
                    atomicReplace = CapabilitySupport.SUPPORTED,
                    replaceDurability = ReplaceDurability.FULLY_DURABLE,
                    preallocation = CapabilitySupport.UNSUPPORTED,
                    holePunching = CapabilitySupport.UNSUPPORTED,
                    rangeLocks = CapabilitySupport.UNSUPPORTED,
                    memoryMap = CapabilitySupport.UNSUPPORTED,
                    directMappedViews = CapabilitySupport.UNSUPPORTED,
                    creationTimestamp = CapabilitySupport.UNSUPPORTED,
                )
            },
            stat = { path, _ ->
                when (path.toString()) {
                    "/existing" -> FileMetadata(path, EntryType.DIRECTORY)
                    "/existing/new-parent" -> FileMetadata.missing(path)
                    "/existing/new-parent/region" -> FileMetadata.missing(path)
                    else -> FileMetadata.missing(path)
                }
            },
            createDirectories = {},
            createTempFile = { parent, _, _ -> Path("${parent.toString()}/replace.tmp") },
            open = { _, _ -> TestFailureFileHandle() },
            move = { _, _, _, _ -> },
            syncDirectory = { path -> syncCalls += path },
            delete = { _, _, _ -> },
        ) { _, _ -> }

        assertEquals(
            listOf(
                Path("/existing"),
                Path("/existing/new-parent"),
                Path("/existing/new-parent/region"),
            ),
            syncCalls,
        )
    }

    @Test
    fun atomicReplaceUsesNonAtomicMoveWhenCapabilityIsEmulated() {
        var observedAtomicFlag: Boolean? = null

        atomicReplaceImpl(
            target = Path("/target/region/r.0.2.mca"),
            options = ReplaceOptions(syncFile = false, syncDirectory = false),
            capabilities = {
                FilesystemCapabilities(
                    dataOnlySync = CapabilitySupport.EMULATED,
                    fullSync = CapabilitySupport.SUPPORTED,
                    directorySync = CapabilitySupport.EMULATED,
                    atomicReplace = CapabilitySupport.EMULATED,
                    replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
                    preallocation = CapabilitySupport.UNSUPPORTED,
                    holePunching = CapabilitySupport.UNSUPPORTED,
                    rangeLocks = CapabilitySupport.UNSUPPORTED,
                    memoryMap = CapabilitySupport.UNSUPPORTED,
                    directMappedViews = CapabilitySupport.UNSUPPORTED,
                    creationTimestamp = CapabilitySupport.UNSUPPORTED,
                )
            },
            createDirectories = {},
            createTempFile = { _, _, _ -> Path("/tmp/replace-emulated.tmp") },
            open = { _, _ -> TestFailureFileHandle() },
            move = { _, _, replaceExisting, atomic ->
                assertTrue(replaceExisting)
                observedAtomicFlag = atomic
            },
            syncDirectory = { error("syncDirectory should not run when disabled") },
            delete = { _, _, _ -> },
        ) { _, _ -> }

        assertEquals(false, observedAtomicFlag)
    }

    @Test
    fun atomicReplaceKeepsDoubleSlashPosixTargetsBesideTheirParent() {
        val target = "//tmp/region/r.0.0.mca"

        assertEquals("//tmp/region", defaultReplaceParentPathString(target))
        assertEquals(".r.0.0.mca.", defaultReplaceTempPrefixPathString(target, explicitPrefix = null))
    }

    @Test
    fun typedViewAccessorsValidateBoundsBeforeTouchingBytes() {
        val region = ChunkedTestMappedRegion(chunkSize = 4, initialBytes = byteArrayOf(1, 2, 3, 4))
        val before = region.snapshot()

        assertFailsWith<IllegalArgumentException> {
            region.putU32Le(2L, 0x01020304u)
        }
        assertContentEquals(before, region.snapshot())

        val countingView = ObservingBinaryView(length = 4L)
        assertFailsWith<IllegalArgumentException> {
            countingView.getU32Be(2L)
        }
        assertEquals(0, countingView.getByteCalls)
    }

private class ChunkedTestFileHandle(
    private val chunkSize: Int,
    initialBytes: ByteArray,
) : FileHandle {
    override val path: Path = Path("/test/chunked-file.bin")
    private var bytes = initialBytes.copyOf()
    var readCalls: Int = 0
        private set
    var writeCalls: Int = 0
        private set

    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        readCalls += 1
        if (offset >= bytes.size) {
            return 0
        }
        val toRead = minOf(chunkSize, byteCount, bytes.size - offset.toInt())
        bytes.copyInto(destination, destinationOffset, offset.toInt(), offset.toInt() + toRead)
        return toRead
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        writeCalls += 1
        val toWrite = minOf(chunkSize, byteCount)
        val endExclusive = offset.toInt() + toWrite
        if (endExclusive > bytes.size) {
            bytes = bytes.copyOf(endExclusive)
        }
        source.copyInto(bytes, offset.toInt(), sourceOffset, sourceOffset + toWrite)
        return toWrite
    }

    override fun size(): Long = bytes.size.toLong()

    override fun truncate(size: Long) {
        bytes = bytes.copyOf(size.toInt())
    }

    override fun sync(mode: SyncMode) = Unit

    override fun preallocate(size: Long): PreallocationResult = PreallocationResult.UNSUPPORTED

    override fun punchHole(offset: Long, length: Long): HolePunchResult = HolePunchResult.UNSUPPORTED

    override fun tryLock(kind: LockKind, offset: Long, length: Long): FileRangeLock? = null

    override fun lock(kind: LockKind, offset: Long, length: Long): FileRangeLock =
        error("not needed for test")

    override fun mapReadOnly(offset: Long, length: Long): ReadableMemoryMappedRegion = error("not needed for test")

    override fun mapReadWrite(offset: Long, length: Long): MemoryMappedRegion = error("not needed for test")

    override fun mapPrivate(offset: Long, length: Long): MemoryMappedRegion = error("not needed for test")

    override fun close() = Unit

    fun snapshot(): ByteArray = bytes.copyOf()
}

private class ChunkedTestMappedRegion(
    private val chunkSize: Int,
    initialBytes: ByteArray,
) : MemoryMappedRegion {
    override val path: Path = Path("/test/chunked-region.bin")
    override val mode: MemoryMapMode = MemoryMapMode.READ_WRITE
    override val offset: Long = 0L
    override val length: Long
        get() = bytes.size.toLong()

    private var bytes = initialBytes.copyOf()
    var readCalls: Int = 0
        private set
    var writeCalls: Int = 0
        private set

    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        readCalls += 1
        if (offset >= bytes.size) {
            return 0
        }
        val toRead = minOf(chunkSize, byteCount, bytes.size - offset.toInt())
        bytes.copyInto(destination, destinationOffset, offset.toInt(), offset.toInt() + toRead)
        return toRead
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        writeCalls += 1
        val toWrite = minOf(chunkSize, byteCount)
        val endExclusive = offset.toInt() + toWrite
        if (endExclusive > bytes.size) {
            bytes = bytes.copyOf(endExclusive)
        }
        source.copyInto(bytes, offset.toInt(), sourceOffset, sourceOffset + toWrite)
        return toWrite
    }

    override fun window(offset: Long, length: Long): MemoryMappedWindow =
        error("not needed for test")

    override fun sync() = Unit

    override fun close() = Unit

    fun snapshot(): ByteArray = bytes.copyOf()
}

private class ObservingBinaryView(
    override val path: Path = Path("/test/observing-view.bin"),
    override val length: Long,
) : BinaryWritableView {
    var getByteCalls: Int = 0
        private set

    override fun getByte(offset: Long): Byte {
        getByteCalls += 1
        return 0
    }

    override fun setByte(offset: Long, value: Byte) {
        error("not needed for test")
    }

    override fun readInto(
        destination: ByteArray,
        destinationOffset: Int,
        sourceOffset: Long,
        byteCount: Int,
    ): Int = error("not needed for test")

    override fun writeFrom(
        source: ByteArray,
        sourceOffset: Int,
        destinationOffset: Long,
        byteCount: Int,
    ): Int = error("not needed for test")
}

private class TestFailureFileHandle(
    private val syncFailureMessage: String? = null,
    private val closeFailureMessage: String? = null,
) : FileHandle {
    override val path: Path = Path("/test/failure-file.bin")

    override fun readAt(offset: Long, destination: ByteArray, destinationOffset: Int, byteCount: Int): Int = 0

    override fun writeAt(offset: Long, source: ByteArray, sourceOffset: Int, byteCount: Int): Int = byteCount

    override fun size(): Long = 0L

    override fun truncate(size: Long) = Unit

    override fun sync(mode: SyncMode) {
        syncFailureMessage?.let { throw IllegalStateException(it) }
    }

    override fun preallocate(size: Long): PreallocationResult = PreallocationResult.UNSUPPORTED

    override fun punchHole(offset: Long, length: Long): HolePunchResult = HolePunchResult.UNSUPPORTED

    override fun tryLock(kind: LockKind, offset: Long, length: Long): FileRangeLock? = null

    override fun lock(kind: LockKind, offset: Long, length: Long): FileRangeLock = error("not needed for test")

    override fun mapReadOnly(offset: Long, length: Long): ReadableMemoryMappedRegion = error("not needed for test")

    override fun mapReadWrite(offset: Long, length: Long): MemoryMappedRegion = error("not needed for test")

    override fun mapPrivate(offset: Long, length: Long): MemoryMappedRegion = error("not needed for test")

    override fun close() {
        closeFailureMessage?.let { throw IllegalStateException(it) }
    }
}

private class TestFailureRangeLock(
    private val closeFailureMessage: String,
) : FileRangeLock {
    override val path: Path = Path("/test/failure-lock.bin")
    override val kind: LockKind = LockKind.EXCLUSIVE
    override val offset: Long = 0L
    override val length: Long = 0L

    override fun release() {
        throw IllegalStateException(closeFailureMessage)
    }
}

private class TestFailureMappedRegion(
    private val closeFailureMessage: String,
) : MemoryMappedRegion {
    override val path: Path = Path("/test/failure-region.bin")
    override val mode: MemoryMapMode = MemoryMapMode.READ_WRITE
    override val offset: Long = 0L
    override val length: Long = 16L

    override fun readAt(offset: Long, destination: ByteArray, destinationOffset: Int, byteCount: Int): Int = 0

    override fun writeAt(offset: Long, source: ByteArray, sourceOffset: Int, byteCount: Int): Int = byteCount

    override fun window(offset: Long, length: Long): MemoryMappedWindow = error("not needed for test")

    override fun sync() = Unit

    override fun close() {
        throw IllegalStateException(closeFailureMessage)
    }
}

    @Test
    fun exclusiveTryLockReturnsNullWhileAnotherHandleOwnsTheRange() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-lock-")
        try {
            val file = Path(tempDir.resolve("r.4.-1.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { first ->
                Filesystem.openReadWrite(file).use { second ->
                    first.lock(LockKind.EXCLUSIVE).use {
                        assertNull(second.tryLock(LockKind.EXCLUSIVE))
                        assertNull(second.tryLock(LockKind.SHARED))
                    }

                    assertNotNull(second.tryLock(LockKind.EXCLUSIVE)).use { reacquired ->
                        assertEquals(LockKind.EXCLUSIVE, reacquired.kind)
                        assertEquals(0L, reacquired.offset)
                        assertEquals(0L, reacquired.length)
                    }
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun releasingJvmLockAfterHandleCloseIsIgnored() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-lock-close-order-")
        try {
            val file = Path(tempDir.resolve("r.5.6.mca").toString())
            val handle = Filesystem.openReadWrite(file, create = true)
            val lock = handle.lock(LockKind.EXCLUSIVE)

            handle.close()
            lock.release()

            Filesystem.openReadWrite(file).use { reopened ->
                assertNotNull(reopened.tryLock(LockKind.EXCLUSIVE)).use { reacquired ->
                    assertEquals(LockKind.EXCLUSIVE, reacquired.kind)
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun memoryMapDirectByteBufferPersistsChanges() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-")
        try {
            val file = Path(tempDir.resolve("r.6.7.mca").toString())
            val payload = "mapped-region-payload".repeat(32).encodeToByteArray()
            val fileOffset = 4_096L

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)

                handle.mapReadWrite(offset = fileOffset, length = 8_192L).use { region ->
                    val direct = region.asByteBuffer(offset = 128L, length = payload.size.toLong())
                    direct.put(payload)
                    region.sync()

                    val mappedRead = ByteArray(payload.size)
                    region.asByteBuffer(offset = 128L, length = payload.size.toLong()).get(mappedRead)
                    assertContentEquals(payload, mappedRead)
                }
            }

            Filesystem.openReadOnly(file).use { handle ->
                val diskRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readFullyAt(fileOffset + 128L, diskRead))
                assertContentEquals(payload, diskRead)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun mappedWindowsBecomeInvalidAfterRegionClose() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-lifecycle-")
        try {
            val file = Path(tempDir.resolve("r.7.8.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(8_192L)
                val region = handle.mapReadWrite(offset = 0L, length = 4_096L)
                val window = region.window(offset = 128L, length = 64L)
                region.close()

                assertFailsWith<IllegalStateException> { region.getByte(0L) }
                assertFailsWith<IllegalStateException> { window.getByte(0L) }
                assertFailsWith<IllegalStateException> { region.asByteBuffer(offset = 0L, length = 16L) }
                assertFailsWith<IllegalStateException> { window.asByteBuffer() }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun windowsJvmMappedRegionCloseReleasesFileForRenameAndDelete() {
        if (!isWindowsHost()) {
            return
        }

        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-release-")
        try {
            val file = tempDir.resolve("r.17.18.mca")
            val renamed = tempDir.resolve("r.17.18.renamed.mca")

            Filesystem.openReadWrite(Path(file.toString()), create = true).use { handle ->
                handle.preallocate(8_192L)
                val region = handle.mapReadWrite(offset = 0L, length = 4_096L)
                region.setByte(0L, 0x5a)
                region.sync()
                region.close()
            }

            Files.move(file, renamed, StandardCopyOption.REPLACE_EXISTING)
            assertTrue(Files.exists(renamed))
            Files.delete(renamed)
            assertFalse(Files.exists(renamed))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmMappedRegionCloseInvokesCleanerOnceForSingleSegment() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-cleaner-single-")
        try {
            val file = Path(tempDir.resolve("r.17.18.mca").toString())
            val cleaned = mutableListOf<MappedByteBuffer>()
            val cleaner = JvmMappedBufferCleaner { buffer -> cleaned += buffer }

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(8_192L)
                val region =
                    mapJvmForTesting(
                        handle = handle,
                        offset = 0L,
                        length = 4_096L,
                        mode = MemoryMapMode.READ_WRITE,
                        maxSegmentLength = 4_096L,
                        cleaner = cleaner,
                    )

                region.close()
                region.close()

                assertEquals(1, cleaned.size)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmMappedRegionCloseInvokesCleanerOncePerCompositeSegment() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-cleaner-composite-")
        try {
            val file = Path(tempDir.resolve("r.18.19.mca").toString())
            val cleaned = mutableListOf<MappedByteBuffer>()
            val cleaner = JvmMappedBufferCleaner { buffer -> cleaned += buffer }

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)
                val region =
                    mapJvmForTesting(
                        handle = handle,
                        offset = 0L,
                        length = 12_288L,
                        mode = MemoryMapMode.READ_WRITE,
                        maxSegmentLength = 4_096L,
                        cleaner = cleaner,
                    )

                region.close()
                region.close()

                assertEquals(3, cleaned.size)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun memoryMapCommonWindowPersistsChanges() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-window-")
        try {
            val file = Path(tempDir.resolve("r.8.9.mca").toString())
            val payload = "mapped-window-payload".repeat(16).encodeToByteArray()
            val fileOffset = 2_048L

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)

                handle.mapReadWrite(offset = fileOffset, length = 4_096L).use { region ->
                    val window = region.window(offset = 96L, length = payload.size.toLong())
                    assertEquals(payload.size, window.writeFrom(payload))

                    val roundTrip = ByteArray(payload.size)
                    assertEquals(payload.size, window.readInto(roundTrip))
                    assertContentEquals(payload, roundTrip)
                    assertEquals(payload.first(), window[0])
                }
            }

            Filesystem.openReadOnly(file).use { handle ->
                val diskRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readFullyAt(fileOffset + 96L, diskRead))
                assertContentEquals(payload, diskRead)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun segmentedMemoryMapWindowsCrossChunkBoundaries() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-segmented-")
        try {
            val file = Path(tempDir.resolve("r.12.13.mca").toString())
            val payload = "segmented-window-payload".repeat(8).encodeToByteArray()
            val directPayload = "second-segment-direct".encodeToByteArray()

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)

                mapJvmForTesting(
                    handle = handle,
                    offset = 0L,
                    length = 12_288L,
                    mode = MemoryMapMode.READ_WRITE,
                    maxSegmentLength = 4_096L,
                ).use { region ->
                    val window = region.window(offset = 3_900L, length = 640L)
                    window[0] = 0x11
                    assertEquals(0x11.toByte(), window[0])
                    assertEquals(payload.size, window.writeFrom(payload, destinationOffset = 32))
                    window[window.length.toInt() - 1] = 0x22

                    val typedWindow = region.window(offset = 8_188L, length = 16L)
                    typedWindow.putU32Le(2L, 0x0a0b0c0du)
                    assertEquals(0x0a0b0c0du, typedWindow.getU32Le(2L))
                    assertContentEquals(
                        byteArrayOf(0x0d, 0x0c, 0x0b, 0x0a),
                        typedWindow.readBytes(2L, 4),
                    )

                    region.putU16Be(8_200L, 0x3344u)
                    assertEquals(0x3344u, region.getU16Be(8_200L))
                    assertContentEquals(byteArrayOf(0x33, 0x44), region.readBytes(8_200L, 2))

                    region.putU64Le(8_204L, 0x0102030405060708uL)
                    assertEquals(0x0102030405060708uL, region.getU64Le(8_204L))

                    region.sync()

                    val direct = region.asByteBuffer(offset = 4_224L, length = directPayload.size.toLong())
                    direct.put(directPayload)
                    region.sync()
                }
            }

            Filesystem.openReadOnly(file).use { handle ->
                val first = ByteArray(1)
                assertEquals(1, handle.readFullyAt(3_900L, first))
                assertEquals(0x11.toByte(), first[0])

                val payloadRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readFullyAt(3_932L, payloadRead))
                assertContentEquals(payload, payloadRead)

                val last = ByteArray(1)
                assertEquals(1, handle.readFullyAt(4_539L, last))
                assertEquals(0x22.toByte(), last[0])

                val directRead = ByteArray(directPayload.size)
                assertEquals(directPayload.size, handle.readFullyAt(4_224L, directRead))
                assertContentEquals(directPayload, directRead)

                val typedRead = ByteArray(4)
                assertEquals(typedRead.size, handle.readFullyAt(8_190L, typedRead))
                assertContentEquals(byteArrayOf(0x0d, 0x0c, 0x0b, 0x0a), typedRead)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun segmentedMemoryMapAllowsZeroLengthWindowAtEof() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-segmented-eof-")
        try {
            val file = Path(tempDir.resolve("r.16.17.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)

                mapJvmForTesting(
                    handle = handle,
                    offset = 0L,
                    length = 12_288L,
                    mode = MemoryMapMode.READ_WRITE,
                    maxSegmentLength = 4_096L,
                ).use { region ->
                    val window = region.window(offset = region.length, length = 0L)

                    assertEquals(0L, window.length)
                    assertEquals(region.offset + region.length, window.offset)
                    assertEquals(0, window.readInto(ByteArray(0)))
                    assertEquals(0, window.writeFrom(ByteArray(0)))
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun mapRejectsReadOnlyPastEofRejectsPrivatePastEofAndGrowsReadWrite() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-contract-")
        try {
            val file = Path(tempDir.resolve("r.14.15.mca").toString())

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
                assertEquals(1, handle.readFullyAt(1_412L, grownByte))
                assertEquals(0x2a.toByte(), grownByte[0])

                val overflowError =
                    assertFailsWith<IllegalArgumentException> {
                        handle.mapReadOnly(offset = Long.MAX_VALUE - 4L, length = 8L)
                    }
                assertTrue(overflowError.message?.contains("overflows Long") == true)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun atomicReplaceHonorsDirectorySyncCapability() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-capability-")
        try {
            val target = Path(tempDir.resolve("DIM-1").resolve("region").resolve("r.3.4.mca").toString())
            val parent = Path(tempDir.resolve("DIM-1").resolve("region").toString())

            Filesystem.atomicReplaceBytes(target, "windows-safe".encodeToByteArray())
            assertEquals("windows-safe", Files.readString(tempDir.resolve("DIM-1").resolve("region").resolve("r.3.4.mca")))

            if (isWindowsHost()) {
                val error =
                    assertFailsWith<FilesystemException> {
                        Filesystem.syncDirectory(parent)
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
                assertEquals("sync-directory", error.operation)
            } else {
                Filesystem.syncDirectory(parent)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun syncDirectoryRejectsRegularFiles() {
        if (isWindowsHost()) {
            return
        }

        val tempDir = Files.createTempDirectory("kotlin-filesystem-sync-dir-file-")
        try {
            val file = Path(tempDir.resolve("region.mca").toString())
            Files.writeString(tempDir.resolve("region.mca"), "not-a-directory")

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.syncDirectory(file)
                }

            assertEquals(FilesystemErrorCode.NOT_DIRECTORY, error.code)
            assertEquals("sync-directory", error.operation)
            assertEquals(file, error.path)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun sparseHolePunchCapabilityIsExplicitOnJvm() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-sparse-jvm-")
        try {
            val file = Path(tempDir.resolve("r.10.11.mca").toString())
            val capabilities = Filesystem.capabilities()

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(8_192L)
                assertEquals(HolePunchResult.UNSUPPORTED, handle.punchHole(1_024L, 2_048L))
            }

            assertEquals(CapabilitySupport.UNSUPPORTED, capabilities.holePunching)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun structuredErrorsAndCapabilitiesAreExposed() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-errors-")
        try {
            val missing = Path(tempDir.resolve("missing.mca").toString())
            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openReadOnly(missing)
                }

            assertEquals(FilesystemErrorCode.NOT_FOUND, error.code)
            assertEquals("open", error.operation)

            val capabilities = Filesystem.capabilities()
            assertEquals(CapabilitySupport.SUPPORTED, capabilities.memoryMap)
            assertEquals(CapabilitySupport.SUPPORTED, capabilities.directMappedViews)
            assertEquals(CapabilitySupport.SUPPORTED, capabilities.rangeLocks)
            assertEquals(CapabilitySupport.EMULATED, capabilities.atomicReplace)
            assertEquals(
                if (isWindowsHost()) CapabilitySupport.UNSUPPORTED else CapabilitySupport.EMULATED,
                capabilities.directorySync,
            )
            assertEquals(
                if (isWindowsHost()) ReplaceDurability.NO_DIRECTORY_DURABILITY else ReplaceDurability.FULLY_DURABLE,
                capabilities.replaceDurability,
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmCapabilitiesDoNotOverpromiseProviderDependentDurability() {
        val linuxDesktop = desktopJvmFilesystemCapabilities(osName = "Linux")
        assertEquals(CapabilitySupport.EMULATED, linuxDesktop.atomicReplace)
        assertEquals(CapabilitySupport.EMULATED, linuxDesktop.directorySync)
        assertEquals(ReplaceDurability.FULLY_DURABLE, linuxDesktop.replaceDurability)

        val windowsDesktop = desktopJvmFilesystemCapabilities(osName = "Windows 11")
        assertEquals(CapabilitySupport.EMULATED, windowsDesktop.atomicReplace)
        assertEquals(CapabilitySupport.UNSUPPORTED, windowsDesktop.directorySync)
        assertEquals(ReplaceDurability.NO_DIRECTORY_DURABILITY, windowsDesktop.replaceDurability)

        assertEquals(CapabilitySupport.EMULATED, ANDROID_FILESYSTEM_CAPABILITIES.atomicReplace)
        assertEquals(CapabilitySupport.UNSUPPORTED, ANDROID_FILESYSTEM_CAPABILITIES.directorySync)
        assertEquals(ReplaceDurability.NO_DIRECTORY_DURABILITY, ANDROID_FILESYSTEM_CAPABILITIES.replaceDurability)
    }

    private fun isWindowsHost(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
}
