# Changelog

## Unreleased

### Fixed
- Mali Venus switch: the unset state (Auto) now survives a save. The `maliVenus` container extra is written only for an explicit On or Off, so an Auto container stays Auto and a G2-Ultra still keeps Venus off. Explicit On and explicit Off behave as before.
- The Mali Venus switch in the Graphics tab is now a three-way choice: Auto, On, Off. Auto is the default.
- The default container config dialog now saves the Mali Venus switch, so new containers and container resets use the chosen state and the spoken launch status matches the route that runs.
- `mali-venus-pins.yml` now declares `permissions: contents: read`.
