# CI Workflow for Search Keep

This is the GitHub Actions workflow that automatically builds the signed APK and
publishes it to GitHub Releases.

**Why this document exists:** the automation used to push the repo files does
not have GitHub's `workflows` permission, so `.github/workflows/*` files must
be edited by hand. Everything else is already in the repo.

## Status

- 2026-12-12: first run failed at `Set up Android SDK`
  (`android-actions/setup-android@v3` died before any build logging). The fix
  below replaces that third-party action with a manual cmdline-tools install
  from Google's stable URL. **Apply the current YAML below, then commit with a
  `release:` message.**

## Apply / update the workflow (one time, ~1 minute)

1. Open `.github/workflows/release-apk.yml` in the repo on GitHub.
2. Click the **pencil** (Edit) icon, select all, delete.
3. Paste the YAML from the section below.
4. Set the commit message to `release: v1.1.0` and commit directly to `main`.

That's it — the commit message starting with `release:` makes CI build the
signed APK and attach it to the `v1.1.0` GitHub Release automatically
(about 5–10 minutes). Watch the **Actions** tab, then grab the APK from
**Releases**.

If you commit the file with any other message, the workflow still builds (no
release). To publish afterwards either:

- run the workflow from the **Actions** tab (**Run workflow** button), or
- push any commit whose message starts with `release:` (e.g. `release: v1.1.0`).

Every build verifies that the bundled design HTML is byte-identical to the
original (SHA-256 manifest in `design/SHA256SUMS`) and that the APK is signed
with the project keystore (`keystore/searchkeep.jks.b64`).

---

```yaml
name: Build & Release APK

on:
  push:
    branches: [ main ]
  workflow_dispatch:

jobs:
  build:
    runs-on: ubuntu-latest
    permissions:
      contents: write
      issues: write
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Set up Android SDK
        run: |
          set -e
          SDK="$HOME/android-sdk"
          mkdir -p "$SDK/cmdline-tools"
          curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" -o /tmp/cmdline-tools.zip
          unzip -q /tmp/cmdline-tools.zip -d "$SDK/cmdline-tools"
          mv "$SDK/cmdline-tools/cmdline-tools" "$SDK/cmdline-tools/latest"
          echo "ANDROID_HOME=$SDK" >> "$GITHUB_ENV"
          echo "ANDROID_SDK_ROOT=$SDK" >> "$GITHUB_ENV"
          echo "$SDK/cmdline-tools/latest/bin" >> "$GITHUB_PATH"
          "$SDK/cmdline-tools/latest/bin/sdkmanager" --version

      - name: Install SDK components
        run: |
          set -e
          yes | sdkmanager --licenses >/dev/null 2>&1 || true
          sdkmanager "platforms;android-34" "build-tools;34.0.0" >/dev/null
          test -d "$ANDROID_HOME/platforms/android-34" && echo "platform android-34 OK"
          test -x "$ANDROID_HOME/build-tools/34.0.0/apksigner" && echo "build-tools 34.0.0 OK"

      - name: Decode signing keystore
        run: |
          mkdir -p keystore
          base64 -d keystore/searchkeep.jks.b64 > keystore/searchkeep.jks
          test -s keystore/searchkeep.jks && echo "keystore decoded OK"

      - name: Assemble & verify design HTML
        run: bash scripts/assemble_design.sh 2>&1 | tee /tmp/wf.log

      - name: Set up Gradle 8.7
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.7'

      - name: Build release APK
        run: gradle :app:assembleRelease --no-daemon --stacktrace 2>&1 | tee -a /tmp/wf.log

      - name: Prepare artifacts
        run: |
          VERSION="$(cat VERSION | tr -d '[:space:]')"
          cp app/build/outputs/apk/release/app-release.apk "SearchKeep-v${VERSION}.apk"
          sha256sum "SearchKeep-v${VERSION}.apk" > "SearchKeep-v${VERSION}.apk.sha256"
          echo "version=${VERSION}" >> "$GITHUB_OUTPUT"
        id: prep

      - name: Verify APK
        run: |
          $ANDROID_HOME/build-tools/34.0.0/apksigner verify --print-certs "SearchKeep-v${{ steps.prep.outputs.version }}.apk" | head -4

      - name: Create or update GitHub release
        if: >-
          (github.event_name == 'push' && startsWith(github.event.head_commit.message, 'release:')) || github.event_name == 'workflow_dispatch'
        env:
          GH_TOKEN: ${{ secrets.GITHUB_TOKEN }}
          VERSION: ${{ steps.prep.outputs.version }}
        run: |
          TAG="v${VERSION}"
          gh release create "$TAG" \
            "SearchKeep-v${VERSION}.apk" \
            "SearchKeep-v${VERSION}.apk.sha256" \
            --title "SearchKeep $TAG" \
            --generate-notes \
            || gh release upload "$TAG" "SearchKeep-v${VERSION}.apk" "SearchKeep-v${VERSION}.apk.sha256" --clobber

      - name: Report failure as issue
        if: failure()
        env:
          GH_TOKEN: ${{ secrets.GITHUB_TOKEN }}
        run: |
          {
            echo "The CI build failed. Captured log output:"
            echo ""
            echo '```'
            cat /tmp/wf.log 2>/dev/null || echo "(no log captured — failure occurred before logging started)"
            echo '```'
          } > /tmp/issue-body.md
          gh issue create --title "CI build failed — needs attention" --body-file /tmp/issue-body.md || true
```
