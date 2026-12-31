// SPDX-License-Identifier: LGPL-2.1-or-later
/*
 * VoxDeck Android Wine Access Helper (Pure Win64 PE)
 *
 * Derived from storm/wine-access (LGPL-2.1-or-later), adapted to run as a
 * standalone pure Windows PE executable inside Winlator/GameNative Wine
 * containers and forward UIA notifications, native menus, Edit/Scintilla
 * actions, and Win32 standard control events over localhost TCP JSON-lines
 * (127.0.0.1:VOXDECK_SPEECH_PORT) to VoxDeck's Android Speech Bridge.
 */

#define WIN32_LEAN_AND_MEAN
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <commctrl.h>
#include <oleacc.h>
#include <shellapi.h>

#include "bootstrapper_controls.h"
#include "bootstrapper_hook.h"
#include "control_class.h"
#include "edit_hook.h"
#include "foreground_hooks.h"
#include "hook_exclusions.h"
#include "menu_bridge.h"

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <algorithm>
#include <deque>
#include <string>
#include <vector>

namespace {

constexpr int DEFAULT_PORT = 3458;
constexpr DWORD SOCKET_TIMEOUT_MS = 250;
constexpr UINT_PTR POLL_TIMER_ID = 1;
constexpr UINT POLL_INTERVAL_MS = 100;
constexpr LONG_PTR PROGRESS_STYLE_MARQUEE = 0x8;
#ifndef PBM_GETRANGE
#define PBM_GETRANGE (WM_USER + 7)
#endif
#ifndef PBM_GETPOS
#define PBM_GETPOS (WM_USER + 8)
#endif

CRITICAL_SECTION g_netLock;
SOCKET g_sock = INVALID_SOCKET;
int g_port = DEFAULT_PORT;
char g_token[128] = {};
// true (default): progress message mode=both, so the app plays the rising beep and speaks
// "Progress: N percent" together, like NVDA.
// false: progress message mode=beep, so the app plays only the rising beep
// (VOXDECK_SPEECH_PROGRESS=beep).
bool g_speakProgress = true;

WineAccessHookExclusions g_exclusions{};
std::deque<WineAccessMenuEvent> g_menuEvents;
std::deque<WineAccessTextEvent> g_textEvents;
std::deque<WineAccessNotificationEvent> g_notificationEvents;

HWND g_bridgeWindow = nullptr;
HDESK g_sessionDesktop = nullptr;
std::string g_lastMenuKey;
ULONGLONG g_lastMenuOwner = 0;
std::string g_lastFocusKey;
HWND g_lastForegroundWindow = nullptr;
std::string g_lastForegroundTitle;
HWND g_lastListBox = nullptr;
int g_lastListBoxIdx = -1;
HWND g_lastCombo = nullptr;
std::string g_lastComboVal;

// Battle.net setup ("Blizzard Bootstrapper") draws its wizard in one window
// and only exposes it through UI Automation. A worker reads the focused
// control; the in-process hook copies checkbox state, which Wine's UIA
// client cannot query across processes.
BootstrapperControlReader g_bootstrapperReader;
WineAccessBootstrapperState g_bootstrapperState{};
HWND g_lastBootstrapperWindow = nullptr;
std::string g_lastBootstrapperIdentity;
std::string g_lastBootstrapperName;
std::string g_lastBootstrapperValue;
std::string g_lastBootstrapperStates;

// Programs whose UI threads never receive the native menu/input hooks.
// The Battle.net launcher is a Chromium (CEF) app: the hooks have nothing to
// read there, and loading them into it only adds risk. The setup wizard is
// not listed because reading it needs the hooks.
const wchar_t *const DEFAULT_HOOK_EXCLUSIONS[] = {
    L"Battle.net.exe",
    L"Battle.net Launcher.exe",
};

struct ControlDesc {
    std::string name;
    std::string role;
    std::string value;
    std::string states;
    std::string description;
    int pos = 0;
    int count = 0;
};

void load_bridge_config() {
    char buf[128] = {};
    DWORD n = GetEnvironmentVariableA("VOXDECK_SPEECH_PORT", buf, sizeof(buf));
    if (n > 0 && n < sizeof(buf)) {
        int p = std::atoi(buf);
        if (p > 0 && p <= 65535) g_port = p;
    }
    n = GetEnvironmentVariableA("VOXDECK_SPEECH_TOKEN", g_token, sizeof(g_token));
    if (n == 0 || n >= sizeof(g_token)) g_token[0] = '\0';
    n = GetEnvironmentVariableA("VOXDECK_SPEECH_PROGRESS", buf, sizeof(buf));
    g_speakProgress = true;
    if (n > 0 && n < sizeof(buf) &&
        (lstrcmpiA(buf, "beep") == 0 || lstrcmpiA(buf, "off") == 0 ||
         lstrcmpiA(buf, "0") == 0 || lstrcmpiA(buf, "false") == 0)) {
        g_speakProgress = false;
    }
}

void close_socket_locked() {
    if (g_sock != INVALID_SOCKET) {
        closesocket(g_sock);
        g_sock = INVALID_SOCKET;
    }
}

bool ensure_connected_locked() {
    if (g_sock != INVALID_SOCKET) return true;
    SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (s == INVALID_SOCKET) return false;
    int nodelay = 1;
    setsockopt(s, IPPROTO_TCP, TCP_NODELAY, reinterpret_cast<const char *>(&nodelay), sizeof(nodelay));
    DWORD timeout = SOCKET_TIMEOUT_MS;
    setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, reinterpret_cast<const char *>(&timeout), sizeof(timeout));
    setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, reinterpret_cast<const char *>(&timeout), sizeof(timeout));

    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(static_cast<unsigned short>(g_port));
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (connect(s, reinterpret_cast<sockaddr *>(&addr), sizeof(addr)) != 0) {
        closesocket(s);
        return false;
    }
    g_sock = s;
    return true;
}

void send_json_line(const std::string &line) {
    EnterCriticalSection(&g_netLock);
    for (int attempt = 0; attempt < 2; ++attempt) {
        if (!ensure_connected_locked()) break;
        const char *ptr = line.c_str();
        int rem = static_cast<int>(line.size());
        bool ok = true;
        while (rem > 0) {
            int sent = send(g_sock, ptr, rem, 0);
            if (sent <= 0) {
                ok = false;
                break;
            }
            ptr += sent;
            rem -= sent;
        }
        if (ok) break;
        close_socket_locked();
    }
    LeaveCriticalSection(&g_netLock);
}

std::string to_utf8(const wchar_t *wstr) {
    if (!wstr || !*wstr) return {};
    int len = WideCharToMultiByte(CP_UTF8, 0, wstr, -1, nullptr, 0, nullptr, nullptr);
    if (len <= 1) return {};
    std::string out(static_cast<size_t>(len - 1), '\0');
    WideCharToMultiByte(CP_UTF8, 0, wstr, -1, out.data(), len - 1, nullptr, nullptr);
    return out;
}

std::string json_escape(const std::string &s) {
    std::string out;
    out.reserve(s.size() + 16);
    for (unsigned char c : s) {
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char hex[8];
                    std::snprintf(hex, sizeof(hex), "\\u%04x", static_cast<unsigned int>(c));
                    out += hex;
                } else {
                    out.push_back(static_cast<char>(c));
                }
        }
    }
    return out;
}

void send_speak(const char *source, const std::string &text, bool interrupt) {
    if (text.empty()) return;
    std::string msg = "{\"op\":\"speak\",\"source\":\"";
    msg += source;
    msg += "\"";
    if (g_token[0] != '\0') {
        msg += ",\"token\":\"";
        msg += json_escape(g_token);
        msg += "\"";
    }
    msg += ",\"interrupt\":";
    msg += interrupt ? "true" : "false";
    msg += ",\"text\":\"";
    msg += json_escape(text);
    msg += "\"}\n";
    send_json_line(msg);
}

void send_progress(const char *source, int percent, const char *mode) {
    std::string msg = "{\"op\":\"progress\",\"source\":\"";
    msg += source;
    msg += "\"";
    if (g_token[0] != '\0') {
        msg += ",\"token\":\"";
        msg += json_escape(g_token);
        msg += "\"";
    }
    msg += ",\"percent\":" + std::to_string(percent);
    if (mode && mode[0] != '\0') {
        msg += ",\"mode\":\"";
        msg += mode;
        msg += "\"";
    }
    msg += "}\n";
    send_json_line(msg);
}

void send_cancel(const char *source) {
    std::string msg = "{\"op\":\"cancel\",\"source\":\"";
    msg += source;
    msg += "\"";
    if (g_token[0] != '\0') {
        msg += ",\"token\":\"";
        msg += json_escape(g_token);
        msg += "\"";
    }
    msg += "}\n";
    send_json_line(msg);
}

void send_control_event(const char *type, const ControlDesc &c) {
    if (c.name.empty() && c.role.empty() && c.value.empty() && c.description.empty()) return;
    std::string msg = "{\"op\":\"event\",\"source\":\"wine-access\",\"type\":\"";
    msg += type;
    msg += "\"";
    if (g_token[0] != '\0') {
        msg += ",\"token\":\"";
        msg += json_escape(g_token);
        msg += "\"";
    }
    if (!c.name.empty()) msg += ",\"name\":\"" + json_escape(c.name) + "\"";
    if (!c.role.empty()) msg += ",\"role\":\"" + json_escape(c.role) + "\"";
    if (!c.value.empty()) msg += ",\"value\":\"" + json_escape(c.value) + "\"";
    if (!c.states.empty()) msg += ",\"states\":\"" + json_escape(c.states) + "\"";
    if (!c.description.empty()) msg += ",\"description\":\"" + json_escape(c.description) + "\"";
    if (c.pos > 0) msg += ",\"pos\":" + std::to_string(c.pos);
    if (c.count > 0) msg += ",\"count\":" + std::to_string(c.count);
    msg += "}\n";
    send_json_line(msg);
}

