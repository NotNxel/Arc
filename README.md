# ARC — focus shield for Instagram and YouTube

ARC is an Android app (Kotlin + Jetpack Compose) that covers specific Instagram surfaces (Reels, Stories, DMs, or the whole app) with a dark, dot-matrix overlay card. YouTube has two modes:
* **Study only:** Shorts and the Home feed are covered, search works, and a video plays only if its title or channel matches one of your study topics.
* **Whole app:** blocked right away or after a daily limit. It uses an `AccessibilityService` and `TYPE_ACCESSIBILITY_OVERLAY` windows, so it doesn't need the "Display over other apps" permission.

## Build & install

1. Open the `ARC/` folder in Android Studio (Ladybug or newer; JDK 17+).
2. Let Gradle sync. The project pins **AGP 8.7.3 · Kotlin 2.0.21 · Compose BOM 2024.12.01 · Gradle 8.11.1**. If Studio offers the AGP upgrade assistant, accepting it is fine.
3. Run the `app` configuration on a phone (minSdk 26, targetSdk 35). Debug builds install as `com.arc.app.debug`, so they can sit next to a release build.
4. In ARC, tap the **ARC SERVICE IS OFF** banner, then turn on **ARC Focus Shield** in Accessibility settings.
   * **Switch greyed out (Android 13+)?** Android restricts accessibility for APKs that weren't installed by a store. Go to *App info → ⋮ → Allow restricted settings*, then try again. Installs from Android Studio/adb are usually not restricted.
5. Optional: tap **GRANT** under *Live waveform* (RECORD_AUDIO). This lets the waveform trace real audio output.

Command line: `./gradlew assembleDebug` (or `assembleRelease`, which is signed with the debug key for personal sideloading).

## What it does

| Surface | Detection (Instagram resource ids) | Card placement |
|---|---|---|
| **Reels tab** | `clips_tab` selected (falls back to the "Reels" content description) | From the status bar down to the top of Instagram's bottom nav. The nav stays tappable. |
| **Reels viewer** (opened from feed / Explore / profile) | `clips_viewer_view_pager`, `clips_video_container`, `root_clips_layout` | Full screen, with a **LEAVE** button (system Back) |
| **Reels in the Home feed** | `video_container` / `video_states` | Pinned over just that media square. Follows the scroll and disappears the moment the Reel leaves the viewport. |
| **Stories** | `reel_viewer_root`, `story_viewer_container`, progress-bar + media combos | Full screen + LEAVE |
| **DMs** | `direct_tab`, `direct_inbox_*`, `direct_thread_header`, `row_thread_composer_*`, focused "Message…" composer | Inbox: above the bottom nav. Thread: full screen. |
| **Full app** | any Instagram window | Full screen + **CLOSE APP** (Home) |

Each surface has its own mode: **Off · 15m · 30m · Custom (5 min–4 h) · Hard Block**. Timed modes count only while that surface is on screen and the phone is unlocked. Usage is saved to DataStore every 10 s and when you leave Instagram, and resets at local midnight.

A Reel opened from a DM counts as a **Reel** and is blocked with Reels. Turn on *Allow Reels sent in chats* (under Reels) to treat it as part of DMs instead.

**Emergency pass:** unlocks everything for a length you choose (1–30 min), a set number of times per day (1, 3, 5 or no limit). Start it by tapping twice on any full-screen card, or from the dashboard. A small countdown pill sits at the top of Instagram while it runs.

### Overlay card modules
* **Always on:** dot-matrix `HH:mm` clock (Canvas, unlit dots stay faintly visible, the colon blinks) and a 1dp monochrome waveform that rests as a flat hairline when nothing plays.
* **Session telemetry:** `14M // 42 POSTS`, top right. A session survives app switches shorter than 90 s. A post is counted each time a new post header or Reel page appears.
* **Hold-to-peek:** a ring fills over 5 s, then a haptic confirms. A feed Reel stays uncovered until it scrolls away. A Reels/Stories peek ends with the next swipe. DMs and full-app peeks last until you leave, up to 2 minutes.
* **Frosted blur + grain:** see the note below.

## How it works (code map)

```
engine/TargetAppRuleEngine.kt   interface: detect(window) / track(window, previous) → Detection
engine/instagram/InstagramIds.kt     every Instagram id in one place (update here after IG changes)
engine/instagram/InstagramRuleEngine.kt   priority rules: Stories > DM Reel > Reels > DMs > feed
engine/youtube/YouTubeShortsRuleEngine.kt skeleton for the next target (not registered)
service/ArcAccessibilityService.kt   event intake → conflated scan loop → policy → overlays
service/ForegroundResolver.kt   focused TYPE_APPLICATION window; ignores IME/shade/own overlays
service/BlockPolicy.kt          pure (detection, settings, usage, peeks) → overlay specs
service/UsageMeter.kt           daily timers, midnight reset, session telemetry
service/PeekLedger.kt           hold-to-peek lifetimes
overlay/OverlayWindow.kt        one WindowManager window + ComposeView, calibrated coordinates
overlay/RegionTracker.kt        per-frame dead reckoning so feed cards keep up with flings
overlay/ServiceComposeOwner.kt  Lifecycle + SavedStateRegistry + ViewModelStore owner for Compose in a Service
overlay/BackdropSampler.kt      Android 14+ contextual frost (window screenshot → tiny blurred crop)
ui/card/…                       ArcOverlayCard, ArcSurface (frost/grain), PeekRing
ui/dotmatrix/…                  5×7 font, DotMatrixText, DotMatrixClock, DotProgress
ui/dashboard/…                  dashboard, live preview, limit chips
```

