/*
 * VoxDeck Windows PE Speech Bridge — Tolk.dll Compatibility Shim (32-bit & 64-bit)
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Implements the public Tolk C API and forwards speech/braille/silence calls
 * directly to VoxDeck's Android Speech Bridge Service (127.0.0.1:3458).
 *
 * No C runtime, no TLS directory, no loader-time work: DllMain only returns TRUE.
 * Winsock and the lock are initialized on the first call.
 */

#define VOXDECK_BRIDGE_SOURCE "tolk"
#include "bridge_core.h"

static int g_tolk_loaded;
static volatile LONG g_logged_call;
static volatile LONG g_logged_speak_sent;
static volatile LONG g_logged_speak_fail;

BOOL WINAPI DllMain(HINSTANCE hinst, DWORD reason, LPVOID reserved)
{
    (void)hinst;
    (void)reason;
    (void)reserved;
    return TRUE;
}

__declspec(dllexport) void __cdecl Tolk_Load(void)
{
    g_tolk_loaded = 1;
    bridge_log_once(&g_logged_call, "VoxDeckBridge: tolk load\n");
}

__declspec(dllexport) bool __cdecl Tolk_IsLoaded(void)
{
    return g_tolk_loaded ? true : false;
}

__declspec(dllexport) void __cdecl Tolk_Unload(void)
{
    g_tolk_loaded = 0;
}

__declspec(dllexport) void __cdecl Tolk_TrySAPI(bool trySAPI)
{
    (void)trySAPI;
}

__declspec(dllexport) void __cdecl Tolk_PreferSAPI(bool preferSAPI)
{
    (void)preferSAPI;
}

__declspec(dllexport) const wchar_t *__cdecl Tolk_DetectScreenReader(void)
{
    return L"NVDA";
}

__declspec(dllexport) bool __cdecl Tolk_HasSpeech(void)
{
    return true;
}

__declspec(dllexport) bool __cdecl Tolk_HasBraille(void)
{
    return true;
}

__declspec(dllexport) bool __cdecl Tolk_Speak(const wchar_t *str, bool interrupt)
{
    if (str == NULL) return false;
    bridge_log_once(&g_logged_call, "VoxDeckBridge: tolk speak\n");
    int ok = bridge_send_json("speak", str, 1, interrupt ? 1 : 0);
    bridge_log_once(ok ? &g_logged_speak_sent : &g_logged_speak_fail,
                    ok ? "VoxDeckBridge: tolk speak sent\n"
                       : "VoxDeckBridge: tolk speak send failed\n");
    return true;
}

__declspec(dllexport) bool __cdecl Tolk_Braille(const wchar_t *str)
{
    if (str == NULL) return false;
    bridge_send_json("braille", str, 0, 0);
    return true;
}

__declspec(dllexport) bool __cdecl Tolk_Output(const wchar_t *str, bool interrupt)
{
    if (str == NULL) return false;
    bridge_send_json("speak", str, 1, interrupt ? 1 : 0);
    return true;
}

__declspec(dllexport) bool __cdecl Tolk_IsSpeaking(void)
{
    return false;
}

__declspec(dllexport) bool __cdecl Tolk_Silence(void)
{
    bridge_send_json("cancel", NULL, 0, 0);
    return true;
}
