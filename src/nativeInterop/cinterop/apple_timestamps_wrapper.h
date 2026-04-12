#ifndef KOTLIN_FILESYSTEM_APPLE_TIMESTAMPS_WRAPPER_H
#define KOTLIN_FILESYSTEM_APPLE_TIMESTAMPS_WRAPPER_H

#include <fcntl.h>
#include <sys/stat.h>
#include <time.h>

static inline int kotlin_filesystem_apple_utimensat_set(
    const char *path,
    long atime_sec,
    long atime_nsec,
    int omit_atime,
    long mtime_sec,
    long mtime_nsec,
    int omit_mtime
) {
    struct timespec times[2];
    times[0].tv_sec = (time_t)atime_sec;
    times[0].tv_nsec = omit_atime ? UTIME_OMIT : atime_nsec;
    times[1].tv_sec = (time_t)mtime_sec;
    times[1].tv_nsec = omit_mtime ? UTIME_OMIT : mtime_nsec;
    return utimensat(AT_FDCWD, path, times, 0);
}

#endif
