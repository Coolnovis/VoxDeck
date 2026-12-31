/*
 * Shared core for the VoxDeck Windows PE speech bridge DLLs (NVDA controller client and
 * Tolk shim). SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Built without the C runtime and without a C runtime entry point: the DLL has no PE TLS
 * directory, no TLS callbacks and no msvcrt import. Only kernel32 is imported; ws2_32 is
 * loaded on the first speech call. This keeps DLL load to the loader's own work and avoids
 * running MinGW CRT/TLS callbacks while Wine's ARM64EC loader lock is held. On Wine ARM64EC
 * a first-chance exception raised inside an x64 callback at that point can make the unwind
 * walk fail at the ARM64EC entry thunk and recurse until the thread stack is exhausted
 * ("virtual_setup_exception stack overflow").
 */

#ifndef VOXDECK_BRIDGE_CORE_H
#define VOXDECK_BRIDGE_CORE_H

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <stddef.h>
#include <stdbool.h>

#ifndef VOXDECK_BRIDGE_SOURCE
#error "Define VOXDECK_BRIDGE_SOURCE before including bridge_core.h"
#endif

#define BRIDGE_DEFAULT_PORT 3458
#define BRIDGE_MAX_WCHAR_LEN 65536
#define BRIDGE_SOCKET_TIMEOUT_MS 250
#define BRIDGE_CP_UTF8 65001

/* Winsock ABI pieces, declared here so the DLL needs no winsock2 headers or import library. */
typedef UINT_PTR bridge_socket_t;
#define BRIDGE_INVALID_SOCKET ((bridge_socket_t)~(UINT_PTR)0)

typedef int (__stdcall *bridge_WSAStartup_fn)(WORD, void *);
typedef int (__stdcall *bridge_WSACleanup_fn)(void);
typedef int (__stdcall *bridge_WSAGetLastError_fn)(void);
typedef bridge_socket_t (__stdcall *bridge_socket_fn)(int, int, int);
typedef int (__stdcall *bridge_setsockopt_fn)(bridge_socket_t, int, int, const char *, int);
typedef int (__stdcall *bridge_connect_fn)(bridge_socket_t, const void *, int);
typedef int (__stdcall *bridge_send_fn)(bridge_socket_t, const char *, int, int);
typedef int (__stdcall *bridge_closesocket_fn)(bridge_socket_t);

struct bridge_sockaddr_in {
    unsigned short sin_family;
    unsigned short sin_port;
    unsigned long sin_addr;
    unsigned char sin_zero[8];
};

/* Freestanding helpers in case the compiler emits library calls (-fno-builtin is used too). */
void *memset(void *dst, int value, size_t count)
{
    unsigned char *p = (unsigned char *)dst;
    while (count--) *p++ = (unsigned char)value;
    return dst;
}

void *memcpy(void *dst, const void *src, size_t count)
{
    unsigned char *d = (unsigned char *)dst;
    const unsigned char *s = (const unsigned char *)src;
    while (count--) *d++ = *s++;
    return dst;
}

static volatile LONG g_bridge_lock_state;
static CRITICAL_SECTION g_bridge_lock;
static bridge_socket_t g_bridge_sock = BRIDGE_INVALID_SOCKET;
static HMODULE g_bridge_ws2 = NULL;
static int g_bridge_wsa_init = 0;
static int g_bridge_port = BRIDGE_DEFAULT_PORT;
static char g_bridge_token[128];

static bridge_WSAStartup_fn g_p_WSAStartup;
static bridge_WSACleanup_fn g_p_WSACleanup;
static bridge_WSAGetLastError_fn g_p_WSAGetLastError;
static bridge_socket_fn g_p_socket;
static bridge_setsockopt_fn g_p_setsockopt;
static bridge_connect_fn g_p_connect;
static bridge_send_fn g_p_send;
static bridge_closesocket_fn g_p_closesocket;

