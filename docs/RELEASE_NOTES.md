# CLIBeats 3.2.0

## Privacy & anonymized data

- **Share anonymized data** in Settings → Account now matches the CLI settings style with a clear toggle and simple description.
- Added a CLI consent dialog offering **Share**, **Ask later** (re-prompts every 3 days), or **Never** (permanently opts out).
- Improved daily ping reliability so failed/offline plays don't silently burn the day's quota.

## Local library & downloads

- **One simple download folder (`Music/CLIBeats`):** Every download saves straight into `Internal Storage/Music/CLIBeats/` as a lossless `.opus` or `.m4a` file with title, artist, album, cover art, and synced/syllable lyrics built in — no manual export or folder pickers needed. Downloads automatically appear in both **Library → Downloaded** and **Library → Local → Folders → CLIBeats**, and older private app-storage downloads migrate automatically on launch.
- **Two-option download removal:** Removing a download (single song or Remove All) lets you choose **Remove from Downloaded only** (keeps the audio file in `Music/CLIBeats` / Local Music) or **Delete file from phone** (removes from Downloaded and deletes the file).
- **Faster downloads:** Streams chunk 0 and all remaining byte ranges concurrently (up to 6 parallel range connections and 3 concurrent track downloads) and prefetches cover art + lyrics in parallel with audio bytes so finalizing adds near-zero delay.
- **Accurate, faster rescan:** Externally deleted files (including from `Music/CLIBeats` and MediaStore) are reliably pruned on rescan, even when another configured folder is unavailable. Incremental rescan, MediaStore metadata fast-path, higher parallelism, and content-addressed album cover deduplication keep rescans sub-second for 100+ tracks.
- **Deleted download fallback:** Going back to a deleted downloaded or local song now automatically resolves and plays its matched online YouTube Music equivalent instead of failing.

## Library, History & Charts

- **A–Z ↑ / Z–A ↓ sorting & Folders views:** Added descending Z–A sorting (with descending fast-scrollbar support) everywhere A–Z sorting exists (Tracks, Artists, Albums, Folders, and Playlist Album sort), plus the Small Grid / Large Grid / List / Details view switcher in **Library → Folders**.
- **Centralized History controls:** Moved clearing for Playback History (all, online-only, or local-only) and Recent Searches into **Settings → History** behind CLI confirmation prompts, while keeping `[ CLEAR ]` on Home's Recently Played section and individual removal in song menus.
- **UI & Accent polish:** Album-art accent colors now require a visually prominent, human-visible area share (ignoring tiny dark specks), and removed the outer grey border box on the Search tab so it matches Home, Library, and Settings.
## Charts, Queue, Widgets & Recap reliability

- **Charts & Top 50:** Always shows Global and home-country YouTube charts plus country charts for your selected music languages (e.g. Japan for Japanese), hides unselected language-specific charts, and adds Grid / Large Grid / List / Details view switching inside Charts & Top 50.
- **YouTube playlist management & picker:** You can now remove tracks directly from your YouTube Music playlists, and the Add to Playlist dialog opens full-height showing both YouTube Music and App playlists cleanly from top to bottom.
- **Now Playing widescreen art toggle:** Music-video / widescreen YouTube thumbnails display cleanly cropped to square by default; double-tap the cover art to toggle full uncropped `16:9` landscape framing without clashing with left/right track swipes.
- **Custom download folder (.opus / .m4a):** Downloads saved to a custom folder now write losslessly remuxed `.opus` or `.m4a` files (never raw `.webm`) with full title, artist, album, album art, and synced/syllable lyrics embedded; custom-folder downloads also export properly, removing a download folder from Local Music cleanly clears the destination, and reused files prefetch offline lyrics and covers.
- **Settings & prompt polish:** Fixed button wrapping in the anonymized data prompt, restyled Settings → Storage & cache's Download location panel in CLI theme, and highlighted Settings section headings in the active accent color.
- **YouTube Music Brand Accounts:** Adding and removing songs on YouTube Music playlists sends the active session context (`visitorData`, client version, and `onBehalfOfUser`).
- **Widgets & Playback:** Fixed Android 12–16 cold-start `ForegroundServiceDidNotStartInTimeException` on widget taps and fixed widget Pause while buffering.
- **Unlimited playback history & Year Recap:** Removed the automatic history cap (backed by fast SQL `GROUP BY` play summaries) so full-year and multi-year Year Recap is never truncated, fixed edge-to-edge padding on empty/loading states, and locked pager/controls safely during "Save all".
- **Daily Downloads backup cleanup:** `Keep a copy in Downloads` is enabled by default and reliably replaces the previous day's backup in `Download/CLIBeats/` so only the latest snapshot remains.
- **Queue accuracy:** Prevented consecutive duplicate Add to Queue / Play Next entries (re-adding after another song still works), fixed "Queue before radio = OFF" when Shuffle is enabled, and fixed Autoplay Radio, queue restore, and prefetch when duplicate tracks exist in the queue.
