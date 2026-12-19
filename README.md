# ReX IPTV 2

A fresh ReX IPTV for Android (private).

- **Home**: a big poster slider of the newest movies and series, then rows for New movies, New series and Recently watched.
- **Live TV / Movies / Series**: category lists (All, Favorites, Recently watched / Continue watching, New, then the playlist's own categories, each with its count). Search on top of each.
- **Details**: movie page with Resume, Download and "More like this"; series page with seasons, episodes and Continue.
- **Player**: tap the middle to pause or play, quality pick, subtitles, audio, picture in picture, cast.
- **Downloads**: saved in Download/ReXIPTV. **Watch** starts playing while the file is still downloading.
- **Posters**: the picture your provider gives, cached on the phone. Movies play on tap; hold a movie for Details, Download or Favorites.
- **TV guide**: open a channel category and tap the guide button: 3 hours of programmes with a gold line at now. Channel lists show what is on now.
- **Download from a link**: paste a video link from any site in Downloads: Watch it now, or save video (best / 720p / 480p) or sound only (MP3). Uses yt-dlp.
- **Sort, hide, lock**: sort categories and lists; hold a category to hide it or lock it with a PIN.
- **Browser** (its own tab): Chrome-style tabs, a speed dial, compact menu, ad block, dark pages, desktop mode; videos on a page show a download button: play in the ReX player or download (HLS: pick the quality), with the page's Referer and cookie.
- **Settings**: playlists (Xtream or M3U), refresh, update schedule, Wi-Fi only downloads, clear picture cache.

Builds run in GitHub Actions: a commit with `[beta]` makes a test pre-release, `[release]` makes a release.
The release key is in `signing/` so every build installs as an update over the last one.
