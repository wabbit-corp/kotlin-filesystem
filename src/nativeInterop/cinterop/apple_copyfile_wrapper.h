#ifndef KOTLIN_FILESYSTEM_APPLE_COPYFILE_WRAPPER_H
#define KOTLIN_FILESYSTEM_APPLE_COPYFILE_WRAPPER_H

#include <errno.h>
#include <stddef.h>

#ifdef __APPLE__
#include <copyfile.h>
#endif

static inline int kotlin_filesystem_apple_fcopyfile_data(int source_fd, int target_fd) {
#ifdef __APPLE__
    return fcopyfile(source_fd, target_fd, NULL, COPYFILE_DATA);
#else
    (void)source_fd;
    (void)target_fd;
    errno = ENOTSUP;
    return -1;
#endif
}

static inline int kotlin_filesystem_apple_fcopyfile_clone_force(int source_fd, int target_fd) {
#ifdef __APPLE__
    return fcopyfile(source_fd, target_fd, NULL, COPYFILE_DATA | COPYFILE_CLONE_FORCE);
#else
    (void)source_fd;
    (void)target_fd;
    errno = ENOTSUP;
    return -1;
#endif
}

#endif
