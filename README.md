# Browser

An Android browser built on the system WebView, written in Kotlin with Jetpack Compose. Its main idea is the carousel tab
view known from Opera: tabs and tab groups are cards you swipe through, with a strip of thumbnails below to scrub quickly.

AI coding tools: read [AGENTS.md](AGENTS.md) first (a short guide to the code for models with a small context window).

See [BROWSER_SUMMARY.md](BROWSER_SUMMARY.md) for what it does, how the code is organised and the open issues.

## Building

- From the command line: `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`).
- Or open the project folder in Android Studio and let Gradle sync (JDK 17 or newer; Android SDK platform 37).
- Run the `app` module. The `release` variant is smaller and faster; it is signed with the debug key unless you create a
  `keystore.properties` file (copy `keystore.properties.example`). That file is ignored by git, keep it private.

## Notes

- Written and tested on a Nothing A015. Not every site works in a WebView; "Open in Chrome" in the site menu is the fallback.
- The DeepL key for translation is entered in the app and stored encrypted on the device; it is not part of the code.
