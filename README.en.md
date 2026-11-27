# Find in Page (页内查找)

[简体中文](README.md) | English

> **This project is entirely AI-generated.** All of the code, documentation and screenshots were written and produced by AI, with no hand-written code; the author only set the requirements, made the decisions and tried it out on real phones.

Search the text on screen in any Android app, the way a browser's "Find in page" works: highlight the matches, go to the previous / next one, scroll on automatically when this screen has none, and list every result.

Requires Android 8.0 (API 26) or later. The app's interface is in Chinese; below, on-screen labels are given in Chinese with their meaning in English.

<table>
  <tr>
    <td align="center" width="33%"><img src="docs/screenshots/find.png" width="240" alt="Highlights and the find bar"><br>The current match in orange, the others in light yellow; the thin strip on the right shows where the matches are on the whole page</td>
    <td align="center" width="33%"><img src="docs/screenshots/words.png" width="240" alt="Each word in its own colour"><br>"Several words": each word gets its own colour</td>
    <td align="center" width="33%"><img src="docs/screenshots/results.png" width="240" alt="Result list after scanning the whole page"><br>After scanning the whole page, every match is listed; tap one to jump to it</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/panel.png" width="240" alt="Advanced panel"><br>The advanced panel: matching, scroll speed and more</td>
    <td align="center"><img src="docs/screenshots/any-app.png" width="240" alt="Searching in system Settings"><br>Works in any app, system Settings for one</td>
    <td></td>
  </tr>
</table>

## How to use

1. After installing, open the app, tap "去开启" (Turn on) and enable "页内查找" in the system's accessibility settings.
2. Switch to any app and tap the handle on the right edge of the screen to bring up the find bar. The handle can be dragged up and down; when left alone it fades to semi-transparent, and touching it brings it back.
3. Type. Matches on the current screen are highlighted at once; the search key on the keyboard closes the keyboard and jumps to the first match.
4. ↑ ↓ move between matches. Once this screen is done, the page scrolls down (or up) automatically until the next match turns up; while it scrolls, touch the screen anywhere or tap "停止" (Stop) to stop it. If you started in the middle of the page and reach one end without finding anything, it tells you the other end has not been read yet; press again to go back and carry on there.
5. Tap the counter (such as `3/7+`) to open the result list, and tap any entry to jump to it.
6. To see every match on the page at once: long-press ↓, or tap "扫描全页" (Scan whole page) in the result list. It scrolls through the whole page, returns to where you were, and lists everything it found.

The `+` in the counter means part of the page has not been read yet. Apps only tell us what is on screen; what is off screen can only be read by scrolling to it, so the total becomes known as the page is scrolled. Once the whole page has been read, the `+` goes away.

### Back

While the find bar is open, back (the back key or the gesture, either way) acts on the find bar first, closing one thing each time: the keyboard → the result list → the advanced panel → automatic scrolling in progress → the find bar itself. Only once the find bar is closed does back go to the app.

For this, the find bar holds keyboard focus while it is open. Tapping and scrolling the app are not affected. To type into a text field in the app, just tap it: the find bar hands focus to the app and its keyboard comes up. Back then acts on the app, and the first press closes its keyboard; once the app's keyboard has closed, or you tap the find bar, focus returns to the find bar and back acts on it first again.

### Leaving the page

Just as a browser closes its find bar when you leave a page, the find bar closes by itself when the app moves to another page (opens a new page, switches tabs, or follows a link to another web page), opens a dialog or a menu, or when you go to the home screen or switch to another app. Scrolling, flinging, a feed loading more, jumping to an anchor within the page, and rotating the screen do not count as leaving.

When you pull down the notification shade or the screen locks, the find bar and highlights step out of sight, and back and the keyboard go to the shade; back on the page, you carry on where you were, with the results found and your position intact. Automatic scrolling in progress stops.

### Advanced

At the far left of the find bar is a button with a slider icon. Tap it to open the "高级" (Advanced) panel above the find bar; tap it again, or the arrow at the top right of the panel, to close it. Starting a search (the search key, ↑ ↓, long-pressing ↓) closes the panel by itself. The panel has: four switches for how to match; under "自动翻屏" (Auto-scroll), the scroll speed and the most screens to scroll in one go; under "其他" (Other), switches for the match strip and for "选中文字后查找" (Find selected text). When space is short (landscape, keyboard up), the panel's contents scroll, and the find bar itself always stays fully visible.

**Matching.** All four switches are off by default, and the last choice is remembered. Whenever one of them is on, the slider icon turns orange, so even with the panel closed you can tell matching is not the default.

