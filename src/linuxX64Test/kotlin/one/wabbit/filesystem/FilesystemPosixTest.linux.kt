@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import one.wabbit.filesystem.linux_timestamps.kotlin_filesystem_linux_utimensat_set
import kotlinx.io.files.Path
import kotlin.time.Instant

internal actual fun setPosixFileTimes(
    path: Path,
    instant: Instant,
) {
    val timestamp = instant.toUnixTimestamp()
    if (
        kotlin_filesystem_linux_utimensat_set(
            path.toString(),
            timestamp.seconds,
            timestamp.nanoseconds,
            0,
            timestamp.seconds,
            timestamp.nanoseconds,
            0,
            1,
        ) != 0
    ) {
        throw FilesystemException(
            "utimensat failed for $path",
            path = path,
            code = FilesystemErrorCode.IO,
            operation = "utimensat-test",
        )
    }
}
