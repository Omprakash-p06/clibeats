# CLIBeats 3.2.0

## Privacy & anonymized data

- **Share anonymized data** in Settings → Account now matches the CLI settings style with a clear toggle and simple description.
- Added a clean CLI consent dialog offering **Share**, **Ask later** (re-prompts every 3 days), or **Never** (permanently opts out), with non-wrapping button layout.
- Improved daily activity ping reliability so failed or offline plays don't silently burn the day's quota.

## Downloads & Local Library

- **One simple download folder (`Music/CLIBeats`):** Every download saves directly into `Internal Storage/Music/CLIBeats/` as a lossless `.opus` or `.m4a` file with title, artist, album, cover art, and synced/syllable lyrics embedded — no manual export or folder pickers needed. Downloads automatically appear in both **Library → Downloaded** and **Library → Local → Folders → CLIBeats**, and older private app-storage downloads migrate automatically on launch.
- **Two-option download removal & batch delete:** Removing one, multiple selected, or all downloads lets you choose **Remove from Downloaded only** (keeps the audio file in `Music/CLIBeats` / Local Music) or **Delete file(s) from phone** (removes from Downloaded and deletes from `Music/CLIBeats`). Externally deleted files also sync out of Downloaded on open and rescan.
- **Faster downloads:** Streams chunk 0 and all remaining byte ranges concurrently (up to 6 parallel range connections and 3 concurrent track downloads) and prefetches cover art + lyrics in parallel with audio bytes so finalizing adds near-zero delay.
- **Accurate, faster local rescan:** Externally deleted files (including from `Music/CLIBeats` and MediaStore) are reliably pruned on rescan, even when another configured folder is unavailable. Incremental rescan, MediaStore metadata fast-path, higher parallelism, and content-addressed album cover deduplication keep rescans sub-second for 100+ tracks.
- **Deleted download fallback:** Going back to a deleted downloaded or local song automatically resolves and plays its matched online YouTube Music equivalent instead of failing.

## Library, History, Search & Settings

- **A–Z ↑ / Z–A ↓ sorting & Folders views:** Added descending Z–A sorting (with descending fast-scrollbar support) everywhere A–Z sorting exists (Tracks, Artists, Albums, Folders, and Playlist Album sort), plus Small Grid / Large Grid / List / Details view switching in **Library → Folders**.
- **Unlimited playback history & History settings:** Removed the automatic history cap (backed by fast SQL `GROUP BY` play summaries) so full-year and multi-year Year Recap is never cut off. Centralized clearing for Playback History (all, online-only, or local-only) and Recent Searches in **Settings → History** behind CLI confirmation prompts, while keeping `[ CLEAR ]` on Home's Recently Played section.
- **Daily Downloads backup rotation:** `Keep a copy in Downloads` is enabled by default and reliably deletes the previous day's backup in `Download/CLIBeats/` so only the latest snapshot remains.
- **UI & Accent polish:** Album-art accent colors now require a visually prominent, human-visible area share (ignoring tiny dark specks), removed the outer grey border box on the Search tab, and highlighted Settings section headings in the active accent color.

## Charts, Playlists, Now Playing, Queue & Widgets

- **Charts & Top 50:** Always shows Global and home-country YouTube charts plus country charts for your selected music languages (e.g. Japan for Japanese), hides unselected language-specific charts, and adds Small Grid / Large Grid / List / Details view switching inside Charts & Top 50.
- **YouTube Music playlists & picker:** Remove tracks directly from signed-in YouTube Music playlists (with full Brand Account session context), and the Add to Playlist dialog opens full-height showing both YouTube Music and App playlists cleanly from top to bottom.
- **Now Playing widescreen art toggle:** Music-video / widescreen YouTube thumbnails display cleanly cropped to square by default; double-tap the cover art to toggle full uncropped `16:9` landscape framing without clashing with left/right track swipes.
- **Queue accuracy:** Prevented consecutive duplicate Add to Queue / Play Next entries (re-adding after another song still works), fixed "Queue before radio = OFF" when Shuffle is enabled, and fixed Autoplay Radio, queue restore, and prefetch when duplicate tracks exist in the queue.
- **Widgets & Year Recap reliability:** Fixed Android 12–16 cold-start `ForegroundServiceDidNotStartInTimeException` on widget taps, fixed widget Pause while buffering, fixed edge-to-edge padding on Year Recap empty/loading states, and locked pager/controls safely during "Save all".
