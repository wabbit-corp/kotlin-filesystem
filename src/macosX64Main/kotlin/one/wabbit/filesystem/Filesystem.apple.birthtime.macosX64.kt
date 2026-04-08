@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.io.files.Path
import kotlin.time.Instant
import platform.posix.lstat64
import platform.posix.stat64
import platform.posix.stat64 as PosixStat64

internal actual fun appleCreatedAt(
    path: Path,
    followSymlinks: Boolean,
): Instant? =
    memScoped {
        val info = alloc<PosixStat64>()
        val rc =
            if (followSymlinks) {
                stat64(path.toString(), info.ptr)
            } else {
                lstat64(path.toString(), info.ptr)
            }
        if (rc != 0) {
            return@memScoped null
        }
        instantOrNull(info.st_birthtimespec.tv_sec, info.st_birthtimespec.tv_nsec)
    }
