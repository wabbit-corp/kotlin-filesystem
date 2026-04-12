#ifndef KOTLIN_FILESYSTEM_LINUX_TIMESTAMPS_WRAPPER_H
#define KOTLIN_FILESYSTEM_LINUX_TIMESTAMPS_WRAPPER_H

#include <fcntl.h>
#include <sys/stat.h>
#include <time.h>

static inline int kotlin_filesystem_linux_utimensat_set(
    const char *path,
    long atime_sec,
    long atime_nsec,
    int omit_atime,
    long mtime_sec,
    long mtime_nsec,
    int omit_mtime,
    int follow_symlinks
) {
    struct timespec times[2];
    times[0].tv_sec = (time_t)atime_sec;
    times[0].tv_nsec = omit_atime ? UTIME_OMIT : atime_nsec;
    times[1].tv_sec = (time_t)mtime_sec;
    times[1].tv_nsec = omit_mtime ? UTIME_OMIT : mtime_nsec;
    return utimensat(AT_FDCWD, path, times, follow_symlinks ? 0 : AT_SYMLINK_NOFOLLOW);
}

#endif
