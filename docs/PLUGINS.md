# Video Tracker plugins (`.rse-plugin`)

From version 3.0 the app contains **no site-specific rules**. Every site other than plain RSS/Atom feeds and YouTube
is read through a *plugin*: one declarative JSON file with the extension `.rse-plugin`. A plugin is data only
(CSS selectors, JSON paths, regexes, URL templates, request settings). The app's built-in, generic engines interpret it.
**No code is ever downloaded or executed.**

The machine-readable schema is [`plugin.schema.json`](plugin.schema.json). The plugins for the original sites are in
[`/plugins`](../plugins) and listed in [`/plugins/index.json`](../plugins/index.json).

## How the app loads plugins

1. **Where plugins live:** plugins live only in the app's private folder `filesDir/plugins/`. The APK bundles none.
2. **Loading and validation:** at start-up, after any install, and after a backup import, `PluginManager.reload()` reads every file in that folder and validates it with `SitePlugin.parse()`. It checks:
   - JSON syntax and `schema` version (newer schemas are refused)
   - the required fields `id`, `name`, `version` and `hosts`
   - that every host pattern compiles as a regex, and that `engine` is a known engine
   - that every `regex`/`match` compiles and every CSS selector parses
   - that `list.items` exists for the `html` and `jsonEmbedded` engines

   Invalid files are not loaded. They appear under **Plugins → Rejected files** with the reason. If two files share an `id`, the higher `version` wins.
3. **Registration:** valid, enabled plugins are registered with `Plugins` (a host → plugin registry).
4. **Use:** `SourceFetcher` looks up the plugin for every URL it fetches (list pages, next pages, video pages, player streams) and passes it to the matching engine.
5. **Missing plugins:** if a site matches a plugin from a cached index or the store but that plugin isn't installed or is turned off, refreshes and details fail with **"Needs the "X" plugin"** instead of guessing. Sources and videos stay in the database and resume as soon as the plugin is installed.
6. **Installing:** a plugin is downloaded into `filesDir/plugins/<id>.rse-plugin`, validated, and registered immediately, with no restart. You can install:
   - from a pasted `.rse-plugin` URL
   - from a plugin index (`index.json`)
   - from Google Drive (the in-app store, or a pasted Drive link)

   If the index lists a `sha256`, the download must match it.
7. **First run:** with no plugins installed, the app offers **Install recommended plugins**, which installs everything in the default index:
   `https://raw.githubusercontent.com/snehashri6296/video-tracker/v3-plugins/plugins/index.json`

Per-plugin state is kept in `filesDir/plugin-state.json`: enabled, source URL and last error, along with index URLs, the store folder, the optional API key, and a cached catalogue of known hosts. `.rse` backups (format 2) include the installed plugin files, their enabled state and the index URLs. Format-1 (v2.5) backups still import.

## File format (schema 1)