void strip_mnemonics(wchar_t *text) {
    wchar_t *out = text;
    for (wchar_t *in = text; *in != L'\0'; ++in) {
        if (*in == L'&') {
            if (in[1] != L'&') continue;
            ++in;
        }
        *out++ = *in;
    }
    *out = L'\0';
}

void trim_label(wchar_t *text) {
    int len = lstrlenW(text);
    if (len > 0 && text[len - 1] == L':') text[len - 1] = L'\0';
}

bool read_progress_bar(HWND window, bool &marquee, int &percent) {
    marquee = false;
    percent = 0;
    const LONG_PTR style = GetWindowLongPtrW(window, GWL_STYLE);
    if (style & PROGRESS_STYLE_MARQUEE) {
        marquee = true;
        return true;
    }
    DWORD_PTR low = 0, high = 0, pos = 0;
    // PBM_GETRANGE: wParam TRUE returns the low limit, FALSE the high limit.
    if (!SendMessageTimeoutW(window, PBM_GETRANGE, 1, 0, SMTO_ABORTIFHUNG, 150, &low) ||
        !SendMessageTimeoutW(window, PBM_GETRANGE, 0, 0, SMTO_ABORTIFHUNG, 150, &high) ||
        !SendMessageTimeoutW(window, PBM_GETPOS, 0, 0, SMTO_ABORTIFHUNG, 150, &pos)) {
        return false;
    }
    const long lo = static_cast<long>(static_cast<LONG_PTR>(low));
    const long hi = static_cast<long>(static_cast<LONG_PTR>(high));
    long value = static_cast<long>(static_cast<LONG_PTR>(pos));
    if (hi <= lo) return false;
    if (value < lo) value = lo;
    if (value > hi) value = hi;
    percent = static_cast<int>((value - lo) * 100 / (hi - lo));
    return true;
}

bool get_control_text(HWND window, wchar_t *text, int capacity) {
    DWORD_PTR res = 0;
    text[0] = L'\0';
    if (!SendMessageTimeoutW(window, WM_GETTEXT, capacity, reinterpret_cast<LPARAM>(text),
                             SMTO_ABORTIFHUNG, 150, &res)) {
        return false;
    }
    wchar_t cls[128] = {};
    if (GetClassNameW(window, cls, 128) &&
        (wine_access_class_matches(cls, L"Button") ||
         (wine_access_class_matches(cls, L"Static") && !(GetWindowLongPtrW(window, GWL_STYLE) & SS_NOPREFIX)))) {
        strip_mnemonics(text);
    }
    return text[0] != L'\0';
}

void find_control_label(HWND window, wchar_t *text, int capacity) {
    text[0] = L'\0';
    wchar_t cls[64] = {};
    HWND prev = window;
    for (int hop = 0; hop < 3; ++hop) {
        prev = GetWindow(prev, GW_HWNDPREV);
        if (!prev || !GetClassNameW(prev, cls, 64)) return;
        if (!wine_access_class_matches(cls, L"Static") && !wine_access_class_matches(cls, L"Button")) continue;
        if (get_control_text(prev, text, capacity)) trim_label(text);
        return;
    }
}

ControlDesc describe_control(HWND window) {
    ControlDesc c;
    wchar_t cls[64] = {};
    wchar_t text[512] = {};
    wchar_t label[256] = {};
    if (!GetClassNameW(window, cls, 64)) return c;

    const LONG_PTR style = GetWindowLongPtrW(window, GWL_STYLE);
    const bool isEdit = wine_access_class_matches(cls, L"Edit") ||
                        wine_access_class_matches(cls, L"RICHEDIT50W") ||
                        wine_access_class_matches(cls, L"RichEdit20W") ||
                        wine_access_class_matches(cls, L"RichEdit20A");
    if (!isEdit || !(style & ES_PASSWORD)) {
        get_control_text(window, text, 512);
    }

    if (wine_access_class_matches(cls, L"Button")) {
        c.name = to_utf8(text);
        DWORD_PTR checked = 0;
        switch (style & BS_TYPEMASK) {
            case BS_CHECKBOX:
            case BS_AUTOCHECKBOX:
            case BS_3STATE:
            case BS_AUTO3STATE:
                c.role = "check box";
                SendMessageTimeoutW(window, BM_GETCHECK, 0, 0, SMTO_ABORTIFHUNG, 150, &checked);
                c.states = checked == BST_CHECKED ? "checked" :
                           checked == BST_INDETERMINATE ? "half checked" : "not checked";
                break;
            case BS_RADIOBUTTON:
            case BS_AUTORADIOBUTTON:
                c.role = "radio button";
                SendMessageTimeoutW(window, BM_GETCHECK, 0, 0, SMTO_ABORTIFHUNG, 150, &checked);
                c.states = checked == BST_CHECKED ? "checked" : "not checked";
                break;
            case BS_GROUPBOX:
                c.role = "grouping";
                break;
            default:
                c.role = "button";
                break;
        }
        return c;
    }

    if (isEdit) {
        find_control_label(window, label, 256);
        c.name = to_utf8(label);
        c.role = (style & ES_READONLY) ? "read only edit" : "edit";
        if (style & ES_PASSWORD) {
            c.description = "password";
        } else {
            c.value = to_utf8(text);
        }
        return c;
    }

    if (wine_access_class_matches(cls, L"ComboBox") || wine_access_class_matches(cls, L"ComboBoxEx32")) {
        find_control_label(window, label, 256);
        c.name = to_utf8(label);
        c.role = "combo box";
        c.value = to_utf8(text);
        g_lastCombo = window;
        g_lastComboVal = c.value;
        return c;
    }

    if (wine_access_class_matches(cls, L"ListBox") || wine_access_class_matches(cls, L"ComboLBox")) {
        find_control_label(window, label, 256);
        c.name = to_utf8(label);
        c.role = "list";
        DWORD_PTR sel = static_cast<DWORD_PTR>(-1);
        DWORD_PTR cnt = 0;
        SendMessageTimeoutW(window, LB_GETCOUNT, 0, 0, SMTO_ABORTIFHUNG, 150, &cnt);
        SendMessageTimeoutW(window, LB_GETCURSEL, 0, 0, SMTO_ABORTIFHUNG, 150, &sel);
        if (static_cast<LONG_PTR>(sel) >= 0) {
            DWORD_PTR len = 0;
            SendMessageTimeoutW(window, LB_GETTEXTLEN, sel, 0, SMTO_ABORTIFHUNG, 150, &len);
            if (len < 512 &&
                SendMessageTimeoutW(window, LB_GETTEXT, sel, reinterpret_cast<LPARAM>(text),
                                    SMTO_ABORTIFHUNG, 150, &len)) {
                c.value = to_utf8(text);
            }
            c.pos = static_cast<int>(sel) + 1;
        }
        if (static_cast<LONG_PTR>(cnt) > 0) c.count = static_cast<int>(cnt);
        g_lastListBox = window;
        g_lastListBoxIdx = static_cast<int>(sel);
        return c;
    }

    if (wine_access_class_matches(cls, L"msctls_trackbar32")) {
        find_control_label(window, label, 256);
        c.name = to_utf8(label);
        c.role = "slider";
        DWORD_PTR pos = 0;
        SendMessageTimeoutW(window, TBM_GETPOS, 0, 0, SMTO_ABORTIFHUNG, 150, &pos);
        c.value = std::to_string(static_cast<LONG>(pos));
        return c;
    }

    if (wine_access_class_matches(cls, L"msctls_progress32")) {
        find_control_label(window, label, 256);
        c.name = to_utf8(label);
        c.role = "progress bar";
        bool marquee = false;
        int percent = 0;
        if (read_progress_bar(window, marquee, percent)) {
            c.value = marquee ? "busy" : std::to_string(percent) + " percent";
        }
        return c;
    }

    if (wine_access_class_matches(cls, L"Static")) {
        c.name = to_utf8(text);
        c.role = "static text";
        return c;
    }

    c.name = to_utf8(text);
    return c;
}

void present_focus_window(HWND window, const char *type) {
    if (!window || !IsWindowVisible(window)) return;
    // Its title is spoken on foreground; its controls come from UIA below.
    if (is_bootstrapper_window(window)) return;
    HWND fg = wine_access_foreground_window();
    if (!fg || GetAncestor(window, GA_ROOT) != GetAncestor(fg, GA_ROOT)) return;

    if (GetPropW(window, EDIT_STATE_PROPERTY)) {
        PostMessageW(window, RegisterWindowMessageW(EDIT_FOCUS_MESSAGE), 0, 0);
        return;
    }

    ControlDesc c = describe_control(window);
    std::string key = std::to_string(reinterpret_cast<uintptr_t>(window)) + "|" +
                      c.name + "|" + c.role + "|" + c.value + "|" + c.states + "|" + std::to_string(c.pos);
    if (key == g_lastFocusKey) return;
    g_lastFocusKey = key;
    send_control_event(type, c);
}