/*
 * Diagnostics: append short milestone lines to C:\voxdeck\wine-access\speech-bridge.log.
 * OutputDebugStringA is not used here: on Wine 11 (Proton) its WARN is on the "seh"
 * channel, not "debugstr", and it raises an internal debug exception each call, which is
 * risky in x64 code under Wine's ARM64EC loader. A plain file append has neither issue.
 */
#define BRIDGE_LOG_PATH "C:\\voxdeck\\wine-access\\speech-bridge.log"
#define BRIDGE_LOG_DIR "C:\\voxdeck\\wine-access"

static char *bridge_log_append(char *out, char *end, const char *text)
{
    while (*text != '\0' && out < end) *out++ = *text++;
    return out;
}

static char *bridge_log_uint(char *out, char *end, unsigned long value)
{
    char digits[24];
    int n = 0;
    if (value == 0) digits[n++] = '0';
    while (value != 0 && n < (int)sizeof(digits)) {
        digits[n++] = (char)('0' + (value % 10));
        value /= 10;
    }
    while (n > 0 && out < end) *out++ = digits[--n];
    return out;
}

static void bridge_debug(const char *text)
{
    char line[900];
    char *end = line + sizeof(line) - 2;
    char *p = line;
    p = bridge_log_append(p, end, VOXDECK_BRIDGE_SOURCE);
    p = bridge_log_append(p, end, " pid=");
    p = bridge_log_uint(p, end, (unsigned long)GetCurrentProcessId());
    p = bridge_log_append(p, end, ": ");
    p = bridge_log_append(p, end, text);
    if (p == line || p[-1] != '\n') *p++ = '\n';
    *p = '\0';

    HANDLE file = CreateFileA(BRIDGE_LOG_PATH, FILE_APPEND_DATA,
                              FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_ALWAYS,
                              FILE_ATTRIBUTE_NORMAL, NULL);
    if (file == INVALID_HANDLE_VALUE) {
        CreateDirectoryA("C:\\voxdeck", NULL);
        CreateDirectoryA(BRIDGE_LOG_DIR, NULL);
        file = CreateFileA(BRIDGE_LOG_PATH, FILE_APPEND_DATA,
                           FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, NULL);
    }
    if (file != INVALID_HANDLE_VALUE) {
        DWORD written = 0;
        WriteFile(file, line, (DWORD)(p - line), &written, NULL);
        CloseHandle(file);
    }
}

static void bridge_log_code(const char *prefix, unsigned long value, const char *suffix,
                            unsigned long value2)
{
    char text[256];
    char *end = text + sizeof(text) - 1;
    char *p = text;
    p = bridge_log_append(p, end, prefix);
    p = bridge_log_uint(p, end, value);
    if (suffix != NULL) {
        p = bridge_log_append(p, end, suffix);
        p = bridge_log_uint(p, end, value2);
    }
    *p = '\0';
    bridge_debug(text);
}

static void bridge_log_once(volatile LONG *flag, const char *text)
{
    if (InterlockedCompareExchange(flag, 1, 0) == 0) bridge_debug(text);
}

static unsigned long bridge_last_error(void)
{
    return g_p_WSAGetLastError != NULL
        ? (unsigned long)(unsigned int)g_p_WSAGetLastError() : 0UL;
}

static void bridge_init_lock(void)
{
    if (InterlockedCompareExchange(&g_bridge_lock_state, 1, 0) == 0) {
        InitializeCriticalSection(&g_bridge_lock);
        InterlockedExchange(&g_bridge_lock_state, 2);
    } else {
        while (InterlockedCompareExchange(&g_bridge_lock_state, 2, 2) != 2) Sleep(0);
    }
}

static int bridge_parse_port(const char *text)
{
    int value = 0;
    int digits = 0;
    while (text[digits] >= '0' && text[digits] <= '9') {
        value = value * 10 + (text[digits] - '0');
        if (value > 65535) return 0;
        ++digits;
    }
    if (digits == 0 || text[digits] != '\0' || value <= 0) return 0;
    return value;
}

