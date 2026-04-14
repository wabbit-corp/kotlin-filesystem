@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import platform.posix.stat as PosixStat

internal actual fun entryTypeOf(stat: PosixStat): EntryType =
    entryTypeOfPosixModeBits(stat.st_mode.toInt())
