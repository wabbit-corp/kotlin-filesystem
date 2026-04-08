@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.io.files.Path
import platform.posix.getenv
import platform.posix.memcpy
import platform.posix.system
import platform.windows.ERROR_ACCESS_DENIED
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.INVALID_HANDLE_VALUE

class FilesystemWindowsNativeTest {
    @Test
    fun statFollowSymlinksUsesTargetTypeForFileLinks() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-symlink-file-")
        try {
            val target = childOf(tempDir, "target.bin")
            val link = childOf(tempDir, "target-link.bin")
            Filesystem.atomicReplaceBytes(target, "file-target".encodeToByteArray())
            if (!createWindowsFileSymlink(link, target)) {
                return
            }

            val noFollow = Filesystem.stat(link, followSymlinks = false)
            val follow = Filesystem.stat(link, followSymlinks = true)

            assertTrue(noFollow.isSymbolicLink)
            assertTrue(follow.isRegularFile)
            assertEquals("file-target".length.toLong(), follow.size)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun statDoesNotSwallowHandleOpenFailures() {
        val path = Path("C:/stat-open-failure.bin")
        val error =
            assertFailsWith<FilesystemException> {
                windowsStat(
                    path = path,
                    followSymlinks = true,
                    entryAttributesProvider = { FILE_ATTRIBUTE_NORMAL.toUInt() },
                    followedAttributesProvider = { FILE_ATTRIBUTE_NORMAL.toUInt() },
                    openHandleProvider = { _, _ -> INVALID_HANDLE_VALUE },
                    handleInfoProvider = { _, _ -> error("handle info should not be read when CreateFileW fails") },
                    lastErrorProvider = { ERROR_ACCESS_DENIED.toUInt() },
                )
            }

        assertEquals(FilesystemErrorCode.ACCESS_DENIED, error.code)
        assertEquals("stat", error.operation)
        assertEquals(path, error.path)
    }

    @Test
    fun listFollowsDirectoryLinks() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-junction-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val linkedDir = childOf(tempDir, "region-link")
            val child = childOf(targetDir, "r.0.0.mca")
            Filesystem.createDirectories(targetDir)
            Filesystem.atomicReplaceBytes(child, "dir-target".encodeToByteArray())
            createWindowsJunction(linkedDir, targetDir)

            val noFollow = Filesystem.stat(linkedDir, followSymlinks = false)
            val follow = Filesystem.stat(linkedDir, followSymlinks = true)
            val listed = Filesystem.list(linkedDir).map { it.toString() }

            assertTrue(noFollow.isSymbolicLink)
            assertTrue(follow.isDirectory)
            assertEquals(listOf(childOf(linkedDir, "r.0.0.mca").toString()), listed)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun atomicReplaceWorksWhenDirectorySyncIsUnsupported() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-")
        try {
            val target = childOf(childOf(tempDir, "DIM0"), "region")
            val file = childOf(target, "r.1.-1.mca")
            Filesystem.atomicReplaceBytes(file, "native-windows".encodeToByteArray())

            val metadata = Filesystem.stat(file)
            assertTrue(metadata.isRegularFile)

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.syncDirectory(target)
                }
            assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun atomicReplaceReplacesExistingFileAndLeavesNoTempSiblings() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-replace-")
        try {
            val regionDir = childOf(tempDir, "region")
            val file = childOf(regionDir, "r.9.-4.mca")
            Filesystem.createDirectories(regionDir)

            Filesystem.atomicReplaceBytes(file, "first".encodeToByteArray())
            Filesystem.atomicReplaceBytes(file, "second".encodeToByteArray())

            Filesystem.open(file, OpenOptions.readOnly()).use { handle ->
                val bytes = ByteArray(6)
                assertEquals(bytes.size, handle.readFullyAt(0L, bytes))
                assertEquals("second", bytes.decodeToString())
            }

            assertEquals(listOf(file.toString()), Filesystem.list(regionDir).map { it.toString() })
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun dataOnlySyncCapabilityDoesNotOverpromiseNtPathAvailability() {
        val capabilities = Filesystem.capabilities()
        assertEquals(CapabilitySupport.EMULATED, capabilities.dataOnlySync)
        assertEquals(CapabilitySupport.SUPPORTED, capabilities.atomicReplace)
        assertEquals(ReplaceDurability.NO_DIRECTORY_DURABILITY, capabilities.replaceDurability)
        if (windowsNtDataSyncAvailableForTesting()) {
            assertTrue(windowsNtDataSyncAvailableForTesting())
        }

        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-sync-")
        try {
            val file = childOf(tempDir, "r.7.7.mca")
            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
                val bytes = "native-data-sync".encodeToByteArray()
                assertEquals(bytes.size, handle.writeFullyAt(0L, bytes))
                handle.sync(SyncMode.DATA)
                handle.sync(SyncMode.FULL)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun windowsDisableEnvParsingIsNotInverted() {
        assertFalse(windowsEnvDisabledValueForTesting(null))
        assertFalse(windowsEnvDisabledValueForTesting(""))
        assertTrue(windowsEnvDisabledValueForTesting("1"))
        assertTrue(windowsEnvDisabledValueForTesting(" true "))
        assertTrue(windowsEnvDisabledValueForTesting("enabled"))
        assertTrue(windowsEnvDisabledValueForTesting("yes"))
        assertFalse(windowsEnvDisabledValueForTesting("0"))
        assertFalse(windowsEnvDisabledValueForTesting("false"))
        assertFalse(windowsEnvDisabledValueForTesting("disabled"))
        assertFalse(windowsEnvDisabledValueForTesting("off"))
    }

    @Test
    fun mappedWindowsAndHolePunchAreExplicit() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-map-")
        try {
            val file = childOf(tempDir, "r.2.3.mca")
            val payload = "windows-native-mapped".repeat(16).encodeToByteArray()

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
                handle.preallocate(16_384L)

                handle.map(offset = 4_096L, length = 4_096L, mode = MemoryMapMode.READ_WRITE).use { region ->
                    val window = region.window(offset = 128L, length = payload.size.toLong())
                    assertEquals(payload.size, window.writeFrom(payload))
                    region.sync()

                    val roundTrip = ByteArray(payload.size)
                    assertEquals(payload.size, window.readInto(roundTrip))
                    assertContentEquals(payload, roundTrip)
                }

                when (handle.punchHole(4_224L, 512L)) {
                    HolePunchResult.PUNCHED -> {
                        val zeroed = ByteArray(512)
                        assertEquals(zeroed.size, handle.readFullyAt(4_224L, zeroed))
                        assertContentEquals(ByteArray(zeroed.size), zeroed)
                    }
                    HolePunchResult.UNSUPPORTED -> assertEquals(CapabilitySupport.SUPPORTED, Filesystem.capabilities().holePunching)
                    HolePunchResult.ZEROED_ONLY -> {
                        val zeroed = ByteArray(512)
                        assertEquals(zeroed.size, handle.readFullyAt(4_224L, zeroed))
                        assertContentEquals(ByteArray(zeroed.size), zeroed)
                    }
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun segmentedMappingsSupportCrossChunkWindowsAndPointers() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-segmented-")
        try {
            val file = childOf(tempDir, "r.15.16.mca")
            val payload = "segmented-windows-window".repeat(8).encodeToByteArray()
            val directPayload = "windows-second-segment".encodeToByteArray()
            val maxSegmentLength = windowsCompositeSegmentLengthForTesting()
            val regionLength = maxSegmentLength * 3
            val windowOffset = maxSegmentLength - 196L
            val windowLength = 640L
            val payloadOffset = windowOffset + 32L
            val lastOffset = windowOffset + windowLength - 1L
            val directOffset = maxSegmentLength + 128L
            val typedWindowOffset = (maxSegmentLength * 2) - 8L
            val typedRegionOffset = maxSegmentLength * 2

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
                handle.preallocate(regionLength)

                mapWindowsForTesting(
                    handle = handle,
                    offset = 0L,
                    length = regionLength,
                    mode = MemoryMapMode.READ_WRITE,
                    maxSegmentLength = maxSegmentLength,
                ).use { region ->
                    val window = region.window(offset = windowOffset, length = windowLength)
                    window[0] = 0x41
                    assertEquals(0x41.toByte(), window[0])
                    assertEquals(payload.size, window.writeFrom(payload, destinationOffset = 32))
                    window[window.length.toInt() - 1] = 0x42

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

            Filesystem.open(file, OpenOptions.readOnly()).use { handle ->
                val first = ByteArray(1)
                assertEquals(1, handle.readFullyAt(windowOffset, first))
                assertEquals(0x41.toByte(), first[0])

                val payloadRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readFullyAt(payloadOffset, payloadRead))
                assertContentEquals(payload, payloadRead)

                val last = ByteArray(1)
                assertEquals(1, handle.readFullyAt(lastOffset, last))
                assertEquals(0x42.toByte(), last[0])

                val directRead = ByteArray(directPayload.size)
                assertEquals(directPayload.size, handle.readFullyAt(directOffset, directRead))
                assertContentEquals(directPayload, directRead)

                val typedRead = ByteArray(4)
                assertEquals(typedRead.size, handle.readFullyAt(typedWindowOffset + 2L, typedRead))
                assertContentEquals(byteArrayOf(0x0d, 0x0c, 0x0b, 0x0a), typedRead)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }
}

private fun createWindowsFileSymlink(
    link: Path,
    target: Path,
): Boolean {
    val linkPath = link.toString().replace('/', '\\')
    val targetPath = target.toString().replace('/', '\\')
    val cmdMklink = """cmd /c mklink "$linkPath" "$targetPath" >NUL"""
    if (system(cmdMklink) == 0) {
        return true
    }
    val ps =
        """powershell -NoProfile -Command "New-Item -ItemType SymbolicLink -Path '$linkPath' -Target '$targetPath' | Out-Null""""
    return system(ps) == 0
}

private fun createWindowsJunction(
    link: Path,
    target: Path,
) {
    val cmd = """cmd /c mklink /J "${link.toString().replace('/', '\\')}" "${target.toString().replace('/', '\\')}" >NUL"""
    check(system(cmd) == 0) { "Failed to create junction $link -> $target" }
}

private fun createWindowsTempDirectory(prefix: String): Path {
    val base =
        getenv("TEMP")?.toKString()?.ifEmpty { "C:/Windows/Temp" }
            ?: "C:/Windows/Temp"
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
