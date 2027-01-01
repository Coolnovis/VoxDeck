import ctypes
import json
import os
import socket
import threading
import time
import uuid


class GUID(ctypes.Structure):
    _fields_ = [
        ("Data1", ctypes.c_uint32),
        ("Data2", ctypes.c_uint16),
        ("Data3", ctypes.c_uint16),
        ("Data4", ctypes.c_ubyte * 8),
    ]

    @classmethod
    def from_str(cls, s: str) -> "GUID":
        u = uuid.UUID(s)
        d4 = (ctypes.c_ubyte * 8)(*u.bytes[8:])
        return cls(u.time_low, u.time_mid, u.time_hi_version, d4)


class WAVEFORMATEX(ctypes.Structure):
    _fields_ = [
        ("wFormatTag", ctypes.c_uint16),
        ("nChannels", ctypes.c_uint16),
        ("nSamplesPerSec", ctypes.c_uint32),
        ("nAvgBytesPerSec", ctypes.c_uint32),
        ("nBlockAlign", ctypes.c_uint16),
        ("wBitsPerSample", ctypes.c_uint16),
        ("cbSize", ctypes.c_uint16),
    ]


CLSID_SpVoice = GUID.from_str("{96749377-3391-11D2-9EE3-00C04F797396}")
CLSID_SpObjectTokenCategory = GUID.from_str("{A910187F-0C7A-45AC-92CC-59EDAFB77B53}")
CLSID_SpObjectToken = GUID.from_str("{EF411752-3736-4CB4-9C8C-8EF4CCB58EFE}")
CLSID_SpStream = GUID.from_str("{715D9C59-4442-11D2-9605-00C04F8EE628}")
IID_IClassFactory = GUID.from_str("{00000001-0000-0000-C000-000000000046}")
IID_ISpVoice = GUID.from_str("{6C44DF74-72B9-4992-A1EC-EF996E0422D4}")
IID_ISpObjectTokenCategory = GUID.from_str("{2D3D3845-39AF-4850-BBF9-40B49780011D}")
IID_ISpObjectToken = GUID.from_str("{14056589-E16C-11D2-BB90-00C04F8EE6C0}")
IID_ISpStream = GUID.from_str("{12E3CCA9-7518-44C5-A5E7-BA5A79CB929E}")
SPDFID_WaveFormatEx = GUID.from_str("{C31ADBAE-527F-4FF5-A230-F62BB61FF70C}")
SPCAT_VOICES = "HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Speech\\Voices"
SPEECH_SERVER_VOICES = "HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Speech Server\\v11.0\\Voices"


def vtable(ptr: ctypes.c_void_p):
    return ctypes.cast(
        ctypes.cast(ptr, ctypes.POINTER(ctypes.c_void_p))[0],
        ctypes.POINTER(ctypes.c_void_p),
    )


def release_com(ptr: ctypes.c_void_p) -> None:
    Release = ctypes.WINFUNCTYPE(ctypes.c_ulong, ctypes.c_void_p)(vtable(ptr)[2])
    Release(ptr)


def create_instance(sapi, clsid: GUID, iid: GUID) -> ctypes.c_void_p:
    factory_ptr = ctypes.c_void_p()
    hr = sapi.DllGetClassObject(ctypes.byref(clsid), ctypes.byref(IID_IClassFactory), ctypes.byref(factory_ptr))
    assert hr == 0 and factory_ptr.value, f"DllGetClassObject failed: {hr:#x}"

    # IClassFactory::CreateInstance is vtable slot 3
    factory_vtbl = vtable(factory_ptr)
    CreateInstance = ctypes.WINFUNCTYPE(
        ctypes.c_long,
        ctypes.c_void_p,
        ctypes.c_void_p,
        ctypes.POINTER(GUID),
        ctypes.POINTER(ctypes.c_void_p),
    )(factory_vtbl[3])
    Release = ctypes.WINFUNCTYPE(ctypes.c_ulong, ctypes.c_void_p)(factory_vtbl[2])

    obj_ptr = ctypes.c_void_p()
    hr = CreateInstance(factory_ptr, None, ctypes.byref(iid), ctypes.byref(obj_ptr))
    Release(factory_ptr)
    assert hr == 0 and obj_ptr.value, f"CreateInstance failed: {hr:#x}"
    return obj_ptr


