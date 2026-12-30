// SPDX-License-Identifier: LGPL-2.1-or-later
#pragma once
#include <windows.h>
#include <stdio.h>
#include <tlhelp32.h>
#include "access_log.h"
#include "bootstrapper_hook.h"
#include "hook_exclusions.h"

#ifndef TH32CS_SNAPMODULE32
#define TH32CS_SNAPMODULE32 0x00000010
#endif

typedef struct WineAccessForegroundHooks {
  HMODULE module;
  HOOKPROC menu_callback, input_callback;
  HHOOK menu, input;
  DWORD thread;
  const WineAccessHookExclusions *exclusions;
} WineAccessForegroundHooks;

static inline void wine_access_release_hooks(WineAccessForegroundHooks *hooks) {
  if (hooks->menu) UnhookWindowsHookEx(hooks->menu);
  if (hooks->input) UnhookWindowsHookEx(hooks->input);
  hooks->menu = hooks->input = NULL;
  hooks->thread = 0;
}

// TRUE when the target process runs 32-bit x86 code and needs the 32-bit hook host.
// IsWow64Process2 distinguishes an emulated x64 process on ARM64EC (process machine AMD64
// or UNKNOWN) from a 32-bit x86 process (I386). IsWow64Process alone only says whether a
// WOW64 environment exists and misclassifies emulated x64 processes on some builds.
static inline BOOL wine_access_process_is_x86(HANDLE process, BOOL *known) {
  USHORT machine = 0, native_machine = 0;
  typedef BOOL (WINAPI *IsWow64Process2Fn)(HANDLE, USHORT *, USHORT *);
  HMODULE kernel = GetModuleHandleW(L"kernelbase.dll");
  if (!kernel) kernel = GetModuleHandleW(L"kernel32.dll");
  IsWow64Process2Fn is_wow64_process2 = kernel
      ? (IsWow64Process2Fn)(void *)GetProcAddress(kernel, "IsWow64Process2") : NULL;
  *known = FALSE;
  if (is_wow64_process2 && is_wow64_process2(process, &machine, &native_machine)) {
    *known = TRUE;
    return machine == IMAGE_FILE_MACHINE_I386;
  }
  BOOL wow64 = FALSE;
  if (IsWow64Process(process, &wow64)) {
    *known = TRUE;
    return wow64;
  }
  return FALSE;
}

// Fallbacks when OpenProcess or the process queries fail (for example for a process in
// another architecture container on ARM64EC): a Toolhelp snapshot gives the executable
// path without a process handle, and the PE header on disk gives the machine type. The
// hook exclusion list only compares the executable file name.
static inline BOOL wine_access_toolhelp_module_path(DWORD pid, WCHAR *path, DWORD capacity) {
  if (!pid || !path || capacity < 2) return FALSE;
  HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPMODULE | TH32CS_SNAPMODULE32, pid);
  if (snapshot == INVALID_HANDLE_VALUE) return FALSE;
  MODULEENTRY32W entry;
  ZeroMemory(&entry, sizeof(entry));
  entry.dwSize = sizeof(entry);
  BOOL found = Module32FirstW(snapshot, &entry) && entry.szExePath[0];
  if (found) lstrcpynW(path, entry.szExePath, capacity);
  CloseHandle(snapshot);
  return found;
}

static inline BOOL wine_access_toolhelp_process_name(DWORD pid, WCHAR *name, DWORD capacity) {
  if (!pid || !name || capacity < 2) return FALSE;
  HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
  if (snapshot == INVALID_HANDLE_VALUE) return FALSE;
  PROCESSENTRY32W entry;
  ZeroMemory(&entry, sizeof(entry));
  entry.dwSize = sizeof(entry);
  BOOL found = FALSE;
  if (Process32FirstW(snapshot, &entry)) {
    do {
      if (entry.th32ProcessID == pid && entry.szExeFile[0]) {
        lstrcpynW(name, entry.szExeFile, capacity);
        found = TRUE;
        break;
      }
    } while (Process32NextW(snapshot, &entry));
  }
  CloseHandle(snapshot);
  return found;
}