static void bridge_load_config(void)
{
    char port_text[12];
    DWORD n = GetEnvironmentVariableA("VOXDECK_SPEECH_PORT", port_text, (DWORD)sizeof(port_text));
    if (n > 0 && n < sizeof(port_text)) {
        int port = bridge_parse_port(port_text);
        if (port > 0) g_bridge_port = port;
    }
    n = GetEnvironmentVariableA("VOXDECK_SPEECH_TOKEN", g_bridge_token, (DWORD)sizeof(g_bridge_token));
    if (n == 0 || n >= sizeof(g_bridge_token)) g_bridge_token[0] = '\0';
}

static int bridge_resolve_ws2(void)
{
    if (g_p_WSAStartup != NULL) return 1;
    HMODULE mod = LoadLibraryA("ws2_32.dll");
    if (mod == NULL) return 0;
    g_p_WSAStartup = (bridge_WSAStartup_fn)(void *)GetProcAddress(mod, "WSAStartup");
    g_p_WSACleanup = (bridge_WSACleanup_fn)(void *)GetProcAddress(mod, "WSACleanup");
    g_p_WSAGetLastError = (bridge_WSAGetLastError_fn)(void *)GetProcAddress(mod, "WSAGetLastError");
    g_p_socket = (bridge_socket_fn)(void *)GetProcAddress(mod, "socket");
    g_p_setsockopt = (bridge_setsockopt_fn)(void *)GetProcAddress(mod, "setsockopt");
    g_p_connect = (bridge_connect_fn)(void *)GetProcAddress(mod, "connect");
    g_p_send = (bridge_send_fn)(void *)GetProcAddress(mod, "send");
    g_p_closesocket = (bridge_closesocket_fn)(void *)GetProcAddress(mod, "closesocket");
    if (g_p_WSAStartup == NULL || g_p_socket == NULL || g_p_setsockopt == NULL ||
        g_p_connect == NULL || g_p_send == NULL || g_p_closesocket == NULL) {
        return 0;
    }
    g_bridge_ws2 = mod;
    return 1;
}

static void bridge_close_socket_locked(void)
{
    if (g_bridge_sock != BRIDGE_INVALID_SOCKET && g_p_closesocket != NULL) {
        g_p_closesocket(g_bridge_sock);
        g_bridge_sock = BRIDGE_INVALID_SOCKET;
    }
}

static volatile LONG g_logged_ws2_fail;
static volatile LONG g_logged_wsa_fail;
static volatile LONG g_logged_socket_fail;
static volatile LONG g_logged_connect_fail;
static volatile LONG g_logged_connect_ok;
static volatile LONG g_logged_send_fail;

static int bridge_ensure_connected_locked(void)
{
    if (!g_bridge_wsa_init) {
        if (!bridge_resolve_ws2()) {
            bridge_log_once(&g_logged_ws2_fail, "bridge: LoadLibrary(ws2_32) failed\n");
            return 0;
        }
        struct { ULONGLONG align; unsigned char data[512]; } wsa;
        memset(&wsa, 0, sizeof(wsa));
        int wsa_rc = g_p_WSAStartup(0x0202, wsa.data);
        if (wsa_rc != 0) {
            if (InterlockedCompareExchange(&g_logged_wsa_fail, 1, 0) == 0)
                bridge_log_code("bridge: WSAStartup failed rc=", (unsigned long)wsa_rc, NULL, 0);
            return 0;
        }
        g_bridge_wsa_init = 1;
        bridge_load_config();
    }
    if (g_bridge_sock != BRIDGE_INVALID_SOCKET) return 1;

    bridge_socket_t s = g_p_socket(2 /* AF_INET */, 1 /* SOCK_STREAM */, 6 /* IPPROTO_TCP */);
    if (s == BRIDGE_INVALID_SOCKET) {
        if (InterlockedCompareExchange(&g_logged_socket_fail, 1, 0) == 0)
            bridge_log_code("bridge: socket failed err=", bridge_last_error(), NULL, 0);
        return 0;
    }

    int nodelay = 1;
    DWORD timeout = BRIDGE_SOCKET_TIMEOUT_MS;
    g_p_setsockopt(s, 6 /* IPPROTO_TCP */, 1 /* TCP_NODELAY */, (const char *)&nodelay, sizeof(nodelay));
    g_p_setsockopt(s, 0xffff /* SOL_SOCKET */, 0x1005 /* SO_SNDTIMEO */, (const char *)&timeout, sizeof(timeout));
    g_p_setsockopt(s, 0xffff /* SOL_SOCKET */, 0x1006 /* SO_RCVTIMEO */, (const char *)&timeout, sizeof(timeout));

    struct bridge_sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = 2; /* AF_INET */
    addr.sin_port = (unsigned short)((g_bridge_port >> 8) | ((g_bridge_port & 0xff) << 8));
    addr.sin_addr = 0x0100007fUL; /* 127.0.0.1 in network byte order on little-endian */

    if (g_p_connect(s, &addr, (int)sizeof(addr)) != 0) {
        if (InterlockedCompareExchange(&g_logged_connect_fail, 1, 0) == 0)
            bridge_log_code("bridge: connect failed port=", (unsigned long)g_bridge_port,
                            " err=", bridge_last_error());
        g_p_closesocket(s);
        return 0;
    }
    g_bridge_sock = s;
    if (InterlockedCompareExchange(&g_logged_connect_ok, 1, 0) == 0)
        bridge_log_code("bridge: connect ok port=", (unsigned long)g_bridge_port, NULL, 0);
    return 1;
}