void handle_menu_event(const WineAccessMenuEvent &ev) {
    HWND owner = reinterpret_cast<HWND>(static_cast<UINT_PTR>(ev.owner));
    if (!owner) return;
    if (ev.flags & WINE_ACCESS_MENU_CLOSED) {
        if (!g_lastMenuKey.empty() && ev.owner == g_lastMenuOwner) {
            g_lastMenuKey.clear();
            g_lastMenuOwner = 0;
            g_lastFocusKey.clear();
            GUITHREADINFO info{};
            info.cbSize = sizeof(info);
            if (owner == GetAncestor(wine_access_foreground_window(), GA_ROOT) &&
                GetGUIThreadInfo(GetWindowThreadProcessId(owner, nullptr), &info) &&
                info.hwndFocus) {
                present_focus_window(info.hwndFocus, "focus");
            }
        }
        return;
    }
    if (owner != GetAncestor(wine_access_foreground_window(), GA_ROOT)) return;

    ControlDesc c;
    c.name = to_utf8(ev.name);
    c.role = (ev.flags & WINE_ACCESS_MENU_SUBMENU) ? "submenu" : "menu item";
    c.value = to_utf8(ev.shortcut);
    if (ev.flags & WINE_ACCESS_MENU_CHECKED) c.states = "checked";
    if (ev.flags & WINE_ACCESS_MENU_DISABLED) {
        if (!c.states.empty()) c.states += ", ";
        c.states += "unavailable";
    }
    std::string key = std::to_string(ev.owner) + ":" + std::to_string(ev.menu) + ":" +
                      std::to_string(ev.item) + ":" + c.name + ":" + c.states;
    if (key == g_lastMenuKey) return;
    g_lastMenuKey = key;
    g_lastMenuOwner = ev.owner;
    send_control_event("menu", c);
}

void handle_text_event(const WineAccessTextEvent &ev) {
    HWND owner = reinterpret_cast<HWND>(static_cast<UINT_PTR>(ev.owner));
    HWND control = reinterpret_cast<HWND>(static_cast<UINT_PTR>(ev.control));
    GUITHREADINFO info{};
    info.cbSize = sizeof(info);
    if (!owner || owner != GetAncestor(wine_access_foreground_window(), GA_ROOT) ||
        !GetGUIThreadInfo(GetWindowThreadProcessId(owner, nullptr), &info) ||
        info.hwndFocus != control) {
        return;
    }
    const bool scintilla = (ev.flags & WINE_ACCESS_TEXT_SCINTILLA) != 0;
    const bool readOnly = scintilla ? ((ev.flags & WINE_ACCESS_TEXT_READONLY) != 0)
                                    : ((GetWindowLongPtrW(control, GWL_STYLE) & ES_READONLY) != 0);
    if (!scintilla && (GetWindowLongPtrW(control, GWL_STYLE) & ES_PASSWORD) &&
        ev.kind != WINE_ACCESS_TEXT_PASSWORD) {
        return;
    }

    if (ev.kind == WINE_ACCESS_TEXT_PASSWORD) {
        wchar_t label[256] = {};
        find_control_label(control, label, 256);
        ControlDesc c;
        c.name = to_utf8(label);
        c.role = "edit";
        c.description = "password";
        send_control_event("focus", c);
        return;
    }

    std::string text = to_utf8(ev.text);
    if (ev.kind == WINE_ACCESS_TEXT_FOCUS) {
        wchar_t label[256] = {};
        find_control_label(control, label, 256);
        ControlDesc c;
        c.name = to_utf8(label);
        c.role = readOnly ? "read only edit" : "edit";
        c.value = text.empty() ? "blank" : text;
        send_control_event("focus", c);
        return;
    }

    if (text == " ") text = "space";
    else if (text == "\t") text = "tab";
    else if (text == "\r" || text == "\n" || text == "\r\n") text = "new line";
    else if (text.empty()) text = "blank";

    if (ev.kind == WINE_ACCESS_TEXT_SELECTED) text += " selected";
    else if (ev.kind == WINE_ACCESS_TEXT_UNSELECTED) text += " unselected";
    else if (ev.kind == WINE_ACCESS_TEXT_DELETED) text += " deleted";

    send_speak("edit", text, true);
}

void handle_notification_event(const WineAccessNotificationEvent &ev) {
    DWORD fgPid = 0;
    GetWindowThreadProcessId(wine_access_foreground_window(), &fgPid);
    if (fgPid != 0 && ev.process != fgPid) return;
    // NotificationProcessing_ImportantAll (0) and ImportantMostRecent (1) interrupt speech.
    const bool important = (ev.processing == 0 || ev.processing == 1);
    std::string text = to_utf8(ev.text);
    if (text.empty()) {
        if (important) send_cancel("uia");
        return;
    }
    send_speak("uia", text, important);
}

std::string bootstrapper_checkbox_state(UINT state) {
    if (state == 1) return "checked";        // ToggleState_On
    if (state == 2) return "half checked";   // ToggleState_Indeterminate
    return "not checked";
}

void poll_bootstrapper(HWND fg, HWND focus) {
    HWND bootstrapper = (fg && focus == fg && is_bootstrapper_window(fg)) ? fg : nullptr;
    g_bootstrapperReader.observe(bootstrapper);
    if (bootstrapper != g_lastBootstrapperWindow) {
        g_bootstrapperState = {};
        g_lastBootstrapperWindow = bootstrapper;
        g_lastBootstrapperIdentity.clear();
        g_lastBootstrapperName.clear();
        g_lastBootstrapperValue.clear();
        g_lastBootstrapperStates.clear();
    }
    if (!bootstrapper) return;

    // Ask the hook in the wizard's UI thread to copy the focused checkbox
    // state, once it has attached to this reader. One request at a time.
    if (GetPropW(bootstrapper, BOOTSTRAPPER_STATE_READY) == reinterpret_cast<HANDLE>(g_bridgeWindow) &&
        !GetPropW(bootstrapper, BOOTSTRAPPER_STATE_PENDING) &&
        SetPropW(bootstrapper, BOOTSTRAPPER_STATE_PENDING, reinterpret_cast<HANDLE>(1))) {
        if (!PostMessageW(bootstrapper, RegisterWindowMessageW(BOOTSTRAPPER_STATE_MESSAGE), 0, 0)) {
            RemovePropW(bootstrapper, BOOTSTRAPPER_STATE_PENDING);
        }
    }

    BootstrapperControl result;
    if (!g_bootstrapperReader.take(result) || !result.available || result.window != bootstrapper ||
        GetTickCount64() > result.deadline + 1000) {
        return;
    }
    DWORD pid = 0;
    const DWORD tid = GetWindowThreadProcessId(bootstrapper, &pid);
    if (tid != result.thread || pid != result.process) return;

    std::string states = result.states;
    if (result.role == "check box" &&
        g_bootstrapperState.owner == static_cast<ULONGLONG>(reinterpret_cast<UINT_PTR>(bootstrapper)) &&
        GetTickCount64() - g_bootstrapperState.tick < 2000 &&
        to_utf8(g_bootstrapperState.name) == result.name &&
        states.find("checked") == std::string::npos) {
        if (!states.empty()) states += ", ";
        states += bootstrapper_checkbox_state(g_bootstrapperState.state);
        if ((g_bootstrapperState.flags & WINE_ACCESS_BOOTSTRAPPER_DISABLED) &&
            states.find("unavailable") == std::string::npos) {
            states += ", unavailable";
        }
    }

    ControlDesc c;
    const char *type = "focus";
    if (result.identity != g_lastBootstrapperIdentity || result.name != g_lastBootstrapperName) {
        c.name = result.name;
        c.role = result.role;
        c.value = result.value;
        c.states = states;
    } else if (result.value != g_lastBootstrapperValue) {
        type = "value";
        c.value = result.value;
    } else if (states != g_lastBootstrapperStates) {
        type = "state";
        c.states = states;
    } else {
        return;
    }
    g_lastBootstrapperIdentity = result.identity;
    g_lastBootstrapperName = result.name;
    g_lastBootstrapperValue = result.value;
    g_lastBootstrapperStates = states;
    send_control_event(type, c);
}

// Inno Setup's wizard draws its own Delphi controls, which Wine exposes as child windows:
// TWizardForm (the form), TNewStaticText (labels) and TNewProgressBar (comctl32 progress bar).
// Labels and progress bars never receive focus, so the focus reader alone misses them.
constexpr int INNO_LABEL_LIMIT = 64;

struct InnoLabel {
    HWND window = nullptr;
    std::string text;
    LONG top = 0;
    LONG left = 0;
};

struct InnoSnapshot {
    std::vector<InnoLabel> labels;
    HWND progressBar = nullptr;
    HWND checkList = nullptr;
};

struct InnoCollect {
    InnoLabel labels[INNO_LABEL_LIMIT];
    int labelCount = 0;
    HWND progressBar = nullptr;
    HWND checkList = nullptr;
};

InnoSnapshot g_innoAnnounced{};
std::string g_innoAnnouncedSignature;
std::string g_innoPendingSignature;
int g_innoPendingCount = 0;
HWND g_innoWindow = nullptr;
HWND g_innoProgressBar = nullptr;
int g_innoAnnouncedPercent = -1;
bool g_innoMarqueeAnnounced = false;
ULONGLONG g_innoLastLabelTick = 0;
ULONGLONG g_innoLastProgressTick = 0;