**How feed covers stay glued to Reels:**
* All in-feed cards live in one touch-through window that spans the feed, and that window never moves (`overlay/InlineLayer.kt`).
* Each card is the size of the whole Reel, so its layout never changes. It moves only via `View.translationY` and is trimmed with `View.clipBounds`. Those are RenderThread property updates, with no WindowManager relayout.
* While the feed moves, `service/InlinePoller.kt` re-reads each covered Reel's bounds with a single-node `refresh()`. It does this every display frame (capped at 60 Hz) on its own thread, and adds a short velocity lead.

**YouTube** (`engine/youtube/`) tells apart:
* the Shorts player
* a watch page (`watch_player` + `watch_panel`; the first lines of the panel are read for the study check)
* Home / Subscriptions (logo + `results` list)
* search, which is allowed

Adding another app = a `TargetApp` in `TargetCatalog` + an engine in `TargetRegistry`.

**Performance:** each id lookup is an IPC that runs on Instagram's UI thread, so lookups are rationed in three tiers:
* **Track** (1–2 lookups) on every scroll event.
* **Probe** (4 lookups, at most every 350 ms) on content changes. It only escalates if the screen changed kind.
* **Full** (~25 lookups) on real window changes, after scrolling settles, and every 3 s.

The service deliberately does not set `flagIncludeNotImportantViews`, and it fetches window roots without prefetching. Card animations draw in their own layers, at 30 fps or less.

## Things to know

* **Frosted glass.** `RenderEffect.createBlurEffect` can only blur pixels the window draws itself. It can't see Instagram through the overlay. So the module picks the best tier available:
  * **Android 12+, full-screen blocks:** real live blur via `FLAG_BLUR_BEHIND`, if the device has cross-window blur enabled.
  * **Android 14+, feed cards and the Reels tab:** a 10× downscaled crop of the Instagram window, sampled about every 1.5 s with `takeScreenshotOfWindow` and blurred with RenderEffect. The card takes on the colours of what it hides, without showing motion. Crops stay in memory only.
  * **Otherwise:** a RenderEffect-blurred procedural light field.

  All tiers add the film grain. The dashboard preview shows true RenderEffect frost over a mock Reel.
* **Feed cards let touches through** (`FLAG_NOT_TOUCHABLE`), otherwise you couldn't scroll past a covered Reel. Tapping a covered Reel opens Instagram's Reels viewer, which ARC then blocks full screen. The peek ring sits in a small separate touchable window.
* **Silence covered media** (on by default) mutes media volume while any ARC card is on screen and unmutes it about 0.7 s after the last one goes. ARC uses mute/unmute, so your volume level is kept. If you had already muted media yourself, ARC leaves it alone.
* **A floating ARC button on every screen** is Android's accessibility *shortcut*, which Android 12+ often switches on for new accessibility apps. ARC doesn't use it. Go to *Settings → Accessibility → ARC Focus Shield* and turn off *ARC Focus Shield shortcut*. The dashboard shows this tip when it detects the button.
* **Waveform tiers:** `Visualizer` on the output mix (needs RECORD_AUDIO; the microphone is never opened, and some OEMs block it). Without that, a procedural wave follows `AudioManager.isMusicActive`. Otherwise a flat hairline.
* **When Instagram renames ids,** a surface just stops being covered. To re-harvest the ids (pause any video first):
  ```bash
  adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml
  grep -o 'resource-id="com.instagram.android:id/[^"]*"' ui.xml | sort -u
  ```
  Debug builds also log every scan: `adb logcat -s ARC/Scan` shows e.g. `full 9ms primary=SHORT_VIDEO tab=clips_tab nav=2154 clips inline=0`.
* Turning ARC off in Accessibility settings (or force-stopping it) always removes every overlay. ARC doesn't try to stop you from disabling it.

## Verification status

The dashboard's Compose UI couldn't be compiled in the environment this was written in (no Google Maven access). Everything else was compiled with Kotlin 2.0.21 against the public Android 35 SDK `android.jar`, with warnings as errors: the accessibility service, rule engines, overlay window plumbing, data layer and audio source. The font, telemetry, limit and midnight-reset logic was also unit-checked on the JVM. The first Gradle sync in Android Studio is the real end-to-end build. If anything in `ui/` fails to compile, it will be a small API mismatch.
