# Startup intro: Monologue logo reveal

## Brief (from the user)
- **R** — the Monologue logo (`res/drawable/ic_monologue.xml`): cream square #F5EFE4, black record r=19/48 #171717,
  terracotta label r=7/48 #A74932, cream spindle hole r=2/48.
- **I** — a 3-second reveal (user changed it from 5 s).
- **S** — exact logo shapes and colours; moves with the brand's own energy (a record player: warm, analogue, unhurried);
  a 3-second jingle written in code, locked to the motion; starts muted.
- **E** — every frame drawn in code from one `render(t)`; real texture so it feels hand-made; check frames at
  0 / 25 / 50 / 75 / 100 % and fix anything that looks off.
- Shown when the app starts, then the app opens.

## Idea — "needle drop" (3.0 s)
| time | picture | sound (jingle, locked to the same keyframes) |
|---|---|---|
| 0.00–0.25 | cream paper, grain fades in | faint vinyl crackle |
| 0.25–0.75 | the black disc drops in, lands at 0.60 with a small bounce and a soft shadow | low thump at 0.60 |
| 0.75–1.35 | disc starts turning; grooves are drawn in one by one, slightly wobbly like ink | 3-note arpeggio at 0.85 / 1.05 / 1.25 |
| 1.35–1.70 | terracotta label stamps onto the centre (squash, then ink bleed) | warm chord at 1.45 |
| 1.70–1.95 | the spindle hole punches through; a highlight sweeps across | high tick at 1.75 |
| 1.95–2.55 | the disc lifts up; "Monologue" writes in underneath | soft held note, gone by 2.9 |
| 2.55–3.00 | hold, then fade into the app | silence |

Plays on every cold start; tap anywhere to skip; 設定 can turn it off. Sound starts muted (speaker button to unmute).

Texture: seeded paper grain, slightly uneven groove strokes, ink bleed at the label edge, a tiny print mis-registration
on the label — deterministic, so every run looks the same.

## Plan
- [x] `ui/Intro.kt`: `fun DrawScope.renderIntro(t: Float)` draws the whole frame for t in 0..1 (only function that draws).
- [x] `IntroScreen` composable: animates t over 3 s with `Canvas { renderIntro(t) }`; tap anywhere skips;
      a mute/unmute button in the corner (muted at start); calls `onDone` at the end.
- [x] `IntroJingle`: synthesises the 3-second jingle into a PCM buffer (sine partials with envelopes + crackle noise),
      plays it through `AudioTrack`, timed from the same clock as the picture; nothing plays until unmuted.
- [x] `MainActivity` / `AppHost`: show the intro on a cold start before the app; the app loads behind it.
- [x] Setting 設定 › 外觀與導航 ›「開啟時播放動畫」(on by default) to turn it off.
- [x] Device test that renders frames at 0/25/50/75/100 % to PNG; look at each and fix what looks off.
- [x] Unit test: jingle is 3.0 s long, silent after 2.9 s, peaks at 0.8, and each sound starts on its keyframe.
- [x] Build, lint, unit + device tests; commit on a branch.
- [x] Published as v0.4.9.

## Review
- `domain/IntroJingle.kt`: `IntroTimeline` keyframes shared by picture and sound; `synthesizeIntroJingle()` makes the
  3 s jingle (crackle, thump, D-major arpeggio, stamp chord, punch tick, held D5) from code.
- `ui/Intro.kt`: `renderIntro(t)` is the only drawing function; `IntroTexture` holds the seeded grain, fibres,
  wobble and ink bleed; `IntroScreen` plays it over the app (tap / Back skips, speaker button unmutes);
  `IntroSound` plays the jingle through a static `AudioTrack` from the picture's current time.
- Shown once per cold start; off with 設定 ›「開啟時播放動畫」, 減少動態效果, or system animations off.
  Android 12+ splash shows plain paper so the intro starts seamlessly.
