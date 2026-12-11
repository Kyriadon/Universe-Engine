# Universe Engine

Explore the real universe on foot. You start standing on Mauna Kea at the real date and time (1.7 m eye height), then walk, fly
and warp across the real solar system, out to the stars and down to a black hole. Real planets, real star positions,
special relativity and a ray-traced black hole, all in a native desktop window (Java, LWJGL, OpenGL 3.3). No browser needed.

Made by [Kyriadon](https://kyriadon.xyz).

## Features
- The solar system from JPL J2000 orbital elements, with light-travel time, atmospheres and baked planet maps
- 18,543 real stars from the HYG catalogue
- Special relativity: switch to relativistic mode to see aberration, Doppler shift and beaming
- Sgr A*, the Milky Way's black hole, rendered with ray tracing (Schwarzschild)
- HDR rendering with auto exposure, bloom and tone mapping
- Time control: speed up, slow down, reverse, pause, or jump back to the real "now"
- A launcher where you choose your resolution (720p to 4K), window mode, performance options and edit the HUD before you fly

## Requirements
- A GPU and driver with **OpenGL 3.3** (integrated graphics such as Intel UHD works)
- 64-bit Windows, Linux or macOS
- To build from source: a full **JDK 17 or newer** (not just a JRE)

## Play
1. Download the latest release from the **Releases** page of this repository.
2. Extract the **whole folder** (keep `UniverseEngine.exe`, `app`, `runtime` and `assets` together).
3. Run `UniverseEngine.exe`, pick your settings and press **Launch**.

The launcher hides while the engine runs and comes back when you quit it. Your settings are saved automatically.

## Build from source
```
gradlew run            # opens the launcher straight from source
gradlew runEngine      # starts the engine directly with your saved settings (no launcher)
gradlew buildExe       # builds dist/UniverseEngine/UniverseEngine.exe with its own Java runtime and the assets
```
On Linux and macOS use `./gradlew` (or `./run.sh` for the launcher). `buildExe` builds a native launcher for the system you run it
on, so use Windows to get `UniverseEngine.exe`. Gradle downloads LWJGL automatically on the first build.

## The launcher
- **Play:** news and the Launch button (Enter also launches)
- **Display:** resolution presets (720p, 1366x768, 900p, 1080p, 1440p, 4K or native), fullscreen / windowed / borderless,
  VSync, frame limit, render scale, dynamic resolution, field of view, exposure
- **Controls:** mouse sensitivity, invert look, starting speed, start time of day, key reference
- **HUD:** live preview, choose which lines show, size, screen corner, accent colour, panel background
- **Advanced:** launcher fullscreen (also F11), reduce motion, memory for the engine, open the log, reset settings

**Reduce motion** turns off the hero panel tilt, the flowing gradient text and the page fades, so everything changes instantly.

### Files the game writes
Next to the exe (or in `~/.universe-engine` if that folder is read-only):
- `settings.properties` your settings
- `logs/latest.log` what the engine printed on its last run

If the engine closes unexpectedly, the launcher returns, shows the error and takes you to **Advanced**, where you can open the log.

### Running on a laptop or an older GPU
Lower **Render scale**, keep **Dynamic resolution** on, set a **Frame limit** (this also saves battery) and choose a lower resolution.
Press **F10** in game to toggle dynamic resolution.

## Controls
| Key | Action |
| --- | --- |
| W A S D | Move |
| Space / Ctrl | Up / down (in flight) |
| Mouse | Look |
| Q / E | Roll |
| Shift | Move 5x faster |
| Mouse wheel | Change speed |
| Tab, 0-9, M, B | Pick a target (0 Sun, 1 Mercury ... 9 Pluto, M Moon, B Sgr A*) |
| G | Go to the target |
| L | Land / lift off |
| V | Switch between warp and relativistic mode |
| , and . | Time slower / faster |
| R | Reverse time |
| P | Pause |
| N | Back to the real "now" |
| [ and ] | Exposure |
| H | Show / hide help text |
| F10 | Dynamic resolution on / off |
| F11 | Fullscreen on / off |
| Esc | Quit |

## Known limits
- Terrain is bump-shaded on a sphere of true radius
- The Moon uses mean orbital elements, and some moon phases are arbitrary
- The Sgr A* accretion disc is hypothetical
- No comets or asteroids yet; only Saturn has rings

## Fonts
The interface and HUD use **Outfit** and **JetBrains Mono** (SIL Open Font License, licence files included in
`src/main/resources/fonts`). They are set in `Theme.java`.

## Credits
- Stars: HYG Database v4.1 (astronexus), CC BY-SA 4.0
- Earth and Moon maps: three.js example textures (NASA-derived)
- Other planet maps: threex.planets / planetpixelemporium (James Hastings-Trew, free for non-commercial use with credit)
- Graphics and windowing: [LWJGL](https://www.lwjgl.org)