```jsonc
{
  "schema": 1,                         // format version (required)
  "id": "examplesite",                 // lowercase id (required)
  "name": "Example Site",              // shown in the app (required)
  "version": "1.0.0",                  // numeric dotted version; higher replaces lower (required)
  "author": "you", "description": "…",
  "hosts": ["(^|\\.)example\\.com$", "example[0-9]+\\."],   // regexes matched against the URL host, mirrors included (required)
  "baseUrl": "https://www.example.com",
  "engine": "html",                    // html | jsonEmbedded | htmlScanner | gamma | rss | youtube
  "urls": { "list": "…", "next": "…", "details": "…", "search": "…" },   // documentation / templates
  "request": {
    "cookies": "ageGate=1",            // sent with every page request (e.g. the site's own "I am 18+" cookie)
    "headers": { "X-Requested-With": "…" },
    "userAgent": "app",                // app (honest app UA first, browser UA on retry) | browser | appOnly
    "retryOn": [403, 429, 503], "retries": 1, "backoffMs": 800,
    "player": { "referer": true, "origin": true, "headers": {} },   // headers the video player sends
    "network": {                       // optional
      "secureDns": true,               // always use DNS-over-HTTPS for this site, even if ⋮ > Secure DNS is Off
      "provider": "cloudflare",        // cloudflare | google; default = the app's setting (Cloudflare if that is Off)
      "hosts": ["(^|\\.)cdn\\.example$"]  // extra hosts (video CDN) treated the same; the plugin's own hosts always are
    },
    "block": {
      "hint": "Shown after DNS/SSL/timeout failures, e.g. 'blocked in your country'",
      "bodyMarkers": ["regex that means a block page"],
      "statusMessages": { "451": "Not available in your region" }
    }
  },
  "sourceName": RULE,                  // name for a new source; default = page title
  "list": {
    "items": { "css": ["first selector", "fallback selector"] }   // html engine: one element per video
          // or { "embedded": "window.__STATE__", "json": "page.videos[*]" }   // jsonEmbedded engine
    "fields": {                        // evaluated in order: id, link, key, title, thumbnail, date, duration, studio
      "id": RULE, "link": RULE (required), "key": RULE (default = link), "title": RULE, "thumbnail": RULE,
      "date": RULE or { "rule": RULE, "epoch": "s"|"ms", "dateFormat": "yyyy-MM-dd" },
      "studio": RULE, "performers": RULE, "tags": RULE
    },
    "next": RULE | "generic" | { "pagination": { "embedded": "…", "objects": ["path.to.pagination"], "current": "currentPage",
                                                 "last": "lastPage", "template": "linkTemplate", "placeholder": "{#}" } },
    "requireItems": true,              // an empty list is an error (age gate / layout change) instead of "no videos"
    "studioLookup": RULE,              // listing has no studio: read it from each NEW video's page with this rule
    "cardStudio": RULE                 // htmlScanner engine: studio / sub-site printed on each generic gallery card
  },
  "details": {
    "embedded": "window.__STATE__",    // optional JSON root for "json" rules below
    "clear": ["description"],          // drop the generic value before applying rules
    "titleRemoveSuffix": [" - Example.com"],
    "fields": {                        // each: RULE or { "rule": RULE, "fill": true (only if generic is empty), "default": "…" }
      "title", "description", "thumbnail", "siteName", "studio", "date", "duration" ({"durationFormat":"hms"}),
      "performers", "tags"
    },
    "streams": { "type": "css", "items": "video source[src]", "url": RULE, "label": RULE, "labelDefault": "Preview" }
            // or { "type": "jsonArrayAfter", "marker": "\"sources\":", "where": {"format": "hls"}, "url": "videoUrl", "label": "{quality}p", "hls": true }
            // omitted = generic extraction (<video>, JSON-LD, og:video, .m3u8/.mp4 in scripts)
    "streamOrder": "asIs" | "hlsFirst" | "near720" | "highestFirst",
    "player": { "embedSelector": ".entry-content iframe[src]",  // players that only start after JavaScript runs: Play loads this iframe in a hidden
                "preferStreamHost": "cdn\\.example\\.net$",     //   WebView (Referer = the video page), skips ads, picks the longest non-ad HLS (>= minMainSeconds)
                "minMainSeconds": 120 },                         //   and plays it in the app. All three optional.
    "download": "generic" | "none" | "bestUpTo720" | { "jsonFlag": "video.isDownloadable" }
  },
  "algolia": { … }                     // gamma engine only, see below
}
```

### Rules

A **RULE** is an object, or an array of rules (the first one that yields a value wins).