static inline BOOL wine_access_pe_image_is_x86(const WCHAR *path, BOOL *is_x86) {
  if (!path || !*path || !is_x86) return FALSE;
  HANDLE file = CreateFileW(path, GENERIC_READ,
                            FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                            NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
  if (file == INVALID_HANDLE_VALUE) return FALSE;
  IMAGE_DOS_HEADER dos;
  DWORD read = 0;
  BOOL ok = FALSE;
  if (ReadFile(file, &dos, sizeof(dos), &read, NULL) && read == sizeof(dos) &&
      dos.e_magic == IMAGE_DOS_SIGNATURE && dos.e_lfanew > 0) {
    struct {
      DWORD signature;
      IMAGE_FILE_HEADER header;
    } nt;
    if (SetFilePointer(file, dos.e_lfanew, NULL, FILE_BEGIN) != INVALID_SET_FILE_POINTER &&
        ReadFile(file, &nt, sizeof(nt), &read, NULL) && read == sizeof(nt) &&
        nt.signature == IMAGE_NT_SIGNATURE) {
      *is_x86 = (nt.header.Machine == IMAGE_FILE_MACHINE_I386);
      ok = TRUE;
    }
  }
  CloseHandle(file);
  return ok;
}

// Snapshot of one top-level window, used by the foreground fallback and by the hook
// diagnostics. The diagnostics list why each window was accepted or skipped.
typedef struct WineAccessWindowInfo {
  HWND hwnd;
  HWND owner;
  DWORD pid;
  DWORD tid;
  BOOL visible;
  BOOL iconic;
  LONG_PTR exstyle;
  RECT rect;
  WCHAR cls[64];
  WCHAR title[160];
} WineAccessWindowInfo;

static inline void wine_access_fill_window(HWND hwnd, WineAccessWindowInfo *info) {
  ZeroMemory(info, sizeof(*info));
  info->hwnd = hwnd;
  info->tid = GetWindowThreadProcessId(hwnd, &info->pid);
  info->visible = IsWindowVisible(hwnd);
  info->iconic = IsIconic(hwnd);
  info->owner = GetWindow(hwnd, GW_OWNER);
  info->exstyle = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
  if (!GetClassNameW(hwnd, info->cls, ARRAYSIZE(info->cls))) info->cls[0] = 0;
  info->cls[ARRAYSIZE(info->cls) - 1] = 0;
  if (!GetWindowRect(hwnd, &info->rect)) ZeroMemory(&info->rect, sizeof(info->rect));
}

// WM_GETTEXT crosses into the target's message loop. A game that pumps messages in
// coarse steps (for example Sleep(50) between frames) needs more than 50 ms to answer,
// so use a 250 ms budget; a failed read still returns in 250 ms at worst.
static inline void wine_access_fill_title(HWND hwnd, WineAccessWindowInfo *info) {
  DWORD_PTR result = 0;
  if (!SendMessageTimeoutW(hwnd, WM_GETTEXT, ARRAYSIZE(info->title), (LPARAM)info->title,
                           SMTO_ABORTIFHUNG, 250, &result)) {
    info->title[0] = 0;
  }
  info->title[ARRAYSIZE(info->title) - 1] = 0;
}

// Reasons a window cannot be the foreground target; NULL when it is acceptable.
static inline const char *wine_access_window_skip_cheap(const WineAccessWindowInfo *info,
                                                        DWORD self_pid) {
  if (!info->visible) return "invisible";
  if (info->iconic) return "iconic";
  if (info->owner) return "owned";
  if (info->exstyle & WS_EX_TOOLWINDOW) return "toolwindow";
  if (!info->pid || info->pid == self_pid) return "ownpid";
  if (!lstrcmpiW(info->cls, L"Progman") || !lstrcmpiW(info->cls, L"Shell_TrayWnd") ||
      !lstrcmpiW(info->cls, L"Shell_SecondaryTrayWnd") || !lstrcmpiW(info->cls, L"WorkerW"))
    return "shell";
  return NULL;
}

static inline const char *wine_access_window_skip(const WineAccessWindowInfo *info, DWORD self_pid) {
  const char *reason = wine_access_window_skip_cheap(info, self_pid);
  if (reason) return reason;
  if (!info->title[0]) return "notitle";
  if (info->rect.right <= info->rect.left || info->rect.bottom <= info->rect.top) return "emptyrect";
  return NULL;
}

// Resolve the active application window. GetForegroundWindow() can return NULL in Wine
// when a newly launched window maps without a window manager to activate it (for example
// right after a setup wizard exits). Fall back to the topmost visible, unowned, titled
// application window on the current desktop so the new process is presented and hooked.
typedef struct WineAccessForegroundSearch {
  HWND found;
  BOOL allow_untitled;
} WineAccessForegroundSearch;

static inline BOOL CALLBACK wine_access_find_foreground_window_cb(HWND hwnd, LPARAM lp) {
  WineAccessForegroundSearch *search = (WineAccessForegroundSearch *)lp;
  WineAccessWindowInfo info;
  wine_access_fill_window(hwnd, &info);
  if (wine_access_window_skip_cheap(&info, GetCurrentProcessId())) return TRUE;
  if (search->allow_untitled) {
    // Title query timed out (busy game loop), but a visible, unowned, non-tool
    // application window is still the game. Empty rectangles are ignored.
    if (info.rect.right <= info.rect.left || info.rect.bottom <= info.rect.top) return TRUE;
  } else {
    wine_access_fill_title(hwnd, &info);
    if (wine_access_window_skip(&info, GetCurrentProcessId())) return TRUE;
  }
  search->found = hwnd;
  return FALSE;
}

static inline HWND wine_access_foreground_window_ex(HWND *raw_out, const char **source_out) {
  HWND foreground = GetForegroundWindow();
  if (raw_out) *raw_out = foreground;
  if (foreground) {
    if (source_out) *source_out = "GetForegroundWindow";
    return foreground;
  }
  WineAccessForegroundSearch search = { NULL, FALSE };
  EnumWindows(wine_access_find_foreground_window_cb, (LPARAM)&search);
  if (search.found) {
    if (source_out) *source_out = "EnumWindows";
    return search.found;
  }
  // Second pass: a visible, unowned, non-tool application window whose title did not
  // answer WM_GETTEXT within 250 ms (busy game loop) is still a valid hook target.
  search.allow_untitled = TRUE;
  EnumWindows(wine_access_find_foreground_window_cb, (LPARAM)&search);
  if (search.found) {
    if (source_out) *source_out = "EnumWindows-notitle";
    return search.found;
  }
  if (source_out) *source_out = "none";
  return NULL;
}

static inline HWND wine_access_foreground_window(void) {
  return wine_access_foreground_window_ex(NULL, NULL);
}

// ---- Desktop and foreground diagnostics ------------------------------------------------
// Written when the hook line is written (state change or every 30 s). The next log line
// shows whether the game window exists on this desktop, on another desktop, or not at all,
// and why a visible window was skipped by the fallback.

static inline void wine_access_object_name(HANDLE handle, WCHAR *name, DWORD capacity) {
  name[0] = 0;
  if (!handle || capacity < 2) return;
  DWORD needed = 0;
  if (!GetUserObjectInformationW(handle, UOI_NAME, name, capacity * sizeof(WCHAR), &needed)) {
    name[0] = 0;
    return;
  }
  name[capacity - 1] = 0;
}

static inline void wine_access_log_window(const char *host, const WCHAR *desk,
                                          const WineAccessWindowInfo *info, DWORD self_pid,
                                          BOOL detail) {
  const char *skip = wine_access_window_skip(info, self_pid);
  if (detail) {
    wine_access_log("wine-access: win host=%s desk=%ls hwnd=%p pid=%lu tid=%lu vis=%d icon=%d "
                    "own=%p ex=%08lx cls=%ls title=%ls rect=%ld,%ld,%ld,%ld skip=%s",
                    host, desk[0] ? desk : L"?", (void *)info->hwnd,
                    (unsigned long)info->pid, (unsigned long)info->tid,
                    info->visible ? 1 : 0, info->iconic ? 1 : 0, (void *)info->owner,
                    (unsigned long)(info->exstyle & 0xffffffff),
                    info->cls[0] ? info->cls : L"?", info->title[0] ? info->title : L"",
                    (long)info->rect.left, (long)info->rect.top, (long)info->rect.right,
                    (long)info->rect.bottom, skip ? skip : "ok");
  } else {
    wine_access_log("wine-access: win host=%s desk=%ls hwnd=%p pid=%lu tid=%lu vis=%d cls=%ls "
                    "title=%ls skip=%s",
                    host, desk[0] ? desk : L"?", (void *)info->hwnd,
                    (unsigned long)info->pid, (unsigned long)info->tid, info->visible ? 1 : 0,
                    info->cls[0] ? info->cls : L"?", info->title[0] ? info->title : L"",
                    skip ? skip : "ok");
  }
}

#define WINE_ACCESS_SCAN_LIMIT 16

typedef struct WineAccessWindowScan {
  const char *host;
  DWORD self_pid;
  int limit;
  int total;
  int visible;
  int count;
  WineAccessWindowInfo windows[WINE_ACCESS_SCAN_LIMIT];
} WineAccessWindowScan;

static inline BOOL CALLBACK wine_access_collect_window_cb(HWND hwnd, LPARAM lp) {
  WineAccessWindowScan *scan = (WineAccessWindowScan *)lp;
  scan->total++;
  WineAccessWindowInfo info;
  wine_access_fill_window(hwnd, &info);
  if (info.visible) scan->visible++;
  if (scan->count >= scan->limit) return TRUE;
  BOOL interesting = info.visible;
  if (!interesting) {
    if (!info.pid || info.pid == scan->self_pid) return TRUE;
    wine_access_fill_title(hwnd, &info);
    interesting = info.title[0] != 0;
  } else {
    wine_access_fill_title(hwnd, &info);
  }
  if (!interesting) return TRUE;
  scan->windows[scan->count++] = info;
  return TRUE;
}

static inline void wine_access_scan_log(const char *host, BOOL current, HDESK desktop,
                                        const WCHAR *desk_name, DWORD self_pid, int limit,
                                        BOOL detail) {
  WineAccessWindowScan scan;
  ZeroMemory(&scan, sizeof(scan));
  scan.host = host;
  scan.self_pid = self_pid;
  scan.limit = limit > WINE_ACCESS_SCAN_LIMIT ? WINE_ACCESS_SCAN_LIMIT : limit;
  if (current) {
    EnumWindows(wine_access_collect_window_cb, (LPARAM)&scan);
  } else if (desktop) {
    EnumDesktopWindows(desktop, wine_access_collect_window_cb, (LPARAM)&scan);
  }
  wine_access_log("wine-access: deskview host=%s current=%d desk=%ls total=%d visible=%d listed=%d",
                  host, current ? 1 : 0, desk_name[0] ? desk_name : L"?", scan.total,
                  scan.visible, scan.count);
  for (int i = 0; i < scan.count; ++i) {
    wine_access_log_window(host, desk_name, &scan.windows[i], self_pid, detail);
  }
}

typedef struct WineAccessDesktopScan {
  const char *host;
  DWORD self_pid;
  WCHAR current[128];
  int seen;
  int limit;
} WineAccessDesktopScan;

static inline BOOL CALLBACK wine_access_scan_desktops_cb(LPWSTR name, LPARAM lp) {
  WineAccessDesktopScan *scan = (WineAccessDesktopScan *)lp;
  if (!name || !name[0] || scan->seen >= scan->limit) return TRUE;
  if (!lstrcmpiW(name, scan->current)) return TRUE;
  scan->seen++;
  HDESK desktop = OpenDesktopW(name, 0, FALSE, DESKTOP_ENUMERATE | DESKTOP_READOBJECTS);
  if (!desktop) {
    wine_access_log("wine-access: deskview host=%s current=0 desk=%ls open_err=%lu",
                    scan->host, name, (unsigned long)GetLastError());
    return TRUE;
  }
  wine_access_scan_log(scan->host, FALSE, desktop, name, scan->self_pid, 5, FALSE);
  CloseDesktop(desktop);
  return TRUE;
}

static inline void wine_access_log_diagnostics(const char *host, HWND raw_fg,
                                               const char *source, HWND resolved, DWORD pid,
                                               DWORD tid) {
  const DWORD self_pid = GetCurrentProcessId();
  HDESK thread_desktop = GetThreadDesktop(GetCurrentThreadId());
  HWINSTA window_station = GetProcessWindowStation();
  WCHAR desk_name[128] = L"";
  WCHAR station_name[128] = L"";
  wine_access_object_name(thread_desktop, desk_name, ARRAYSIZE(desk_name));
  wine_access_object_name(window_station, station_name, ARRAYSIZE(station_name));

  GUITHREADINFO info;
  ZeroMemory(&info, sizeof(info));
  info.cbSize = sizeof(info);
  const BOOL have_info = tid && GetGUIThreadInfo(tid, &info);
  const BOOL fallback = !raw_fg && source &&
      (lstrcmpA(source, "EnumWindows") == 0 || lstrcmpA(source, "EnumWindows-notitle") == 0);
  wine_access_log("wine-access: fg host=%s raw_fg=%p fallback=%d resolved_fg=%p src=%s desk=%ls "
                  "winsta=%ls",
                  host, (void *)raw_fg, fallback ? 1 : 0, (void *)resolved,
                  source, desk_name[0] ? desk_name : L"?",
                  station_name[0] ? station_name : L"?");
  wine_access_log("wine-access: fgthread host=%s pid=%lu tid=%lu gui_ok=%d flags=%u active=%p "
                  "focus=%p capture=%p menu=%p",
                  host, (unsigned long)pid, (unsigned long)tid, have_info ? 1 : 0,
                  have_info ? (unsigned)info.flags : 0u,
                  have_info ? (void *)info.hwndActive : NULL,
                  have_info ? (void *)info.hwndFocus : NULL,
                  have_info ? (void *)info.hwndCapture : NULL,
                  have_info ? (void *)info.hwndMenuOwner : NULL);
  if (raw_fg) {
    WineAccessWindowInfo window;
    wine_access_fill_window(raw_fg, &window);
    wine_access_fill_title(raw_fg, &window);
    wine_access_log_window(host, L"rawfg", &window, self_pid, TRUE);
  }
  if (resolved && resolved != raw_fg) {
    WineAccessWindowInfo window;
    wine_access_fill_window(resolved, &window);
    wine_access_fill_title(resolved, &window);
    wine_access_log_window(host, L"resolved", &window, self_pid, TRUE);
  }
  wine_access_scan_log(host, TRUE, NULL, desk_name, self_pid, 12, TRUE);

  WineAccessDesktopScan scans;
  ZeroMemory(&scans, sizeof(scans));
  scans.host = host;
  scans.self_pid = self_pid;
  scans.limit = 8;
  lstrcpynW(scans.current, desk_name, ARRAYSIZE(scans.current));
  if (window_station) {
    if (!EnumDesktopsW(window_station, wine_access_scan_desktops_cb, (LPARAM)&scans)) {
      wine_access_log("wine-access: deskview host=%s enum_desktops_err=%lu", host,
                      (unsigned long)GetLastError());
    }
  }
}

// Global hooks cross the 32/64-bit boundary through the installing thread.
// Avoid that synchronous traffic and hook only the matching foreground UI
// thread. Both hosts use the same detach/retry rules.
static inline void wine_access_update_hooks(WineAccessForegroundHooks *hooks, BOOL target_wow64) {
  HWND raw_fg = NULL;
  const char *source = "none";
  HWND foreground = wine_access_foreground_window_ex(&raw_fg, &source);
  DWORD pid = 0;
  DWORD thread = foreground ? GetWindowThreadProcessId(foreground, &pid) : 0;
  HANDLE process = pid ? OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid) : NULL;
  const DWORD open_error = (pid && !process) ? GetLastError() : 0;
  BOOL known = FALSE;
  BOOL is_x86 = process ? wine_access_process_is_x86(process, &known) : FALSE;
  WCHAR image[1024] = L"";
  BOOL have_image = FALSE;
  DWORD image_error = 0;
  if (process) {
    DWORD length = ARRAYSIZE(image);
    have_image = QueryFullProcessImageNameW(process, 0, image, &length) && image[0];
    if (!have_image) image_error = GetLastError();
    CloseHandle(process);
  }

  // If the process cannot be opened or queried, identify its image and machine type
  // without a process handle. This path is cached briefly so the 100 ms poll does not
  // snapshot the module list on every tick.
  static DWORD fallback_pid;
  static ULONGLONG fallback_tick;
  static BOOL fallback_have_image, fallback_known, fallback_is_x86;
  static WCHAR fallback_image[1024];
  if ((!have_image || !known) && pid) {
    const ULONGLONG now = GetTickCount64();
    if (fallback_pid != pid || now - fallback_tick > 2000) {
      fallback_pid = pid;
      fallback_tick = now;
      fallback_have_image = FALSE;
      fallback_known = FALSE;
      fallback_image[0] = 0;
      if (wine_access_toolhelp_module_path(pid, fallback_image, ARRAYSIZE(fallback_image)) ||
          wine_access_toolhelp_process_name(pid, fallback_image, ARRAYSIZE(fallback_image))) {
        fallback_have_image = TRUE;
        BOOL image_is_x86 = FALSE;
        if (wine_access_pe_image_is_x86(fallback_image, &image_is_x86)) {
          fallback_is_x86 = image_is_x86;
          fallback_known = TRUE;
        }
      }
    }
    if (!have_image && fallback_have_image) {
      lstrcpynW(image, fallback_image, ARRAYSIZE(image));
      have_image = TRUE;
    }
    if (!known && fallback_known) {
      is_x86 = fallback_is_x86;
      known = TRUE;
    }
  }

  // An excluded program's thread never receives the hooks; its controller
  // speech does not need them and its anti-tamper code may object to them.
  // With exclusions configured, an unidentifiable target is not hooked.
  const BOOL excluded = pid && hooks->exclusions && hooks->exclusions->count
      ? (!have_image || !wine_access_hooks_allowed_image(hooks->exclusions, image))
      : FALSE;
  const BOOL want_x86 = target_wow64 ? TRUE : FALSE;
  const BOOL eligible = thread && known && is_x86 == want_x86 && !excluded;
  DWORD attach_thread = eligible ? thread : 0;
  DWORD attach_error = 0;

  if (attach_thread != hooks->thread) {
    wine_access_release_hooks(hooks);
    if (attach_thread && hooks->menu_callback && hooks->input_callback) {
      hooks->menu = SetWindowsHookExW(WH_CALLWNDPROC, hooks->menu_callback, hooks->module, attach_thread);
      if (!hooks->menu) attach_error = GetLastError();
      if (hooks->menu) {
        hooks->input = SetWindowsHookExW(WH_GETMESSAGE, hooks->input_callback, hooks->module, attach_thread);
        if (!hooks->input) attach_error = GetLastError();
      }
      if (hooks->menu && hooks->input) {
        hooks->thread = attach_thread;
        HWND current = wine_access_foreground_window();
        WCHAR className[128];
        if (GetWindowThreadProcessId(current, NULL) == attach_thread &&
            GetClassNameW(current, className, ARRAYSIZE(className)) &&
            !lstrcmpW(className, L"Blizzard Bootstrapper")) {
          // A query may have arrived while detached. Reestablish readiness on
          // every attachment, including return from another application.
          RemovePropW(current, BOOTSTRAPPER_STATE_READY);
          RemovePropW(current, BOOTSTRAPPER_STATE_PENDING);
          PostMessageW(current, WM_NULL, 0, 0);
        }
        foreground = current;
      } else {
        wine_access_release_hooks(hooks); // Retry both on the next foreground poll.
      }
    }
  }

  // Short diagnostics in the helper's own log: log when the hook state, raw foreground or
  // target changes, and at most every 30 s while a target is skipped or missing.
  static BOOL logged;
  static DWORD last_sig;
  static ULONGLONG last_log;
  const unsigned state = (eligible ? 1u : 0u) | (is_x86 ? 2u : 0u) | (known ? 4u : 0u) |
                         (excluded ? 8u : 0u) | (have_image ? 16u : 0u) |
                         (hooks->menu && hooks->input ? 32u : 0u) |
                         (hooks->menu_callback && hooks->input_callback ? 64u : 0u) |
                         ((pid != 0) ? 128u : 0u);
  const DWORD sig = (pid << 16) ^ (attach_thread << 4) ^ (pid >> 8) ^ (state << 24) ^
                    (DWORD)((ULONG_PTR)raw_fg) ^ (DWORD)((ULONG_PTR)foreground >> 7);
  const ULONGLONG now = GetTickCount64();
  if (!logged || sig != last_sig || now - last_log > 30000) {
    logged = TRUE;
    last_sig = sig;
    last_log = now;
#ifdef _WIN64
    const char *host = "x64";
#else
    const char *host = "x86";
#endif
    WCHAR desk_name[128] = L"";
    wine_access_object_name(GetThreadDesktop(GetCurrentThreadId()), desk_name,
                            ARRAYSIZE(desk_name));
    wine_access_log("wine-access: hooks host=%s rawfg=%p fg=%p src=%s desk=%ls pid=%lu tid=%lu "
                    "want_x86=%d x86=%d known=%d excluded=%d eligible=%d callbacks=%d attached=%d "
                    "menu=%p input=%p err=%lu open_err=%lu img_err=%lu image=%ls",
                    host, (void *)raw_fg, (void *)foreground, source,
                    desk_name[0] ? desk_name : L"?", (unsigned long)pid, (unsigned long)thread,
                    want_x86 ? 1 : 0, is_x86 ? 1 : 0, known ? 1 : 0, excluded ? 1 : 0,
                    eligible ? 1 : 0, (hooks->menu_callback && hooks->input_callback) ? 1 : 0,
                    (hooks->menu && hooks->input) ? 1 : 0, (void *)hooks->menu,
                    (void *)hooks->input, (unsigned long)attach_error, (unsigned long)open_error,
                    (unsigned long)image_error, have_image ? image : L"(unavailable)");
    wine_access_log_diagnostics(host, raw_fg, source, foreground, pid, thread);
  }
}