| Switch | When on | Example |
| --- | --- | --- |
| 大小写 (Match case) | Upper and lower case must match | `Apps` no longer matches `apps` |
| 忽略空格标点 (Ignore spaces and punctuation) | Spaces, line breaks and punctuation are skipped in both the page text and the search text | `13800000000` matches `138-0000-0000` |
| 多个词 (Several words) | Separate several words with spaces; a match of any of them counts, each word in its own colour | `退款 发票` |
| 正则 (Regex) | The search text is read as a regular expression | `10[0-2]\d` |

By default (all off), the text is searched as typed, ignoring case, with spaces counting as part of the search text.

Regular expressions use RE2 syntax: the usual constructs are supported, but there are no backreferences (`\1`) and no lookaround (`(?=…)`). In return, matching time is guaranteed; no pattern can make it hang. With regex on, "ignore spaces and punctuation" and "several words" have no effect, since a regular expression can say those things itself. While a regular expression is unfinished or wrong, the page keeps the previous results, and it is pointed out only after a short pause.

All matching happens within a single block of text: if an app splits a word into two separate text blocks, no setting will match it.

**Scroll speed.** Fast, normal or slow; normal by default, and remembered.

- Fast: shorter drags and waits, suited to long pages that do not load new content.
- Slow: waits a little longer before reading each screen, and at the end of the page waits about another 1.5 seconds, giving feeds, chat histories and other pages that load more only when you reach the bottom time to do so, rather than deciding the end is reached before it has loaded.
- Normal and fast do not wait extra at the end of the page. On a slow-loading page, once it stops, it says "这一屏没有…" (Not on this screen…); once the content has loaded, press ↓ again to carry on.

Reading a screen of a web page takes a while by itself (about 0.8 seconds on the demo web page, against about 0.15 seconds on a native page), so on web pages the three speeds make little difference.

**Most screens in one go.** How many screens automatic scrolling and scanning the whole page go through at most in one go: 10, 20, 50, 100, 200 or 500, with 100 by default. If nothing has turned up by then, it stops and says so; press again to carry on. Pages that keep loading new content have no end, which is why this limit is needed.

**Match strip.** On by default. While searching, a thin vertical strip on the right edge of the screen stands for the whole page: the parts read so far are a little darker, those not read yet are very faint; while the top or bottom of the page has not been reached, that end shows a faint stretch to say there is more. The small white frame is where the current screen is within the page, and the short marks are the matches, in the same colours as the highlights, with the current one in orange. Tap anywhere on the strip to jump to the nearest match there. It is hidden while typing, and when the page cannot scroll.

**Find selected text.** On by default. While it is on, when you select text in any app, the system's "Copy, Share" menu gets an extra "页内查找" entry (sometimes under "⋮"). Turn it off and the entry disappears from every app's menu.

### Other ways to open it

- Selected text: select text in any app and tap "页内查找" in the menu; the find bar opens with that text and searches for it straight away, without the keyboard and without changing the selection. It starts from the first match on screen, as a normal search does; a long selection is cut to its first 200 characters. Apps that use the system's text selection all have this entry; apps that make their own selection menu (some chat apps) may not.
- Quick Settings tile: pull down the notification shade, edit the tiles, and drag "页内查找" in.
- System accessibility shortcut: turn on the shortcut for "页内查找" in the system's accessibility settings. Which kind it is depends on the system settings: a floating button, or, with gesture navigation, a two-finger swipe up from the bottom of the screen. If you do not want it, turn off "用系统无障碍快捷方式唤起" (Open with the system accessibility shortcut) in the app.

## Privacy

An accessibility service can see everything on the screen, so here is plainly what it does and does not do:

- **It cannot go online.** Apart from the accessibility service grant itself, the app asks for no permissions at all, not even network access, so nothing it reads can leave the phone.
- **It reads the screen only while the find bar is open.** While the find bar is closed, the service does not read what is on screen, even when the system sends it events.
- **The text it reads is used only in memory.** It is used to find the matches and draw the highlights, and is dropped when the find bar closes. No search history is kept, and none of the text it reads is stored.
- **Only settings are stored on the phone.** The handle's position, the matching switches, scroll speed, most screens in one go, the match strip and similar switches.
- **Selected text reaches it only when you tap "页内查找".** It is used as the search text, the same as typed text.
- **It acts for you only in these ways:** while scrolling to find matches, it drags the page or has the page scroll itself by a screen (touching the screen stops it); after you tap a text field in the app, it taps the same spot once more so the app's keyboard comes up; when opened from the Quick Settings tile, it closes the notification shade. It never types for you, and never taps anywhere else.

