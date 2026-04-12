package one.wabbit.filesystem

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertContentEquals
import kotlinx.io.files.Path

class FilesystemLinuxTest {
    @Test
    fun linuxMetadataReportsCreationTimestampCapability() {
        val tempDir = createLinuxTempDirectory("kotlin-filesystem-linux-meta-")
        try {
            val file = childOf(tempDir, "r.13.14.mca")
            Filesystem.atomicReplaceBytes(file, "linux-statx".encodeToByteArray())

            val metadata = Filesystem.stat(file)
            assertEquals(CapabilityGuarantee.BEST_EFFORT, Filesystem.capabilities().creationTimestamp)
            assertTrue(metadata.exists)
            val modifiedAt = assertNotNull(metadata.modifiedAt)
            assertNotNull(metadata.accessedAt)
            metadata.createdAt?.let { createdAt ->
                assertTrue(createdAt <= modifiedAt)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun cloneOrCopyUsesBestAvailableLinuxPath() {
        val tempDir = createLinuxTempDirectory("kotlin-filesystem-linux-clone-copy-")
        try {
            val source = childOf(tempDir, "source.bin")
            val target = childOf(tempDir, "target.bin")
            val payload = byteArrayOf(0, 0, 0, 0, 11, 12, 13, 0, 0, 14)
            Filesystem.writeAllBytes(source, payload)

            val result = Filesystem.cloneOrCopyResult(source, target)

            assertTrue(
                result.method == CopyMethod.CLONE ||
                    result.method == CopyMethod.FAST_COPY ||
                    result.method == CopyMethod.SPARSE_AWARE,
            )
            assertEquals(payload.size.toLong(), result.bytesCopied)
            assertContentEquals(payload, Filesystem.readAllBytes(target))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyResultUsesFastCopyOnLinux() {
        val tempDir = createLinuxTempDirectory("kotlin-filesystem-linux-fast-copy-")
        try {
            val source = childOf(tempDir, "source.bin")
            val target = childOf(tempDir, "target.bin")
            val payload = ByteArray(256 * 1024) { index -> (index and 0x3F).toByte() }
            Filesystem.writeAllBytes(source, payload)

            val result = Filesystem.copyResult(source, target, CopyOptions())

            assertEquals(CopyMethod.FAST_COPY, result.method)
            assertTrue(result.usedFastCopy)
            assertEquals(payload.size.toLong(), result.bytesCopied)
            assertContentEquals(payload, Filesystem.readAllBytes(target))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun backendOpenRejectsAncestorSymlinksWithRejectAnyInPath() {
        val tempDir = createLinuxTempDirectory("kotlin-filesystem-linux-openat2-open-")
        try {
            val realDir = childOf(tempDir, "real")
            val linkDir = childOf(tempDir, "link")
            val payload = childOf(realDir, "payload.bin")
            Filesystem.createDirectories(realDir)
            Filesystem.writeAllBytes(payload, "payload".encodeToByteArray())
            Filesystem.createSymbolicLink(linkDir, realDir, targetIsDirectory = true)

            val error =
                assertFailsWith<FilesystemException> {
                    PlatformFilesystem.open(
                        childOf(linkDir, "payload.bin"),
                        OpenOptions.readOnly(symlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                    )
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun backendOpenDirectoryRejectsAncestorSymlinksWithRejectAnyInPath() {
        val tempDir = createLinuxTempDirectory("kotlin-filesystem-linux-openat2-dir-")
        try {
            val realDir = childOf(tempDir, "real")
            val nested = childOf(realDir, "nested")
            val linkDir = childOf(tempDir, "link")
            Filesystem.createDirectories(nested)
            Filesystem.createSymbolicLink(linkDir, realDir, targetIsDirectory = true)

            val error =
                assertFailsWith<FilesystemException> {
                    PlatformFilesystem.openDirectory(
                        childOf(linkDir, "nested"),
                        followSymlinks = false,
                        rejectSymlinksInPath = true,
                    )
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun backendAtomicAppendRejectsAncestorSymlinksWithRejectAnyInPath() {
        val tempDir = createLinuxTempDirectory("kotlin-filesystem-linux-openat2-append-")
        try {
            val realDir = childOf(tempDir, "real")
            val logFile = childOf(realDir, "events.log")
            val linkDir = childOf(tempDir, "link")
            Filesystem.createDirectories(realDir)
            Filesystem.writeAllBytes(logFile, "seed".encodeToByteArray())
            Filesystem.createSymbolicLink(linkDir, realDir, targetIsDirectory = true)

            val error =
                assertFailsWith<FilesystemException> {
                    PlatformFilesystem.openAtomicAppend(
                        path = childOf(linkDir, "events.log"),
                        create = false,
                        followSymlinks = false,
                        rejectSymlinksInPath = true,
                        creationAttributes = CreationAttributes.NONE,
                    )
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }
}

private fun createLinuxTempDirectory(prefix: String): Path {
    val base = Path("build/linux-test-tmp")
    Filesystem.createDirectories(base)
    repeat(128) {
        val candidate = childOf(base, "$prefix${Random.nextLong().toULong().toString(16).padStart(16, '0')}")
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
        path = base,
        code = FilesystemErrorCode.IO,
        operation = "create-temp-directory",
    )
}