def get_token_string(token_ptr: ctypes.c_void_p, name: str | None):
    # ISpObjectToken vtable: IUnknown(3) + ISpDataKey(12); GetStringValue is slot 6.
    GetStringValue = ctypes.WINFUNCTYPE(
        ctypes.c_long,
        ctypes.c_void_p,
        ctypes.c_wchar_p,
        ctypes.POINTER(ctypes.c_void_p),
    )(vtable(token_ptr)[6])
    value_ptr = ctypes.c_void_p()
    hr = GetStringValue(token_ptr, name, ctypes.byref(value_ptr))
    if hr != 0:
        return hr, None
    assert value_ptr.value, "GetStringValue returned a null string"
    text = ctypes.wstring_at(value_ptr.value)
    ctypes.WinDLL("ole32").CoTaskMemFree(value_ptr)
    return hr, text


def read_wave_format(stream_ptr: ctypes.c_void_p):
    # ISpStreamFormat vtable: IUnknown(3) + ISequentialStream(2) + IStream(9); GetFormat is slot 14.
    GetFormat = ctypes.WINFUNCTYPE(
        ctypes.c_long,
        ctypes.c_void_p,
        ctypes.POINTER(GUID),
        ctypes.POINTER(ctypes.POINTER(WAVEFORMATEX)),
    )(vtable(stream_ptr)[14])
    format_id = GUID()
    wave_ptr = ctypes.POINTER(WAVEFORMATEX)()
    hr = GetFormat(stream_ptr, ctypes.byref(format_id), ctypes.byref(wave_ptr))
    assert hr == 0 and wave_ptr, f"GetFormat failed: {hr:#x}"
    wave = WAVEFORMATEX()
    ctypes.memmove(ctypes.byref(wave), wave_ptr, ctypes.sizeof(WAVEFORMATEX))
    ctypes.WinDLL("ole32").CoTaskMemFree(ctypes.cast(wave_ptr, ctypes.c_void_p))
    return format_id, wave


