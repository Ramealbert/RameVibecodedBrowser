# Browser – summary

An Android browser on top of the system WebView, written in Kotlin with Jetpack Compose. Its idea is the
carousel tab view known from Opera: tabs and tab groups are cards you swipe through, with a strip of
thumbnails underneath to scrub quickly. Tested on a Nothing A015.

Build: compileSdk 37, minSdk 26, targetSdk 35, AGP 9.5.0 (built-in Kotlin, Compose compiler plugin 2.4.20), Gradle 9.6.0,
Compose BOM 2026.09.00. The whole project zip can be opened as it is; or copy `app/src/main` (and
`app/build.gradle.kts` when dependencies change) into your own project.

## What it does

**Tab view**
- Cards for tabs and groups in a horizontal pager; a strip of thumbnails (11 across) below.
- Swipe a tab card up to close it: half the card's height, or a quick clear swipe (groups are closed with their buttons only).
  The cards to the right slide in to the place of a closed one. A flick while the carousel is moving adds to its current speed.
- A group's header has a button that opens a random tab of the group (there is no add button; the big add button of the bottom toolbar does that). Hold a card to pick it up and move it. Select several and "Move to group".
- A group opens as a folder with one header; closing it plays the opening animation backwards.
- One scroll speed for the whole tab view: swiping the cards and scrubbing the strip use the same
  finger travel per page, sensitivity and inertia (`scrubPages` and `glide` in `Pages.kt`). Sensitivity goes 20–500 %, inertia 0–200 %.
- Undo notice after closing tabs; recently closed list (100 tabs, 3 groups).

**Page view**
- Address bar, page, bottom bar (back with long press for history, forward, home,
  tab count, three-dots menu).
- The site's logo in the address bar opens the **site menu**: Ad block, Block new tabs (no pop-up tabs from this site;
  pop-ups that were not started by a tap are always blocked), Force dark, Invert page,
  Compatibility mode, Desktop site (the switch is for all sites, the square beside it turns it on for this site only, like Ad block and Force dark) and Open in Chrome. Tap anywhere else to close it.
- The three-dots menu: Find in page, Add bookmark, Fullscreen, History, Settings.
- Selecting text on a page shows the browser's own menu (no system Translate entry); in the address bar the edit buttons
  (cut, copy, paste, select all, clear) sit inside the bar while it is focused.
- A tab opened from a link (long press), from a search of selected text, or by a popup remembers where it came from:
  Back in it, with no page left to go back to, returns to that tab (a link or search tab is closed with an Undo notice).
  Opening a link in the background shows a notice with an OPEN button.
- Reader mode, page translation (ML Kit; DeepL for reader mode with your own key), find in page, pinch zoom,
  long press on a link (open in new tab, private tab, copy).

**Saved tabs and offline use**
- Every tab's back/forward history and scroll position is saved to a file (`webstate/`) when the app stops and when a tab is
  unloaded, so history survives closing the app and unloading. Private tabs are never saved.
- A copy of each page is saved as an MHTML file (`offline/`, at most 80 files / 250 MB / 15 MB per page, newest kept) a few
  seconds after it has loaded. With no connection the page and its files are answered from the copy (`Offline.kt`), without
  scripts, so tabs open and scroll offline. Pages keep their real address.
- How many tabs keep their page in memory depends on the phone's RAM (3 to 12).

**Privacy and data**
- Private tabs use a separate WebView profile, are not saved to history, recently closed or backups, and
  expire after 24 hours.
- Ad block: a large host list, path list, cancelling of pop-up network redirects, harmless stubs for blocked requests, hiding of common ad slots.
- Daily automatic backup (last 7 kept) and manual backup/restore. Backups leave out private tabs and the DeepL key.
- Import: bookmarks, history and link lists (Settings → Data → Add links).

**Per-site settings** (Settings → Site exceptions lists them)
- Block new tabs, Ad block off, Force dark off, Invert page on, Compatibility mode on.
- *Force dark* uses the WebView's own algorithmic darkening (our own script is only a fallback).
- *Invert page* inverts the whole site's colours with a colour filter on the web view (photos and video are flipped back by the page) and beats force dark.
- *Compatibility mode* turns off ad block, dark modes and the zoom/viewport patches for that site, and gives the page none of the
  browser's scripts and no browser objects (the reader and media bridges), so nothing of the browser is visible to the page.

## Files (`app/src/main/java/com/example/carouselbrowser/`)