## Building and installing

Requires JDK 17 or later and the Android SDK (compileSdk 36).

```sh
./gradlew :app:assembleRelease      # release build, signed with the release key if keystore.properties exists, else the debug key
./gradlew :app:assembleDebug        # debug build, with logging and debug commands
./gradlew :app:testDebugUnitTest    # unit tests

adb install -r app/build/outputs/apk/release/app-release.apk
```

**Signing.** The release build is signed with the key named in `keystore.properties` at the project root (this file stays out of git), in this form:

```properties
storeFile=/path/to/release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

Without that file, the release build is signed with the debug key, which is only fit for installing on your own devices. Keep a safe copy of the release key: every future version must be signed with the same key, and without it no update can ever be shipped to people who have the app installed.

**The version is worked out from git; there is nothing to edit by hand.** Built on tag `vX.Y.Z` it is `X.Y.Z`; with each commit after the tag it becomes `X.Y.Z-N-g<commit>` (N being the number of commits since the tag), so you can tell at a glance it is a build in development and which version it is based on; uncommitted changes add `-dirty`. Before the first tag it is `0.0.0-N-g<commit>`. The version code is the number of commits, so it only ever grows. Releasing therefore takes nothing more than a tag. The version is shown at the bottom of the app's main screen. This needs the full git history and tags; without them (a shallow clone, a source archive) set them by hand with `-PversionName=… -PversionCode=…`.

**Releasing.** GitHub Actions does it; nothing is built locally and uploaded. On the repository's Actions page, choose "Release", click "Run workflow" and give a version (such as `0.2.0`); pushing a tag `v0.2.0` works too. The workflow checks the version is newer than any before it, runs the unit tests, builds and signs with the release key, checks the signing certificate, then tags the commit and publishes a release with the APK and its SHA-256 attached. Tick "Dry run" to only build and check, publishing nothing; the APK is then kept with the run as an artifact. The release key and its passwords live in the repository's Actions secrets: `RELEASE_KEYSTORE_BASE64` (the keystore file in base64), `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`. Separately, a build workflow runs the tests and builds the APKs on every push and pull request.

## How it works

The app is, at heart, an accessibility service (`FindService`). Only an accessibility service can do these three things: read the text other apps show, swipe the screen for the user, and draw over other apps without asking for a separate permission.

| Part | File | What it does |
| --- | --- | --- |
| Matching | `core/Query.kt` | Turns the typed text and the four switches into a search, and finds every place it occurs in a piece of text |
| Screen reading | `core/ScreenReader.kt` | Walks the foreground app's accessibility nodes and finds where the search text occurs, down to the screen coordinates of each character |
| Shift measurement | `core/Shift.kt` | Compares the same text in two successive reads to work out how many pixels the page scrolled |
| Match list | `core/MatchList.kt` | Merges each read's results into one list in reading order, so the same match is not counted twice after scrolling |
| Read stretches | `core/Spans.kt` | Records which parts of the page have been read; parts the user flung past count as unread, leaving gaps |
| Scrolling | `core/Scroller.kt` | Scrolls the page with simulated drags that hold still before lifting, to avoid coasting |
| Find engine | `core/FindEngine.kt` | Session state and navigation: next match, automatic scrolling, jumping, scanning the whole page |
| Floating UI | `ui/` | The find bar, highlight layer, result list, match strip and edge handle |

Some design points that are less than obvious:

- **Scroll by dragging rather than with "page down" commands.** Dragging works in every app, its distance can be controlled, and the system cancels it the moment the user touches the screen, which is exactly what "touch to stop" needs. Each drag scrolls only most of a screen, leaving some overlap to line the two reads up.
- **Line up by text position, not by view identity.** Lists recycle views, so after scrolling the same view shows another row; a match is therefore recognised by "the text plus its position on the page".
- **Bars that stay put within the page are handled separately.** A web page's fixed header or sticky bar does not move while scrolling; once recognised, it is counted only once and placed before or after the page content.
- **Scrolling and reading are one unbreakable step.** If the page moves without being read, every position after that is wrong, so even when the user presses in quick succession, each step finishes reading before responding.
- **Drags avoid buttons floating over the page.** Lists often have buttons floating over them, such as "+" or "back to top"; a finger put down on one of them never reaches the list. Screen reading notes what floats over the scrolling area, can be tapped and is not part of the scrolling content, and drags start clear of it: in the middle first, then a little to the left or right, and if the whole row is blocked, just above it.
- **A page saying "this is the end" has to be borne out first.** Most pages report truthfully whether they can still scroll up or down, but the lists in ColorOS's own apps say they "cannot scroll up" wherever they are. Taking that at its word makes the current position the top of the page: searching back says the top is reached straight away, starting in the middle means the part above is never read, and it wrongly reports the text is "not on the whole page". So that word only counts once the page has said elsewhere that it can (showing its answer changes), or a drag that way really gets nowhere; if it says it cannot go up after content above has been seen, or a drag moves it after all, it is no longer believed, and the end is found by dragging instead. When a drag makes progress but not enough, as long as the page still says it can scroll on, it is also asked to scroll itself by a screen before deciding, rather than taking that as the end.
- **What counts as leaving the page.** It looks at the foreground app windows: when the window being searched is replaced, or another app window comes up over it (a dialog, a menu), the find bar closes; when there is no app window at all, the system's own screens, such as the notification shade or the lock screen, are in front, and it only pauses. Changing content within the same window (switching tabs, web navigation) shows no change of window, so it looks at the scrolling area instead: only when nothing scrolled between two reads, yet the scrolling area was replaced by another one, and most of the text on the new screen had not been seen before, does it count as a new page. Some pages switch from an outer scrolling area to an inner one by themselves as their top bar collapses while scrolling, so a new area alone does not count; pages of one website often share a menu, so a little text in common is allowed; and while flinging, web pages now and then briefly report no scrolling area at all, which does not count either.

## Debugging

The debug build can drive the find bar through broadcasts (`adb` cannot type Chinese into a text field, so testing relies mostly on this):

```sh
adb shell am broadcast -a dev.findinpage.DEBUG --es cmd query --es q 退款
adb shell am broadcast -a dev.findinpage.DEBUG --es cmd options --ez words true --ez loose true   # switches: case / loose / words / regex; any not given are off
adb shell am broadcast -a dev.findinpage.DEBUG --es cmd panel    # open the advanced panel; add --ez open false to close it
adb shell am broadcast -a dev.findinpage.DEBUG --es cmd speed --es v slow   # scroll speed: fast / normal / slow
adb shell am broadcast -a dev.findinpage.DEBUG --es cmd submit   # same as pressing the search key
adb shell am broadcast -a dev.findinpage.DEBUG --es cmd next     # also prev / sweep / results / stop / close
adb shell am broadcast -a dev.findinpage.DEBUG --es cmd dump     # write the current state and match list to the log
adb shell am broadcast -a dev.findinpage.DEBUG --es cmd tree     # write the foreground window's text nodes to the log
adb logcat -s FindInPage
```

The app comes with three demo pages (long text, list, web page), matching the three most common page structures in real apps. The list loads in batches like a feed: 60 rows first, then 40 more 1.5 seconds after reaching the bottom, up to 160 rows.

```sh
adb shell am start -n dev.findinpage/.DemoActivity --ei page 0   # 0 long text, 1 list, 2 web page
```

A note for testing: `adb shell uiautomator dump` makes the system temporarily unbind every accessibility service, which closes the find bar.

## Known limitations

- **Text in images cannot be found.** Only text that apps provide through the accessibility interface can be read.
- **Screens that provide no accessibility text cannot be used.** Most games and some custom-drawn screens offer no text at all; it then says "这个界面读不到文字" (No text can be read on this screen).
- **Apps that give no character positions can only be highlighted a whole block at a time.** In Flutter apps, for example, the whole block of text containing a match is framed, rather than the exact word.
- **While the keyboard is open, matches hidden behind the keyboard and the find bar cannot be read.** They are filled in once the keyboard closes.
- **Screens where dragging up and down means something else are not scrolled automatically.** The home screen, for example (swiping up opens the app drawer). Such screens offer no way to scroll, so the search stays within the current screen.
- **Endlessly loading feeds have no "bottom".** Automatic scrolling and scanning the whole page stop after the number of screens set in "most screens in one go" (100 by default).
- **The edge handle shows above the notification shade.**
- **In a list where every screen shows the same content, positions can only be estimated.** For example, dozens of identical "19:13 响一次" (19:13, once) alarms: there is no unique text to line up with, so positions are worked out from the scroll distances the app reports, and some apps do not report them accurately while springing back at the top. The screen number in the result list may be off by one, and now and then one match is counted as two; this is corrected automatically once two or more unique matches are read.
- **When content changes within the same window, closing automatically is not always right.** New pages, dialogs and menus are recognised reliably; but when an app changes content within the same window (switching tabs, web navigation), the find bar does not close by itself if the page cannot scroll, if the new content scrolls itself when it appears, or if most of the text on the old and new screens is the same. Just tap ×.

## License

MIT; see [LICENSE](LICENSE).
