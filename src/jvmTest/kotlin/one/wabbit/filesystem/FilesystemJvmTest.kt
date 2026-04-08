package one.wabbit.filesystem

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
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

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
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
    fun preallocateExtendsFileWithoutShrinking() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-preallocate-")
        try {
            val file = Path(tempDir.resolve("r.2.3.mca").toString())

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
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
    fun exclusiveTryLockReturnsNullWhileAnotherHandleOwnsTheRange() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-lock-")
        try {
            val file = Path(tempDir.resolve("r.4.-1.mca").toString())

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { first ->
                Filesystem.open(file, OpenOptions.readWrite()).use { second ->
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
    fun memoryMapDirectByteBufferPersistsChanges() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-")
        try {
            val file = Path(tempDir.resolve("r.6.7.mca").toString())
            val payload = "mapped-region-payload".repeat(32).encodeToByteArray()
            val fileOffset = 4_096L

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
                handle.preallocate(16_384L)

                handle.map(offset = fileOffset, length = 8_192L, mode = MemoryMapMode.READ_WRITE).use { region ->
                    val direct = region.asByteBuffer(offset = 128L, length = payload.size.toLong())
                    direct.put(payload)
                    region.sync()

                    val mappedRead = ByteArray(payload.size)
                    region.asByteBuffer(offset = 128L, length = payload.size.toLong()).get(mappedRead)
                    assertContentEquals(payload, mappedRead)
                }
            }

            Filesystem.open(file, OpenOptions.readOnly()).use { handle ->
                val diskRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readFullyAt(fileOffset + 128L, diskRead))
                assertContentEquals(payload, diskRead)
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

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
                handle.preallocate(16_384L)

                handle.map(offset = fileOffset, length = 4_096L, mode = MemoryMapMode.READ_WRITE).use { region ->
                    val window = region.window(offset = 96L, length = payload.size.toLong())
                    assertEquals(payload.size, window.writeFrom(payload))

                    val roundTrip = ByteArray(payload.size)
                    assertEquals(payload.size, window.readInto(roundTrip))
                    assertContentEquals(payload, roundTrip)
                    assertEquals(payload.first(), window[0])
                }
            }

            Filesystem.open(file, OpenOptions.readOnly()).use { handle ->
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

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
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

            Filesystem.open(file, OpenOptions.readOnly()).use { handle ->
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
    fun sparseHolePunchCapabilityIsExplicitOnJvm() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-sparse-jvm-")
        try {
            val file = Path(tempDir.resolve("r.10.11.mca").toString())
            val capabilities = Filesystem.capabilities()

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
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
                    Filesystem.open(missing, OpenOptions.readOnly())
                }

            assertEquals(FilesystemErrorCode.NOT_FOUND, error.code)
            assertEquals("open", error.operation)

            val capabilities = Filesystem.capabilities()
            assertEquals(CapabilitySupport.SUPPORTED, capabilities.memoryMap)
            assertEquals(CapabilitySupport.SUPPORTED, capabilities.directMappedViews)
            assertEquals(CapabilitySupport.SUPPORTED, capabilities.rangeLocks)
            assertEquals(CapabilitySupport.SUPPORTED, capabilities.atomicReplace)
            assertEquals(
                if (isWindowsHost()) CapabilitySupport.UNSUPPORTED else CapabilitySupport.SUPPORTED,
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

    private fun isWindowsHost(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
}