- Frame check (IntroFramesTest, 1080×2340): first pass showed a faceted record edge and label and spotty ink bleed;
  fixed with smooth 240-point outlines, less wobble and a finer bleed. Re-checked 0/25/50/75/100 %, land, stamp, hold.
- Verified on MuMu: plays on cold start, fades into the library, tap skips, unmuting starts a 44.1 kHz static track
  in audio_flinger (emulator music volume is muted, so not audible there).
- 59 unit + 31 device tests pass, lint clean.

---

# Faster start (user saw ~1.5 s of blank screen before the intro)

## Findings (MuMu, cold start, ms from process start)
- 0 → ~530: process start plus ML Kit's and WorkManager's own start-up providers, before any app code.
- ~530 → ~650: app graph and ViewModel (~0.1 s).
- ~650 → ~1080: the whole app composed and laid out together with the intro; intro's first frame at ~1080.
- ~1080 → ~1360: data arriving, recompositions, skipped frames.
- The intro's first ~0.4 s was paper only (record started above the screen).

## Plan
- [x] Remove ML Kit's and WorkManager's start-up providers; start ML Kit on the first translation and WorkManager on
      first use (`Configuration.Provider`), with scheduling off the main thread.
- [x] Intro: the record is in view from the first frame; keyframes 0.2 s earlier.
- [x] Draw the intro first, build the app one frame later, and start the intro clock only after that.
- [x] Device tests: ML Kit starts on first use; WorkManager starts on first use.

## Review
- First frame (with the record already visible) now at 0.85–0.93 s on MuMu, from 1.0–1.5 s of paper before;
  no "Skipped frames" warnings during the intro.
- 59 unit + 33 device tests pass, lint clean.

---

# Three playback / recap features (requested 2026-10-02)

## Plan (user chose: add silence between songs)
- [x] **Silence between songs** — 設定 › 播放「歌曲之間的靜音」: 關閉 / 2 / 3 / 5 / 10 秒.
- [x] **Listening history** — 聆聽回顧 gets a third chip「按最近播放」: every library song, last played first, never-played
      songs last, each row showing when it was last played. Not limited to the selected period.
- [x] **Resume after other media** — when another app's music or video takes audio focus, pause; when no other app is
      playing any more (AudioManager playback callback), take focus back and resume. Only if the interruption was
      shorter than 30 minutes. Folded into the existing 設定 › 播放「中斷後恢復播放」 (on by default) instead of a second toggle.
- [x] Tests: unit tests for the history order and the gap timing; device check on MuMu (play a video in another app).
- [x] Build, lint, unit + device tests; commit on a branch.
- [x] Published as v0.4.11.

## Review
- Gap: ExoPlayer pauses at the end of each song (`pauseAtEndOfMediaItems`), the next one starts after the gap; the app
  shows "playing" during the gap; pause during the gap stops the next song; skip starts the chosen song at once.
- Resume: on `PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS`, poll `AudioManager.isMusicActive` each second; resume once
  the other app has played and then been quiet for 1.5 s; give up after 30 min or on any user play/pause.
- History: `listeningHistory()` (unit-tested) orders library + played songs by last listen; never-played last;
  labels 剛剛 / N 分鐘前 / N 小時前 / N 日前 / date / 從未播放.
- GapAndFocusDeviceTest (real audio): next song only after the gap; another player taking focus pauses Monologue and it
  resumes when that player stops. It cleans up its fixtures (first version left counted plays that broke
  PlaybackDeviceTest).
- 61 unit + 35 device tests pass (twice), lint clean.

---

# 加入時間 sort in 媒體庫 and 雲端 (requested 2026-10-03)

## Plan
- [x] `Track.addedMs` + database column (version 3, `MIGRATION_2_3`, default 0).
- [x] Drive: request `createdTime` (when the file was uploaded); local: MediaStore `DATE_ADDED`; chosen folders: last modified.
- [x] 媒體庫「依加入時間（由新至舊）」 and 雲端「加入時間，由新至舊」; songs without a date last, by title.
- [x] Unit tests (`sortLibrary`, `driveTimeMs`); migration checked on MuMu by installing over the version-2 database.