std::string normalize_spoken_text(const wchar_t *text) {
    const std::string utf8 = to_utf8(text);
    std::string out;
    out.reserve(utf8.size());
    bool pendingSpace = false;
    for (unsigned char ch : utf8) {
        if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
            if (!out.empty()) pendingSpace = true;
            continue;
        }
        if (pendingSpace) {
            out.push_back(' ');
            pendingSpace = false;
        }
        out.push_back(static_cast<char>(ch));
    }
    return out;
}

BOOL CALLBACK collect_inno_controls_cb(HWND child, LPARAM lp) {
    auto *collect = reinterpret_cast<InnoCollect *>(lp);
    if (!IsWindowVisible(child)) return TRUE;
    wchar_t cls[64] = {};
    if (!GetClassNameW(child, cls, 64)) return TRUE;
    if (wine_access_class_matches(cls, L"Static")) {
        if (collect->labelCount >= INNO_LABEL_LIMIT) return TRUE;
        wchar_t text[512] = {};
        if (!get_control_text(child, text, 512)) return TRUE;
        const std::string spoken = normalize_spoken_text(text);
        if (spoken.empty()) return TRUE;
        RECT rect{};
        if (!GetWindowRect(child, &rect)) return TRUE;
        InnoLabel &label = collect->labels[collect->labelCount++];
        label.window = child;
        label.text = spoken;
        label.top = rect.top;
        label.left = rect.left;
        return TRUE;
    }
    if (!collect->progressBar && wine_access_class_matches(cls, L"msctls_progress32")) {
        collect->progressBar = child;
    }
    if (!collect->checkList && wine_access_class_matches(cls, L"TNewCheckListBox")) {
        collect->checkList = child;
    }
    return TRUE;
}

std::string inno_signature(const InnoSnapshot &snapshot) {
    std::string signature;
    char buf[32];
    for (const auto &label : snapshot.labels) {
        std::snprintf(buf, sizeof(buf), "%llx:",
                      static_cast<unsigned long long>(reinterpret_cast<uintptr_t>(label.window)));
        signature += buf;
        signature += label.text;
        signature += '\n';
    }
    std::snprintf(buf, sizeof(buf), "bar=%llx",
                  static_cast<unsigned long long>(reinterpret_cast<uintptr_t>(snapshot.progressBar)));
    signature += buf;
    return signature;
}

const InnoLabel *find_inno_label(const InnoSnapshot &snapshot, HWND window) {
    for (const auto &label : snapshot.labels) {
        if (label.window == window) return &label;
    }
    return nullptr;
}

// ---- Inno Setup checklists (TNewCheckListBox) ----
// The task check boxes and radio buttons live inside one owner-drawn TNewCheckListBox
// control, not in child windows. The control answers the list box messages
// (LB_GETCOUNT, LB_GETTEXT, LB_GETCURSEL) but keeps each item's on/off state only in
// its Delphi state objects. Wine's MSAA standard object has no list box support, so
// the helper reads those state objects from the wizard process memory after finding
// the state list by its structure: a TList whose count matches LB_GETCOUNT and whose
// entries are TItemState objects with plausible flags (TItemState layout of Inno
// Setup's NewCheckListBox unit: Enabled, HasInternalChildren, CheckWhenParentChecked,
// IsLastChild: Boolean at +4..+7; ItemType at +8; Level at +9; State at +16).
constexpr int INNO_CHECK_ITEM_LIMIT = 64;
constexpr int INNO_LIST_CACHE_LIMIT = 8;
constexpr ULONGLONG INNO_SCAN_BUDGET_MS = 2500;

struct InnoCheckItem {
    std::string text;
    int type = 0;     // 0 = group heading, 1 = check box, 2 = radio button
    int state = 0;    // 0 = not checked/selected, 1 = checked/selected, 2 = mixed
    bool enabled = true;
};

struct InnoCheckSnapshot {
    std::vector<InnoCheckItem> items;
    bool statesKnown = false;
    int selected = -1;
    bool focused = false;
};

struct InnoListCache {
    HWND list = nullptr;
    DWORD pid = 0;
    uint32_t tlist = 0;
};

InnoListCache g_innoListCache[INNO_LIST_CACHE_LIMIT];
HANDLE g_innoMemProcess = nullptr;
DWORD g_innoMemPid = 0;
ULONGLONG g_innoListScanTick = 0;
bool g_innoListStatesWarned = false;

InnoCheckSnapshot g_innoCheckPrev;
HWND g_innoCheckPrevList = nullptr;
std::vector<std::string> g_innoCheckPrevKeys;
bool g_innoCheckHavePrev = false;
HWND g_innoCheckAnnouncedList = nullptr;
std::vector<std::string> g_innoCheckAnnouncedKeys;
HWND g_innoCheckPendingList = nullptr;
std::vector<std::string> g_innoCheckPendingKeys;
int g_innoCheckPendingCount = 0;

void inno_close_memory_process() {
    if (g_innoMemProcess) CloseHandle(g_innoMemProcess);
    g_innoMemProcess = nullptr;
    g_innoMemPid = 0;
}

HANDLE inno_memory_process(DWORD pid) {
    if (!pid) return nullptr;
    if (g_innoMemProcess && g_innoMemPid == pid) return g_innoMemProcess;
    inno_close_memory_process();
    HANDLE process = OpenProcess(PROCESS_VM_READ | PROCESS_QUERY_INFORMATION, FALSE, pid);
    if (!process) process = OpenProcess(PROCESS_VM_READ, FALSE, pid);
    if (process) {
        g_innoMemProcess = process;
        g_innoMemPid = pid;
    }
    return process;
}

bool inno_read_memory(HANDLE process, uint32_t address, void *buffer, size_t size) {
    SIZE_T read = 0;
    return ReadProcessMemory(process, reinterpret_cast<LPCVOID>(static_cast<uintptr_t>(address)),
                             buffer, size, &read) && read == size;
}

bool inno_read_tlist_states(HANDLE process, uint32_t tlist, int expectCount, InnoCheckSnapshot &snapshot) {
    if (!tlist || expectCount <= 0 || expectCount > INNO_CHECK_ITEM_LIMIT) return false;
    uint32_t head[4] = {};
    if (!inno_read_memory(process, tlist, head, sizeof(head))) return false;
    const uint32_t flist = head[1];
    const uint32_t count = head[2];
    const uint32_t capacity = head[3];
    if (static_cast<int>(count) != expectCount || capacity < count || capacity > 65536 || !flist) return false;
    uint32_t items[INNO_CHECK_ITEM_LIMIT] = {};
    if (!inno_read_memory(process, flist, items, static_cast<size_t>(expectCount) * sizeof(uint32_t))) return false;
    int types[INNO_CHECK_ITEM_LIMIT] = {};
    int states[INNO_CHECK_ITEM_LIMIT] = {};
    bool enabled[INNO_CHECK_ITEM_LIMIT] = {};
    uint32_t vmt = 0;
    for (int i = 0; i < expectCount; ++i) {
        if (!items[i]) return false;
        unsigned char object[20] = {};
        if (!inno_read_memory(process, items[i], object, sizeof(object))) return false;
        const uint32_t itemVmt = *reinterpret_cast<const uint32_t *>(object);
        if (i == 0) vmt = itemVmt;
        else if (itemVmt != vmt) return false;
        if (object[4] > 1 || object[5] > 1 || object[6] > 1 || object[7] > 1) return false;
        if (object[8] > 2 || object[9] > 16 || object[16] > 2) return false;
        types[i] = object[8];
        states[i] = object[16];
        enabled[i] = object[4] != 0;
    }
    for (int i = 0; i < expectCount; ++i) {
        InnoCheckItem &item = snapshot.items[static_cast<size_t>(i)];
        item.type = types[i];
        item.state = states[i];
        item.enabled = enabled[i];
    }
    return true;
}

// Finds the checklist's TList in the 32-bit wizard process. The list is a private heap
// allocation whose header is [vmt][item pointers][count][capacity].
bool inno_find_tlist(HANDLE process, DWORD pid, HWND forList, int expectCount, uint32_t *found) {
    const ULONGLONG deadline = GetTickCount64() + INNO_SCAN_BUDGET_MS;
    uint64_t cursor = 0x10000;
    std::vector<unsigned char> buffer;
    while (cursor < 0xfff00000ull) {
        MEMORY_BASIC_INFORMATION info{};
        if (!VirtualQueryEx(process, reinterpret_cast<LPCVOID>(static_cast<uintptr_t>(cursor)), &info, sizeof(info))) break;
        const uint64_t start = reinterpret_cast<uintptr_t>(info.BaseAddress);
        const uint64_t end = start + info.RegionSize;
        const bool candidateRegion = info.State == MEM_COMMIT && info.Type == MEM_PRIVATE &&
            (info.Protect == PAGE_READWRITE || info.Protect == PAGE_WRITECOPY || info.Protect == PAGE_EXECUTE_READWRITE);
        if (candidateRegion) {
            constexpr size_t CHUNK = 1u << 20;
            for (uint64_t pos = start; pos < end && pos < 0xfff00000ull; pos += CHUNK) {
                if (GetTickCount64() > deadline) return false;
                const size_t want = static_cast<size_t>(std::min<uint64_t>(CHUNK, end - pos));
                buffer.assign(want, 0);
                SIZE_T read = 0;
                if (!ReadProcessMemory(process, reinterpret_cast<LPCVOID>(static_cast<uintptr_t>(pos)),
                                       buffer.data(), want, &read) || read < 16) continue;
                for (size_t off = 8; off + 8 <= read; off += 4) {
                    const uint32_t count = *reinterpret_cast<const uint32_t *>(buffer.data() + off);
                    if (count != static_cast<uint32_t>(expectCount)) continue;
                    const uint32_t capacity = *reinterpret_cast<const uint32_t *>(buffer.data() + off + 4);
                    if (capacity < count || capacity > 65536) continue;
                    const uint32_t flist = *reinterpret_cast<const uint32_t *>(buffer.data() + off - 4);
                    if (!flist) continue;
                    const uint32_t tlist = static_cast<uint32_t>(pos + off - 8);
                    bool otherList = false;
                    for (const auto &entry : g_innoListCache) {
                        if (entry.pid == pid && entry.list != forList && entry.tlist == tlist) {
                            otherList = true;
                            break;
                        }
                    }
                    if (otherList) continue;
                    InnoCheckSnapshot probe;
                    probe.items.resize(static_cast<size_t>(expectCount));
                    if (inno_read_tlist_states(process, tlist, expectCount, probe)) {
                        *found = tlist;
                        return true;
                    }
                }
            }
        }
        if (end <= cursor || end > 0xffffffffull) break;
        cursor = end;
    }
    return false;
}

