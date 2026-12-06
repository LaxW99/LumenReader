# Lumen Reader for Android

A lightweight, offline-first EPUB reader with an in-app XHTML source editor. The app uses Android WebView for reading and a locally bundled CodeMirror 5 editor for source editing. EPUB files are unpacked and repacked on-device; there are no runtime network requests and no third-party Android SDK dependencies.

## Features

- Open EPUB files through Android's document picker.
- Read EPUB spine XHTML in a typography-focused, scrollable reader with paper, warm and night themes.
- Adjust text size and reading width.
- Navigate chapters from the chapter picker or previous/next controls.
- Switch between reading and source editing using the toolbar, two-finger double tap, or two-finger swipe left. Gesture shortcuts can be configured or disabled in Reader settings.
- Edit all XHTML/HTML documents found in the EPUB, not only the currently displayed chapter. The source picker also exposes common text assets such as CSS, OPF/NCX/XML, SVG, JavaScript, JSON and TXT files.
- CodeMirror source editor with HTML/XML syntax highlighting, line numbers, bracket matching, auto-closing tags, search, undo and redo.
- Return to the updated chapter and restore the edited paragraph's structural position and viewport offset where possible.
- Changes are staged in the app's private workspace. Save stays disabled until actual content differs from the opened EPUB. Save overwrites the opened document; Save As creates a separate EPUB.
- The EPUB `mimetype` entry is written first and stored uncompressed when rebuilding the archive.

## Requirements

- Android 6.0 (API 23) or later.
- Internet access is needed only by GitHub Actions / Android Studio while downloading the Android Gradle Plugin and Android SDK. The installed app itself does not need network access.

## Build an APK with GitHub Actions (no coding required)

1. Sign in to GitHub and create a new repository. A private repository is fine.
2. Download this project ZIP from the ChatGPT conversation and extract it on your computer.
3. Open the new GitHub repository. Choose **Add file → Upload files**, then drag in the *contents* of the extracted project folder. Include the hidden `.github` folder so `.github/workflows/android.yml` is uploaded. On Windows, turn on **View → Show → Hidden items** in File Explorer first; on macOS, press **Command + Shift + .** in Finder to show hidden files. Commit the upload to the `main` branch.
4. Open the repository's **Actions** tab. Select **Build Android APK**. The workflow should start automatically after the commit. The first run may ask you to enable GitHub Actions; approve it.
5. When the workflow shows a green check mark, open the completed run. Scroll to **Artifacts** and download **lumen-reader-debug-apk**.
6. Extract that artifact ZIP. It contains `app-debug.apk`. Transfer the APK to your Android phone, tap it, and approve Android's “Install unknown apps” prompt for the app you used to open it.

For future updates, upload/commit the changed project files; the workflow will build a new APK automatically. You do not need to edit the code.

## Build route

This source package intentionally uses the GitHub Actions workflow above as its no-setup build path. It installs Gradle 8.9, JDK 17 and Android SDK Platform 35 on the hosted runner. No Gradle wrapper or local Android SDK is bundled in this ZIP.

## Project structure

- `app/src/main/java/com/inkwell/reader/MainActivity.java` — Android host, document picker, safe EPUB extraction/repacking, and JavaScript bridge.
- `app/src/main/assets/app/` — reader/editor interface and bundled CodeMirror files.
- `.github/workflows/android.yml` — cloud APK build.

## Scope and compatibility notes

This initial version is designed for reflowable EPUB novels whose reading content is XHTML/HTML in the EPUB spine. It displays one spine document at a time in a vertically scrolling reader. It does not yet implement fixed-layout EPUB pagination, DRM-protected books, audio/video media overlays, advanced RTL/vertical writing systems, or a complete Calibre-style EPUB package/metadata editor. The in-app source picker edits common text-based EPUB assets; it does not expose arbitrary binary assets such as images, audio or fonts. Complex publisher-specific CSS may render differently from dedicated commercial EPUB engines.

The editor preserves the rest of the EPUB package when rebuilding the ZIP, but it does not preserve every ZIP compression detail or every obscure per-entry ZIP extra field. Keep a backup of important source books before the first overwrite. “Save As…” is the safer way to create an independently recoverable edited copy.

## License notes

The Android application source in this project is provided for personal use and modification. The initial APK produced by the workflow is a debug build and is not Play Store-signed. CodeMirror 5.58.3 is bundled under its MIT license; see `app/src/main/assets/app/vendor/codemirror/LICENSE.txt`. CodeMirror copyright belongs to Marijn Haverbeke and contributors.
