@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.linux_timestamps.kotlin_filesystem_linux_utimensat_set
import kotlinx.io.files.Path
import kotlin.time.Instant

internal actual fun setPosixFileTimes(
    path: Path,
    instant: Instant,
) {
    val epochMillis = instant.toEpochMilliseconds()
    val seconds = epochMillis / 1_000L
    val nanos = (epochMillis % 1_000L) * 1_000_000L
    if (kotlin_filesystem_linux_utimensat_set(path.toString(), seconds, nanos, seconds, nanos, 1) != 0) {
        throw FilesystemException(
            "utimensat failed for $path",
            path = path,
            code = FilesystemErrorCode.IO,
            operation = "utimensat-test",
        )
    }
}
