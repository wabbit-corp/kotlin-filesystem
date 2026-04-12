#ifndef KOTLIN_FILESYSTEM_WINDOWS_RANDOM_WRAPPER_H
#define KOTLIN_FILESYSTEM_WINDOWS_RANDOM_WRAPPER_H

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif

#include <stdint.h>
#include <windows.h>
#include <bcrypt.h>

static inline int kotlin_filesystem_windows_fill_random(
    uint8_t *buffer,
    unsigned int size
) {
    return BCRYPT_SUCCESS(
        BCryptGenRandom(
            NULL,
            (PUCHAR)buffer,
            (ULONG)size,
            BCRYPT_USE_SYSTEM_PREFERRED_RNG
        )
    ) ? 0 : -1;
}

#endif
