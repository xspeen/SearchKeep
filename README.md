# Search Keep (Android)

**Search Keep** — keep your notes, books, highlights and reminders, all searchable.

This is the native Android app of the original **SearchKeep** web design. The design
(`app/src/main/assets/index.html`) is included as a **byte-identical copy** of the
original HTML — nothing in it was changed, so the app looks and behaves exactly like
the design: same splash animation, same liquid-glass navigation, same themes,
same notes/labels/reminders/trash, same mascot.

## Screenshots

Real screenshots of the app — recorded from the exact design build shipped inside
the APK at phone dimensions, with the same runtime script the Kotlin shell injects:

<table>
  <tr>
    <td><img src="https://searchkeep-demo-72d2.zai-ai.site/media/01-intro.png" width="190" alt="Intro slides"><br><sub>Intro — first launch only</sub></td>
    <td><img src="https://searchkeep-demo-72d2.zai-ai.site/media/04-editor-paste.png" width="190" alt="Editor with pasted text"><br><sub>Pasted text lays out on the note background</sub></td>
    <td><img src="https://searchkeep-demo-72d2.zai-ai.site/media/06a-list-editor.png" width="190" alt="Checklist editor"><br><sub>List note with a checklist</sub></td>
    <td><img src="https://searchkeep-demo-72d2.zai-ai.site/media/07-home-grid.png" width="190" alt="Home grid"><br><sub>Home — masonry note grid</sub></td>
  </tr>
  <tr>
    <td><img src="https://searchkeep-demo-72d2.zai-ai.site/media/08-search.png" width="190" alt="Search sheet"><br><sub>Instant search</sub></td>
    <td><img src="https://searchkeep-demo-72d2.zai-ai.site/media/11-reminder-picker.png" width="190" alt="Reminder picker"><br><sub>Reminder picker</sub></td>
    <td><img src="https://searchkeep-demo-72d2.zai-ai.site/media/13-dictionary.png" width="190" alt="Dictionary drawer"><br><sub>Dictionary with pronunciation</sub></td>
    <td><img src="https://searchkeep-demo-72d2.zai-ai.site/media/14-settings.png" width="190" alt="Settings"><br><sub>Settings &amp; themes</sub></td>
  </tr>
</table>

## Demo video

A 2-minute walkthrough of the whole app — creating a note by typing, then **pasting
a long paragraph** (the editor grows so the pasted text lays out on the note
background), the colour palette, a checklist note, search, labels, reminders with
the drum picker, the dictionary drawer, settings, profile, and long-press select →
delete → trash:

<img src="https://searchkeep-demo-72d2.zai-ai.site/demo/searchkeep-demo.gif" width="280" alt="SearchKeep app demo (animated)">

▶ **Watch the full video:** [searchkeep-demo-72d2.zai-ai.site](https://searchkeep-demo-72d2.zai-ai.site)
· [download the MP4](https://searchkeep-demo-72d2.zai-ai.site/demo/searchkeep-demo.mp4) (2.4 MB)

## Install

Grab the latest APK from [**Releases**](../../releases) — open it on your phone and
allow "Install from unknown sources" when prompted. That's it.

- Requires Android 7.0 (API 24) or newer
- The app backs up its data with the system (notes, labels, prefs survive reinstalls
  that keep app data)

## How it works

The Kotlin shell is deliberately thin and faithful:

| Design capability | Native plumbing |
| --- | --- |
| Notes, labels, profile, prefs in `localStorage` | Served over `https://appassets.androidplatform.net` via `WebViewAssetLoader` for a stable, persistent origin |
| Animated splash & dark UI | Window theme matches `#0A090F` so the system splash blends into the in-app splash |
| `navigator.vibrate` feedback | `VIBRATE` permission |
| WebAudio chimes / dictionary audio | `mediaPlaybackRequiresUserGesture = false` so timer-driven sounds work |
| Image pickers (`accept="image/*"`) and JSON backup import | `WebChromeClient.onShowFileChooser` bridge to the system picker |
| "Export backup" (Blob + `<a download>`) | In-page blob fetch → `NativeBridge.saveBlob` → public **Downloads** folder (MediaStore on Android 10+, file API with permission prompt on 8.x and older) |
| Keyboard lifting toolbars | `adjustResize` + the design's own `visualViewport` logic |
| Web Share / clipboard | Passed through to the system where the WebView supports it, with the design's own fallbacks |
| Dictionary "Pronounce" & "Read aloud" (`speechSynthesis`) | WebView has no Web Speech API — a runtime shim forwards utterances to native Android TTS |
| Reminder notifications (`Notification` API) | WebView has no Web Notifications — a runtime shim maps them to real Android notifications with the `POST_NOTIFICATIONS` runtime permission (requested once, after onboarding) |
| Full-viewport layout (`viewport-fit=cover`, `env(safe-area-inset-*)`) | Edge-to-edge window + `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`; on WebViews too old to resolve `env()` the shell letterboxes with the design background instead |
| Intro shown once | Returning launches go straight from the splash logo into the app (runtime flag, no design change) |

## Dynamic Island (v1.2.0)

A liquid-glass island that floats over whatever you're doing and adapts to
**your phone model** — it reads the device's real camera cutout / punch-hole
position and centers itself on it (status-bar middle when the device has none).

Every phone behaves differently, so the island is **permission-gated by you**:

- **Display over other apps** — required for the island to appear at all
- **Notification access** — required to sense your device's music and alerts

What it does once granted:

- **Music** — animated responsive waves, track info, play/pause/skip for any
  player on the device
- **Volume** — pop-up segments whenever the volume changes; live slider in
  the drawer
- **Battery & alerts** — level + charging bolt; recent alerts from the device
- **Quick note** — tap the pill: the glass drawer drops down, jot a note,
  save it *without opening the app* — it lands in Search Keep on next open
- **Gestures** — swipe the island away (it comes back on the next device
  event), swipe down to expand, swipe up to collapse
- **Customization** — module toggles, position (auto/center/left/right),
  height nudge, all inside the island drawer

The island is a new asset (`assets/island.html`); the original design parts
stay byte-identical behind the SHA-256 gate.


## Build it yourself

```bash
bash scripts/assemble_design.sh    # rebuilds assets/index.html from the verified design parts
gradle :app:assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

The original design HTML is kept under `design/` as five parts with a SHA-256
manifest (`design/SHA256SUMS`). `scripts/assemble_design.sh` reassembles it and
**fails the build if even one byte differs** from the original design — CI runs
this on every build, so every APK is cryptographically guaranteed to contain
the untouched design.

CI (`.github/workflows/release-apk.yml`) builds every push and **publishes a GitHub
Release with the signed APK whenever a commit message starts with `release:`**.

To cut a new version: bump `VERSION` + `versionCode`/`versionName` in
`app/build.gradle.kts`, then commit with a message starting `release:` — the
workflow attaches the new APK to the release tag.

## Signing note

The release signing key lives in this repo (`keystore/searchkeep.jks.b64`, decoded by
CI before building) so every build produces the same signature and app updates
install over each other. That is fine for a personal app distributed via GitHub
Releases. **If you ever publish to Play Store or distribute widely, generate a new
private key and keep it out of the repo.**
