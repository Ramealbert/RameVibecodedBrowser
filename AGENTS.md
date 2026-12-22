# Guide for AI models working on this project

Read this first. It is written for models with a small context window, so it is short, concrete and lists where things are.
The project is about 5,900 lines of Kotlin. Do not try to read all of it. Read this file, then only the function you change.

## What this is

An Android web browser on top of the system `WebView`, written in Kotlin with Jetpack Compose (Material 3).
Its main idea: tabs and tab groups are **cards in a horizontal carousel** (like Opera's tab view), with a strip of
thumbnails under it. The user tests on a Nothing A015 phone. UI text is in English.
Package: `com.example.carouselbrowser`. Sources: `app/src/main/java/com/example/carouselbrowser/`.

## Build

- `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`). The `release` variant uses R8 shrinking (`app/proguard-rules.pro`).
- Versions: AGP 9.5.0 (built-in Kotlin, so there is **no** `kotlin-android` plugin), Gradle 9.6.0, Kotlin 2.4.20 (Compose
  compiler plugin), compileSdk 37, minSdk 26, targetSdk 35, Compose BOM 2026.09.00. **Do not change these** unless asked.
- There are no automated tests. After every change, build. Fix compile errors before doing anything else.
- Earlier versions of this code were written without being able to compile it, so a compile error may be old. Fix it too.

## Rules for editing

1. Change one thing at a time. Read the function first (`grep -n "fun name" file.kt`, then view the lines around it).
2. Never rewrite a whole file. Make small exact edits. Keep the surrounding style.
3. Write comments that explain **why**, in plain English (KDoc `/** */` for functions and classes).
4. Do not add libraries. Do not change the Gradle setup, the package name or the minSdk.
5. Do not re-add features that were removed on purpose (see "Removed on purpose" below).
6. Never put keys, passwords or `keystore.properties` in the repo.
7. If a change needs a new setting, a new per-site toggle or new JavaScript, follow the recipes below.

## Files (read in this order when you need context)

| File | Lines | What is in it |
|---|---|---|
| `BrowserState.kt` | ~1960 | **All state and logic.** Tabs, groups, WebView creation (`webViewFor`), settings, persistence, backups, per-site features, injected JavaScript (raw strings), reader mode, translation glue, media glue, offline copies, rotation button logic |
| `Pages.kt` | ~1950 | **Screens.** `BrowserPage` (address bar, page area, bottom bar, three-dots menu, site menu), `NewTabPage` (bookmarks), `TabSwitcher` (the carousel, the strip, drag to move, groups, folder), `TabCard`, `GroupCard`, `GroupHeader`, `HistoryScreen`, dialogs, `PageScrollBar` |
| `Screens.kt` | ~800 | `App` (shell that picks the screen), `SettingsScreen` and its rows/dialogs, `RecentlyClosedSheet`, `UndoBar`, `OpenedBar`, `RotateButton`, `TabCountButton`, `swipeToClose`, `entriesOf` (tabs+groups to carousel cards), `rememberThumb` |
| `MediaPlayback.kt` | ~290 | Media session, notification, foreground service, `MediaBridge`, `MEDIA_JS` |
| `ReaderTranslate.kt` | ~250 | Translation (ML Kit on device, DeepL online) for the page and for reader mode |
| `Offline.kt` | ~110 | Saved page copies (MHTML) and serving them without network (`OfflineStore`) |
| `AdBlock.kt` | ~100 | Host list, path list, pop-up networks, cosmetic CSS, stub responses |
| `BrowserWebView.kt` | ~80 | `WebView` subclass: own text-selection menu, scroll numbers for the scroll bar |
| `MainActivity.kt` | ~90 | Single activity, system bars, rotation sensor, notification permission, life cycle |
| `DebugLog.kt` | ~35 | In-memory debug log (Settings > Debug log); call `DebugLog.log("...")` to add lines |
| `Secrets.kt` | ~60 | Encrypts the DeepL key with the Android Keystore |
| `Importer.kt`, `ImportScreen.kt` | ~200 | Import of bookmarks, history and link lists |

