#ifndef KOTLIN_FILESYSTEM_POSIX_RAW_WRAPPER_H
#define KOTLIN_FILESYSTEM_POSIX_RAW_WRAPPER_H

#include <fcntl.h>
#include <stdint.h>
#include <sys/stat.h>
#include <unistd.h>

static inline int kotlin_filesystem_posix_openat(
    int dirfd,
    const uint8_t *path,
    int flags,
    int mode
) {
    return openat(dirfd, (const char *)path, flags, mode);
}

static inline int kotlin_filesystem_posix_fstatat(
    int dirfd,
    const uint8_t *path,
    struct stat *info,
    int flags
) {
    return fstatat(dirfd, (const char *)path, info, flags);
}

static inline int kotlin_filesystem_posix_mkdirat(
    int dirfd,
    const uint8_t *path,
    int mode
) {
    return mkdirat(dirfd, (const char *)path, (mode_t)mode);
}

static inline long kotlin_filesystem_posix_readlinkat(
    int dirfd,
    const uint8_t *path,
    uint8_t *buffer,
    unsigned long capacity
) {
    return (long)readlinkat(dirfd, (const char *)path, (char *)buffer, (size_t)capacity);
}

static inline int kotlin_filesystem_posix_symlink(
    const uint8_t *target,
    const uint8_t *linkpath
) {
    return symlink((const char *)target, (const char *)linkpath);
}

static inline int kotlin_filesystem_posix_at_symlink_nofollow(void) {
    return AT_SYMLINK_NOFOLLOW;
}

static inline int kotlin_filesystem_posix_at_fdcwd(void) {
    return AT_FDCWD;
}

#endif
