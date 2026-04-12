#ifndef KOTLIN_FILESYSTEM_WINDOWS_FILE_ID_WRAPPER_H
#define KOTLIN_FILESYSTEM_WINDOWS_FILE_ID_WRAPPER_H

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif

#include <windows.h>

typedef struct kotlin_filesystem_windows_file_id_info_result {
    unsigned long long volume_serial_number;
    char file_id_hex[33];
} kotlin_filesystem_windows_file_id_info_result;

typedef struct kotlin_filesystem_windows_file_id_128 {
    unsigned char Identifier[16];
} kotlin_filesystem_windows_file_id_128;

typedef struct kotlin_filesystem_windows_file_id_info_buffer {
    unsigned long long VolumeSerialNumber;
    kotlin_filesystem_windows_file_id_128 FileId;
} kotlin_filesystem_windows_file_id_info_buffer;

#define KOTLIN_FILESYSTEM_WINDOWS_FILE_ID_INFO_CLASS 18

static inline int kotlin_filesystem_windows_query_file_id_info(
    HANDLE handle,
    kotlin_filesystem_windows_file_id_info_result *result
) {
    kotlin_filesystem_windows_file_id_info_buffer info;
    if (GetFileInformationByHandleEx(handle, KOTLIN_FILESYSTEM_WINDOWS_FILE_ID_INFO_CLASS, &info, sizeof(info)) == 0) {
        return 0;
    }

    result->volume_serial_number = info.VolumeSerialNumber;
    static const char hex_digits[] = "0123456789abcdef";
    for (int index = 0; index < 16; index++) {
        unsigned char value = info.FileId.Identifier[index];
        result->file_id_hex[index * 2] = hex_digits[(value >> 4) & 0x0f];
        result->file_id_hex[index * 2 + 1] = hex_digits[value & 0x0f];
    }
    result->file_id_hex[32] = '\0';
    return 1;
}

#endif
