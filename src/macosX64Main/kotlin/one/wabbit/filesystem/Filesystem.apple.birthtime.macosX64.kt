@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlin.time.Instant
import platform.posix.stat as PosixStat
import platform.posix.stat64 as PosixStat64

internal actual fun appleCreatedAt(stat: PosixStat): Instant? {
    val widened = stat.ptr.reinterpret<PosixStat64>().pointed
    return instantOrNull(widened.st_birthtimespec.tv_sec, widened.st_birthtimespec.tv_nsec)
}
