#ifndef KOTLIN_FILESYSTEM_APPLE_MOVE_NOREPLACE_WRAPPER_H
#define KOTLIN_FILESYSTEM_APPLE_MOVE_NOREPLACE_WRAPPER_H

#include <stdint.h>
#include <stdio.h>

#ifndef RENAME_EXCL
#define RENAME_EXCL 0x00000004
#endif

static inline int kotlin_filesystem_apple_move_noreplace(const char *source, const char *target) {
    return renamex_np(source, target, RENAME_EXCL);
}

static inline int kotlin_filesystem_apple_move_noreplace_at(
    int source_dirfd,
    const uint8_t *source,
    int target_dirfd,
    const uint8_t *target
) {
    return renameatx_np(
        source_dirfd,
        (const char *)source,
        target_dirfd,
        (const char *)target,
        RENAME_EXCL
    );
}

#endif
