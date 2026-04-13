@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import platform.posix.EBADF
import platform.posix.EINVAL
import platform.posix.EIO
import platform.posix.UF_HIDDEN
import platform.posix.stat
import platform.posix.stat as PosixStat

class FilesystemAppleTest {
    @Test
    fun unexpectedPreallocateFailuresThrowInsteadOfResizingOnly() {
        val path = Path("/tmp/apple-preallocate.bin")
        var resetCalls = 0

        val error =
            assertFailsWith<FilesystemException> {
                applePreallocateImpl(
                    path = path,
                    size = 32_768L,
                    resetStore = { resetCalls += 1 },
                    preallocateCall = { -1 },
                    ftruncateCall = { error("ftruncate should not run after unexpected F_PREALLOCATE failure") },
                    errnoProvider = { EBADF },
                    resizeOnly = { error("unexpected errors must not fall back to resize-only") },
                )
            }

        assertEquals(2, resetCalls)
        assertEquals(FilesystemErrorCode.IO, error.code)
        assertEquals(FilesystemOperation.F_PREALLOCATE, error.operationKind)
        assertEquals(path, error.path)
    }

    @Test
    fun supportedFallbackErrorsStillResizeOnly() {
        val path = Path("/tmp/apple-preallocate-resize.bin")
        var resetCalls = 0

        val result =
            applePreallocateImpl(
                path = path,
                size = 32_768L,
                resetStore = { resetCalls += 1 },
                preallocateCall = { -1 },
                ftruncateCall = { error("ftruncate should not run when resize-only fallback is chosen") },
                errnoProvider = { EINVAL },
                resizeOnly = { PreallocationResult.RESIZED_ONLY },
            )

        assertEquals(2, resetCalls)
        assertEquals(PreallocationResult.RESIZED_ONLY, result)
    }

    @Test
    fun secondAttemptUnexpectedIoFailureAlsoThrows() {
        val path = Path("/tmp/apple-preallocate-io.bin")
        var calls = 0

        val error =
            assertFailsWith<FilesystemException> {
                applePreallocateImpl(
                    path = path,
                    size = 16_384L,
                    resetStore = {},
                    preallocateCall = {
                        calls += 1
                        -1
                    },
                    ftruncateCall = { error("ftruncate should not run after preallocate I/O failure") },
                    errnoProvider = { EIO },
                    resizeOnly = { error("unexpected errors must not fall back to resize-only") },
                )
            }

        assertEquals(2, calls)
        assertEquals(FilesystemErrorCode.IO, error.code)
        assertEquals(FilesystemOperation.F_PREALLOCATE, error.operationKind)
    }

    @Test
    fun appleMetadataUsesProvidedStatBirthtimeWithoutRestatingPath() {
        val tempDir = Filesystem.createTempDirectory(prefix = "kotlin-filesystem-apple-birthtime-", suffix = "")
        try {
            val file = childOf(tempDir, "region.bin")
            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())

            memScoped {
                val info = alloc<PosixStat>()
                assertEquals(0, stat(file.toString(), info.ptr))

                val expectedCreatedAt = assertNotNull(instantOrNull(info.st_birthtimespec.tv_sec, info.st_birthtimespec.tv_nsec))
                val metadata =
                    appleMetadata(
                        path = childOf(tempDir, "missing-${info.st_ino}"),
                        stat = info,
                        followSymlinks = true,
                    )

                assertEquals(expectedCreatedAt, metadata.createdAt)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun setPosixFileFlagsRoundTripsOnApple() {
        val tempDir = Filesystem.createTempDirectory(prefix = "kotlin-filesystem-apple-flags-", suffix = "")
        try {
            val file = childOf(tempDir, "region.bin")
            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())

            val original = assertNotNull(Filesystem.posixFileFlags(file))
            val updated = PosixFileFlags(original.rawBits xor UF_HIDDEN.toULong())

            Filesystem.setPosixFileFlags(file, updated)
            assertEquals(updated, Filesystem.posixFileFlags(file))

            Filesystem.setPosixFileFlags(file, original)
            assertEquals(original, Filesystem.posixFileFlags(file))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }
}