| Key | Meaning |
|---|---|
| `sel` | CSS selector relative to the current element (list item or page) |
| `page: true` | Select from the whole page, not the current item |
| `attr` | Attribute name, or a list of names tried in order. `text`, `ownText` and `html` are special. Default: `text` |
| `abs: true` | Resolve to an absolute URL |
| `srcset: true` | Pick the srcset entry closest to 640 px |
| `json` | JSON path in the current JSON: `a.b`, `a[0]`, `a[*].name`, `a[?isTag\|isCategory].name`, `a[?type=hls].url` |
| `embedded` | Parse the JSON object assigned after this marker in the page, e.g. `window.__STATE__` |
| `fromUrl: true` | Use the page URL as the value |
| `regex` | Keep the match (group 1 if present) |
| `replace` | `[[regex, replacement], …]` |
| `removeSuffix` | List of suffixes to strip |
| `capitalize` | Upper-case the first letter |
| `match` / `notMatch` | Regex filters |
| `minLen` / `maxLen` | Length filters |
| `parentContains` | Only elements whose parent's text contains this |
| `differentFrom` | Skip the value if it equals another field (e.g. `"title"`) |
| `template` | `{}` is the value. `{origin}`, `{host}` and `{$field}` (another field, e.g. `{$id}`) also work |
| `const` | A fixed value (templates allowed), applied after the filters |

`data:` URIs are always skipped. Date values are parsed with the app's date parser (ISO dates, `Nov 27, 2026`, "2 days ago" and so on). Day-only dates keep the site's order within a day.

### Engines

| Engine | Use |
|---|---|
| `html` | Listing items chosen by CSS (`list.items.css`) |
| `jsonEmbedded` | Listing items from JSON embedded in the page (`list.items.embedded` + `json`) |
| `htmlScanner` | The app's generic gallery-card scanner, plus the plugin's `cardStudio`, `next` and `details` rules |
| `gamma` | Sites that render their grid from a public, search-only Algolia key embedded in the page. The `algolia` block holds:<ul><li>`keyRegex` (groups: app id, key), `filterRegex` / `siteRegex` + `siteFilter`, `defaultFilter`</li><li>`host`, `latestIndex`, `detailsIndex`, `clipIdRegex`</li><li>`linkTemplate` (`{origin}`, `{lang}` and any hit field), `keyPrefix`, `imageBase`, `pictureKeys`</li><li>`fields` (hit field names), `streams` (`array`/`url`/`labelField`, or `map`), `downloadMaxHeight`</li></ul> |
| `rss`, `youtube` | Plain feeds. These are handled without a plugin too. |
| `booru` | Image boards (Gelbooru 0.2 style, e.g. rule34.xxx). See [Image sites](#image-sites-mediatype-booru-search-settings). |

## Image sites (`mediaType`, `booru`, `search`, `settings`)

Added in app 4.0.

**`"mediaType": "image"`** (top level, default `"video"`) marks an image site. Its sources show a thumbnail-only
staggered grid. The columns follow Settings > Layout:

- Grid: adaptive by panel size (110 / 160 / 240 dp).
- List: 3 / 2 / 1 columns.
- Compact: 5 / 4 / 3 columns.

The next page loads automatically as you scroll. Settings > Layout > Endless scroll turns this on for video sources too.
Tapping a post opens the full-screen viewer:

- Swipe between posts, and pinch or double-tap to zoom.
- See the tags; tapping a tag searches for it.
- Open the post page, share the link, or save the picture to Pictures/VideoTracker.

Each post has its own type, set from its file extension: `image`, `gif` (animated) or `video` (mp4/webm). Clips play in the app's player.

**Safety filter (always on, not configurable).** For image sites and every `booru` / tag-search plugin, the app:

- appends `-loli -shota -lolicon -shotacon -toddlercon -cub -young -child -underage` to every tag query;
- drops any returned post that has one of the hardcoded underage tags (see `core/SafetyFilter.kt`);
- removes those tags from autocomplete;
- never sends them as positive search terms.

No plugin key or setting can turn this off. Apart from this, nothing is filtered.

**`booru` engine.** A source URL is the site's post list, optionally with `tags=` (e.g.
`https://rule34.xxx/index.php?page=post&s=list&tags=blonde_hair+-sketch`).

- `api` (JSON, preferred):
  - `url`, `limit`, `pageParam` (page number), `limitParam`, `tagsParam`.
  - `auth`: a map of query parameter to settings key, e.g. `{"api_key": "api_key", "user_id": "user_id"}`.
  - `authRequired`: the API is used only when every auth setting is filled in.
  - Fields read: `id`, `preview_url`, `sample_url`, `file_url`, `tags` (space-separated), `score`, `rating`, `width`, `height`, `created_at`.
  - The answer can be a bare array or `{"post": [...]}`.
