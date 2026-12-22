# Third-party notices

ReX IPTV's own code is licensed under GPL-3.0 with the additional
attribution terms in [NOTICE](NOTICE). The libraries below keep their own
licenses; they are not relicensed by this project.

| Component | License |
|---|---|
| AndroidX Media3 (ExoPlayer, HLS, UI) 1.5.1 | Apache License 2.0 |
| AndroidX ViewPager2 1.1.0, AppCompat, WebKit, SwipeRefreshLayout, Lifecycle and other AndroidX libraries | Apache License 2.0 |
| Google Play services Cast framework 21.5.0 | Google APIs / Play services terms |
| CloudStream (JsUnpacker, StreamTape, DoodStream, MixDrop extractors, ported) | GPL-3.0 |
| Kotlin and Kotlin coroutines | Apache License 2.0 |
| OkHttp 4.12.0, Coil 2.7.0 | Apache License 2.0 |
| jsoup 1.18.3 | MIT License |
| JUnit 4.13.2 (tests only) | Eclipse Public License 1.0 |
| org.json (tests only) | JSON License |

No channel, playlist, server, or login is bundled with ReX IPTV. Users add
their own playlist (Xtream Codes login or M3U) and are responsible for
having the right to use it.

## Plus Jakarta Sans
The app font is Plus Jakarta Sans (SIL Open Font License 1.1), fetched from github.com/google/fonts at build time.

## yt-dlp, youtubedl-android, Python, FFmpeg
The Websites section and downloads use youtubedl-android (GPL-3.0) which bundles yt-dlp (Unlicense), Python (PSF) and FFmpeg (LGPL/GPL).

## Ad block filter lists
The browser can download filter lists chosen in its Ad filters menu (EasyList, EasyPrivacy, uBlock Origin uAssets, AdGuard, Peter Lowe, Fanboy, OISD, HaGeZi, DandelionSprout and others). They are fetched from their own sites at run time and keep their own licences (GPL-3.0 / CC BY-SA 3.0 / MIT and others); none is included in the app.

## Websites section
CloudStream (https://github.com/recloudstream/cloudstream, GPL-3.0): the P.A.C.K.E.R. unpacker (which CloudStream credits to
https://github.com/cylonu87/JsUnpacker) and the StreamTape, DoodStream and MixDrop extractors. Those files keep a header that names their origin.
Dailymotion videos are read from its public API (api.dailymotion.com) and Reddit posts from its public .json pages. No keys are bundled.

No website and no video is bundled. The section only shows what a website itself serves to a normal browser. It does not open
DRM-protected videos and does not get past logins or paywalls.
