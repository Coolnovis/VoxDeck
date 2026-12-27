# Changelog

## Unreleased

### Fixed
- Mali gamescope payload `20261227.1-mali` (gamescope A62) for the black picture on Gamescope + Mali Venus: the pool-backed scan-out image now takes the storage-shadow path on a gamenative-drm session (only TRANSFER_DST, not STORAGE), and rate-limited `gamenative A62:` lines on stderr log every present/composite/commit decision for the next `wine_debug.log`.
- Mali Venus switch: the unset state (Auto) now survives a save. The `maliVenus` container extra is written only for an explicit On or Off, so an Auto container stays Auto and a G2-Ultra still keeps Venus off. Explicit On and explicit Off behave as before.
- The Mali Venus switch in the Graphics tab is now a three-way choice: Auto, On, Off. Auto is the default.
- The default container config dialog now saves the Mali Venus switch, so new containers and container resets use the chosen state and the spoken launch status matches the route that runs.
- `mali-venus-pins.yml` now declares `permissions: contents: read`.