InnoListCache *inno_list_cache_slot(HWND list, DWORD pid) {
    for (auto &entry : g_innoListCache) {
        if (entry.list == list && entry.pid == pid) return &entry;
    }
    for (auto &entry : g_innoListCache) {
        if (!entry.list || entry.pid != pid) {
            entry.list = list;
            entry.pid = pid;
            entry.tlist = 0;
            return &entry;
        }
    }
    static int nextSlot = 0;
    InnoListCache &entry = g_innoListCache[nextSlot++ % INNO_LIST_CACHE_LIMIT];
    entry.list = list;
    entry.pid = pid;
    entry.tlist = 0;
    return &entry;
}

bool inno_read_list_states(HWND list, DWORD pid, InnoCheckSnapshot &snapshot) {
    const int count = static_cast<int>(snapshot.items.size());
    HANDLE process = inno_memory_process(pid);
    if (!process) return false;
    InnoListCache *entry = inno_list_cache_slot(list, pid);
    if (entry->tlist && inno_read_tlist_states(process, entry->tlist, count, snapshot)) return true;
    const ULONGLONG now = GetTickCount64();
    if (now - g_innoListScanTick < 500) return false;
    g_innoListScanTick = now;
    uint32_t found = 0;
    if (!inno_find_tlist(process, pid, list, count, &found)) return false;
    entry->tlist = found;
    return inno_read_tlist_states(process, found, count, snapshot);
}

void inno_read_check_snapshot(HWND list, DWORD pid, InnoCheckSnapshot &snapshot) {
    snapshot = InnoCheckSnapshot{};
    DWORD_PTR count = 0;
    if (!SendMessageTimeoutW(list, LB_GETCOUNT, 0, 0, SMTO_ABORTIFHUNG, 150, &count)) return;
    LONG_PTR n = static_cast<LONG_PTR>(count);
    if (n <= 0) return;
    if (n > INNO_CHECK_ITEM_LIMIT) n = INNO_CHECK_ITEM_LIMIT;
    snapshot.items.resize(static_cast<size_t>(n));
    for (LONG_PTR i = 0; i < n; ++i) {
        wchar_t text[512] = {};
        DWORD_PTR copied = 0;
        if (SendMessageTimeoutW(list, LB_GETTEXT, static_cast<WPARAM>(i), reinterpret_cast<LPARAM>(text),
                                SMTO_ABORTIFHUNG, 150, &copied)) {
            text[ARRAYSIZE(text) - 1] = L'\0';
            strip_mnemonics(text);
            snapshot.items[static_cast<size_t>(i)].text = normalize_spoken_text(text);
        }
    }
    snapshot.statesKnown = inno_read_list_states(list, pid, snapshot);
    DWORD_PTR sel = static_cast<DWORD_PTR>(-1);
    if (SendMessageTimeoutW(list, LB_GETCURSEL, 0, 0, SMTO_ABORTIFHUNG, 150, &sel)) {
        const LONG_PTR index = static_cast<LONG_PTR>(sel);
        if (index >= 0 && index < n) snapshot.selected = static_cast<int>(index);
    }
    HWND fg = wine_access_foreground_window();
    const DWORD tid = fg ? GetWindowThreadProcessId(fg, nullptr) : 0;
    GUITHREADINFO info{};
    info.cbSize = sizeof(info);
    snapshot.focused = tid && GetGUIThreadInfo(tid, &info) && info.hwndFocus == list;
}

const char *inno_check_role(int type) {
    if (type == 1) return "check box";
    if (type == 2) return "radio button";
    return "grouping";
}

std::string inno_check_state(int type, int state, bool enabled) {
    std::string text;
    if (type == 1) {
        text = state == 1 ? "checked" : state == 2 ? "partially checked" : "not checked";
    } else if (type == 2) {
        text = state == 1 ? "selected" : "not selected";
    }
    if (!enabled) {
        if (!text.empty()) text += ", ";
        text += "unavailable";
    }
    return text;
}

std::string inno_check_item_spoken(const InnoCheckSnapshot &snapshot, int index) {
    const InnoCheckItem &item = snapshot.items[static_cast<size_t>(index)];
    std::string out = item.text.empty() ? "(blank)" : item.text;
    if (item.type != 0) {
        out += ", ";
        out += inno_check_role(item.type);
        if (snapshot.statesKnown) {
            const std::string state = inno_check_state(item.type, item.state, item.enabled);
            if (!state.empty()) {
                out += ", ";
                out += state;
            }
        } else if (!item.enabled) {
            out += ", unavailable";
        }
    }
    return out;
}

std::string inno_check_list_speech(const InnoCheckSnapshot &snapshot) {
    std::string speech;
    for (size_t i = 0; i < snapshot.items.size(); ++i) {
        const std::string part = inno_check_item_spoken(snapshot, static_cast<int>(i));
        if (part.empty()) continue;
        if (!speech.empty()) {
            const char last = speech.back();
            if (last != '.' && last != '?' && last != '!' && last != ':') speech += '.';
            speech += ' ';
        }
        speech += part;
    }
    if (!speech.empty() && speech.find_first_of(".?!:", speech.size() - 1) == std::string::npos) speech += '.';
    return speech;
}

void inno_send_check_item(const char *type, const InnoCheckSnapshot &snapshot, int index) {
    if (index < 0 || index >= static_cast<int>(snapshot.items.size())) return;
    const InnoCheckItem &item = snapshot.items[static_cast<size_t>(index)];
    ControlDesc c;
    c.name = item.text;
    c.role = inno_check_role(item.type);
    if (snapshot.statesKnown) c.states = inno_check_state(item.type, item.state, item.enabled);
    else if (!item.enabled) c.states = "unavailable";
    c.pos = index + 1;
    c.count = static_cast<int>(snapshot.items.size());
    wine_access_log("wine-access: inno item event=%s pos=%d count=%d type=%s state=%s text=%s",
                    type, c.pos, c.count, c.role.c_str(), c.states.c_str(), c.name.c_str());
    send_control_event(type, c);
}

void inno_send_check_list(const InnoCheckSnapshot &snapshot) {
    const int count = static_cast<int>(snapshot.items.size());
    ControlDesc c;
    c.role = "list";
    c.description = std::to_string(count) + (count == 1 ? " item" : " items");
    wine_access_log("wine-access: inno list event=focus role=list items=%d", count);
    send_control_event("focus", c);
}

void reset_inno_checklist() {
    g_innoCheckAnnouncedList = nullptr;
    g_innoCheckAnnouncedKeys.clear();
    g_innoCheckPendingList = nullptr;
    g_innoCheckPendingKeys.clear();
    g_innoCheckPendingCount = 0;
    g_innoCheckPrev = InnoCheckSnapshot{};
    g_innoCheckPrevList = nullptr;
    g_innoCheckPrevKeys.clear();
    g_innoCheckHavePrev = false;
    g_innoListStatesWarned = false;
}

std::vector<std::string> inno_check_keys(const InnoCheckSnapshot &snapshot) {
    std::vector<std::string> keys;
    keys.reserve(snapshot.items.size());
    for (const auto &item : snapshot.items) keys.push_back(std::to_string(item.type) + ":" + item.text);
    return keys;
}

