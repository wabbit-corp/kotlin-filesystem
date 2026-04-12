#ifndef KOTLIN_FILESYSTEM_LINUX_FASTCOPY_WRAPPER_H
#define KOTLIN_FILESYSTEM_LINUX_FASTCOPY_WRAPPER_H

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include <errno.h>
#include <stddef.h>
#include <sys/sendfile.h>
#include <sys/syscall.h>
#include <unistd.h>

static inline ssize_t kotlin_filesystem_linux_copy_file_range(
    int source_fd,
    long long *source_offset,
    int target_fd,
    long long *target_offset,
    size_t byte_count
) {
#if defined(__linux__) && (defined(SYS_copy_file_range) || defined(__NR_copy_file_range))
    off_t source = source_offset ? (off_t)(*source_offset) : (off_t)0;
    off_t target = target_offset ? (off_t)(*target_offset) : (off_t)0;
    ssize_t result =
        syscall(
#if defined(SYS_copy_file_range)
            SYS_copy_file_range,
#else
            __NR_copy_file_range,
#endif
            source_fd,
            source_offset ? &source : NULL,
            target_fd,
            target_offset ? &target : NULL,
            byte_count,
            0
        );
    if (source_offset) {
        *source_offset = (long long)source;
    }
    if (target_offset) {
        *target_offset = (long long)target;
    }
    return result;
#else
    (void)source_fd;
    (void)source_offset;
    (void)target_fd;
    (void)target_offset;
    (void)byte_count;
    errno = ENOTSUP;
    return -1;
#endif
}

static inline ssize_t kotlin_filesystem_linux_sendfile(
    int target_fd,
    int source_fd,
    long long *source_offset,
    size_t byte_count
) {
#if defined(__linux__)
    off_t source = source_offset ? (off_t)(*source_offset) : (off_t)0;
    ssize_t result = sendfile(target_fd, source_fd, source_offset ? &source : NULL, byte_count);
    if (source_offset) {
        *source_offset = (long long)source;
    }
    return result;
#else
    (void)target_fd;
    (void)source_fd;
    (void)source_offset;
    (void)byte_count;
    errno = ENOTSUP;
    return -1;
#endif
}

#endif
