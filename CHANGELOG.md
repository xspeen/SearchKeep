# Changelog

## v1.2.0 — Dynamic Island

- New **Dynamic Island** overlay: a liquid-glass island pill that floats over
  whatever the user is doing and adapts to **their phone model** — it reads the
  device's real camera cutout / punch-hole position and centers itself on it
  (status-bar middle when the device has none), with per-device alignment
  (auto/center/left/right) and a height nudge.
- Because no two phones behave the same, the island is strictly
  permission-gated by the user: **Display over other apps** (overlay) is
  required for the island to appear at all, and **Notification access** is
  required to sense the device's media sessions and alerts.
- **Sensing:** live music with animated responsive waves + play/pause/skip
  controls, volume pop-up segments on volume change, battery level with
  charging bolt, and recent alerts surfaced from the device.
- **Quick note:** tap the pill to expand the glass drawer (springy
  Material-3-expressive drawer that drops down like an iOS Dynamic Island
  drawer) and save a note instantly — without opening the app. Notes land in
  the app's own storage on the next open ("1 note from Dynamic Island").
- **Gestures:** swipe the island away and it disappears until the next device
  event brings it back; swipe down to expand, swipe up to collapse; the
  overlay window itself resizes on expand so nothing under it is blocked.
- Clean customization inside the island: module toggles (music, volume,
  alerts, battery), position, height nudge, open-app shortcut, and turn-off.
  Restarted automatically after a device reboot while enabled.
- Design untouched: the island is a new asset (`assets/island.html`); the
  original design parts remain byte-identical and the SHA-256 gate is
  unchanged. The quick-note import is injected at runtime by the shell script.


## v1.1.2

- Smaller launcher icon: the logo now sits inside the adaptive-icon safe zone
  with comfortable margin instead of filling the whole visible circle (~91% ->
  ~70%). Legacy (Android 7-8) launcher tiles adjusted to match.
- Smaller splash screen logo: 124px/70px -> 96px/54px, per user request. This
  is the only design change in this release (applied via the documented design
  sync pipeline, design/SHA256SUMS updated accordingly); the original design
  snapshot parts stay untouched.


## v1.1.1

- Fixed pasted text clipping in the note editor: the note area now grows to fit
  the content (Keep-style), so long pasted text lays out over the note
  background instead of hiding behind the floating format bar. Design unchanged.

## v1.1.0

- Splash intro is now shown only on the first launch — returning users see the
  centered logo splash (SEARCH KEEP wordmark), then go straight into the app.
- Dictionary "Pronounce" and editor "Read aloud" now speak through native
  Android text-to-speech (Android WebView has no built-in Web Speech API).
- Reminders now produce real Android notifications, and the app requests the
  Android 13+ notification permission after onboarding.
- Full-screen edge-to-edge layout: the app fills the whole viewport including
  the area behind the status bar and display cutout (design safe areas still
  respected via viewport-fit=cover).
- Design unchanged — the bundled HTML stays byte-identical to the original,
  verified by SHA-256 on every CI build.

## v1.0.0

- Initial release.
