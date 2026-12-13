**English** | [Bahasa Indonesia](CHANGELOG.id.md)

# KomiKita changelog

## Unreleased

- Keep the reader menu and page slider visible in landscape, even with auto scroll controls enabled.
- Keep reading modes, rotation options, the Apply button and long-press actions readable on narrow screens and with larger text.
- Keep the page number from covering the next chapter title between chapters.
- Explain when no migration destinations are available and show Continue only after a source is selected.
- Hide old results when the search text changes and show a message above the keyboard when no results match the filters.
- Keep reading progress visible in the Monochrome theme and preserve the grid style when tapping the active grid button.
- Give chapter names more room in Updates with large text and translate the auto scroll and volume key settings into Indonesian.
- Stop reporting filtered chapters as missing and show active filters consistently on tablets.
- Keep comic titles visible in narrow compact grids and show the full reading time with larger text.
- Improve contrast on the In library button and keep scrolling text out of the Activity and Settings headers.
- Open the correct setting when search results share a name and translate time format options into Indonesian.
- When reading online, load nearby pages while other images download and give the page you jump to priority.
- Merge Mihon upstream through `f7f294511`, adding reader auto scroll, predictive back animations, Material 3 `ModalBottomSheet`, WebView user-agent/client-hints/third-party cookie fixes, unknown scanlator exclusion, and Kotlin 2.5.0 / Compose BOM 2026.12.00 / WebGPU viewer 60 updates.
- Merge Mihon upstream through `0cbc0f171`, adding extension store icons, prioritizing the selected page and current chapter in online reader loading, and fixing list key, intent handling, and wheel picker crashes.
- Merge Mihon upstream through `ede052af1`, updating WebGPU viewer to version 57 with fast rendering, final-tile display, and custom upscaler/downscaler settings. Retain KomiKita's newer XML dependency and direct resource imports.
- Protect hidden categories with Android biometrics or device credentials, with automatic locking in the background and protected reader entry points.
- Exclude hidden titles from Continue reading, history, updates, notifications, widgets, and reading recaps, including titles that also belong to visible categories.
- Swipe through up to five Continue reading recommendations and resume from new chapter notifications.
- Export diagnostic logs with app and device details, bounded collection time, and redacted URLs, credentials, and hidden titles.
- Record daily reading activity for current and best streaks, yearly completed chapters, time, top titles, and monthly recaps. Daily activity begins with this version and is not yet included in backups.
- Add original emulator screenshots to both READMEs and a reproducible demo script.

## 1.0.6 — 2026-11-03

### Library

- Continue reading keeps the most recently opened comic selected while it has unread chapters.
- After catching up, the card switches to an unread comic with the newest chapter update. Sources without upload dates use the chapter fetch time as a fallback.
- Suggestions respect the comics visible in the current collection and its filters.

### Fixes

- Manual **Check for updates** now requests fresh release information instead of reusing a cached response.

## 1.0.0 — 2026-11-02

- KomiKita branding for the app name, icons, splash screen, notifications, documentation, store metadata, and releases.
- Separate application ID: `app.komikita`.
- Telemetry disabled by default; GitHub release APKs, including FOSS, enable app updates from the KomiKita repository. Local and CI builds keep the updater disabled by default.
- Hide categories and their comics, and extensions and their sources.
- Optional extension icon badges in the library.
- Rust module for chapter processing with a Kotlin fallback.
- Reader battery saver setting with display refresh rate selection.
- Fixes for version comparisons, chapter number validation, and the telemetry manifest.
- English project documentation with linked Indonesian versions and localized store descriptions.

Changes made before the fork are recorded in the [upstream changelog](docs/UPSTREAM_CHANGELOG.md).