## Review
- MuMu: database upgraded to version 3 in place; after the Drive refresh all 329 songs had dates (2023-08 → today),
  and both lists showed the newest upload first, matching the database.
- 63 unit + 35 device tests pass, lint clean.
- 2026-10-03 follow-up: choosing 大小 (雲端) or 加入時間 (both) again flips the direction (`nextSort`, `baseSort`);
  labels show the direction in use (由新至舊 ↔ 由舊至新, 由大至小 ↔ 由小至大). Checked on MuMu against the database.

---

# 搜尋 page like Spotify's browse grid (requested 2026-10-03, screenshot)

## Plan (waiting for the user's choices)
- [ ] Before typing: the search box on top, then a 2-column grid of coloured tiles; each tile has a bold title top-left
      and one of the user's album covers tilted in the bottom-right corner, clipped by the tile.
- [ ] Tiles come from the user's own music (only ones with songs show): 最近加入, 最近播放, 最愛, 未聽過,
      日文歌, 中文歌, 英文歌 (by the script of title/artist), 已下載. Tapping opens the list with 播放全部 / 隨機播放.
- [ ] Typing works as today (媒體庫, Google Drive, 線上).
- [ ] Tile colours: to be chosen by the user.
- [x] UI test at phone size; build, lint, unit + device tests; published as v0.4.12.
- Decisions: warm palette; tiles are online categories (YouTube Music), not the user's own songs; all 16 categories;
  covers load when 搜尋 opens (only category words are sent; cached a day).

## Review
- 16 tiles (熱門新歌 … 放鬆) in a 2-column grid under a solid search box; each tile's cover is its top song's album art,
  tilted into the corner. Tapping opens a category page (coloured header, songs; tap to play, arrow to download).
- `OnlineRepository.browse()` uses YouTube Music's song search (falls back to ordinary YouTube search when empty),
  cached 24 h in `online-browse`; "J-Pop" returned no songs, so its query is "jpop hits"; empty results count as
  failures so the tile retries when opened.
- Checked on MuMu: all covers load, 日本樂曲 lists 30 songs, tapping 夜に駆ける plays it, switching tabs returns to the
  grid, typing still searches 媒體庫/Drive/線上. Phone-size UI test checks the two-column layout and tile tap.

---

# Fan translations not found (agony / KOTOKO, 君にふれて / 安月名莉子; reported 2026-10-05)

## Findings
- The search stops at the first good original (usually LRCLIB synced Japanese), so 網易雲 / 巴哈姆特 / VocaDB are never
  asked for their translation; songs already saved are never looked at again either.
- 巴哈姆特 agony post (sn=2160052): title has no artist (KOTOKO is only in the text and tags), and each line comes as
  Japanese / kana reading / romaji / Chinese, so the pairing failed; credits (作詞：…, 歌：…, 線上試聽：…) at the top.
- 巴哈姆特 君にふれて post (sn=5827854): the credit lines contain kana, so they counted as lyrics and broke the pairing.
- marumaru-x.com: not usable — lyrics load through a token-protected script (403 to other clients) and robots.txt
  disallows it.

## Plan
- [x] `splitBilingualLyrics`: skip the credit header (more labels: 歌, 翻譯, 線上試聽, 作詞．作曲 …) and credit lines;
      strip inline furigana "俯(うつむ)"; when an original run is 2× or 3× its Chinese run and the extra lines are
      readings (kana / romaji), keep only the lyric lines.
- [x] `borrowTranslation`: put a translation from another source onto the shown lyrics by matching line text
      (joined / split lines handled), keeping the shown lyrics' timestamps; only when ≥ 70 % of lines match.
