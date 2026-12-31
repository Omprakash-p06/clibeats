# CLIBeats 3.0.0

**Android 8.0 and newer** · Install `CLIBeats-v3.0.0.apk` over your existing app. The download includes a separate `SHA256SUMS.txt` for verification.

CLIBeats 3.0.0 introduces optional YouTube Music (Google) sign-in with live playlist & Like sync, YouTube Music Premium 256 kbps playback, a redesigned Home & Charts Hub, Library Folders with a dedicated Playlists hub, song sharing via YouTube Music links, Queue-before-radio control, and major search and playback reliability fixes.

## YouTube Music (Google) account & sync

- **Sign in with YouTube Music (Google):** Optional sign-in under **Settings → Account** (plus a one-time welcome prompt on launch). Keeps your library personalized with better Home recommendations and Radio autoplay.
- **Complete live playlist sync:** Syncs full YouTube Music playlists beyond the first 100 tracks with accurate track counts on both Library cards and inside each playlist, plus live Like / Unlike synchronization.
- **YouTube Music Premium 256 kbps:** Signed-in Premium accounts stream higher-bitrate audio automatically.

## Search, playback & reliability

- **Reliable separated Online & Local search:** Public YouTube Music search runs with proper locale (`hl`/`gl`) handling and improved ranking so official releases appear at the top; local search matches across hyphens, spaces, and punctuation (e.g. `Nod-Krai` matches `nodkrai`).
- **HTTP 403 & instant seek fixes:** Eliminated HTTP 403 errors across search, browse, playback, seeking, and downloads with per-client stream headers and probing; fixed start pause/resume stutter and restored instant seeking.
- **Lyrics end-jump fix:** Fixed synced lyrics jumping near track boundaries.

## Home, Charts Hub & onboarding

- **Redesigned Explore Home & Charts Hub:** Compact Online / Local status bar, reordered Explore shelves, 6-tile Recent small grid, and a dedicated **Charts Hub**.
- **Redesigned 4-step onboarding:** Faster, clearer first-run setup for music source, folders, and preferences.

## Library, playlists, queue & sharing

- **Library Folders & A–Z scrollbar:** Browse local music by folder with an A–Z fast scrollbar; `.m3u` / `.m3u8` playlists are grouped inside a dedicated **Playlists** hub pinned at the bottom of **Library → Folders** showing each file's path.
- **Ghost track cleanup:** Automatically skips zero-byte or missing MediaStore entries during local scans.
- **Share songs (YouTube Music links):** Tap **Share** in any song's menu (Home, Playlists hold → 3-dot menu, Library, Search, Artist & Album pages) or directly in **Now Playing** to share accurate `https://music.youtube.com/watch?v=...` links (or title & artist for local files).
- **Playlist duplicate protection:** Prevents adding the same song twice to a playlist across different release IDs or ID formats.
- **Queue before radio & swipe cues:** Added **Settings → Playback & quality → Queue before radio** (default **On** so manually queued songs play ahead of radio; turn **Off** to append below radio with an `ADDED TO QUEUE` divider). Added an armed swipe visual cue and locked outer tab paging inside playlists so right-swiping to queue works reliably.
- **Default export to `Music/CLIBeats`:** Added one-tap **`EXPORT TO MUSIC/CLIBEATS`** above **`EXPORT TO FOLDER`** in **Settings → Downloads**.

## Now Playing & defaults

- **Centered Now Playing layout:** Title, artist, and quality pill sit evenly centered between the album art and waveform across all screen sizes and aspect ratios, with a cleaner File Info sheet.
- **Fresh-install defaults updated:**

| Setting | Default | Where to change |
| --- | --- | --- |
| Animated covers | Off | Settings → Appearance → Now Playing |
| Animated blurred background | Off | Settings → Appearance → Now Playing |
| Queue before radio | On | Settings → Playback & quality |
| Drag for two actions | On | Settings → Gestures |
| Lock screen album art | Removed | Standard Android media notification artwork is used instead |

[Earlier releases through 2.20.0](https://github.com/Omprakash-p06/clibeats/blob/main/docs/RELEASE_HISTORY.md)
