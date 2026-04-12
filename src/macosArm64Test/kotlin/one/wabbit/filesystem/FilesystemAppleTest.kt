package one.wabbit.filesystem

import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import platform.posix.EBADF
import platform.posix.EINVAL
import platform.posix.EIO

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
}
