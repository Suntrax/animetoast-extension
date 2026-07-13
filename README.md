# AnimeToast Extension

A scraper extension for the [AnimeClient](https://github.com/Suntrax/AnimeClient)
app that resolves anime episode stream URLs via **animetoast.cc** (German anime
site with Ger Sub + Ger Dub).

## How it works

When AnimeClient queries this extension, it follows a 4-step pipeline:

1. **Search** — `GET /wp-json/wp/v2/posts?search=<title>+Ger+Sub` (and Ger Dub)
   → WordPress REST API returns posts with slugs.
2. **Episode list** — `GET /<slug>/?link=0` → parse HTML for episode buttons
   (`<a class="multilink-btn" href="...?link=N">Ep. N</a>`).
3. **Stream embed** — `GET /<slug>/?link=N` → extract iframe URL from
   `#player-embed` div (e.g. `https://waaw.ac/e/<video_id>`).
4. **M3u8 extraction** — `GET https://waaw.ac/e/<id>` → regex-extract the
   m3u8 URL from the HTML (directly embedded, no packed JS).

## Two-mode contract (Format 3)

### Mode A — Episode list

```
content://com.blissless.animetoast.provider/scrape?anime=Blue Lock&anilistId=137822
```

Returns episodes with available langs (sub/dub merged from both Ger Sub and
Ger Dub posts):

```json
{
  "episodes": [
    {"number": "1", "langs": ["sub", "dub"]},
    {"number": "2", "langs": ["sub", "dub"]},
    ...
  ]
}
```

### Mode B — Single stream

```
content://com.blissless.animetoast.provider/scrape?anilistId=137822&episode=1&lang=sub
```

Returns the m3u8 URL with required headers + both sub/dub streams:

```json
{
  "url": "https://4fw4gd.cfglobalcdn.com/.../master.m3u8",
  "headers": {
    "Referer": "https://waaw.ac/",
    "User-Agent": "Mozilla/5.0 ..."
  },
  "url_with_headers": "https://...m3u8|Referer=https%3A%2F%2Fwaaw.ac%2F&User-Agent=...",
  "streams": [
    {"lang": "sub", "default": true,  "url": "...", "headers": {...}, "url_with_headers": "..."},
    {"lang": "dub", "default": false, "url": "...", "headers": {...}, "url_with_headers": "..."}
  ]
}
```

### Mode C — Episode map (old Format 1)

```
content://com.blissless.animetoast.provider/scrape?anime=Blue Lock&anilistId=137822&mode=episode_map
```

Returns all episodes with pipe-encoded m3u8 URLs:

```json
{
  "1": {"sub": "https://...m3u8|Referer=...", "dub": "https://...m3u8|Referer=..."},
  "2": {"sub": "https://...m3u8|Referer=..."}
}
```

## IP-locked m3u8 tokens

The m3u8 URL from waaw.ac contains a **signed token** with the client's IP
address embedded:

```
https://4fw4gd.cfglobalcdn.com/secip/1/<signature>/<base64(IP)>/<expiry>/...
```

This means:
- ✅ **Works on-device** — the Android device fetches waaw.ac, gets a token
  for its own IP, then ExoPlayer plays from the same IP
- ❌ **Won't work through a proxy** — a server-side proxy would get a token
  for the server's IP, which won't match the player's IP

This is fine for Tensei extensions because they run on-device.

## Required headers

| Target | Required headers |
|---|---|
| animetoast.cc | `User-Agent: Mozilla/5.0 ...` |
| waaw.ac | `User-Agent` + `Referer: https://www.animetoast.cc/` |
| Stream CDN | `User-Agent` + `Referer: https://waaw.ac/` |

## German content

All anime on animetoast.cc are German:
- **Ger Sub** — Japanese audio + German subtitles
- **Ger Dub** — German dubbed audio

The extension searches for both variants. If you search "Blue Lock", it will
find "Blue Lock Ger Sub" and "Blue Lock Ger Dub" as separate posts and merge
their episode lists. Use `lang=sub` or `lang=dub` in Mode B to pick.

## ExoPlayer integration

```kotlin
val dataSourceFactory = DefaultHttpDataSource.Factory()
    .setUserAgent(headers["User-Agent"])
    .setDefaultRequestProperties(headers)

val player = ExoPlayer.Builder(context)
    .setMediaSourceFactory(
        DefaultMediaSourceFactory(context).setDataSourceFactory(dataSourceFactory)
    )
    .build()
player.setMediaItem(MediaItem.fromUri(url))
player.prepare()
```

The `Referer: https://waaw.ac/` header is applied to every request (master
playlist, sub-playlists, and segments).

## Package info

| Field                     | Value                                              |
| ------------------------- | -------------------------------------------------- |
| Package                   | `com.blissless.animetoast`                         |
| Display name              | `Tensei: AnimeToast`                               |
| ContentProvider authority | `com.blissless.animetoast.provider`                |
| Beacon action             | `com.blissless.animeclient.EXTENSION_BEACON`       |

## Dependencies

None. Uses only Android built-in APIs (`HttpURLConnection`, `org.json`).

## Files

```
app/src/main/
├── AndroidManifest.xml
├── java/com/blissless/animetoast/
│   ├── ExtensionBeaconReceiver.kt
│   ├── ScraperProvider.kt
│   └── AnimeToastScraper.kt
└── keepRules/rules.keep
```

## Pipeline summary

| Step | Endpoint | Purpose |
|---|---|---|
| 1. Search | `GET /wp-json/wp/v2/posts?search=<name>+Ger+Sub` | Find WP post slug |
| 2. Episodes | `GET /<slug>/?link=0` | Parse episode buttons (HTML) |
| 3. Embed | `GET /<slug>/?link=N` | Extract iframe URL from player-embed |
| 4. M3u8 | `GET https://waaw.ac/e/<id>` | Extract m3u8 URL from HTML |

Mode A: steps 1+2 (2 HTTP calls)
Mode B: steps 1+2+3+4 (4 HTTP calls per stream, +4 for the other lang = 8 total)