## Core ideas

- **`BrowserState` is the single source of truth.** Composables read its state and call its functions. Do not keep app
  state in composables except for short-lived UI state.
- **`Tab`**: `id`, `url`, `title`, `groupId`, `isPrivate`, `webView` (created lazily, can be unloaded), `reader`, `translated`,
  `openerId` (the tab it was opened from: Back returns there), `popup`, `linkOpened`, `error`, `painted`. `Tab.home` is
  derived: it is true when `url == HOME_URL`.
- **Home page is a real history entry.** `HOME_URL = https://home.browser.local/` is answered locally (blank page) in
  `shouldInterceptRequest`. When a tab is on it, the UI shows `NewTabPage` (bookmarks) instead of the WebView.
  Back/forward therefore need no special cases.
- **Groups.** `TabGroup` holds name and colour; tabs point to it with `groupId`. In the tab view each group is one card
  (`GroupCard`); opening it (`openGroup`) shows its tabs with a folder look (`FolderPanel`, `GroupHeader`).
  `entriesOf(s)` makes the list of cards (`TabEntry` / `GroupEntry`).
- **Tab view (`TabSwitcher`).** A `HorizontalPager` with `userScrollEnabled = false`: the app moves it itself through
  `scrubPages` (finger moves it) and `glide` (flick momentum). Cards and the thumbnail strip share these two functions, so
  they feel the same. Settings `scrollSens` and `swipeInertia` control them.
- **Private tabs** use a separate WebView profile, are not saved, not in history, not in backups, and expire after 24 h.
- **Per-site settings** are lists of host names in `BrowserState`: `adExceptions`, `darkExceptions`, `invertSites`,
  `compatSites` ("plain mode": no injected scripts, no bridges), `popupSites`, `desktopSites`. They are shown in the site menu (press the site logo in the address bar) and
  listed in Settings > Site exceptions (`SiteExceptionsDialog`).
- **Saving.** `state.json` (AtomicFile in `filesDir`) holds tabs, groups, bookmarks, history, settings, per-site lists
  (`stateJson` writes, `applyJson` reads). Each tab also has `webstate/<id>.bin` (WebView back/forward history) and
  `offline/<id>.mht` (saved page copy). Backups: `filesDir/backups/auto-<date>.json` (last 7) and manual backup files.
- **Thumbnails** are taken with `PixelCopy` of the page area (`capture`), stored as JPEGs in `filesDir/thumbs`, cached in memory.

## Where do I change X?

| Task | Where |
|---|---|
| Address bar, bottom bar, site menu, three-dots menu | `Pages.kt` > `BrowserPage` |
| Bookmarks screen | `Pages.kt` > `NewTabPage`, `BookmarkTile` |
| Carousel, strip, drag to move, multi-select | `Pages.kt` > `TabSwitcher` |
| One tab card / one group card | `Pages.kt` > `TabCard` / `GroupCard` |
| Scroll bar drawn over pages | `Pages.kt` > `PageScrollBar` (numbers come from `BrowserState.onScroll`, `onReaderScroll`) |
| A setting in the Settings screen | `Screens.kt` > `SettingsScreen` (`SwitchRow`, `ClickRow`, `SliderRow`) |
| WebView settings, user agent, desktop mode | `BrowserState.kt` > `applySettings`, `applySite`, `installIdentity` |
| What happens on page load, errors, popups | `BrowserState.kt` > `webViewFor` (the `WebViewClient` and `WebChromeClient` are inside it) |
| Request blocking and ad lists | `AdBlock.kt` (+ `shouldInterceptRequest` in `webViewFor`) |
| Force dark / invert / desktop / reader JavaScript | `BrowserState.kt` raw strings `DARK_JS`, `INVERT_JS`, `DESKTOP_JS`, `READER_JS` |
| Back, forward, home, opener logic | `BrowserState.kt` > `goBack`, `goForward`, `canBack`, `closeToOpener`, `goHome` |
| Closing tabs, undo, recently closed | `BrowserState.kt` > `closeTab`, `undoClose`, `pushClosed`; UI in `Screens.kt` |
| Media notification and earbuds | `MediaPlayback.kt` |
| Translation | `ReaderTranslate.kt` + `translateReader`, `togglePageTranslate` in `BrowserState.kt` |
| Rotation button | `BrowserState.onDeviceOrientation`, `rotateNow`; UI `Screens.kt` > `RotateButton` |

