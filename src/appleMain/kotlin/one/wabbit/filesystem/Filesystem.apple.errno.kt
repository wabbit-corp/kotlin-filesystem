@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlinx.cinterop.pointed
import kotlinx.cinterop.value
import platform.posix.__error

internal actual fun clearPosixErrno() {
    __error()?.pointed?.value = 0
}