void poll_inno_checklist(HWND list, bool pageTextReady) {
    if (!list || !IsWindowVisible(list)) {
        if (g_innoCheckAnnouncedList || g_innoCheckHavePrev || g_innoCheckPendingList) reset_inno_checklist();
        return;
    }
    DWORD pid = 0;
    GetWindowThreadProcessId(list, &pid);
    InnoCheckSnapshot cur;
    inno_read_check_snapshot(list, pid, cur);
    if (cur.items.empty()) {
        if (g_innoCheckAnnouncedList || g_innoCheckHavePrev || g_innoCheckPendingList) reset_inno_checklist();
        return;
    }
    if (!cur.statesKnown && !g_innoListStatesWarned) {
        g_innoListStatesWarned = true;
        wine_access_log("wine-access: inno list states unavailable");
    }
    const std::vector<std::string> keys = inno_check_keys(cur);
    const int n = static_cast<int>(cur.items.size());

    // Announce the whole list once its content and the page text are stable.
    if (g_innoCheckPendingList != list || g_innoCheckPendingKeys != keys) {
        g_innoCheckPendingList = list;
        g_innoCheckPendingKeys = keys;
        g_innoCheckPendingCount = 1;
    } else if (g_innoCheckPendingCount < 100) {
        ++g_innoCheckPendingCount;
    }
    if (pageTextReady && g_innoCheckPendingCount >= 2 &&
        (g_innoCheckAnnouncedList != list || g_innoCheckAnnouncedKeys != keys)) {
        const std::string speech = inno_check_list_speech(cur);
        if (!speech.empty()) {
            const std::string logged = speech.size() > 400 ? speech.substr(0, 400) + "..." : speech;
            wine_access_log("wine-access: inno list items=%d states=%d text=%s", n,
                            cur.statesKnown ? 1 : 0, logged.c_str());
            send_speak("wine-access", speech, false);
        }
        g_innoCheckAnnouncedList = list;
        g_innoCheckAnnouncedKeys = keys;
        g_innoCheckPrev = cur;
        g_innoCheckPrevList = list;
        g_innoCheckPrevKeys = keys;
        g_innoCheckHavePrev = true;
        return;
    }

    if (g_innoCheckAnnouncedList != list || g_innoCheckAnnouncedKeys != keys) return;
    if (!g_innoCheckHavePrev || g_innoCheckPrevList != list || g_innoCheckPrevKeys != keys) {
        g_innoCheckPrev = cur;
        g_innoCheckPrevList = list;
        g_innoCheckPrevKeys = keys;
        g_innoCheckHavePrev = true;
        return;
    }

    const bool focusGained = cur.focused && !g_innoCheckPrev.focused;
    const bool selectionChanged = cur.focused && !focusGained &&
        cur.selected >= 0 && cur.selected != g_innoCheckPrev.selected;

    int stateTarget = -1;
    if (cur.statesKnown && g_innoCheckPrev.statesKnown) {
        std::vector<int> changed;
        for (int i = 0; i < n; ++i) {
            if (cur.items[static_cast<size_t>(i)].state != g_innoCheckPrev.items[static_cast<size_t>(i)].state) {
                changed.push_back(i);
            }
        }
        if (!changed.empty()) {
            if (cur.focused && cur.selected >= 0 &&
                std::find(changed.begin(), changed.end(), cur.selected) != changed.end()) {
                stateTarget = cur.selected;
            } else {
                for (int index : changed) {
                    if (cur.items[static_cast<size_t>(index)].state == 1) {
                        stateTarget = index;
                        break;
                    }
                }
                if (stateTarget < 0) stateTarget = changed.front();
            }
        }
    }

    int spoken = -1;
    if (focusGained) {
        if (cur.selected >= 0) {
            inno_send_check_item("focus", cur, cur.selected);
            spoken = cur.selected;
        } else {
            inno_send_check_list(cur);
        }
    }
    if (selectionChanged && cur.selected != spoken) {
        inno_send_check_item("selection", cur, cur.selected);
        spoken = cur.selected;
    }
    if (stateTarget >= 0 && stateTarget != spoken) {
        inno_send_check_item("state", cur, stateTarget);
    }

    g_innoCheckPrev = cur;
    g_innoCheckPrevList = list;
    g_innoCheckPrevKeys = keys;
    g_innoCheckHavePrev = true;
}

void reset_inno_progress() {
    g_innoProgressBar = nullptr;
    g_innoAnnouncedPercent = -1;
    g_innoMarqueeAnnounced = false;
    g_innoLastProgressTick = 0;
}

void reset_inno_wizard() {
    reset_inno_checklist();
    g_innoWindow = nullptr;
    g_innoAnnounced = {};
    g_innoAnnouncedSignature.clear();
    g_innoPendingSignature.clear();
    g_innoPendingCount = 0;
    g_innoLastLabelTick = 0;
    reset_inno_progress();
}

bool inno_path_label(const std::string &text) {
    if (text.size() >= 3 &&
        ((text[0] >= 'A' && text[0] <= 'Z') || (text[0] >= 'a' && text[0] <= 'z')) &&
        text[1] == ':' && (text[2] == '\\' || text[2] == '/'))
        return true;
    return text.rfind("\\\\", 0) == 0;
}

void poll_inno_wizard(HWND fg) {
    wchar_t cls[64] = {};
    if (!fg || !IsWindowVisible(fg) || !GetClassNameW(fg, cls, 64) ||
        lstrcmpiW(cls, L"TWizardForm") != 0) {
        if (g_innoWindow) reset_inno_wizard();
        return;
    }
    if (fg != g_innoWindow) {
        reset_inno_wizard();
        g_innoWindow = fg;
        wine_access_log("wine-access: inno wizard=%p", (void *)fg);
    }

    InnoCollect collected{};
    EnumChildWindows(fg, collect_inno_controls_cb, reinterpret_cast<LPARAM>(&collected));
    std::sort(collected.labels, collected.labels + collected.labelCount,
              [](const InnoLabel &a, const InnoLabel &b) {
                  if (a.top != b.top) return a.top < b.top;
                  if (a.left != b.left) return a.left < b.left;
                  return reinterpret_cast<uintptr_t>(a.window) < reinterpret_cast<uintptr_t>(b.window);
              });
    InnoSnapshot current{};
    current.progressBar = collected.progressBar;
    current.checkList = collected.checkList;
    current.labels.assign(collected.labels, collected.labels + collected.labelCount);

    // Wait for one stable poll so a page change finishes laying out before reading it.
    const std::string signature = inno_signature(current);
    if (signature != g_innoPendingSignature) {
        g_innoPendingSignature = signature;
        g_innoPendingCount = 1;
    } else if (g_innoPendingCount < 100) {
        ++g_innoPendingCount;
    }
    if (g_innoPendingCount >= 2 && signature != g_innoAnnouncedSignature) {
        bool controlsChanged = current.labels.size() != g_innoAnnounced.labels.size();
        if (!controlsChanged) {
            for (const auto &prev : g_innoAnnounced.labels) {
                if (!find_inno_label(current, prev.window)) {
                    controlsChanged = true;
                    break;
                }
            }
        }
        std::vector<std::string> parts;
        for (const auto &cur : current.labels) {
            const InnoLabel *prev = find_inno_label(g_innoAnnounced, cur.window);
            if (prev && prev->text == cur.text) continue;
            // Inno's Installing page updates a label with the current file path for
            // every extracted file. A screen reader does not read that label; speaking
            // it between progress steps is noise.
            if (current.progressBar && inno_path_label(cur.text)) continue;
            parts.push_back(cur.text);
        }
        const ULONGLONG now = GetTickCount64();
        const bool firstAnnouncement = g_innoAnnouncedSignature.empty();
        if (parts.empty()) {
            g_innoAnnounced = current;
            g_innoAnnouncedSignature = signature;
        } else if (firstAnnouncement || controlsChanged || now - g_innoLastLabelTick >= 1200) {
            std::string speech;
            for (const auto &part : parts) {
                if (speech.empty()) {
                    speech = part;
                } else {
                    const char last = speech.back();
                    if (last != '.' && last != '?' && last != '!' && last != ':') speech += '.';
                    speech += ' ';
                    speech += part;
                }
            }
            // Queue page text behind the button/title that opened the page instead of cutting it off.
            if (!speech.empty()) {
                std::string logged = speech.size() > 400 ? speech.substr(0, 400) + "..." : speech;
                wine_access_log("wine-access: inno page labels=%u text=%s",
                                static_cast<unsigned>(parts.size()), logged.c_str());
                send_speak("wine-access", speech, false);
            }
            g_innoLastLabelTick = now;
            g_innoAnnounced = current;
            g_innoAnnouncedSignature = signature;
        }
    }

    // Read the wizard's task/component check boxes and radio buttons once the page
    // text is announced, and speak every change of selection or state.
    poll_inno_checklist(current.checkList, signature == g_innoAnnouncedSignature);

    if (!current.progressBar) {
        reset_inno_progress();
        return;
    }
    if (current.progressBar != g_innoProgressBar) {
        reset_inno_progress();
        g_innoProgressBar = current.progressBar;
    }
    bool marquee = false;
    int percent = 0;
    if (!read_progress_bar(current.progressBar, marquee, percent)) return;
    const ULONGLONG now = GetTickCount64();
    if (marquee) {
        if (!g_innoMarqueeAnnounced) {
            wine_access_log("wine-access: inno progress busy");
            send_speak("wine-access", "Progress: busy", false);
            g_innoMarqueeAnnounced = true;
            g_innoLastProgressTick = now;
        }
        return;
    }
    g_innoMarqueeAnnounced = false;
    if (percent == g_innoAnnouncedPercent) return;
    const bool first = g_innoAnnouncedPercent < 0;
    const bool completed = percent >= 100;
    const bool bucketChanged = !first &&
        (percent / 10) != (g_innoAnnouncedPercent / 10);
    if (first || completed || (bucketChanged && now - g_innoLastProgressTick >= 1200)) {
        const char *progressMode = g_speakProgress ? "both" : "beep";
        wine_access_log("wine-access: inno progress percent=%d mode=%s", percent, progressMode);
        // NVDA-style progress: one progress message. Its mode tells the app to play the rising
        // beep and, when the "Speak setup progress" switch is on, also speak the percentage.
        send_progress("wine-access", percent, progressMode);
        g_innoAnnouncedPercent = percent;
        g_innoLastProgressTick = now;
    }
}

void present_foreground_window(HWND hwnd);

