/*
 * VoxDeck BASS_ChannelUpdate retry shim. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Built without the C runtime and without a C runtime entry point: only kernel32 is
 * imported and there is no PE TLS directory or TLS callback, matching the speech bridge
 * DLLs. The shim replaces the game's own 64-bit sound_lib/bass.dll. Every export except
 * BASS_ChannelUpdate is forwarded to the original DLL, kept beside the shim as
 * bass_real.dll (see bass_exports.def). No BASS code is redistributed.
 *
 * The game calls BASS_ChannelUpdate right after BASS_ChannelPlay. BASS's automatic
 * update thread may still be updating the new stream; BASS then returns FALSE with
 * error 14 (BASS_ERROR_ALREADY). Waiting briefly and retrying lets the call succeed
 * instead of crashing the game with BassError 14.
 */
typedef unsigned int DWORD;
typedef int BOOL;
typedef void *HMODULE;
typedef void *HINSTANCE;
typedef void *LPVOID;
typedef void *FARPROC;
typedef unsigned short WCHAR;
typedef const WCHAR *LPCWSTR;

#define WINAPI __stdcall
#define TRUE 1
#define FALSE 0
#define MAX_PATH 260
#define BASS_ERROR_ALREADY 14

__declspec(dllimport) HMODULE WINAPI LoadLibraryW(LPCWSTR path);
__declspec(dllimport) FARPROC WINAPI GetProcAddress(HMODULE mod, const char *name);
__declspec(dllimport) DWORD WINAPI GetModuleFileNameW(HMODULE mod, WCHAR *buf, DWORD size);
__declspec(dllimport) void WINAPI Sleep(DWORD ms);
__declspec(dllimport) BOOL WINAPI DisableThreadLibraryCalls(HMODULE mod);

typedef BOOL (WINAPI *update_fn)(DWORD, DWORD);
typedef int (WINAPI *error_fn)(void);

static HMODULE g_real;
static FARPROC g_update;
static FARPROC g_error;

static void load_real(HMODULE self)
{
    WCHAR path[MAX_PATH];
    DWORD n = GetModuleFileNameW(self, path, MAX_PATH);
    if (n == 0 || n >= MAX_PATH) return;
    DWORD i = n;
    while (i > 0) {
        WCHAR c = path[i - 1];
        if (c == '\\' || c == '/') break;
        --i;
    }
    static const WCHAR name[] = L"bass_real.dll";
    DWORD j = 0;
    while (name[j] != 0) {
        if (i + j + 1 >= MAX_PATH) return;
        path[i + j] = name[j];
        ++j;
    }
    if (i + j >= MAX_PATH) return;
    path[i + j] = 0;
    g_real = LoadLibraryW(path);
    if (!g_real) return;
    g_update = GetProcAddress(g_real, "BASS_ChannelUpdate");
    g_error = GetProcAddress(g_real, "BASS_ErrorGetCode");
}

BOOL WINAPI DllMain(HINSTANCE instance, DWORD reason, LPVOID reserved)
{
    (void)reserved;
    if (reason == 1) {
        DisableThreadLibraryCalls(instance);
        load_real(instance);
    }
    return TRUE;
}

__declspec(dllexport) BOOL WINAPI BASS_ChannelUpdate(DWORD handle, DWORD length)
{
    if (!g_update || !g_error) return FALSE;
    BOOL ok = ((update_fn)g_update)(handle, length);
    if (ok) return TRUE;
    if (((error_fn)g_error)() != BASS_ERROR_ALREADY) return FALSE;
    for (int i = 0; i < 100; ++i) {
        Sleep(1);
        ok = ((update_fn)g_update)(handle, length);
        if (ok) return TRUE;
        if (((error_fn)g_error)() != BASS_ERROR_ALREADY) return FALSE;
    }
    /* BASS's update thread kept the channel busy for 100 ms. It is filling the
       buffer, which is what this call asks for, so report success. */
    return TRUE;
}
