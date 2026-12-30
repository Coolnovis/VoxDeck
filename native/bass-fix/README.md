# BASS update retry shim

Small x64 Windows DLL that VoxDeck puts in place of a game's own
`sound_lib/lib/x64/bass.dll` when its Audiogame Manager recipe sets
`"bassUpdateRetry": true` (currently only `rs-games`).

## Why

RS Games bundles Un4seen BASS 2.4.16.7 through `sound_lib`. After
`BASS_ChannelPlay` its `sound.py` immediately calls `BASS_ChannelUpdate`. BASS's
automatic update thread can still be updating that new stream. The call then
returns FALSE with error 14 (`BASS_ERROR_ALREADY`), and `sound_lib` raises
`BassError: 14`, which stops the login music (and on the phone stopped the
launch sequence). Wine's PulseAudio path makes the race easier to hit.

Official BASS 2.4.18.3 does not remove the race: both DLLs still return error 14
from `BASS_ChannelUpdate` in a concurrent-update probe. Its licence is also
free only for non-commercial use, and the licence covers only "your own
software, not the publishing of other's software", so VoxDeck does not bundle
any BASS binary.

## What it does

`bass_shim.c` is a freestanding DLL (only `kernel32` imported, no C runtime, no
TLS directory). It implements `BASS_ChannelUpdate`: if the game's BASS returns
error 14, it waits 1 ms and retries up to 100 times, then reports success
because BASS's own update thread is filling the buffer. All other exports are
forwarded by `bass_exports.def` to `bass_real.dll`, which is the game's own DLL
kept beside the shim. The list matches the 105 exports of the bundled x64 BASS
2.4.16.7.

`AudiogameInstaller.applyRecipeAudioFix()` swaps the files once at game install,
when the recipe opts in. The launch path does not touch the game's DLLs. To
patch an existing install, reinstall the game, or launch it once on build 19,
which still had the temporary per-launch patch. It only touches
`sound_lib/lib/x64/bass.dll` in 64-bit PE form.

## Build

```sh
ZIG=/path/to/zig native/bass-fix/build.sh
cp native/bass-fix/out/x64/bass.dll app/src/main/assets/voxdeck/bass-fix/x64/bass.dll
```
