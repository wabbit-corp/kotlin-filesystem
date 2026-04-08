@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.io.files.Path
import kotlin.time.Instant
import platform.posix.lstat
import platform.posix.stat
import platform.posix.stat as PosixStat

internal actual fun appleCreatedAt(
    path: Path,
    followSymlinks: Boolean,
): Instant? =
    memScoped {
        val info = alloc<PosixStat>()
        val rc =
            if (followSymlinks) {
                stat(path.toString(), info.ptr)
            } else {
                lstat(path.toString(), info.ptr)
            }
        if (rc != 0) {
            return@memScoped null
        }
        instantOrNull(info.st_birthtimespec.tv_sec, info.st_birthtimespec.tv_nsec)
    }
