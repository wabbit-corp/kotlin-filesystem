#ifndef KOTLIN_FILESYSTEM_POSIX_RAW_WRAPPER_H
#define KOTLIN_FILESYSTEM_POSIX_RAW_WRAPPER_H

#ifdef __linux__
#define _GNU_SOURCE
#endif

#include <fcntl.h>
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#if defined(__APPLE__)
extern int renameat(int, const char *, int, const char *);
#endif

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

static inline int kotlin_filesystem_posix_symlinkat(
    const uint8_t *target,
    int newdirfd,
    const uint8_t *linkpath
) {
    return symlinkat((const char *)target, newdirfd, (const char *)linkpath);
}

static inline int kotlin_filesystem_posix_linkat(
    int olddirfd,
    const uint8_t *oldpath,
    int newdirfd,
    const uint8_t *newpath,
    int flags
) {
    return linkat(olddirfd, (const char *)oldpath, newdirfd, (const char *)newpath, flags);
}

static inline int kotlin_filesystem_posix_unlinkat(
    int dirfd,
    const uint8_t *path,
    int flags
) {
    return unlinkat(dirfd, (const char *)path, flags);
}

static inline int kotlin_filesystem_posix_renameat(
    int olddirfd,
    const uint8_t *oldpath,
    int newdirfd,
    const uint8_t *newpath
) {
    return renameat(olddirfd, (const char *)oldpath, newdirfd, (const char *)newpath);
}

static inline int kotlin_filesystem_posix_at_symlink_nofollow(void) {
    return AT_SYMLINK_NOFOLLOW;
}

static inline int kotlin_filesystem_posix_at_symlink_follow(void) {
#ifdef AT_SYMLINK_FOLLOW
    return AT_SYMLINK_FOLLOW;
#else
    return 0;
#endif
}

static inline int kotlin_filesystem_posix_at_empty_path(void) {
#ifdef AT_EMPTY_PATH
    return AT_EMPTY_PATH;
#else
    return 0;
#endif
}

static inline int kotlin_filesystem_posix_at_fdcwd(void) {
    return AT_FDCWD;
}

static inline int kotlin_filesystem_posix_unlinkat_removedir(void) {
#ifdef AT_REMOVEDIR
    return AT_REMOVEDIR;
#else
    return 0;
#endif
}

static inline int kotlin_filesystem_posix_o_tmpfile(void) {
#ifdef O_TMPFILE
    return O_TMPFILE;
#else
    return 0;
#endif
}

static inline int kotlin_filesystem_posix_mkstemp(
    uint8_t *path
) {
    return mkstemp((char *)path);
}

static inline int kotlin_filesystem_posix_mkstemps(
    uint8_t *path,
    int suffixlen
) {
    return mkstemps((char *)path, suffixlen);
}

static inline int kotlin_filesystem_posix_mkdtemp(
    uint8_t *path
) {
    return mkdtemp((char *)path) != NULL ? 0 : -1;
}

static inline int kotlin_filesystem_posix_chmod(
    const char *path,
    int mode
) {
    return chmod(path, (mode_t)mode);
}

static inline int kotlin_filesystem_posix_mkdir(
    const char *path,
    int mode
) {
    return mkdir(path, (mode_t)mode);
}

static inline uint64_t kotlin_filesystem_posix_stat_device_id(
    const struct stat *info
) {
    return (uint64_t)info->st_dev;
}

static inline uint64_t kotlin_filesystem_posix_stat_inode(
    const struct stat *info
) {
    return (uint64_t)info->st_ino;
}

static inline int64_t kotlin_filesystem_posix_stat_blocks(
    const struct stat *info
) {
    return (int64_t)info->st_blocks;
}

static inline int kotlin_filesystem_posix_stat_permissions(
    const struct stat *info
) {
    return (int)(info->st_mode & 0x0FFF);
}

static inline uint64_t kotlin_filesystem_posix_stat_uid(
    const struct stat *info
) {
    return (uint64_t)info->st_uid;
}

static inline uint64_t kotlin_filesystem_posix_stat_gid(
    const struct stat *info
) {
    return (uint64_t)info->st_gid;
}

static inline uint64_t kotlin_filesystem_posix_stat_nlink(
    const struct stat *info
) {
    return (uint64_t)info->st_nlink;
}

static inline uint64_t kotlin_filesystem_posix_stat_flags(
    const struct stat *info
) {
#if defined(__APPLE__)
    return (uint64_t)info->st_flags;
#else
    (void)info;
    return 0;
#endif
}

static inline int kotlin_filesystem_posix_fchmod(
    int fd,
    int mode
) {
    return fchmod(fd, (mode_t)mode);
}

static inline int kotlin_filesystem_posix_futimens_set(
    int fd,
    int64_t access_seconds,
    int64_t access_nanos,
    int omit_access,
    int64_t modified_seconds,
    int64_t modified_nanos,
    int omit_modified
) {
    struct timespec times[2];
    times[0].tv_sec = (time_t)access_seconds;
    times[0].tv_nsec = omit_access ? UTIME_OMIT : (long)access_nanos;
    times[1].tv_sec = (time_t)modified_seconds;
    times[1].tv_nsec = omit_modified ? UTIME_OMIT : (long)modified_nanos;
    return futimens(fd, times);
}

#endif
