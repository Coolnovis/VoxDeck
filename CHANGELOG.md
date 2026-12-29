# Changelog

## Unreleased

### Fixed
- Mali gamescope payload `20261227.2-mali` (gamescope A63) for the vc33 black picture on Gamescope + Mali Venus: a shm Wayland commit on a gamenative-drm session is signaled ready instead of waiting on a memory fence that has no fd (the vc33 EBADF waitable error), the commit done path requests a focus reroll when its window is not focused, and `gamenative A63:` lines on stderr log the commit/focus chain for the next `wine_debug.log`.
- Mali gamescope payload `20261227.1-mali` (gamescope A62) for the black picture on Gamescope + Mali Venus: the pool-backed scan-out image now takes the storage-shadow path on a gamenative-drm session (only TRANSFER_DST, not STORAGE), and rate-limited `gamenative A62:` lines on stderr log every present/composite/commit decision for the next `wine_debug.log`.
- Mali Venus switch: the unset state (Auto) now survives a save. The `maliVenus` container extra is written only for an explicit On or Off, so an Auto container stays Auto and a G2-Ultra still keeps Venus off. Explicit On and explicit Off behave as before.
- The Mali Venus switch in the Graphics tab is now a three-way choice: Auto, On, Off. Auto is the default.
- The default container config dialog now saves the Mali Venus switch, so new containers and container resets use the chosen state and the spoken launch status matches the route that runs.
- `mali-venus-pins.yml` now declares `permissions: contents: read`.
- Wine Access (`android-wine-access.exe`) now starts explicitly in every Wine container session (X11 and Gamescope, including custom games), once the guest Wine server is up. Wine does not process the HKLM `Run` key on an `explorer /desktop` launch, so the bridge never started before. Missing files and an already-running bridge are handled safely.
- Audiogame Manager installer launches now fall back to the normal installer when a silent install did not install the game, so Wine Access can read and complete the setup wizard. Working silent installs are unchanged.
- Container settings now has a "Use Wine Access" switch next to "Report to games as". It is on by default for every container. Turning it off stops the explicit Wine Access launch in X11, Gamescope and installer setup launches.
- Wine Access startup now gets `VOXDECK_SPEECH_PORT`, `VOXDECK_SPEECH_TOKEN` and `WINEDLLOVERRIDES` explicitly, waits for the live speech bridge port before launch, and writes `drive_c/voxdeck/wine-access/startup.log` in the prefix with the bridge state, exit code and any error output.
