#ifndef KOTLIN_FILESYSTEM_STATX_WRAPPER_H
#define KOTLIN_FILESYSTEM_STATX_WRAPPER_H

#define _GNU_SOURCE

#include <stdint.h>
#include <string.h>
#include <unistd.h>

#define KOTLIN_FILESYSTEM_AT_FDCWD (-100)
#define KOTLIN_FILESYSTEM_AT_SYMLINK_NOFOLLOW 0x100
#define KOTLIN_FILESYSTEM_STATX_BASIC_STATS 0x000007ffU
#define KOTLIN_FILESYSTEM_STATX_BTIME 0x00000800U
#define KOTLIN_FILESYSTEM_SYS_STATX 332L

struct kotlin_filesystem_statx_timestamp {
    int64_t tv_sec;
    uint32_t tv_nsec;
    int32_t __reserved;
};

struct kotlin_filesystem_statx {
    uint32_t stx_mask;
    uint32_t stx_blksize;
    uint64_t stx_attributes;
    uint32_t stx_nlink;
    uint32_t stx_uid;
    uint32_t stx_gid;
    uint16_t stx_mode;
    uint16_t __spare0[1];
    uint64_t stx_ino;
    uint64_t stx_size;
    uint64_t stx_blocks;
    uint64_t stx_attributes_mask;
    struct kotlin_filesystem_statx_timestamp stx_atime;
    struct kotlin_filesystem_statx_timestamp stx_btime;
    struct kotlin_filesystem_statx_timestamp stx_ctime;
    struct kotlin_filesystem_statx_timestamp stx_mtime;
    uint32_t stx_rdev_major;
    uint32_t stx_rdev_minor;
    uint32_t stx_dev_major;
    uint32_t stx_dev_minor;
    uint64_t stx_mnt_id;
    uint32_t stx_dio_mem_align;
    uint32_t stx_dio_offset_align;
    uint64_t __spare3[12];
};

static inline int kotlin_filesystem_statx_btime(
    const char* path,
    int follow_symlinks,
    int64_t* seconds_out,
    uint32_t* nanos_out,
    int* has_btime_out
) {
    struct kotlin_filesystem_statx info;
    memset(&info, 0, sizeof(info));

    const int flags = follow_symlinks ? 0 : KOTLIN_FILESYSTEM_AT_SYMLINK_NOFOLLOW;
    const unsigned int mask = KOTLIN_FILESYSTEM_STATX_BASIC_STATS | KOTLIN_FILESYSTEM_STATX_BTIME;
    if (syscall(KOTLIN_FILESYSTEM_SYS_STATX, KOTLIN_FILESYSTEM_AT_FDCWD, path, flags, mask, &info) != 0) {
        return -1;
    }

    const int has_btime = (info.stx_mask & KOTLIN_FILESYSTEM_STATX_BTIME) != 0;
    if (has_btime_out != NULL) {
        *has_btime_out = has_btime;
    }
    if (has_btime) {
        if (seconds_out != NULL) {
            *seconds_out = info.stx_btime.tv_sec;
        }
        if (nanos_out != NULL) {
            *nanos_out = info.stx_btime.tv_nsec;
        }
    }
    return 0;
}

#endif
