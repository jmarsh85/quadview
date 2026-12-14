# QuadView

Android TV app (NVIDIA Shield, works on Fire TV too) that shows 1–4 web pages in a grid,
each in its own browser pane, all sharing one sign-in.

## Setup
1. Create a **public** GitHub repo named `quadview` and upload everything in this folder,
   including the hidden `.github` folder.
2. GitHub builds the app automatically (Actions tab, about 3–5 minutes).
3. On the Shield, install **Downloader** from the Play Store, enable
   "Install unknown apps" for it, and open:
   `https://github.com/jmarsh85/quadview/releases/latest/download/QuadView.apk`

## Presets
Edit `presets.json` in the repo (phone is fine). The app downloads it every time it opens.
Editing presets does not trigger a new build.

- `loginUrl`: page opened by the "Sign in / browse" button
- `desktopMode`: pretend to be a desktop browser (true/false)
- `videoOnly`: stretch the main video to fill the pane and hide the page around it
- `presets[].name`: button label
- `presets[].panes`: 1–4 links (1 = full screen, 2 = side by side, 3–4 = 2×2 grid)
- `presets[].audio`: which pane starts with sound (0 = first)
- `desktopMode` / `videoOnly` can also be set per preset

## Remote controls
| Key | Grid | Pointer mode |
|---|---|---|
| Arrows | pick pane (full screen: switch pane) | move pointer |
| OK | give that pane the sound | click |
| Hold OK | full screen on/off | — |
| Menu (☰) | pointer mode | exit pointer mode |
| Play/Pause | pause/play that pane | — |
| Rewind | reload that pane | — |
| Back | exit full screen / back to presets | exit pointer mode |

## Phone / computer remote
With QuadView open on the TV, visit the address shown at the top of its home screen
(e.g. `http://192.168.1.50:8765`) from any phone or computer on your home Wi-Fi.
Paste up to 4 links, tap **Launch on TV**. Regular YouTube links are converted automatically.
You can also save presets on the TV, and control sound, full screen, pause, reload and close.

## Updating
After this version, updates install from the TV home screen ("Check for app update")
or the phone remote ("TV app" section). Android asks you to confirm on the TV each time,
and the first time it asks you to allow QuadView to install apps.

## Keyboard and mouse
Click a pane with a mouse (or press Menu for the pointer) and a USB/Bluetooth keyboard types
straight into the page: arrows, Enter and Tab work on suggestion lists. Remote Back to finish.
The phone remote's "Type on the TV" box types into the selected field too.

## In-app controls (build 7+)
In the grid, **Menu** or **Back** opens the pane menu: change what's playing, add a pane,
sound, full screen, pause, reload, click & type, save layout, close pane, exit to home.
Left/right in the menu switches which pane it controls. "Change what's playing" opens the
Browse panel (search history and YouTube, filter by source, links on the page, or type a link)
while the other panes keep playing. Sources and suggestions come from your play history.

## Page navigation (build 8+)
Pane menu → **Navigate the page**: arrows jump between links and buttons (highlighted in blue),
OK opens. A small toolbar at the bottom of the pane has Back, Forward, Reload, Home, Pointer and Done:
press Menu to move into it. Back leaves navigation. Adding or closing panes no longer reloads the others.