def main() -> None:
    received = []
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", 13460))
    srv.listen(5)
    srv.settimeout(2.0)

    def handle_client(conn: socket.socket) -> None:
        conn.settimeout(0.8)
        while True:
            try:
                data = conn.recv(4096)
                if not data:
                    break
                received.append(data.decode("utf-8", "replace"))
            except (socket.timeout, OSError):
                break
        conn.close()

    def accept_loop() -> None:
        end = time.time() + 2.0
        while time.time() < end:
            try:
                c, _ = srv.accept()
                threading.Thread(target=handle_client, args=(c,), daemon=True).start()
            except (socket.timeout, OSError):
                break

    t = threading.Thread(target=accept_loop, daemon=True)
    t.start()

    os.environ["VOXDECK_SPEECH_PORT"] = "13460"
    os.environ["VOXDECK_SPEECH_TOKEN"] = "sapitok"
    arch = "x86" if ctypes.sizeof(ctypes.c_void_p) == 4 else "x64"
    dll_path = os.path.join(os.path.dirname(__file__), "out", arch, "sapi.dll")
    sapi = ctypes.WinDLL(dll_path)
    sapi.DllGetClassObject.argtypes = [ctypes.POINTER(GUID), ctypes.POINTER(GUID), ctypes.POINTER(ctypes.c_void_p)]
    sapi.DllGetClassObject.restype = ctypes.c_long
    ctypes.WinDLL("ole32").CoTaskMemFree.argtypes = [ctypes.c_void_p]

    voice_ptr = create_instance(sapi, CLSID_SpVoice, IID_ISpVoice)
    # ISpVoice vtable: IUnknown(3) + ISpNotifySource(7) + ISpEventSource(3) + ISpVoice:
    # 13=SetOutput, 14=GetOutputObjectToken, 15=GetOutputStream, 16=Pause, 17=Resume,
    # 18=SetVoice, 19=GetVoice, 20=Speak, 28=SetRate, 30=SetVolume
    voice_vtbl = vtable(voice_ptr)
    SetOutput = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_int)(voice_vtbl[13])
    GetOutputStream = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p))(voice_vtbl[15])
    SetVoice = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.c_void_p)(voice_vtbl[18])
    GetVoice = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p))(voice_vtbl[19])
    Speak = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.c_wchar_p, ctypes.c_uint32, ctypes.POINTER(ctypes.c_uint32))(voice_vtbl[20])
    SetRate = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.c_long)(voice_vtbl[28])
    SetVolume = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.c_uint16)(voice_vtbl[30])

    # Prism's SAPI backend creates CLSID_SpObjectTokenCategory, selects SPCAT_VOICES and
    # enumerates one VoxDeck token.
    category_ptr = create_instance(sapi, CLSID_SpObjectTokenCategory, IID_ISpObjectTokenCategory)
    category_vtbl = vtable(category_ptr)
    # IUnknown(3) + ISpDataKey(12) + ISpObjectTokenCategory: SetId=15, EnumTokens=18
    SetId = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.c_wchar_p, ctypes.c_int)(category_vtbl[15])
    EnumTokens = ctypes.WINFUNCTYPE(
        ctypes.c_long,
        ctypes.c_void_p,
        ctypes.c_wchar_p,
        ctypes.c_wchar_p,
        ctypes.POINTER(ctypes.c_void_p),
    )(category_vtbl[18])
    assert SetId(category_ptr, SPCAT_VOICES, 0) == 0
    assert SetId(category_ptr, SPEECH_SERVER_VOICES, 0) != 0, "Speech Server v11 category must be absent"

    enum_ptr = ctypes.c_void_p()
    assert EnumTokens(category_ptr, None, None, ctypes.byref(enum_ptr)) == 0 and enum_ptr.value
    enum_vtbl = vtable(enum_ptr)
    # IUnknown(3) + Next=3, Skip=4, Reset=5, Clone=6, Item=7, GetCount=8
    Next = ctypes.WINFUNCTYPE(
        ctypes.c_long,
        ctypes.c_void_p,
        ctypes.c_uint32,
        ctypes.POINTER(ctypes.c_void_p),
        ctypes.POINTER(ctypes.c_uint32),
    )(enum_vtbl[3])
    GetCount = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.POINTER(ctypes.c_uint32))(enum_vtbl[8])

    count = ctypes.c_uint32(0)
    assert GetCount(enum_ptr, ctypes.byref(count)) == 0 and count.value == 1
    token_ptr = ctypes.c_void_p()
    fetched = ctypes.c_uint32(0)
    assert Next(enum_ptr, 1, ctypes.byref(token_ptr), ctypes.byref(fetched)) == 0
    assert token_ptr.value and fetched.value == 1
    exhausted = ctypes.c_void_p()
    assert Next(enum_ptr, 1, ctypes.byref(exhausted), ctypes.byref(fetched)) == 1  # S_FALSE, end
    assert fetched.value == 0 and not exhausted.value

    hr, name = get_token_string(token_ptr, None)
    assert hr == 0 and name == "VoxDeck", f"token name was {name!r}"
    hr, language = get_token_string(token_ptr, "Language")
    assert hr == 0 and language == "409", f"token language was {language!r}"
    hr, display_name = get_token_string(token_ptr, "Name")
    assert hr == 0 and display_name == "VoxDeck", f"token display name was {display_name!r}"

    # ISpVoice::GetVoice must return the same non-null token, and SetVoice must accept it.
    current_token = ctypes.c_void_p()
    assert GetVoice(voice_ptr, ctypes.byref(current_token)) == 0 and current_token.value
    assert current_token.value == token_ptr.value, "GetVoice must return the enumerated VoxDeck token"
    hr, current_name = get_token_string(current_token, None)
    assert hr == 0 and current_name == "VoxDeck", f"GetVoice token name was {current_name!r}"
    assert SetVoice(voice_ptr, current_token) == 0
    release_com(current_token)

    # ISpVoice::GetOutputStream returns a minimal ISpStreamFormat with a PCM WAVEFORMATEX.
    assert SetOutput(voice_ptr, None, 1) == 0
    output_ptr = ctypes.c_void_p()
    assert GetOutputStream(voice_ptr, ctypes.byref(output_ptr)) == 0 and output_ptr.value
    format_id, wave = read_wave_format(output_ptr)
    assert bytes(format_id) == bytes(SPDFID_WaveFormatEx)
    assert wave.wFormatTag == 1 and wave.nChannels == 1
    assert wave.nSamplesPerSec == 22050 and wave.wBitsPerSample == 16
    assert wave.nBlockAlign == 2 and wave.cbSize == 0

    # CLSID_SpStream accepts Prism's base stream and format.
    spstream_ptr = create_instance(sapi, CLSID_SpStream, IID_ISpStream)
    spstream_vtbl = vtable(spstream_ptr)
    # ISpStreamFormat::GetFormat=14, ISpStream::SetBaseStream=15
    SetBaseStream = ctypes.WINFUNCTYPE(
        ctypes.c_long,
        ctypes.c_void_p,
        ctypes.c_void_p,
        ctypes.POINTER(GUID),
        ctypes.POINTER(WAVEFORMATEX),
    )(spstream_vtbl[15])
    assert SetBaseStream(spstream_ptr, None, ctypes.byref(SPDFID_WaveFormatEx), ctypes.byref(wave)) == 0
    sp_format_id, sp_wave = read_wave_format(spstream_ptr)
    assert bytes(sp_format_id) == bytes(SPDFID_WaveFormatEx)
    assert sp_wave.wFormatTag == 1 and sp_wave.nChannels == 1 and sp_wave.nSamplesPerSec == 22050
    assert SetOutput(voice_ptr, spstream_ptr, 0) == 0
    stored_output = ctypes.c_void_p()
    assert GetOutputStream(voice_ptr, ctypes.byref(stored_output)) == 0 and stored_output.value
    release_com(stored_output)

    assert SetRate(voice_ptr, 2) == 0
    assert SetVolume(voice_ptr, 85) == 0
    stream_num = ctypes.c_uint32(0)
    assert Speak(voice_ptr, "Swamp: Zombie approaching from the north!", 2, ctypes.byref(stream_num)) == 0
    assert Speak(voice_ptr, "", 2, ctypes.byref(stream_num)) == 0

    release_com(spstream_ptr)
    release_com(output_ptr)
    release_com(enum_ptr)
    release_com(token_ptr)
    release_com(category_ptr)
    release_com(voice_ptr)

    time.sleep(0.4)
    srv.close()

    lines = [ln for blk in received for ln in blk.splitlines() if ln.strip()]
    parsed = [json.loads(ln) for ln in lines]
    print(f"Verified {len(parsed)} SAPI 5 bridge messages:")
    for item in parsed:
        print(" ", item)
    assert len(parsed) == 2
    assert parsed[0]["op"] == "speak"
    assert parsed[0]["source"] == "sapi"
    assert parsed[0]["token"] == "sapitok"
    assert parsed[0]["interrupt"] is True
    assert parsed[0]["text"] == "Swamp: Zombie approaching from the north!"
    assert parsed[1]["op"] == "cancel"
    print("SAPI 5 COM BRIDGE LIVE TEST PASSED!")


if __name__ == "__main__":
    main()
