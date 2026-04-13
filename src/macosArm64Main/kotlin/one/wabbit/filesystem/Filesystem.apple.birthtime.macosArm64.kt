@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlin.time.Instant
import platform.posix.stat as PosixStat

internal actual fun appleCreatedAt(stat: PosixStat): Instant? =
    instantOrNull(stat.st_birthtimespec.tv_sec, stat.st_birthtimespec.tv_nsec)