static int bridge_send_line(const char *line, int len)
{
    bridge_init_lock();
    EnterCriticalSection(&g_bridge_lock);
    int ok = 0;
    for (int attempt = 0; attempt < 2; ++attempt) {
        if (!bridge_ensure_connected_locked()) break;
        int total = 0;
        int sent_ok = 1;
        while (total < len) {
            int sent = g_p_send(g_bridge_sock, line + total, len - total, 0);
            if (sent <= 0) {
                sent_ok = 0;
                break;
            }
            total += sent;
        }
        if (sent_ok) {
            ok = 1;
            break;
        }
        if (InterlockedCompareExchange(&g_logged_send_fail, 1, 0) == 0)
            bridge_log_code("bridge: send failed err=", bridge_last_error(), NULL, 0);
        bridge_close_socket_locked();
    }
    LeaveCriticalSection(&g_bridge_lock);
    return ok;
}

typedef struct bridge_buf {
    char *data;
    int cap;
    int len;
    int ok;
} bridge_buf;

static void bridge_buf_init(bridge_buf *b, char *data, int cap)
{
    b->data = data;
    b->cap = cap;
    b->len = 0;
    b->ok = 1;
}

static void bridge_buf_char(bridge_buf *b, char c)
{
    if (!b->ok || b->len + 1 >= b->cap) {
        b->ok = 0;
        return;
    }
    b->data[b->len++] = c;
}

static void bridge_buf_text(bridge_buf *b, const char *text)
{
    while (*text != '\0') bridge_buf_char(b, *text++);
}

static void bridge_buf_hex2(bridge_buf *b, unsigned int value)
{
    static const char hex[] = "0123456789abcdef";
    bridge_buf_char(b, hex[(value >> 4) & 0xf]);
    bridge_buf_char(b, hex[value & 0xf]);
}

static wchar_t *bridge_wcsnlen_ptr(const wchar_t *text, size_t max)
{
    size_t i = 0;
    while (i < max && text[i] != 0) ++i;
    return (wchar_t *)text + i;
}