| File | Role |
|---|---|
| `MainActivity.kt` | Single activity; creates the state, applies rotation, forwards life-cycle events |
| `BrowserState.kt` | All state and logic: tabs, groups, WebView set-up, private profile, thumbnails, favicons, persistence, backups, injected scripts |
| `Pages.kt` | Page view, new tab page, tab view (carousel, strip, drag, groups), history, dialogs, covers |
| `Screens.kt` | App shell, settings and its dialogs, recently closed, undo bar, card helpers |
| `ReaderTranslate.kt` | Reader mode and translation (ML Kit, DeepL) |
| `AdBlock.kt` | Blocking lists, stubs and cosmetic CSS |
| `Importer.kt`, `ImportScreen.kt` | Import of bookmarks, history and links |
| `Offline.kt` | Saved page copies (MHTML) and serving them without a network |
| `Secrets.kt` | Keystore encryption of the DeepL key |
| `BrowserWebView.kt` | WebView with the browser's own menu for selected text (Copy, Cut, Paste, Select all, Share, Search) |

## How the pieces fit

- `BrowserState` is the single source of truth; the composables read it and call its functions.
- Each tab owns a WebView, created when first needed. Beyond 6 loaded tabs (2 under memory pressure) the
  oldest ones are unloaded and rebuilt from their saved URL and thumbnail.
- The home page (bookmarks) is a real entry in each tab's WebView history: the address `https://home.browser.local/` is answered
  locally with an empty page, and the tab shows the bookmarks screen while it is the current page (`HOME_URL` in
  `BrowserState.kt`). Back, Forward and the history menu need no special cases for it.
- Desktop site gives a page the desktop identity and a 1280 px wide viewport (every viewport tag of the page is set to it, also ones added late), so responsive pages lay out as their
  desktop version.
- Reload drops a Cloudflare check token from the address first, so a check that went wrong is not repeated; in desktop mode the
  platform a page can read is set to match the desktop identity.
- A Cloudflare check page that comes back three times within two minutes in a tab shows a notice with an OPEN IN CHROME button
  (some sites do not accept a WebView's check; `noteCheckPage` in `BrowserState.kt`).
- Thumbnails always fit their card by width (the width never changes), are cropped from the bottom, and are stretched only in
  height when the picture is too short for the card.
- Thumbnails are taken with PixelCopy from the window, stored as half-size JPEGs, and cached in memory.
- The browser draws its own scroll bar (`PageScrollBar` in `Pages.kt`): a thin line while scrolling, and after a fast scroll a
  dark handle that can be dragged to move through the page (it appears after a fast scroll of about 3000 dp/s). It also works in the
  reader view, which reports its own scroll numbers. The page's own scroll bar is switched off.
- Media: a script in every page (`MEDIA_JS` in `MediaPlayback.kt`) reports playing video and audio; `MediaPlayback` shows it in a
  media session and notification (play/pause, previous/next when the page offers them), so earbuds and the lock screen can control
  it. A foreground service keeps the app alive while something plays. Private tabs are never shown.
- Hold the name of a tab or group card to see the whole name in a small window; it stays until you touch somewhere else (the card is not picked up then).
- Settings > Debug log (off by default) records page loads, redirects, errors, blocked requests and cookie names (never values); "Copy the debug log" puts it on the clipboard (`DebugLog.kt`).
- Rotation: in the screen rotation mode "Rotation button" (which ignores the system's rotation and its own button), the browser's own button shows for 5 seconds after the phone has been turned over 60 degrees (and stayed there half a second); it needs the phone back within 30 degrees of the app's direction before it can show again; above the toolbar, in the lower left corner (lower right in landscape), after the phone has
  been turned to within 20 degrees of an upright, left or right position and stayed there for a moment.
- Tab reordering: the card follows the finger and swaps places with a neighbour once it passes half a slot; the
  carousel itself stays still and scrolls a page only when the finger rests at the screen edge.

## Code review – findings

Fixed during this pass
- The address bar was drawn into the status bar area (clip applied in the wrong order).
- Pager `key` made the carousel follow a moved card, causing jumps; removed.
- Group closing could stay stuck after an interrupted animation; now driven by a local state.

Worth knowing / possible next steps
1. **Not compiled here.** Everything is written without a build in the sandbox; expect the odd compile error.
2. **DeepL key** is encrypted with a key in the Android Keystore (`Secrets.kt`) before it is saved.
3. **State is saved as one JSON file** (`state.json`, written with AtomicFile so a crash cannot leave half a file).
   With very large histories a Room database would still scale better; it was left out because it needs KSP,
   which is risky together with AGP 9's built-in Kotlin.
4. **DeepL runs in coroutines** tied to the tab, so closing the tab (or unloading its page) cancels the request.
5. **Release build** is signed with your own key when `keystore.properties` exists (see `keystore.properties.example`),
   otherwise with the debug key.
6. **Own scripts in pages** (force-dark fallback, invert page, zoom patch) can interact badly with some
   sites; Compatibility mode is the escape hatch, "Open in Chrome" the last resort.
7. **Address bar** uses the state-based text field (`TextFieldState`) so the selection handles scroll the text correctly.
8. **Some sites do not work in a WebView** (for example ones that check for Chrome features); no fix planned.
