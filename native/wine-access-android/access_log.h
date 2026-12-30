// SPDX-License-Identifier: LGPL-2.1-or-later
#pragma once
#include <windows.h>
#include <stdarg.h>
#include <stdio.h>

// Per-process hook log. The 64-bit helper writes hooks-x64.log and the 32-bit hook host
// writes hooks-x86.log, in the folder that holds the executable (C:\voxdeck\wine-access
// in the Wine prefix). Every line is also written to stderr with one WriteFile call, so the
// two processes cannot split or mix their lines in the captured helper output.
static HANDLE g_wineAccessLogFile = INVALID_HANDLE_VALUE;
static WCHAR g_wineAccessLogPath[4096];

static inline void wine_access_log_path(WCHAR *path, DWORD capacity, const WCHAR *fileName) {
  DWORD length = GetModuleFileNameW(NULL, path, capacity);
  if (length == 0 || length >= capacity) {
    path[0] = 0;
    return;
  }
  WCHAR *slash = NULL;
  for (DWORD i = 0; i < length; ++i) {
    if (path[i] == L'\\' || path[i] == L'/') slash = path + i;
  }
  if (!slash) {
    path[0] = 0;
    return;
  }
  lstrcpynW(slash + 1, fileName, (int)(capacity - (DWORD)(slash + 1 - path)));
}

// Call once at process start, after any single-instance check. Truncates this host's log.
static inline void wine_access_log_init(void) {
#ifdef _WIN64
  const WCHAR *name = L"hooks-x64.log";
#else
  const WCHAR *name = L"hooks-x86.log";
#endif
  wine_access_log_path(g_wineAccessLogPath, ARRAYSIZE(g_wineAccessLogPath), name);
  if (!g_wineAccessLogPath[0]) return;
  g_wineAccessLogFile = CreateFileW(g_wineAccessLogPath, GENERIC_WRITE,
                                    FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                                    NULL, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
  if (g_wineAccessLogFile == INVALID_HANDLE_VALUE) g_wineAccessLogPath[0] = 0;
}

static inline const WCHAR *wine_access_log_file_path(void) {
  return g_wineAccessLogPath;
}

static inline void wine_access_log_raw(const char *line, size_t length) {
  HANDLE error_handle = GetStdHandle(STD_ERROR_HANDLE);
  if (error_handle && error_handle != INVALID_HANDLE_VALUE) {
    DWORD written = 0;
    WriteFile(error_handle, line, (DWORD)length, &written, NULL);
  }
  if (g_wineAccessLogFile != INVALID_HANDLE_VALUE) {
    DWORD written = 0;
    WriteFile(g_wineAccessLogFile, line, (DWORD)length, &written, NULL);
  }
}

static inline void wine_access_log(const char *fmt, ...) {
  char buffer[4096];
  va_list args;
  va_start(args, fmt);
  int length = vsnprintf(buffer, sizeof(buffer) - 2, fmt, args);
  va_end(args);
  if (length < 0) return;
  size_t size = (size_t)length;
  if (size > sizeof(buffer) - 3) size = sizeof(buffer) - 3;
  buffer[size++] = '\r';
  buffer[size++] = '\n';
  wine_access_log_raw(buffer, size);
}