void poll_foreground_controls() {
    GUITHREADINFO info{};
    info.cbSize = sizeof(info);
    HWND fg = wine_access_foreground_window();
    present_foreground_window(fg);
    poll_inno_wizard(fg);
    if (!fg || !GetGUIThreadInfo(GetWindowThreadProcessId(fg, nullptr), &info) ||
        (info.flags & GUI_INMENUMODE) || !info.hwndFocus) {
        poll_bootstrapper(nullptr, nullptr);
        return;
    }
    poll_bootstrapper(fg, info.hwndFocus);
    HWND focus = info.hwndFocus;
    wchar_t cls[64] = {};
    if (!GetClassNameW(focus, cls, 64)) return;

    if (wine_access_class_matches(cls, L"ListBox") || wine_access_class_matches(cls, L"ComboLBox")) {
        DWORD_PTR sel = static_cast<DWORD_PTR>(-1);
        if (SendMessageTimeoutW(focus, LB_GETCURSEL, 0, 0, SMTO_ABORTIFHUNG, 100, &sel)) {
            if (focus != g_lastListBox || static_cast<int>(sel) != g_lastListBoxIdx) {
                present_focus_window(focus, "selection");
            }
        }
    } else if (wine_access_class_matches(cls, L"ComboBox") || wine_access_class_matches(cls, L"ComboBoxEx32")) {
        wchar_t text[512] = {};
        get_control_text(focus, text, 512);
        std::string cur = to_utf8(text);
        if (focus != g_lastCombo || cur != g_lastComboVal) {
            present_focus_window(focus, "value");
        }
    }
}

// Speaks a foreground window's title once per change. Windows and Wine send
// EVENT_SYSTEM_FOREGROUND with idObject = OBJID_WINDOW (0), not OBJID_CLIENT (-4), and
// plain SDL/Win32 windows have no child controls, so this is their only Wine Access event.
// poll_foreground_controls() calls it too, in case a Wine build does not deliver the WinEvent.
void present_foreground_window(HWND hwnd) {
    if (!hwnd || !IsWindowVisible(hwnd)) {
        g_lastForegroundWindow = nullptr;
        g_lastForegroundTitle.clear();
        return;
    }
    wchar_t title[256] = {};
    if (GetWindowTextW(hwnd, title, 256) <= 0) {
        g_lastForegroundWindow = nullptr;
        g_lastForegroundTitle.clear();
        return;
    }
    std::string titleUtf8 = to_utf8(title);
    if (titleUtf8.empty()) {
        g_lastForegroundWindow = nullptr;
        g_lastForegroundTitle.clear();
        return;
    }
    if (hwnd == g_lastForegroundWindow && titleUtf8 == g_lastForegroundTitle) {
        return;
    }
    ControlDesc c;
    c.name = titleUtf8;
    c.role = "window";
    g_lastForegroundWindow = hwnd;
    g_lastForegroundTitle = titleUtf8;
    send_control_event("focus", c);
}

bool inno_wizard_foreground() {
    HWND fg = wine_access_foreground_window();
    wchar_t cls[64] = {};
    return fg && GetClassNameW(fg, cls, 64) && lstrcmpiW(cls, L"TWizardForm") == 0;
}

void CALLBACK win_event_proc(HWINEVENTHOOK, DWORD event, HWND hwnd, LONG idObject, LONG, DWORD, DWORD) {
    if (!hwnd) return;
    if (event == EVENT_SYSTEM_FOREGROUND) {
        present_foreground_window(hwnd);
        return;
    }
    if (idObject != OBJID_CLIENT) return;
    switch (event) {
        case EVENT_OBJECT_FOCUS:
            present_focus_window(hwnd, "focus");
            break;
        case EVENT_OBJECT_SELECTION:
            present_focus_window(hwnd, "selection");
            break;
        case EVENT_OBJECT_VALUECHANGE: {
            // Inno's progress bar reports dozens of value changes. Each event would
            // interrupt the queued page text and progress speech, so the wizard poll
            // announces progress at 10% steps instead.
            wchar_t cls[64] = {};
            if (GetClassNameW(hwnd, cls, 64) &&
                wine_access_class_matches(cls, L"msctls_progress32") &&
                inno_wizard_foreground())
                break;
            present_focus_window(hwnd, "value");
            break;
        }
        default:
            break;
    }
}

LRESULT CALLBACK bridge_wnd_proc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    if (msg == WM_COPYDATA && lp != 0) {
        const auto *data = reinterpret_cast<const COPYDATASTRUCT *>(lp);
        if (data->dwData == WINE_ACCESS_NOTIFICATION_TAG &&
            data->cbData == sizeof(WineAccessNotificationEvent) &&
            data->lpData && g_notificationEvents.size() < 32) {
            auto ev = *static_cast<const WineAccessNotificationEvent *>(data->lpData);
            ev.text[ARRAYSIZE(ev.text) - 1] = L'\0';
            g_notificationEvents.push_back(ev);
            PostMessageW(hwnd, WINE_ACCESS_MENU_MESSAGE + 2, 0, 0);
            return TRUE;
        }
        if (data->dwData == WINE_ACCESS_MENU_TAG &&
            data->cbData == sizeof(WineAccessMenuEvent) &&
            data->lpData && g_menuEvents.size() < 32) {
            auto ev = *static_cast<const WineAccessMenuEvent *>(data->lpData);
            ev.name[ARRAYSIZE(ev.name) - 1] = L'\0';
            ev.shortcut[ARRAYSIZE(ev.shortcut) - 1] = L'\0';
            ev.title[ARRAYSIZE(ev.title) - 1] = L'\0';
            g_menuEvents.push_back(ev);
            PostMessageW(hwnd, WINE_ACCESS_MENU_MESSAGE, 0, 0);
            return TRUE;
        }
        if (data->dwData == WINE_ACCESS_BOOTSTRAPPER_TAG &&
            data->cbData == sizeof(WineAccessBootstrapperState) && data->lpData) {
            auto ev = *static_cast<const WineAccessBootstrapperState *>(data->lpData);
            ev.name[ARRAYSIZE(ev.name) - 1] = L'\0';
            HWND owner = reinterpret_cast<HWND>(static_cast<UINT_PTR>(ev.owner));
            // Only the wizard the reader is watching; the hook sends from its UI thread.
            if (owner && owner == g_lastBootstrapperWindow && ev.state <= 2) {
                ev.tick = GetTickCount64();
                g_bootstrapperState = ev;
            }
            return TRUE;
        }
        if (data->dwData == WINE_ACCESS_TEXT_TAG &&
            data->cbData == sizeof(WineAccessTextEvent) &&
            data->lpData && g_textEvents.size() < 64) {
            auto ev = *static_cast<const WineAccessTextEvent *>(data->lpData);
            ev.text[ARRAYSIZE(ev.text) - 1] = L'\0';
            ev.title[ARRAYSIZE(ev.title) - 1] = L'\0';
            g_textEvents.push_back(ev);
            PostMessageW(hwnd, WINE_ACCESS_MENU_MESSAGE + 1, 0, 0);
            return TRUE;
        }
        return FALSE;
    }
    if (msg == WINE_ACCESS_MENU_MESSAGE) {
        while (!g_menuEvents.empty()) {
            auto ev = g_menuEvents.front();
            g_menuEvents.pop_front();
            handle_menu_event(ev);
        }
        return 0;
    }
    if (msg == WINE_ACCESS_MENU_MESSAGE + 1) {
        while (!g_textEvents.empty()) {
            auto ev = g_textEvents.front();
            g_textEvents.pop_front();
            handle_text_event(ev);
        }
        return 0;
    }
    if (msg == WINE_ACCESS_MENU_MESSAGE + 2) {
        while (!g_notificationEvents.empty()) {
            auto ev = g_notificationEvents.front();
            g_notificationEvents.pop_front();
            handle_notification_event(ev);
        }
        return 0;
    }
    return DefWindowProcW(hwnd, msg, wp, lp);
}

// Built-in exclusions plus any --exclude-hook-program <name.exe> arguments.
// The 32-bit hook host reads the same list from the environment it inherits.
bool configure_hook_exclusions() {
    for (const wchar_t *name : DEFAULT_HOOK_EXCLUSIONS) {
        wine_access_hook_exclusions_add(&g_exclusions, name);
    }
    int argc = 0;
    LPWSTR *argv = CommandLineToArgvW(GetCommandLineW(), &argc);
    bool valid = true;
    for (int index = 1; argv && index < argc; ++index) {
        if (lstrcmpW(argv[index], L"--exclude-hook-program") != 0) continue;
        if (++index >= argc || !wine_access_hook_exclusions_add(&g_exclusions, argv[index])) {
            valid = false;
            break;
        }
    }
    if (argv) LocalFree(argv);
    if (!valid) return false;

    std::wstring joined;
    for (int index = 0; index < g_exclusions.count; ++index) {
        if (!joined.empty()) joined += L'\n';
        joined += g_exclusions.names[index];
    }
    SetEnvironmentVariableW(L"WINE_ACCESS_EXCLUDE_HOOK_PROGRAMS", joined.empty() ? nullptr : joined.c_str());
    return true;
}

BOOL CALLBACK has_desktop_window_cb(HWND, LPARAM lp) {
    *reinterpret_cast<bool *>(lp) = true;
    return FALSE;
}