- [x] `LyricsSources.findTranslation`: ask 網易雲 / 巴哈姆特 / VocaDB (enabled ones, user's order) for a translation.
- [x] ViewModel: when lyrics have no person-made translation (none or ML Kit), look once per session before ML Kit.
- [x] 巴哈姆特: a post whose title names the song but not the artist counts when its text or tags name the artist.
- [x] Unit tests with both posts' layouts; device check with agony and 君にふれて on MuMu.
- [x] Translation credit under the lyrics when the translation came from elsewhere (translator's name kept).

## Review
- Real posts: agony (sn=2160052) now gives 43 lyric lines with 43 translations (readings and romaji left out);
  君にふれて (sn=5827854 and sn=4315151) 27/27 and 16/16. Moved onto LRCLIB's synced lyrics: agony 42/43 lines,
  君にふれて 16/16 (12/16 from the post that writes 掛け/始め in kanji where LRCLIB uses kana).
- MuMu, only LRCLIB + 巴哈姆特 on: agony shows LRCLIB lyrics after ~1 s and the 巴哈姆特 translation (synced,
  saved to the database) after ~3.5 s. With MuMu's own order 網易雲 already had agony's translation.
- The search is marked done only after it runs, so a settings change mid-search doesn't skip the song.
- 72 unit + 38 device tests pass, no lint errors.

---

# Paused song resumed after a video (bug) + Kanogoma source (requested 2026-10-05)

## Review
- Bug: Media3 1.7.1 keeps the audio focus while paused and reports losing it as a pause (reason AUDIO_FOCUS_LOSS,
  playWhenReady false → false), so the "resume after other media" watcher started for a song the user had paused.
  Now it only starts when the song was playing (or in the silence between songs, which is cancelled) just before.
  New device test `staysPausedWhenItWasPausedBeforeAnotherAppPlayed` failed before the fix and passes after; the
  resume-when-playing test still passes.
- Kanogoma 歌の胡麻 (kanogoma.com, ~400 hand translations): new source, off by default, also used for the translation
  lookup. Songs found with the site's WordPress search API, lyrics read from the song page (`#kngm div[data-i]`:
  furigana in `<rt>` dropped, `p.zh` is the translation). robots.txt allows it; no protection to get past.
- Checked on MuMu: アイドル / YOASOBI found in 1.6 s (59 lines, all translated). Moved onto LRCLIB's synced lyrics
  offline: 57 of 77 lines get a translation (the rest are lines Kanogoma writes joined with the line before).
  agony and 君にふれて are not on Kanogoma.
- 73 unit + 39 device tests pass, no lint errors.

---

# More online translation sources (requested 2026-10-05: "95% of the time I won't use ML Kit")

## Looked at
- **THBWiki** (thwiki.cc, Touhou doujin songs): public MediaWiki API, 歌词 pages with timestamps, Japanese and a named
  translator's Chinese, CC BY-NC-SA 3.0 → added.
- 萌娘百科: API answers "Unauthorized API call" to anonymous use → not used (would mean getting past a block).
- QQ音樂: lyric API refuses without its own site's Referer (-1310) → not used.
- 酷狗: lyrics are encrypted (KRC) → not used.
- UtaTime (was Lyrical Nonsense): English translations only.
- Other LRCLIB uploads of the same song: none carried Chinese for agony / 君にふれて / アイドル.

## Review
- `ThbWikiLyrics`: search the 歌词 namespace for the title; a page counts when the circle in its title, or an album
  page linking to it (制作方 / 演唱 …), names one of the artists or the album; last timestamp within the file's length.
  Off by default (new sources are added off); also used by the translation lookup.
- MuMu: FELT "Time and again" and "OUR SHIP" found in 0.7 s / 0.3 s, synced, translation on 41/41 and 40/40 lines,
  translator credited, converted to 繁體中文.
- First device run failed: Android's regex engine rejects a bare "}" / "]" that the desktop JVM accepts, so the unit
  tests passed. Escaped, and `LyricsParsersDeviceTest` now runs every lyric parser on the device.
- 74 unit + 40 device tests pass, no lint errors.

---

# 設定 with icons instead of 01 02 03 (requested 2026-10-05)

## Plan (user chose: coloured icon list on the home; an icon on every row)
- [x] Home: each group gets a white icon on a disc of its colour (the 搜尋 tiles' warm palette) and a one-line summary.
- [x] Rows: every Toggle / Choice / SettingAction / EditSetting in 設定 gets a small icon tile in theme colours
      (reads in light and dark), looked up by title in `SettingsIcons.kt`; song-menu rows sharing SettingAction get none.
- [x] Toggle rows use the same 16 dp side padding as the other rows so icons line up.

## Review
- All 85 settings titles have an icon (checked by comparing every row title in the code against the map).
- Screenshots at phone size, light and dark: home, 外觀與導航, 歌詞.
- 74 unit + 41 device tests pass, no lint errors. One full device run had 1 failure that four reruns did not repeat;
  the failing test's name was not kept (logcat had rotated).

---

# App laggy on the phone (reported 2026-10-05; Galaxy A55, Android 15)

## Findings (phone, 0.4.14)
- While a song played the app used 112–135 % CPU: the main thread and Room's query thread were busy all the time.
- Cause: a listening row was written every 500 ms tick. The phone had 43,504 rows (748 songs); every write made
  the statistics re-read all of them and recompute ranks/history on the main thread — twice a second, growing with
  every hour of listening.
- Published APKs were debug builds (DEBUGGABLE, run-from-apk): no ahead-of-time compilation, Compose debug checks.

## Fix
- [x] One row per stretch of continuous listening (pause, song change, gap, or the player going away closes it),
      written at most every 15 s while playing (`putEvent` upsert).
- [x] One-time join of the old half-second rows (`joinListeningSlices`, rows ended before this launch only).
      On the phone's data: 43,504 → 213 rows; plays identical; listening time 355 min, differs by 1.6 s in total.
- [x] Release builds (not debuggable), signed with the same key so in-app updates and Google sign-in keep working;
      no code shrinking (reflection in NewPipe/Rhino/jsoup/Kuromoji).

## Review (phone, same script: play the first 雲端 song, then 12 swipes while it plays)
| | 0.4.14 (debug) | fix (release, before ART compiles it) |
|---|---|---|
| CPU while playing | 112–135 % | 28–34 % (ExoPlayer + MediaCodec decoding) |
| Janky frames while scrolling | 8.9 % | 0.85 % |
| 95th percentile frame | 300 ms | 14 ms |
| Frames rendered in the same swipes | 235 | 590 |
- PlaybackDeviceTest now asserts two stretches of playing make two rows: old code made 13 (fails), fix makes 2.
- 76 unit tests, lint clean. Device suite: 40/41 on one full run — GapAndFocusDeviceTest.silenceBetweenSongs timed out
  waiting for playback to start; 4 isolated runs and 3 runs after ExpansionTest all pass (not reproduced).

---

# README for GitHub (requested 2026-10-07)

## Review
- README.md is now English, in the layout common on GitHub trending: centred logo, badges, language links,
  screenshots, features, download, lyrics sources, build, privacy, disclaimer, license. Translations in
  docs/i18n/: 繁體中文, 简体中文, 日本語, 한국어, Español.
- Screenshots come from `UiAcceptanceTest.readmeScreenshots` (phone size, demo songs and made-up lyrics, no real
  covers) → docs/screenshots/. Logo: docs/assets/logo.svg drawn from res/drawable/ic_monologue.xml.
- The old Chinese README (architecture, dependency versions, Drive setup) moved to docs/DEVELOPMENT.md; the long
  version-history paragraph was dropped (Releases has it). Release flow no longer bumps a version line in README.
- All 108 relative links/images checked; rendered with GitHub's markdown API to check the layout.

---

# Data use, 上一首, Vietnamese lyrics, resume delay (reported 2026-10-08)

## Findings
- Data (1.66 GB mobile data, Oct 1–8, all foreground): measured on MuMu with TrafficStats —
  - Streaming opened one open-ended request per song: the whole file arrived within ~2 s (a 4.9 MB song cost 5.1 MB
    even when skipped after 6 s). The stream cache works (a replay costs 0 KB) but holds 1 GB vs a 1.7 GB library.
  - Translation / lyrics re-checks ran again on every launch: 80–180 KB per song each time.
  - In-app updates are ~100 MB each (5 in October) — only when the user taps update.
  - Not confirmed on the phone yet (it was not connected): which of these dominates there.
- 上一首 restarted the song after 3 s (Media3 default) — user wants it to always go to the previous song.
- Vietnamese lines: LRCLIB uploads of 悪魔の子 put a Vietnamese line under each Japanese one; the second layer was
  judged Japanese because one credit line had katakana ("Nhạc: ヒグチアイ"), so nothing was split. A Latin layer under
  Japanese was also always taken for romaji.
- Resume after other media: polled once a second and waited 1.5 s of quiet → 3.0 s measured.

## Review
- `ChunkedDataSource`: 512 KB range requests (length from Content-Range; servers ignoring Range read once) +
  buffer 20–30 s instead of 50 s. Skip after 6 s: 5,135 KB → 1,864 KB (rest is the MP3's ID3/cover and the buffer);
  seeking near the end still works.
- Translation and lyrics re-checks remembered for 14 days (`RecentLookups`), cleared by 重新搜尋.
- `setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)`: 上一首 always previous (app, notification, headphones).
- `embeddedLayers`: language by majority of lines; a Latin layer is romaji only if it reads as romaji, otherwise
  dropped. All 8 Vietnamese uploads of 悪魔の子 → 49 Japanese lines, 0 Vietnamese. Stored rows re-fetched on load.
- Resume: AudioPlaybackCallback triggers the check; carry on after 0.3 s of quiet (old code: 3,045 ms measured).
- New tests fail on the old code: previous (timeout), resume (3,045 ms ≥ 1,500 ms). 78 unit + 46 device tests pass.

## Phone data (connected 2026-10-08) — the real cause
- netstats, uid 10443: 1,438 MB on mobile data 08:00–10:00 with mobile *not* the default network, 98 MB on mobile
  as default (listening), 400 MB on Wi-Fi at 14:00; almost nothing on mobile on other days.
- 下載中心: 成功 331 — the whole Drive library (~1.7 GB) was downloaded today by 每日檢查新歌曲 (on), whose first run
  downloads every song not yet downloaded. 只用 Wi-Fi 下載 was on: WorkManager started it on Wi-Fi, then Samsung's
  "switch to mobile data" (wifi_watchdog_poor_network_test_enabled=1) moved the traffic to mobile data while Wi-Fi
  stayed the default network.
- Fix: downloads bound to the worker's network (sockets + DNS) and checked unmetered before every song (retry
  otherwise); 每日檢查新歌曲 now says it downloads every song not yet downloaded (all on the first run).
- 78 unit + 47 device tests pass, no lint errors.

---

# 每週推薦 from ListenBrainz; no automatic downloads (requested 2026-10-08)

## Plan (user chose: auto-load + both playlists; downloads only when the user asks)
- [x] 探索 loads 每週推薦 on opening (saved on the phone, fetched again after 12 h or with 更新; shown offline).
- [x] Both newest playlists: 每週精選 (Weekly Jams) and 每週探索 (Weekly Exploration), switched with chips; the week
      reads "9 月 14 日那週" instead of the raw ISO timestamp.
- [x] 每日檢查新歌曲 removed: Drive songs download only from 下載未儲存的… or a song's download button. Work scheduled
      by older versions is cancelled at launch; IncrementalWorker does nothing if it still runs.

## Review
- Phone (release build): 探索 opened with 每週精選 already showing (50 songs, 9 月 14 日那週); 每週探索 switches to its
  own 50 songs. The old daily download job is gone from the phone's job scheduler.
- ListenBrainz has made no newer weekly playlists since 2026-09-14 although listens arrive (509, latest today):
  that is on ListenBrainz's side.
- 78 unit + 48 device tests pass, no lint errors.

---

# No cover in the media controls (reported 2026-10-09)

## Review
- Cause: a finished download sets the song's artwork to a "monologue-art://" URI (cover read from inside the file),
  which only the app's Coil fetcher understands; Media3's notification loader could not load it, so the controls
  showed a blank note. Every Drive song became like that after the 331-song download on 2026-10-08.
- Fix: `EmbeddedArtworkBitmapLoader` for the MediaSession (wrapped in CacheBitmapLoader) reads those covers from the
  file; other URIs still go to Media3's DataSourceBitmapLoader. No database change needed.
- ArtworkLoaderDeviceTest builds an MP3 with an ID3 cover: Media3's loader fails on it, the new loader returns it.
- 78 unit + 49 device tests pass, no lint errors. Not yet checked on the phone (not connected).

---

# Reels resume, translation links, partial translations (reported 2026-10-09)

## Findings
- Resume after a reel: a short video takes the audio "for a moment" (transient focus). Media3 then holds playback
  until that app gives the audio back, which Facebook does not do when the reel is scrolled away, so Monologue
  stayed paused. Only the full-loss case was watched.
- 明日がくるなら: NetEase joins two LRCLIB lines into one and LRCLIB types 觸/壞 where NetEase has 触/壊, so the
  borrowed translation covered 60 % of the lines; NetEase's own synced lyrics are translated 100 %.
- DAYS of DASH: the translations are on 巴哈姆特 哈啦區 (403 + captcha: not readable, not bypassed) and a Pixnet
  blog (readable, but Pixnet search is disallowed by robots.txt and rendered by JavaScript): no automatic search.

## Review
- Transient focus loss is watched like a full loss; on quiet the player pauses and plays to take the audio back
  (0.3 s, no 歌曲之間的靜音). New device test (other app keeps the audio after stopping): old code stays paused,
  fix carries on within 1.5 s.
- `findTranslation`: a borrowed translation must cover ≥ 85 % of lines; otherwise a source whose own synced lyrics
  are translated ≥ 85 % replaces the shown lyrics; partial is the last resort. Saved partial translations are
  looked up once more. Kanji forms unified for matching (`japaneseKanjiForms`, table moved from RomajiGenerator,
  觸触 繫繋 added). Real data: 明日がくるなら 60 % borrowed → NetEase lyrics 100 %.
- 貼上翻譯連結 (song menu ⋮, song playing now): reads the page (https), finds the post body, splits Japanese /
  Chinese, lines it up with the lyrics. Untranslated English lines no longer void a whole post. Real pages: Pixnet
  DAYS of DASH 45/45 → 41/43 LRCLIB lines; 巴哈姆特 agony 43/43, 君にふれて 27/27 and 16/16; Kanogoma 59/59.
- 81 unit + 50 device tests pass, no lint errors. Facebook reels flow not yet checked on the phone.

## 0.4.19: lyrics sync, album cover, translations (review)
- 私がモテないのは…: "鈴木このみ n' キバオブアキバ" now splits into two artists (not "Guns N' Roses"), so the keyword
  search finds the 巴哈姆特 post; posts with each translation under its line parse even with an untranslated line
  ("ん～ 1 2 3 4!") or an English line written twice. Real data: 45/45 lines, 98 % onto LRCLIB.
- Bull's Eye: NetEase translated 87 % of LRCLIB's lines (lines split differently); lines still missing are now filled
  from the source lines sung during them when most of their text is in the line → 100 %. Saved translations with
  any gap are looked up once more per session.
- Colors (FLOW): LRCLIB has same-length uploads timed 8.3 s and 12.7 s apart (NetEase 10.5 s); nothing in the data
  says which fits the file. New 調整歌詞時間 in the lyrics view: tap the line being sung, or 提早/延後 0.5 秒;
  saved as the song's own offset.
- 外觀與導航 › 正在播放畫面: 黑膠唱片 or 完整專輯封面.
- 85 unit + 52 device tests pass, no lint errors.

## Next: lyrics search and the player's ⋮ (review)
- 穢れなき薔薇十字 (Ariabl’eyeS): found on 巴哈姆特 by the title tag but rejected, as the post writes Ariabl'eyeS;
  names now compare without apostrophes, and searches use a straight one. The post also failed to parse: Chinese
  lines with a katakana name counted as Japanese, and the translator's notes after the lyrics (quoting の) voided
  the pairing. Real post: 23/23 lines through the app's own search on MuMu.
- 黑膠唱片 / 完整專輯封面 moved from 外觀與導航 to 正在播放 › ⋮.
- 86 unit + 53 device tests pass, no lint errors.

## Next: translation order and Taiwanese kanji forms (review)
- 新時代 (Ado): the 巴哈姆特 post gives each line's Chinese first; it was read Japanese-first, so every line showed
  the next line's translation. Both orders are now tried, and the one whose pairs share more kanji wins. Saved
  巴哈姆特 translations are looked up once more. Real data: 44 lines, onto LRCLIB 88 %, 24/29 pairs share kanji.
- 黄泉より聴こゆ、皇国の燈と焔の少女。(ICDD): the post (Chinese, romaji, then Japanese per verse) is titled with
  黃泉/皇國 and only tagged #歌詞翻譯; now found by a Traditional-form title search and parsed (49 lines, ending
  before the translator's notes). Lyrics with katakana endings stay Japanese. On LRCLIB's lines 60 % (rest are
  lines the post does not have); 33/35 pairs share kanji. Kanji variants 黃黄 虛虚 處処 遙遥 著着 added.
- 88 unit + 53 device tests pass, no lint errors.
- Broader 巴哈姆特 search: title + singer (2 pages) and, for distinctive titles, the title alone (3 pages), both in
  Japanese and Traditional forms; title tags in both forms; posts without a translation are kept only as a
  fallback; at most 15 posts read. Readings written as sung are left out. Live on MuMu, 9 songs from the library:
  8 find a translated post (DAYS of DASH and Bull's Eye newly: 45/45 and 58/58 lines); Colors finds none (9 s).
- 89 unit + 53 device tests pass, no lint errors.
- Colors (FLOW): the user's 巴哈姆特 post is titled with the anime, not FLOW, and was buried in 70 pages of "Colors"
  results. Added "title 中文翻譯" (2 pages); short titles read only posts titled as lyrics/translations; Latin
  singer names match whole words. Live: all 9 library songs find the right translated post (Colors 22/22).

## NAS music source via Jellyfin (review)
- Branch `feature/nas-source` (24 commits on 070bace, not pushed). Design: docs/superpowers/specs/2026-12-22-nas-jellyfin-source-design.md;
  plan: docs/superpowers/plans/2026-12-22-nas-jellyfin-source.md.
- 雲端歌庫 picks Google Drive or NAS for 單曲／歌手／專輯; 資料夾 shows both. NAS: password or Quick Connect sign-in
  (token encrypted, bound to the server's Id; password never stored), 主歌庫 + optional 後備, original stream on Wi-Fi,
  320k on metered networks, original-file downloads, 連唔到 NAS state with fast failure. Plain http only to the
  configured private/Tailscale NAS address, checked on every redirect hop.
- Also fixed: a malformed-tag native abort (debug CheckJNI) crashed every launch; now at most once per file version.
- Verified on MuMu signed in to the real NAS (345 MP3s): 133 unit + 79 device tests OK, live NAS tests 7/7, no crashes;
  manual: switch libraries, play, download, NAS blocked (iptables) → 播放失敗：連唔到 NAS, banner + rows, downloaded
  song plays, 重試 recovers; upgrade keeps the sign-in.
- Pending: phone check (Tailscale + mobile data, 允許行動網絡串流 on → 已轉碼 320k, seek); pairing check once the FLAC
  and MP3 libraries exist. Follow-ups: transcode double-request per open/seek, network-switch trust window, NAS cover
  disk cache, single-flight probes, Drive disconnect stopping NAS downloads.
