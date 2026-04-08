#ifndef KOTLIN_FILESYSTEM_NTDLL_WRAPPER_H
#define KOTLIN_FILESYSTEM_NTDLL_WRAPPER_H

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif

#include <windows.h>

#ifndef FLUSH_FLAGS_FILE_DATA_ONLY
#define FLUSH_FLAGS_FILE_DATA_ONLY 0x00000001UL
#endif

typedef LONG kotlin_filesystem_ntstatus_t;

typedef struct kotlin_filesystem_io_status_block {
    union {
        kotlin_filesystem_ntstatus_t Status;
        PVOID Pointer;
    };
    ULONG_PTR Information;
} kotlin_filesystem_io_status_block;

typedef kotlin_filesystem_ntstatus_t (NTAPI *kotlin_filesystem_nt_flush_buffers_file_ex_fn)(
    HANDLE,
    ULONG,
    PVOID,
    ULONG,
    kotlin_filesystem_io_status_block *
);

typedef ULONG (NTAPI *kotlin_filesystem_rtl_nt_status_to_dos_error_fn)(kotlin_filesystem_ntstatus_t);

static inline HMODULE kotlin_filesystem_ntdll_module(void) {
    HMODULE module = GetModuleHandleW(L"ntdll.dll");
    if (module != NULL) {
        return module;
    }
    return LoadLibraryW(L"ntdll.dll");
}

static inline int kotlin_filesystem_windows_nt_flush_data_available(void) {
    HMODULE module = kotlin_filesystem_ntdll_module();
    if (module == NULL) {
        return 0;
    }

    return GetProcAddress(module, "NtFlushBuffersFileEx") != NULL ? 1 : 0;
}

static inline DWORD kotlin_filesystem_windows_nt_flush_data(HANDLE handle) {
    HMODULE module = kotlin_filesystem_ntdll_module();
    if (module == NULL) {
        return GetLastError();
    }

    kotlin_filesystem_nt_flush_buffers_file_ex_fn flush_fn =
        (kotlin_filesystem_nt_flush_buffers_file_ex_fn)GetProcAddress(module, "NtFlushBuffersFileEx");
    if (flush_fn == NULL) {
        return ERROR_PROC_NOT_FOUND;
    }

    kotlin_filesystem_rtl_nt_status_to_dos_error_fn rtl_nt_status_to_dos_error =
        (kotlin_filesystem_rtl_nt_status_to_dos_error_fn)GetProcAddress(module, "RtlNtStatusToDosError");

    kotlin_filesystem_io_status_block io_status;
    ZeroMemory(&io_status, sizeof(io_status));

    kotlin_filesystem_ntstatus_t status =
        flush_fn(handle, FLUSH_FLAGS_FILE_DATA_ONLY, NULL, 0, &io_status);
    if (status >= 0) {
        return ERROR_SUCCESS;
    }

    if (rtl_nt_status_to_dos_error != NULL) {
        return rtl_nt_status_to_dos_error(status);
    }

    return ERROR_FUNCTION_FAILED;
}

#endif