// Join the session's virtual desktop (VOXDECK_WINE_DESKTOP=shell) only once that desktop
// already has a window. Creating a window before the session desktop's own window exists makes
// Wine's get_desktop_window() wait 10 s for an explorer and then ask wineserver to fabricate a
// thread-less desktop window. That window never gets the display-device GUID property, so
// load_desktop_driver() cannot find GraphicsDriver and the process falls back to the null
// driver (nodrv_CreateWindow). OpenDesktop/EnumDesktopWindows do not touch the display driver
// and do not create anything; the session's desktop window and its graphics driver are ready
// by the time any child window exists. Keep the desktop handle open for the process lifetime.
bool join_session_desktop() {
    wchar_t name[64] = {};
    DWORD len = GetEnvironmentVariableW(L"VOXDECK_WINE_DESKTOP", name, ARRAYSIZE(name));
    if (len == 0 || len >= ARRAYSIZE(name)) return true;

    constexpr ACCESS_MASK access = DESKTOP_READOBJECTS | DESKTOP_CREATEWINDOW | DESKTOP_CREATEMENU |
        DESKTOP_HOOKCONTROL | DESKTOP_JOURNALRECORD | DESKTOP_JOURNALPLAYBACK | DESKTOP_ENUMERATE |
        DESKTOP_WRITEOBJECTS | DESKTOP_SWITCHDESKTOP | STANDARD_RIGHTS_REQUIRED;
    const ULONGLONG deadline = GetTickCount64() + 120000;
    for (;;) {
        HDESK desktop = OpenDesktopW(name, 0, FALSE, access);
        if (desktop) {
            bool has_window = false;
            EnumDesktopWindows(desktop, has_desktop_window_cb, reinterpret_cast<LPARAM>(&has_window));
            if (has_window && SetThreadDesktop(desktop)) {
                g_sessionDesktop = desktop;
                wine_access_log("wine-access: joined desktop=%.64ls", name);
                return true;
            }
            CloseDesktop(desktop);
        }
        if (GetTickCount64() >= deadline) {
            wine_access_log("wine-access: desktop %.64ls not ready", name);
            return false;
        }
        Sleep(100);
    }
}

void spawn_host32(HWND bridge) {
    wchar_t dir[4096] = {};
    DWORD n = GetModuleFileNameW(nullptr, dir, 4096);
    if (n == 0 || n >= 4096) return;
    wchar_t *slash = wcsrchr(dir, L'\\');
    if (!slash) slash = wcsrchr(dir, L'/');
    if (!slash) return;
    lstrcpyW(slash + 1, L"wine-access-menu-host32.exe");

    wchar_t cmd[4200] = {};
    std::swprintf(cmd, 4200, L"\"%ls\" %lu %llu", dir,
                  static_cast<unsigned long>(GetCurrentProcessId()),
                  static_cast<unsigned long long>(reinterpret_cast<uintptr_t>(bridge)));
    STARTUPINFOW si{};
    si.cb = sizeof(si);
    // The x86 host writes its hook state to stderr. Give it its own copies of this
    // process's standard handles so its diagnostics reach the same captured output.
    const DWORD stdIds[3] = { STD_INPUT_HANDLE, STD_OUTPUT_HANDLE, STD_ERROR_HANDLE };
    HANDLE stdHandles[3] = { nullptr, nullptr, nullptr };
    bool anyHandle = false;
    for (int i = 0; i < 3; ++i) {
        HANDLE source = GetStdHandle(stdIds[i]);
        if (!source || source == INVALID_HANDLE_VALUE) continue;
        HANDLE copy = nullptr;
        if (DuplicateHandle(GetCurrentProcess(), source, GetCurrentProcess(), &copy,
                            0, TRUE, DUPLICATE_SAME_ACCESS)) {
            stdHandles[i] = copy;
            anyHandle = true;
        }
    }
    if (anyHandle) {
        si.dwFlags |= STARTF_USESTDHANDLES;
        si.hStdInput = stdHandles[0];
        si.hStdOutput = stdHandles[1];
        si.hStdError = stdHandles[2];
    }
    // Drop the previous session's host log so a failed host start cannot leave a stale
    // hooks-x86.log behind. The host writes a new file (CREATE_ALWAYS) when it starts.
    WCHAR oldHostLog[4096] = {};
    wine_access_log_path(oldHostLog, ARRAYSIZE(oldHostLog), L"hooks-x86.log");
    if (oldHostLog[0]) DeleteFileW(oldHostLog);
    PROCESS_INFORMATION pi{};
    const BOOL started = CreateProcessW(dir, cmd, nullptr, nullptr, anyHandle ? TRUE : FALSE,
                                        CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi);
    const DWORD error = started ? 0 : GetLastError();
    for (HANDLE handle : stdHandles) {
        if (handle) CloseHandle(handle);
    }
    if (started) {
        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
    } else {
        wine_access_log("wine-access: x86 hook host start failed err=%lu",
                        static_cast<unsigned long>(error));
    }
}

}  // namespace

int WINAPI WinMain(HINSTANCE instance, HINSTANCE, LPSTR, int) {
    HANDLE mutex = CreateMutexW(nullptr, TRUE, L"Local\\VoxDeckWineAccessHelper");
    if (!mutex || GetLastError() == ERROR_ALREADY_EXISTS) {
        if (mutex) CloseHandle(mutex);
        return 0;
    }

    // Open hooks-x64.log (or hooks-x86.log in the 32-bit host) after the single-instance
    // check, so a second start cannot truncate the running helper's log.
    wine_access_log_init();
    wine_access_log("wine-access: hook log host=x64 file=%ls",
                    wine_access_log_file_path()[0] ? wine_access_log_file_path() : L"(unavailable)");

    if (!configure_hook_exclusions()) {
        CloseHandle(mutex);
        return 1;
    }

    load_bridge_config();
    if (!join_session_desktop()) {
        CloseHandle(mutex);
        return 1;
    }

    InitializeCriticalSection(&g_netLock);
    WSADATA wsa{};
    WSAStartup(MAKEWORD(2, 2), &wsa);

    WNDCLASSW wc{};
    wc.lpfnWndProc = bridge_wnd_proc;
    wc.hInstance = instance;
    wc.lpszClassName = WINE_ACCESS_MENU_CLASS;
    RegisterClassW(&wc);

    g_bridgeWindow = CreateWindowExW(0, WINE_ACCESS_MENU_CLASS, L"VoxDeckWineAccess",
                                     0, 0, 0, 0, 0, nullptr, nullptr, instance, nullptr);
    if (!g_bridgeWindow) {
        WSACleanup();
        DeleteCriticalSection(&g_netLock);
        CloseHandle(mutex);
        return 1;
    }

    wchar_t dllPath[4096] = {};
    DWORD len = GetModuleFileNameW(nullptr, dllPath, 4096);
    wchar_t *slash = (len > 0 && len < 4096) ? wcsrchr(dllPath, L'\\') : nullptr;
    if (!slash && len > 0 && len < 4096) slash = wcsrchr(dllPath, L'/');
    HMODULE hookMod = nullptr;
    if (slash) {
        lstrcpyW(slash + 1, L"wine-access-menu.dll");
        hookMod = LoadLibraryW(dllPath);
    }
    HOOKPROC menuCb = hookMod ? reinterpret_cast<HOOKPROC>(GetProcAddress(hookMod, "WineAccessMenuHook")) : nullptr;
    HOOKPROC inputCb = hookMod ? reinterpret_cast<HOOKPROC>(GetProcAddress(hookMod, "WineAccessInputHook")) : nullptr;
    WineAccessForegroundHooks hooks{hookMod, menuCb, inputCb, nullptr, nullptr, 0, &g_exclusions};

    g_bootstrapperReader.start();
    spawn_host32(g_bridgeWindow);

    HWINEVENTHOOK evFocus = SetWinEventHook(EVENT_OBJECT_FOCUS, EVENT_OBJECT_FOCUS, nullptr,
                                            win_event_proc, 0, 0, WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS);
    HWINEVENTHOOK evSel = SetWinEventHook(EVENT_OBJECT_SELECTION, EVENT_OBJECT_SELECTION, nullptr,
                                          win_event_proc, 0, 0, WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS);
    HWINEVENTHOOK evVal = SetWinEventHook(EVENT_OBJECT_VALUECHANGE, EVENT_OBJECT_VALUECHANGE, nullptr,
                                          win_event_proc, 0, 0, WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS);
    HWINEVENTHOOK evFg = SetWinEventHook(EVENT_SYSTEM_FOREGROUND, EVENT_SYSTEM_FOREGROUND, nullptr,
                                         win_event_proc, 0, 0, WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS);

    SetTimer(g_bridgeWindow, POLL_TIMER_ID, POLL_INTERVAL_MS, nullptr);

    MSG msg{};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
        if (msg.message == WM_TIMER && msg.wParam == POLL_TIMER_ID) {
            wine_access_update_hooks(&hooks, FALSE);
            poll_foreground_controls();
        }
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }

    KillTimer(g_bridgeWindow, POLL_TIMER_ID);
    if (evFocus) UnhookWinEvent(evFocus);
    if (evSel) UnhookWinEvent(evSel);
    if (evVal) UnhookWinEvent(evVal);
    if (evFg) UnhookWinEvent(evFg);
    wine_access_release_hooks(&hooks);
    g_bootstrapperReader.stop();
    if (hookMod) FreeLibrary(hookMod);
    DestroyWindow(g_bridgeWindow);
    if (g_sessionDesktop) {
        CloseDesktop(g_sessionDesktop);
        g_sessionDesktop = nullptr;
    }
    EnterCriticalSection(&g_netLock);
    close_socket_locked();
    LeaveCriticalSection(&g_netLock);
    WSACleanup();
    DeleteCriticalSection(&g_netLock);
    CloseHandle(mutex);
    return 0;
}
