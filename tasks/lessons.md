# Lessons

Rules learned from the user's corrections in this project.

- **Bottom tabs never remember inner pages.** Tapping a tab always opens that tab's first page.
- **A control that exists should always be visible.** Don't hide a chip or button when the current song lacks the
  data (e.g. 原文＋羅馬拼音): show it and explain what's missing instead.
- **Everything must work inside the app.** No external downloads, plugins or tools as part of a feature.
- **Check what a "translation" really is before removing it.** Bracketed English in Japanese lyrics can be sung
  backing vocals; offer a display option rather than deleting source data.
- **Lyrics views should use the available height.** Test portrait layouts at phone size (MuMu is landscape-only;
  use a UI test with a phone-sized box).
- **Only push or publish when asked** ("publish" / "發布"); commit on a branch otherwise.
- **The startup intro is 3 seconds**, not 5. Keep intros short; always skippable.
- **Run new regexes on the device, not only in unit tests.** Android's ICU regex engine rejects a bare `}` or `]`
  that the desktop JVM accepts; a top-level `Regex` then breaks the whole class with ExceptionInInitializerError.
  Escape brackets and keep `LyricsParsersDeviceTest` covering every lyric parser.
- **Never write to the database at UI-tick rate.** Room re-runs every observing query on each write; a 500 ms
  listening write grew to 43k rows and kept the phone's CPU above 100 %. Keep state in memory, write on change of
  state (pause, song change) and at most every ~15 s.
- **Publish release builds, not debug.** A debuggable APK skips ahead-of-time compilation and runs Compose with debug
  checks; measure performance on the user's phone with the build that will ship.
- **Never stream with one open-ended HTTP request.** The network fills socket buffers with the rest of the file while
  the player waits, so a skipped song still costs its full size. Use bounded range requests and measure data with
  `TrafficStats.getUidRxBytes` before and after.
- **Decide a text layer's language by the majority of its lines**, not "≥3 characters of a script anywhere": one credit
  line can flip the whole layer.
- **A Wi-Fi-only constraint is not enough.** WorkManager checks the default network when work starts, but phones
  that move traffic to mobile data on weak Wi-Fi (Samsung) send sockets over mobile data anyway. Bind downloads to
  the worker's `network` and re-check NOT_METERED; and ask for the phone's `dumpsys netstats` before guessing.
- **Custom image URIs must work everywhere they are passed.** An artwork URI scheme handled only by Coil broke the
  media notification, which loads artwork through Media3's BitmapLoader; give the MediaSession a loader that
  understands it.
- **Git Bash passes non-ASCII arguments to curl.exe mangled.** Japanese search queries "found nothing" on 巴哈姆特
  only because of this; run web checks with non-ASCII text through Python `urllib` instead.
- **Check what the app actually picks before theorising.** A throwaway device test calling the real `LyricsClient`
  / `NetEaseLyrics` / `BahamutLyrics` for the user's tracks (durations from MuMu's synced library) showed the exact
  lines missing; delete the test afterwards.
- **Artist names differ in punctuation between sources.** Ariabl’eyeS (curly) on the phone, Ariabl'eyeS / AriableyeS
  on 巴哈姆特: compare names without case, spaces or apostrophes, and search with the straight apostrophe.
- KKBOX song pages answer 403 to non-browser requests, animelyrics.com sits behind a Cloudflare challenge, and
  Google search results may not be scraped: none of them can be a lyrics source.
- **Fan posts put the translation before or after each line.** Reading a Chinese-first post the usual way shifts
  every translation by one line yet still "covers" every line, so nothing flags it. Try both orders and keep the
  one whose pairs share more kanji; check real posts by counting pairs that share kanji.
- **A rule for one post can break another.** "Kanji + katakana, no hiragana = Chinese with a name" also caught
  lyrics written with katakana endings (救イノ無イ); re-run every saved real post after changing line classing.
- **Taiwanese posts write 黃泉/皇國, and 巴哈姆特 search matches only the written form**: also search the title
  through Simplified→Traditional (it changes 黄/国 but keeps 聴), and compare titles in Japanese kanji forms.
- Python heredocs turned "\n" inside Kotlin strings into real newlines again: edit Kotlin with the Edit tool.
- **Search 巴哈姆特 the way a person does**: title + singer, then the title alone over a few pages, in both kanji
  forms. Skip the title-alone search for short titles ("Colors": 29 s for nothing), cap posts read per song, and
  never stop at a post without a translation (pronunciation guides) while a translated one may follow.
- Translators write readings as sung (レール → れうぇえる, "rwe e ru"): the line / kana / romaji shape is evidence
  enough; exact-reading checks drop such posts.
- **A Latin singer name must match as a word.** "FLOW" inside "overflow"/"flowers" let a 東方 "Floral Colors" post
  pass as FLOW's Colors. Short titles also burn the read cap on unrelated posts (figure reviews called COLORS): read
  those only when the post title says lyrics/translation.
- Many translation posts name the anime, not the singer ("【歌詞中文翻譯】反逆のルルーシュ Colors"); the site searches
  titles, so "title 中文翻譯" finds them. artwork.php?sn=N and creationDetail.php?sn=N are the same post.
- **The lint gate `grep -c "<issue "` never matched**: lint-results XML writes `<issue` followed by a newline, so it
  printed 0 with 58 warnings present. Count with `grep -c "<issue"` or parse the XML, and compare against main.
- **Never `svc wifi disable` on MuMu**: its adb runs over that network and goes offline. To make the NAS unreachable
  use `MuMuManager.exe sh -v 2 -c "iptables -I OUTPUT 1 -d 192.168.0.7 -p tcp -j REJECT --reject-with tcp-reset"`
  (root shell, not over adb) and delete the rule afterwards.
- **A per-instance memo in a Media3 DataSource doesn't survive**: RoutedDataSource builds a new upstream chain on every
  open, so per-song knowledge (e.g. "this server ignores Range") must live in a shared map keyed by URI.
- **Check NAS pairing against the real libraries, not only fixtures**: the FLAC and MP3 copies carried different
  MusicBrainz *track* ids (one per release), so an "ids win over names" rule left 240+ duplicates in 單曲. After a
  library change, compare the 單曲 count with main + unpaired fallback (MuMu root: sqlite3 on monologue.db plus
  shared_prefs/nas-library.xml) before calling pairing verified.
