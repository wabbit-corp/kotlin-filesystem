@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlinx.cinterop.pointed
import kotlinx.cinterop.value
import platform.posix.__errno_location

internal actual fun clearPosixErrno() {
    __errno_location()?.pointed?.value = 0
}
