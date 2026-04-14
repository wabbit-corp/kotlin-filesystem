@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.posix_raw.kotlin_filesystem_posix_symlink
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlin.native.OsFamily
import kotlin.native.Platform
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PosixRawDirectoryHandleTest {
    @Test
    fun topLevelRawPathApisListStatAndOpenInvalidUtf8Names() {
        val tempDir = Filesystem.createTempDirectory(prefix = "kotlin-filesystem-posix-raw-top-level-", suffix = "")
        try {
            val rawDirectory = PosixRawPath.utf8(tempDir.toString())
            val rawName = testRawName()
            val rawPath = rawDirectory.resolve(rawName)
            val payload = "top-level-raw-posix-entry".encodeToByteArray()

            Filesystem.openPosixRawReadWrite(rawPath, create = true).use { handle ->
                handle.writeFullyAt(0L, payload)
                handle.truncate(payload.size.toLong())
                assertEquals(rawPath, handle.rawPath)
            }

            val listed = Filesystem.listPosixRaw(rawDirectory)
            assertTrue(listed.contains(rawName))

            val metadata = Filesystem.statPosixRaw(rawPath)
            assertTrue(metadata.isRegularFile)

            Filesystem.openPosixRawReadOnly(rawPath).use { handle ->
                val readBack = ByteArray(payload.size)
                assertEquals(payload.size, handle.readUpToAt(0L, readBack))
                assertContentEquals(payload, readBack)
                assertEquals(rawPath, handle.rawPath)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun topLevelRawPathApisReadRawSymlinkTargets() {
        val tempDir = Filesystem.createTempDirectory(prefix = "kotlin-filesystem-posix-raw-top-level-link-", suffix = "")
        try {
            val rawDirectory = PosixRawPath.utf8(tempDir.toString())
            val linkName = testRawLinkName()
            val rawLinkPath = rawDirectory.resolve(linkName)
            val rawTarget = testRawLinkTarget()

            createRawSymlink(
                link = rawLinkPath,
                target = rawTarget,
            )

            val readBack = Filesystem.readPosixRawLink(rawLinkPath)
            assertEquals(rawTarget, readBack)
            if (usesIllFormedUtf8TestBytes()) {
                assertNull(readBack.utf8OrNull())
            } else {
                assertNotNull(readBack.utf8OrNull())
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rawDirectoryHandleListsAndOpensInvalidUtf8Names() {
        val tempDir = Filesystem.createTempDirectory(prefix = "kotlin-filesystem-posix-raw-", suffix = "")
        try {
            Filesystem.openPosixRawDirectory(tempDir).use { directory ->
                val rawName = testRawName()
                val payload = "raw-posix-entry".encodeToByteArray()

                directory.openReadWrite(rawName, create = true).use { handle ->
                    handle.writeFullyAt(0L, payload)
                    handle.truncate(payload.size.toLong())
                    assertEquals(directory.rawPath.resolve(rawName), handle.rawPath)
                }

                val listed = directory.listRaw()
                assertTrue(listed.contains(rawName))

                val metadata = directory.stat(rawName)
                assertTrue(metadata.isRegularFile)

                directory.openReadOnly(rawName).use { handle ->
                    val readBack = ByteArray(payload.size)
                    assertEquals(payload.size, handle.readUpToAt(0L, readBack))
                    assertContentEquals(payload, readBack)
                    assertEquals(directory.rawPath.resolve(rawName), handle.rawPath)
                }

                if (usesIllFormedUtf8TestBytes()) {
                    assertNull(rawName.utf8OrNull())
                } else {
                    assertNotNull(rawName.utf8OrNull())
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rawDirectoryEntriesExposeLosslessRawAndOptionalUtf8Views() {
        val tempDir = Filesystem.createTempDirectory(prefix = "kotlin-filesystem-posix-raw-views-", suffix = "")
        try {
            Filesystem.openPosixRawDirectory(tempDir).use { directory ->
                val rawName = testRawName()
                directory.openWriteOnly(rawName, create = true).use { handle ->
                    handle.writeFullyAt(0L, "raw-entry".encodeToByteArray())
                }

                val entry = assertNotNull(directory.listRawEntries().singleOrNull())
                assertEquals(rawName, entry.rawName)
                assertEquals(directory.rawPath.resolve(rawName), entry.rawPath)
                assertEquals(rawName.utf8OrNull(), entry.utf8NameOrNull)
                assertEquals(directory.rawPath.resolve(rawName).utf8OrNull(), entry.utf8PathOrNull)
                assertEquals(rawName.toString(), entry.displayName)
                assertEquals(directory.rawPath.resolve(rawName).toString(), entry.displayPath)

                if (usesIllFormedUtf8TestBytes()) {
                    assertNull(entry.toUtf8DirectoryEntryOrNull())
                } else {
                    assertEquals(rawName.toString(), assertNotNull(entry.toUtf8DirectoryEntryOrNull()).name.toString())
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rawStatMetadataRetainsRawPathInsteadOfSyntheticPath() {
        val tempDir = Filesystem.createTempDirectory(prefix = "kotlin-filesystem-posix-raw-stat-", suffix = "")
        try {
            Filesystem.openPosixRawDirectory(tempDir).use { directory ->
                val rawName = testRawName()
                val rawPath = directory.rawPath.resolve(rawName)
                val payload = "raw-stat".encodeToByteArray()

                directory.openReadWrite(rawName, create = true).use { handle ->
                    handle.writeFullyAt(0L, payload)
                    handle.truncate(payload.size.toLong())
                }

                val handleMetadata = directory.stat(rawName)
                assertEquals(rawPath, handleMetadata.rawPath)
                assertEquals(rawPath.utf8OrNull(), handleMetadata.utf8PathOrNull)
                assertEquals(rawPath.toString(), handleMetadata.displayPath)
                assertTrue(handleMetadata.isRegularFile)
                assertEquals(payload.size.toLong(), handleMetadata.size)

                val topLevelMetadata = Filesystem.statPosixRaw(rawPath)
                assertEquals(rawPath, topLevelMetadata.rawPath)
                assertEquals(handleMetadata, topLevelMetadata)
                assertEquals(rawPath.toString(), topLevelMetadata.toDisplayMetadata().path.toString())
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rawDirectoryHandleReadsRawSymlinkTargets() {
        val tempDir = Filesystem.createTempDirectory(prefix = "kotlin-filesystem-posix-raw-link-", suffix = "")
        try {
            Filesystem.openPosixRawDirectory(tempDir).use { directory ->
                val linkName = testRawLinkName()
                val rawTarget = testRawLinkTarget()

                createRawSymlink(
                    link = directory.rawPath.resolve(linkName),
                    target = rawTarget,
                )

                val readBack = directory.readRawLink(linkName)
                assertEquals(rawTarget, readBack)
                if (usesIllFormedUtf8TestBytes()) {
                    assertNull(readBack.utf8OrNull())
                } else {
                    assertNotNull(readBack.utf8OrNull())
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rawDirectoryHandleSupportsRelativeDeleteMoveAndLinkOps() {
        val tempDir = Filesystem.createTempDirectory(prefix = "kotlin-filesystem-posix-raw-relative-", suffix = "")
        try {
            Filesystem.openPosixRawDirectory(tempDir).use { sourceDirectory ->
                val targetDirPath = Filesystem.createTempDirectory(tempDir, prefix = "target-", suffix = "")
                Filesystem.openPosixRawDirectory(PosixRawPath.utf8(targetDirPath.toString())).use { targetDirectory ->
                    val rawName = testRawName()
                    val hardLinkName = PosixRawName.utf8("hard-link.bin")
                    val symlinkName = testRawLinkName()
                    val movedName = PosixRawName.utf8("moved.bin")
                    val payload = "raw-relative-entry".encodeToByteArray()
                    val rawTarget = testRawLinkTarget()

                    sourceDirectory.openReadWrite(rawName, create = true).use { handle ->
                        handle.writeFullyAt(0L, payload)
                        handle.truncate(payload.size.toLong())
                    }

                    sourceDirectory.createSymbolicLink(symlinkName, rawTarget)
                    assertEquals(rawTarget, sourceDirectory.readRawLink(symlinkName))

                    sourceDirectory.createHardLink(
                        name = hardLinkName,
                        existingDirectory = sourceDirectory,
                        existingName = rawName,
                    )

                    sourceDirectory.move(
                        name = rawName,
                        targetDirectory = targetDirectory,
                        targetName = movedName,
                        replaceExisting = false,
                        atomic = false,
                    )

                    sourceDirectory.delete(symlinkName)

                    assertFalse(sourceDirectory.exists(rawName))
                    assertFalse(sourceDirectory.exists(symlinkName))
                    assertTrue(sourceDirectory.exists(hardLinkName))
                    assertTrue(targetDirectory.exists(movedName))
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rawNameValidationRejectsInvalidDirectoryEntries() {
        assertFailsWith<IllegalArgumentException> { PosixRawName.of(byteArrayOf()) }
        assertFailsWith<IllegalArgumentException> { PosixRawName.of(byteArrayOf('.'.code.toByte())) }
        assertFailsWith<IllegalArgumentException> { PosixRawName.of(byteArrayOf('.'.code.toByte(), '.'.code.toByte())) }
        assertFailsWith<IllegalArgumentException> { PosixRawName.of(byteArrayOf('a'.code.toByte(), '/'.code.toByte())) }
        assertFailsWith<IllegalArgumentException> { PosixRawName.of(byteArrayOf('a'.code.toByte(), 0)) }
    }
}

@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
private fun usesIllFormedUtf8TestBytes(): Boolean =
    when (Platform.osFamily) {
        OsFamily.MACOSX,
        OsFamily.IOS,
        OsFamily.TVOS,
        OsFamily.WATCHOS,
        -> false

        else -> true
    }

private fun testRawName(): PosixRawName =
    if (usesIllFormedUtf8TestBytes()) {
        PosixRawName.of(
            byteArrayOf(
                'r'.code.toByte(),
                'a'.code.toByte(),
                'w'.code.toByte(),
                '-'.code.toByte(),
                0xff.toByte(),
                '.'.code.toByte(),
                'b'.code.toByte(),
                'i'.code.toByte(),
                'n'.code.toByte(),
            ),
        )
    } else {
        PosixRawName.utf8("raw-eclair-\u00e9.bin")
    }

private fun testRawLinkName(): PosixRawName =
    if (usesIllFormedUtf8TestBytes()) {
        PosixRawName.of(
            byteArrayOf(
                'l'.code.toByte(),
                'i'.code.toByte(),
                'n'.code.toByte(),
                'k'.code.toByte(),
                '-'.code.toByte(),
                0xfe.toByte(),
            ),
        )
    } else {
        PosixRawName.utf8("link-eclair-\u00e9")
    }

private fun testRawLinkTarget(): PosixRawPath =
    if (usesIllFormedUtf8TestBytes()) {
        PosixRawPath.of(
            byteArrayOf(
                '.'.code.toByte(),
                '.'.code.toByte(),
                '/'.code.toByte(),
                'r'.code.toByte(),
                'a'.code.toByte(),
                'w'.code.toByte(),
                '-'.code.toByte(),
                0xff.toByte(),
                '.'.code.toByte(),
                'm'.code.toByte(),
                'c'.code.toByte(),
                'a'.code.toByte(),
            ),
        )
    } else {
        PosixRawPath.utf8("../raw-eclair-\u00e9.mca")
    }

private fun createRawSymlink(
    link: PosixRawPath,
    target: PosixRawPath,
) {
    memScoped {
        val targetCString = target.bytes.toCString(this)
        val linkCString = link.bytes.toCString(this)
        check(kotlin_filesystem_posix_symlink(targetCString.reinterpret(), linkCString.reinterpret()) == 0) {
            "symlink failed for $link -> $target"
        }
    }
}

private fun ByteArray.toCString(scope: kotlinx.cinterop.MemScope): CPointer<ByteVar> {
    val cString = scope.allocArray<ByteVar>(size + 1)
    for (index in indices) {
        cString[index] = this[index]
    }
    cString[size] = 0
    return cString
}