static char *bridge_build_json(const char *op, const wchar_t *wtext, int include_interrupt,
                               int interrupt, int *out_len)
{
    char *utf8 = NULL;
    int utf8_len = 0;

    if (wtext != NULL) {
        size_t wlen = (size_t)(bridge_wcsnlen_ptr(wtext, BRIDGE_MAX_WCHAR_LEN + 1) - wtext);
        if (wlen > BRIDGE_MAX_WCHAR_LEN) return NULL;
        if (wlen > 0) {
            int n = WideCharToMultiByte(BRIDGE_CP_UTF8, 0, wtext, (int)wlen, NULL, 0, NULL, NULL);
            if (n <= 0) return NULL;
            HANDLE heap = GetProcessHeap();
            utf8 = (char *)HeapAlloc(heap, 0, (SIZE_T)n + 1);
            if (utf8 == NULL) return NULL;
            if (WideCharToMultiByte(BRIDGE_CP_UTF8, 0, wtext, (int)wlen, utf8, n, NULL, NULL) <= 0) {
                HeapFree(heap, 0, utf8);
                return NULL;
            }
            utf8[n] = '\0';
            utf8_len = n;
        }
    }

    SIZE_T cap = (SIZE_T)utf8_len * 6 + 384;
    HANDLE heap = GetProcessHeap();
    char *out = (char *)HeapAlloc(heap, 0, cap);
    if (out == NULL) {
        if (utf8 != NULL) HeapFree(heap, 0, utf8);
        return NULL;
    }

    bridge_buf b;
    bridge_buf_init(&b, out, (int)cap);
    bridge_buf_text(&b, "{\"op\":\"");
    bridge_buf_text(&b, op);
    bridge_buf_text(&b, "\",\"source\":\"");
    bridge_buf_text(&b, VOXDECK_BRIDGE_SOURCE);
    bridge_buf_char(&b, '"');
    if (g_bridge_token[0] != '\0') {
        bridge_buf_text(&b, ",\"token\":\"");
        for (int i = 0; g_bridge_token[i] != '\0'; ++i) {
            unsigned char c = (unsigned char)g_bridge_token[i];
            if (c == '"' || c == '\\') {
                bridge_buf_char(&b, '\\');
                bridge_buf_char(&b, (char)c);
            } else if (c < 0x20) {
                bridge_buf_text(&b, "\\u00");
                bridge_buf_hex2(&b, c);
            } else {
                bridge_buf_char(&b, (char)c);
            }
        }
        bridge_buf_char(&b, '"');
    }
    if (include_interrupt) {
        bridge_buf_text(&b, interrupt ? ",\"interrupt\":true" : ",\"interrupt\":false");
    }
    if (wtext != NULL) {
        bridge_buf_text(&b, ",\"text\":\"");
        for (int i = 0; i < utf8_len; ++i) {
            unsigned char c = (unsigned char)utf8[i];
            if (c == '"' || c == '\\') {
                bridge_buf_char(&b, '\\');
                bridge_buf_char(&b, (char)c);
            } else if (c == '\b') {
                bridge_buf_text(&b, "\\b");
            } else if (c == '\f') {
                bridge_buf_text(&b, "\\f");
            } else if (c == '\n') {
                bridge_buf_text(&b, "\\n");
            } else if (c == '\r') {
                bridge_buf_text(&b, "\\r");
            } else if (c == '\t') {
                bridge_buf_text(&b, "\\t");
            } else if (c < 0x20) {
                bridge_buf_text(&b, "\\u00");
                bridge_buf_hex2(&b, c);
            } else {
                bridge_buf_char(&b, (char)c);
            }
        }
        bridge_buf_char(&b, '"');
    }
    bridge_buf_text(&b, "}\n");
    if (b.ok) bridge_buf_char(&b, '\0');
    if (!b.ok) {
        HeapFree(heap, 0, out);
        if (utf8 != NULL) HeapFree(heap, 0, utf8);
        return NULL;
    }
    if (utf8 != NULL) HeapFree(heap, 0, utf8);
    if (out_len != NULL) *out_len = b.len - 1;
    return out;
}

static int bridge_send_json(const char *op, const wchar_t *wtext, int include_interrupt, int interrupt)
{
    int len = 0;
    char *msg = bridge_build_json(op, wtext, include_interrupt, interrupt, &len);
    if (msg == NULL) return 0;
    int ok = bridge_send_line(msg, len);
    HeapFree(GetProcessHeap(), 0, msg);
    return ok;
}

#endif /* VOXDECK_BRIDGE_CORE_H */
