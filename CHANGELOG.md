# Changelog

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
