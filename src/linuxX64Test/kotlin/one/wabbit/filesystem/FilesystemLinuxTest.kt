package one.wabbit.filesystem

import kotlin.random.Random
import kotlin.test.Test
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

            assertTrue(result.method == CopyMethod.CLONE || result.method == CopyMethod.SPARSE_AWARE)
            assertEquals(payload.size.toLong(), result.bytesCopied)
            assertContentEquals(payload, Filesystem.readAllBytes(target))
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
