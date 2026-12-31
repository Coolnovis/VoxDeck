/*
 * VoxDeck Windows PE Speech Bridge — NVDA Controller Client (32-bit & 64-bit)
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Implements nvdaControllerClient32.dll / nvdaControllerClient64.dll (v1, v2, v3)
 * and forwards speech, cancel, and braille requests over localhost TCP JSON-lines
 * to VoxDeck's Android Speech Bridge Service (127.0.0.1:3458 by default).
 *
 * No C runtime, no TLS directory, no loader-time work: DllMain only returns TRUE.
 * Winsock and the lock are initialized on the first call.
 */

#define VOXDECK_BRIDGE_SOURCE "nvda"
#include "bridge_core.h"

static volatile LONG g_logged_test;
static volatile LONG g_logged_connect;
static volatile LONG g_logged_return;
static volatile LONG g_logged_speak;
static volatile LONG g_logged_speak_sent;
static volatile LONG g_logged_speak_fail;
static volatile LONG g_logged_braille;

BOOL WINAPI DllMain(HINSTANCE hinst, DWORD reason, LPVOID reserved)
{
    (void)hinst;
    (void)reason;
    (void)reserved;
    return TRUE;
}

__declspec(dllexport) unsigned long __stdcall nvdaController_testIfRunning(void)
{
    bridge_log_once(&g_logged_test, "VoxDeckBridge: nvda testIfRunning\n");
    bridge_init_lock();
    EnterCriticalSection(&g_bridge_lock);
    int ok = bridge_ensure_connected_locked();
    LeaveCriticalSection(&g_bridge_lock);
    bridge_log_once(&g_logged_connect, ok ? "VoxDeckBridge: nvda connect ok\n"
                                         : "VoxDeckBridge: nvda connect failed\n");
    bridge_log_once(&g_logged_return, "VoxDeckBridge: nvda testIfRunning returns 0\n");
    /* Return ERROR_SUCCESS even if the bridge is momentarily starting so games enable NVDA output. */
    return 0;
}

__declspec(dllexport) unsigned long __stdcall nvdaController_speakText(const wchar_t *text)
{
    if (text == NULL) return 87; /* ERROR_INVALID_PARAMETER */
    bridge_log_once(&g_logged_speak, "VoxDeckBridge: nvda speakText\n");
    int ok = bridge_send_json("speak", text, 1, 0);
    bridge_log_once(ok ? &g_logged_speak_sent : &g_logged_speak_fail,
                    ok ? "VoxDeckBridge: nvda speakText sent\n"
                       : "VoxDeckBridge: nvda speakText send failed\n");
    return 0;
}

__declspec(dllexport) unsigned long __stdcall nvdaController_cancelSpeech(void)
{
    bridge_send_json("cancel", NULL, 0, 0);
    return 0;
}

__declspec(dllexport) unsigned long __stdcall nvdaController_brailleMessage(const wchar_t *message)
{
    if (message == NULL) return 87;
    bridge_log_once(&g_logged_braille, "VoxDeckBridge: nvda brailleMessage\n");
    bridge_send_json("braille", message, 0, 0);
    return 0;
}

__declspec(dllexport) unsigned long __stdcall nvdaController_speakSsml(
    const wchar_t *ssml,
    int symbolLevel,
    int priority,
    int asynchronous)
{
    (void)symbolLevel;
    (void)asynchronous;
    if (ssml == NULL) return 87;
    bridge_send_json("ssml", ssml, 1, priority >= 2);
    return 0;
}

__declspec(dllexport) unsigned long __stdcall nvdaController_setOnSsmlMarkReachedCallback(void *callback)
{
    (void)callback;
    return 120; /* ERROR_CALL_NOT_IMPLEMENTED */
}

__declspec(dllexport) unsigned long __stdcall nvdaController_getProcessId(unsigned long *pid)
{
    if (pid == NULL) return 87;
    *pid = (unsigned long)GetCurrentProcessId();
    return 0;
}
