#ifndef KOTLIN_FILESYSTEM_LINUX_MOVE_NOREPLACE_WRAPPER_H
#define KOTLIN_FILESYSTEM_LINUX_MOVE_NOREPLACE_WRAPPER_H

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef RENAME_NOREPLACE
#define RENAME_NOREPLACE (1 << 0)
#endif

static inline int kotlin_filesystem_linux_move_noreplace(const char *source, const char *target) {
    return (int)syscall(SYS_renameat2, AT_FDCWD, source, AT_FDCWD, target, RENAME_NOREPLACE);
}

#endif