## Recipes

**New boolean setting:** (1) `var x by mutableStateOf(false)` in `BrowserState`; (2) write it in `stateJson` and read it in
`applyJson` (`o.optBoolean("x", false)`); (3) a `SwitchRow` in `SettingsScreen`; (4) if it affects WebViews, apply it in
`applySettings` and call `applyToAll()` from the row.

**New per-site toggle (copy `desktopSites` or `popupSites`):** (1) `val xSites = mutableStateListOf<String>()`;
(2) `fun toggleX(host)`; (3) JSON write/read; (4) a `PanelItem` in the site menu in `BrowserPage`; (5) a row in
`SiteExceptionsDialog` (`Screens.kt`); (6) use `host in xSites` where the behaviour happens. Host names come from `hostOf(url)`.

**New injected JavaScript:** write it as a Kotlin raw string `"""..."""` next to the others. Pass per-site config as
`window.__fooCfg = {...};` built in a small Kotlin function and add it to `darkScript()`; `refreshDark()` re-installs the
scripts. In raw strings write a regex dot as `\.` (one backslash); do not double it.

## Compose pitfalls specific to this project

- **Do not read fast-changing state in composition** (for example inside the composable body) if it changes every frame.
  Read it in `graphicsLayer {}`, `drawBehind {}`, `Modifier.offset {}` or in a `snapshotFlow`. A whole-screen recomposition per
  touch event made the page scroll feel heavy once.
- **`AnimatedVisibility` inside a `Box`** resolves to the wrong overload; write `androidx.compose.animation.AnimatedVisibility(...)`.
- **Modifier order matters:** put `clip(...)` before `clickable(...)` so the press highlight is cut to the shape.
- **Do not give `HorizontalPager` a `key`.** With keys the pager follows a moved card and jumps.
- **Two `lerp` functions exist:** `androidx.compose.ui.util.lerp` (Float) and `androidx.compose.ui.graphics.lerp` (Color). Qualify the Color one.
- Do not resize the page's WebView every frame (it flashes black strips and re-lays out the page).
- A Compose overlay with `pointerInput` above the WebView takes **all** touches in its area. Make overlays only as large as what must be touchable.
- Thumbnails use the custom `WidthFirst` content scale (width always fits, height cropped). Do not switch back to `FillBounds` or `Crop`.

## Removed on purpose (do not add back)

- Hiding the address bar while scrolling (it caused scroll and layout problems). Full screen mode is the alternative.
- Closing a group card by swiping it up (groups close with their buttons).
- A global "desktop site" only: desktop mode is a global switch **and** a per-site square in the site menu.

## Known limits and ideas

- Some sites do not work in a WebView (`Open in Chrome` is in the site menu as the fallback).
- Cloudflare checks can loop in some cases; reload drops the check token from the address (`BrowserState.reload`).
- The whole state is one JSON file; a database would scale better for very large histories.
- Nothing is tested automatically. A good manual check after a change: open and close tabs, open and close a group,
  Back/Forward/Home, reader mode, rotate the phone, restart the app and see that tabs and history are back.

See also `README.md` (short intro) and `BROWSER_SUMMARY.md` (feature list and architecture notes for people).
