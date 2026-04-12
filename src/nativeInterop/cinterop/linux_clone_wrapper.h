#ifndef KOTLIN_FILESYSTEM_LINUX_CLONE_WRAPPER_H
#define KOTLIN_FILESYSTEM_LINUX_CLONE_WRAPPER_H

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include <errno.h>
#include <sys/ioctl.h>

#ifdef __linux__
#include <linux/fs.h>
#endif

static inline int kotlin_filesystem_linux_ficlone(int target_fd, int source_fd) {
#ifdef FICLONE
    return ioctl(target_fd, FICLONE, source_fd);
#else
    errno = ENOTSUP;
    return -1;
#endif
}

#endif
