# CLIBeats 3.2.0

## Privacy & anonymized data

- **Share anonymized data** in Settings → Account now matches the CLI settings style with a clear toggle and simple description.
- Added a CLI consent dialog offering **Share**, **Ask later** (re-prompts every 3 days), or **Never** (permanently opts out).
- Improved daily ping reliability so failed/offline plays don't silently burn the day's quota.

## Local library & downloads

- **Accurate, faster rescan:** Externally deleted files (including from `Downloads/CLIBeats` and MediaStore) are reliably pruned on rescan, even when another configured folder is unavailable. Incremental rescan, MediaStore metadata fast-path, higher parallelism, and content-addressed album cover deduplication keep rescans sub-second for 100+ tracks.
- **Native M4A (AAC) & Opus export:** Exports both Opus (`.opus`) and AAC (`.m4a`) streams losslessly with full title, artist, album, cover art, and synced/plain lyrics embedded.
- **Deleted download fallback:** Going back to a deleted downloaded or local song now automatically resolves and plays its matched online YouTube Music equivalent instead of failing.

## Library, History & Charts

- **A–Z ↑ / Z–A ↓ sorting:** Added descending Z–A sorting (with descending fast-scrollbar support) everywhere A–Z sorting exists (Tracks, Artists, Albums, Folders, and Playlist Album sort).
- **Centralized History controls:** Moved clearing for Playback History (all, online-only, or local-only), Recently Played, and Recent Searches into **Settings → History** behind CLI confirmation prompts, with individual removal available from song menus.
- **Charts & Top 50 filtering:** Always shows Global and country-specific charts while hiding unselected language-specific charts (such as Haryanvi, Punjabi, or Tamil weekly videos unless those languages are selected).