- `html` (fallback): `items` (CSS of one post), `link`, `image`, and `tagsAttr` (the attribute holding the tags; `score:`/`rating:` words become the info line). Also `idRegex`, `perPage`, and `pageParam` (offset = page × perPage). Page 0 is the stored source URL itself, so a page passed in the in-app browser (captcha) is reused.
- `post.media` / `post.original`: `css@attr` candidates. They read the picture and original file from a post page when the list only has thumbnails.
- `postUrl`: a template with `{id}`.

**`search`** (any engine):

- `url`: a template with `{query}`.
- `mode`: `"text"` or `"tags"`. Tags are space-separated, and `-tag` excludes.
- `placeholder`
- `autocomplete`: `{url with {term}, items (JSON path; omit for a bare list), value, label, minChars, max}`.

Sources of the site get a search button. Results load as you scroll, and the overflow menu can **track the search as a source**.

**`settings`**: `[{"key", "label", "help", "secret"}]`. Values the user enters under Plugins > *plugin* > Settings, such as an API key. They are stored only on the phone and are not included in backups.

## Plugin index (`index.json`)

```json
{ "schema": 1, "name": "Video Tracker plugins",
  "plugins": [ { "id": "pornhub", "name": "Pornhub", "version": "1.0.0", "file": "pornhub.rse-plugin",
                 "hosts": ["(^|\\.)pornhub\\.(com|org|net)$"], "sites": "https://www.pornhub.com",
                 "description": "…", "sha256": "…" } ] }
```

Each entry gives `file` (relative to the index URL), `url` (absolute) or `fileId` (Google Drive). The `hosts` patterns let the app say "needs plugin X" before the plugin is installed. Regenerate the index after editing a plugin with `python3 tools/make_index.py`.

## Plugin store (Google Drive)

The store screen (**drawer → Plugin store**, or the cart icon on the Plugins screen) lists every plugin in a Google Drive folder. For each one it shows the name, the site, how many addresses it covers, the version, a description, and a status button: **Install**, **Installed** or **Update**. Tapping a button downloads the plugin into `filesDir/plugins`, validates it and registers it immediately. Pull down to refresh. Errors show with a *Copy error details* button.

- **Folder:** set under **Store → ⚙ → Plugin store Drive folder**. It accepts a folder link or ID. The default is the owner's "Video Tracker Plugins" folder.
- **Access:** no sign-in is needed. The folder must be shared as **Anyone with the link: Viewer**.
- **Listing:** by default the app reads the public folder page `https://drive.google.com/embeddedfolderview?id=<folderId>` to get file names and IDs. If you enter a Google API key in the store settings, it uses the Drive API v3 `files.list` instead.
- **Index:** if the folder contains `index.json`, the app reads it from `https://drive.google.com/uc?export=download&id=<fileId>`. Its `file` names are matched to the Drive file IDs, or an entry can give a `fileId` directly. Without an index, each `.rse-plugin` is downloaded and its header is read.
- **Downloads:** plugins download from `uc?export=download`. Drive's "can't scan for viruses" confirm page is followed automatically.
- **Publishing:** to publish a plugin, drop the `.rse-plugin` file into the folder and update `index.json`.

## Rules for plugins

Plugins may only read what a site serves publicly: listing pages, public trailers and previews, and public HLS streams. No logins, paywall or DRM bypass. Respect a site's own download flags.

## Secure DNS (`request.network`)

Since app 3.1 every request (pages, player, plugin downloads) resolves names with DNS-over-HTTPS, chosen in
⋮ > Secure DNS (Cloudflare by default, Google, or Off). If the secure lookup fails the phone's DNS is used.
A plugin for a site that internet providers commonly block by DNS can set `request.network.secureDns: true`:
its hosts (and any `request.network.hosts`) then always use DoH, even when the setting is Off, with
`provider` if given. Older apps (3.0) ignore the field. Downloads go through Android's DownloadManager, which
uses the phone's DNS.
