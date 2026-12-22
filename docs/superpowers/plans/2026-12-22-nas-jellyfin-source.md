# NAS (Jellyfin) Music Source Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a NAS source to Monologue that signs in to Mario's Jellyfin, browses and streams his music (FLAC preferred over MP3), downloads originals, and can be chosen instead of Google Drive as the cloud library merged into 單曲／歌手／專輯.

**Architecture:**
- A native `JellyfinClient` (OkHttp, modelled on `DriveClient`) talks to about 7 Jellyfin REST endpoints. The token lives in `SecretStore` and is sent as a header, never in URLs.
- Pure decision logic (address handling, the plain-http rule, pairing, stream URLs, cache keys) lives in `domain/Nas.kt` and is unit-tested.
- NAS tracks are ordinary `Track` rows with `source=Source.Nas` and `uri=jellyfin://<itemId>`. The player resolves that URI to the original or a 320 kbps transcode when the stream opens.

**Tech Stack:** Kotlin, Jetpack Compose, Media3 1.7.1, OkHttp 4.12, Room, WorkManager, Coil 2.7. No new dependencies.

**Spec:** `docs/superpowers/specs/2026-12-22-nas-jellyfin-source-design.md`

## Global Constraints

- **No new third-party dependencies.** Builds run `./gradlew.bat --offline`.
- **Signing:** keep the existing key (`~/.android/debug.keystore`, SHA-256 0ccfb3…ce19). Don't touch the signing config.
- **Commits:**
  - Commit on `feature/nas-source` with `git -c user.name=HKmario852 -c user.email=180153126+HKmario852@users.noreply.github.com commit …`.
  - No Claude attribution, never `--no-verify`.
  - Don't push.
- **Password:** never stored. Only the token, user ID and device ID go in `SecretStore`.
- **Token:** never in a URL. The `Authorization` header carries it:
  `MediaBrowser Client="Monologue", Device="<Build.MODEL>", DeviceId="<id>", Version="<VERSION_NAME>", Token="<token>"`.
- **Plain http:** allowed only to the configured NAS home or away host, and only when that host is private (`10/8`, `172.16/12`, `192.168/16`), Tailscale (`100.64/10`) or ends in `.ts.net`.
- **Streaming bitrate:** on metered networks, cap at `320000` bps. On unmetered networks, stream the original.
- **Downloads:** always the original (`/Items/{id}/Download`), following 只用 Wi-Fi 下載 (`wifiOnly`, default true).
- **UI text** is Traditional Chinese:

  | Text | Where |
  |---|---|
  | 雲端歌庫 | the setting |
  | Google Drive / NAS | its two choices |
  | NAS | the 資料夾 row title |
  | NAS · 串流 / NAS · 已轉碼 320k | the Now Playing label |
  | 連唔到 NAS | the unreachable reason |
  | 下載未儲存的 N 首 | the download button |

- **Track IDs** are `nas:<itemId>`. A track's `folder` is `nas:<libraryId>`. `remoteVersion` is the Jellyfin `Etag`.
- **Full check:**
  - `./gradlew.bat --offline -q :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:testDebugUnitTest :app:lintDebug`
  - Lint issues: `grep -c "<issue " app/build/reports/lint-results-debug.xml` must print `0`.
- **Unit tests:** `org.json` is stubbed (`unitTests.isReturnDefaultValues = true`). JSON parsing is tested in `androidTest` only, and pure logic in `test`.

## Review Focus

1. **Address typed loosely** (`192.168.0.7:8096`, a trailing `/`, `/web/` path, upper-case scheme): it is normalized to `http://192.168.0.7:8096`. A public host over http is refused at save time. → Task 1 `normalizesTypedAddresses`, `refusesPublicCleartext`.
2. **Phone switches Wi-Fi → mobile data mid-song:** the playing song keeps its stream. The next song is transcoded, and the original and the transcode never share a cache entry. → Task 1 `cacheKeyDiffersByQuality`, Task 5 device check.
3. **Same title and artist but different recordings** (two FLAC versions, or an MP3 cover with a different MBID): neither is hidden. Only an MBID match, or an exact normalized title+artist match when the MP3 has no MBID, hides an MP3. → Task 1 `differentRecordingsAreNotPaired`.
4. **Token revoked or password changed in Jellyfin:** a 401 shows the sign-in-again state, keeps the saved index and downloads, and causes no retry loop. → Task 1 `classifiesFailures`, Task 3 device test `unauthorizedKeepsIndex`.
5. **Library renamed or deleted in Jellyfin after roles were chosen:** roles fall back to the name defaults (音樂, 音樂（MP3）) or to none, without crashing. → Task 1 `rolesSurviveRenamedLibraries`.

---

### Task 1: Pure NAS logic

**Files:**
- Create: `app/src/main/java/io/hkmario/monologue/domain/Nas.kt`
- Test: `app/src/test/java/io/hkmario/monologue/NasTest.kt`

**Interfaces — Produces:**
```kotlin
data class NasLibrary(val id: String, val name: String)
data class NasRoles(val main: String?, val fallback: String?)
/** A listed audio item before pairing; recordingId = ProviderIds MusicBrainzTrack/MusicBrainzRecording, null if absent. */
data class NasItem(val track: Track, val recordingId: String?)
enum class NasFailure { SignIn, Unreachable, Server }
const val NAS_TRANSCODE_BPS = 320_000
fun normalizeNasAddress(input: String): String?          // "scheme://host[:port]", lower-case scheme+host, no path; null if unparsable
fun isPrivateNasHost(host: String): Boolean
fun cleartextAllowed(scheme: String, host: String, nasHosts: Set<String>): Boolean
fun nasAddressOrder(home: String?, away: String?, lastWorking: String?): List<String>   // lastWorking first if it is home/away, then home, then away; distinct, nulls dropped
fun chooseNasRoles(libraries: List<NasLibrary>, savedMain: String?, savedFallback: String?): NasRoles
fun preferMain(main: List<NasItem>, fallback: List<NasItem>): List<Track>              // all main + fallback items not paired
fun nasStreamPath(itemId: String, metered: Boolean, userId: String, deviceId: String): String  // path+query, no leading slash, no token
fun nasCacheKey(itemId: String, metered: Boolean): String
fun jellyfinAuthorization(device: String, deviceId: String, version: String, token: String?): String
fun nasFailure(httpCode: Int?): NasFailure                // null (IO error) → Unreachable, 401/403 → SignIn, else Server
fun inCloudLibrary(track: Track, mode: String, driveIds: Set<String>, nasIds: Set<String>): Boolean
```

- [ ] **Step 1: Write failing tests** in `NasTest.kt`:
  - `normalizesTypedAddresses`:
    - `"192.168.0.7:8096"` → `"http://192.168.0.7:8096"`
    - `"HTTP://192.168.0.7:8096/web/"` → `"http://192.168.0.7:8096"`
    - `"https://nas.tail1234.ts.net/"` → `"https://nas.tail1234.ts.net"`
    - `""` → `null`
    - `"not a host"` → `null`
  - `refusesPublicCleartext`, with `hosts = setOf("192.168.0.7","100.101.1.2")`:
    - `cleartextAllowed("http","192.168.0.7",hosts)` is true;
    - `("http","100.101.1.2",hosts)` is true;
    - `("http","192.168.0.8",hosts)` is false (not configured);
    - `("http","192.168.0.7.evil.com",hosts)` is false;
    - `("https","example.com",emptySet())` is true.
    - `isPrivateNasHost`:

      | Host | Result |
      |---|---|
      | `8.8.8.8` | false |
      | `172.15.0.1` | false |
      | `172.16.0.1` | true |
      | `100.63.255.255` | false |
      | `100.64.0.1` | true |
      | `x.ts.net` | true |
      | `ts.net.evil.com` | false |

  - `addressOrderPrefersLastWorking`:
    - `nasAddressOrder("http://a","http://b","http://b")` → `["http://b","http://a"]`
    - `nasAddressOrder("http://a",null,"http://zzz")` → `["http://a"]`
  - `rolesSurviveRenamedLibraries`:
    - libraries `[("1","音樂"),("2","音樂（MP3）")]` with saved `null,null` → `NasRoles("1","2")`;
    - saved `"9","2"` (9 deleted) → `NasRoles("1","2")`;
    - libraries `[("5","Songs")]`, saved `null,null` → `NasRoles("5",null)` (a single library becomes main);
    - main and fallback must never be the same id.
  - `differentRecordingsAreNotPaired`:
    - **Hidden:** a fallback item with the same `recordingId` as a main item.
    - **Hidden:** a fallback item with `recordingId=null` and normalized title+artist equal to a main item. Use full-width/case variants, e.g. `"ＢＵＬＬ'Ｓ ＥＹＥ"`/`"bull's eye"`.
    - **Kept:** a fallback item whose `recordingId` differs from a same-titled main item. Keep it.
    - **Kept:** an unmatched fallback item.
    - **Kept:** two main items with the same title. Both are kept.
  - `cacheKeyDiffersByQuality`:
    - `nasCacheKey("abc",true) != nasCacheKey("abc",false)`
    - neither contains a token.
  - `streamPathsCarryNoToken`:
    - `nasStreamPath("abc",false,"u","d")` starts with `"Audio/abc/stream"` and contains `"static=true"`;
    - `nasStreamPath("abc",true,"u","d")` starts with `"Audio/abc/universal"` and contains `"MaxStreamingBitrate=320000"`;
    - neither contains `"api_key"` or `"Token"`.
  - `classifiesFailures`: `null`→Unreachable, `401`→SignIn, `403`→SignIn, `500`→Server.
  - `cloudLibraryFollowsMode`:
    - a Drive track in `driveIds` passes in mode `"drive"` and fails in `"nas"`;
    - a Nas track in `nasIds` is the reverse;
    - a Local track passes in both.
  - `authorizationHeaderShape`: `jellyfinAuthorization("Pixel","d1","0.5.0","t")` equals `MediaBrowser Client="Monologue", Device="Pixel", DeviceId="d1", Version="0.5.0", Token="t"`. With a null token, the `Token` part is omitted.

- [ ] **Step 2: Run, expect FAIL (unresolved references)**
  `./gradlew.bat --offline -q :app:testDebugUnitTest --tests "io.hkmario.monologue.NasTest"`

- [ ] **Step 3: Implement `domain/Nas.kt`**
  - Use the existing `normalize` for title and artist keys.
  - `isPrivateNasHost` parses dotted IPv4 itself (no DNS).
  - Metered stream path:
    `Audio/{id}/universal?UserId=&DeviceId=&Container=mp3,aac,m4a|aac&TranscodingContainer=mp3&TranscodingProtocol=http&AudioCodec=mp3&MaxStreamingBitrate=320000`
    Builder may change the container or codec in Task 5 if Media3 can't seek it; update this test then.

- [ ] **Step 4: Run, expect PASS** (same command).

- [ ] **Step 5: Commit** `Add NAS source decision logic`

---

### Task 2: One guarded HTTP client factory, cleartext only for the NAS

**Files:**
- Create: `app/src/main/java/io/hkmario/monologue/cloud/Http.kt`
- Modify, replacing every raw construction with `httpClient()`:
  - `BahamutLyrics.kt`, `DriveClient.kt`, `KanogomaLyrics.kt`, `ListenBrainzClient.kt`
  - `LyricsClient.kt`, `NetEaseLyrics.kt`, `OnlineRepository.kt`, `SpotifyClient.kt`
  - `ThbWikiLyrics.kt`, `TranslationLink.kt`, `UpdateRepository.kt`, `VocaDbLyrics.kt`, `WebLyrics.kt`
- Modify: `MonologueApp.kt` (Coil `ImageLoader.Builder…okHttpClient(httpClient().build())`)
- Modify: `app/src/main/AndroidManifest.xml` (`android:usesCleartextTraffic="true"`; comment pointing to `Http.kt`)
- Test: `app/src/test/java/io/hkmario/monologue/HttpGuardTest.kt`

**Interfaces:**
- Consumes: `cleartextAllowed` (Task 1).
- Produces:
  - `object NasHosts { @Volatile var hosts: Set<String> }`: Task 3 sets it from the saved home and away addresses.
  - `fun httpClient(): OkHttpClient.Builder`, which adds `CleartextGuard`. The guard throws `java.net.UnknownServiceException("只可以經 http 連接已設定的 NAS")` when `!cleartextAllowed(url.scheme, url.host, NasHosts.hosts)`.

- [ ] **Step 1: Write the failing test** `HttpGuardTest.onlyHttpKtBuildsClients`. Walk `src/main/java` (path relative to the module working dir `app/`). Assert that no file other than `cloud/Http.kt` contains `OkHttpClient.Builder()` or `OkHttpClient()`.
- [ ] **Step 2: Run, expect FAIL**, listing the 13 files:
  `./gradlew.bat --offline -q :app:testDebugUnitTest --tests "io.hkmario.monologue.HttpGuardTest"`
- [ ] **Step 3: Implement `Http.kt`.** Swap each construction to `httpClient().<same options>.build()`, set Coil's client, and flip the manifest flag.
- [ ] **Step 4: Run the full check** (Global Constraints). Expect PASS, all existing tests green, lint 0.
- [ ] **Step 5: Commit** `Route every HTTP client through a NAS-only cleartext guard`

---

### Task 3: JellyfinClient: sign-in, libraries, index, download

**Files:**
- Create: `app/src/main/java/io/hkmario/monologue/cloud/JellyfinClient.kt`
- Modify:
  - `data/Settings.kt`:
    - `SecretStore.put` whitelist += `"jellyfin-token","jellyfin-user","jellyfin-device"`;
    - `allowedSettings` += `"cloudLibrary","nasHome","nasAway","nasMain","nasFallback"`.
- Modify: `data/Database.kt`: add to `MusicDao`
  `@Query("DELETE FROM tracks WHERE source='Nas' AND scanGeneration!=:generation AND offlinePath IS NULL") suspend fun finishNasSync(generation: Long)`.
  No schema change; `source` is stored as text.
- Modify: `domain/Models.kt`: `enum class Source { Local, Drive, Online, Nas }`.
- Modify: `MonologueApp.kt`: `val nas=JellyfinClient(context,db.dao(),secrets,settings)` in `AppGraph`.
- Test: `app/src/androidTest/java/io/hkmario/monologue/JellyfinParsingDeviceTest.kt`

**Interfaces:**
- Consumes: everything in Task 1, plus `httpClient()` and `NasHosts` from Task 2.
- Produces:

```kotlin
class JellyfinClient(context: Context, dao: MusicDao, secrets: SecretStore, settings: SettingsRepository) {
    val signedIn: Boolean
    val userName: String?
    @Volatile var libraryIds: Set<String>      // visible main-library track ids after preferMain, persisted like DriveClient.libraryIds
    val authInterceptor: okhttp3.Interceptor   // adds jellyfinAuthorization header to requests whose host ∈ NasHosts.hosts
    suspend fun setAddresses(home: String, away: String?)        // normalizes, refuses non-private http, updates NasHosts
    suspend fun signIn(user: String, password: String)           // POST /Users/AuthenticateByName {Username,Pw}
    suspend fun quickConnectStart(): String                      // POST /QuickConnect/Initiate → shows Code; keeps Secret
    suspend fun quickConnectFinish(): Boolean                    // GET /QuickConnect/Connect?secret= until Authenticated, then POST /Users/AuthenticateWithQuickConnect
    fun signOut()                                               // clears secrets; keeps rows and downloads
    suspend fun libraries(): List<NasLibrary>                    // GET /UserViews?userId= , CollectionType=="music"
    suspend fun sync(roles: NasRoles): Int                       // pages /Items (Recursive, IncludeItemTypes=Audio, Fields=ProviderIds,Etag,DateCreated,MediaSources,ParentId, Limit=500)
    suspend fun baseUrl(): String                                // first reachable of nasAddressOrder(...) via GET /System/Info/Public, 2 s timeout; remembers it
    suspend fun streamUri(itemId: String, metered: Boolean): android.net.Uri   // baseUrl()+nasStreamPath(...)
    suspend fun version(trackId: String): String                 // item Etag
    suspend fun download(trackId: String, network: android.net.Network?): okhttp3.Response // /Items/{id}/Download; NasFailure mapped to IOException with 連唔到 NAS / 需要重新登入 NAS
}
internal fun jellyfinTrack(item: org.json.JSONObject, libraryId: String, old: Track?): NasItem   // pure mapping, tested on device
```

Track mapping:
- `title` = `Name`
- `artist` = `AlbumArtist` ?: `Artists[0]` ?: 未知歌手
- `album` = `Album` ?: 未知專輯
- `durationMs` = `RunTimeTicks/10_000`
- `bytes` = `MediaSources[0].Size`
- `mime` from `Container`
- `artwork` = `jellyfin://<id>/image` (loaded in Task 5)
- `addedMs` from `DateCreated`
- Keep `favorite`, `offlinePath` and `downloadedVersion` from `old`.

`sync` steps:
1. Write rows with `row(generation)`.
2. Call `finishNasSync(generation)`.
3. Set `libraryIds` from `preferMain`.

- [ ] **Step 1: Write failing device tests** in `JellyfinParsingDeviceTest`, using inline JSON fixtures shaped like the server's `/Items` response:
  - `mapsAudioItem`: title, artist, album, duration (ticks ÷ 10 000), bytes, Etag → `remoteVersion`, `ProviderIds.MusicBrainzTrack` → `recordingId`, `id="nas:<Id>"`, `uri="jellyfin://<Id>"`.
  - `keepsFavoriteAndDownload`: an `old` track with `favorite=true` and an `offlinePath` keeps both.
  - `missingFieldsFallBack`: no `Album` and no artists give 未知專輯 and 未知歌手, without throwing.
  - `unauthorizedKeepsIndex`: insert a NAS row, then call `signOut()`. The row is still in `dao.tracks()`.
- [ ] **Step 2: Run, expect FAIL** (`:app:assembleDebugAndroidTest` compile error).
- [ ] **Step 3: Implement `JellyfinClient`.** On a 401 from any call, clear only the token (`jellyfin-token`) and throw the sign-in exception.
- [ ] **Step 4: Run** `assembleDebug assembleDebugAndroidTest testDebugUnitTest`.
  - Install both APKs on MuMu (`127.0.0.1:16448`).
  - Run: `am instrument -w -e class io.hkmario.monologue.JellyfinParsingDeviceTest io.hkmario.monologue.test/androidx.test.runner.AndroidJUnitRunner`
  - Expected: `OK (4 tests)`.
- [ ] **Step 5: Commit** `Add Jellyfin client for the NAS source`

---

### Task 4: Main library follows 雲端歌庫

**Files:**
- Modify: `ui/AppViewModel.kt`:
  - `libraryTracks()`: use `inCloudLibrary(track, settings.text("cloudLibrary","drive"), graph.drive.libraryIds, graph.nas.libraryIds)` in place of the inline Drive clause.
  - Lines ~337 and ~411: treat `Source.Nas` as a cloud source.
- Review every `Source.Drive` branch and decide Drive-only vs any cloud:

  | Site | What it does today | Change |
  |---|---|---|
  | `ui/LibraryScreens.kt:255` | the 雲端 tag on a song | applies to Nas too |
  | `ui/LibraryScreens.kt:356` | the 雲端硬碟 row in 資料夾 | stays Drive-only; Task 6 adds the NAS row |
  | `ui/OnlineScreens.kt:41` | search splits local and cloud matches | Nas counts as cloud |
  | `ui/Screens.kt:99` | the Now Playing source label | Task 5 |
  | `ui/AppHost.kt:144` | the download action | unchanged |
  | `cloud/Workers.kt` | the download branch | Task 5 |

- Test: `app/src/androidTest/java/io/hkmario/monologue/UiAcceptanceTest.kt`, new test `cloudLibrarySettingSwitchesMergedSongs`.

**Interfaces:**
- Consumes: `inCloudLibrary` (Task 1), `graph.nas.libraryIds` (Task 3).

- [ ] **Step 1: Write the failing UI test.**
  - Seed one Drive row (its id in `drive.libraryIds`) and one Nas row (its id in `nas.libraryIds`) through the DAO, the same way existing fixtures seed rows; `QaFixtureCleanup` removes them.
  - With `cloudLibrary=drive`, 單曲 shows the Drive title and not the NAS title.
  - After choosing NAS in 設定 → 雲端歌庫, it's the reverse.
- [ ] **Step 2: Run it on MuMu; expect FAIL** (the setting doesn't exist yet).
- [ ] **Step 3: Implement the filter change and the setting.**
  - The setting is a choice row in the Settings group "Google Drive 與下載", renamed to "雲端與下載": 雲端歌庫 with Google Drive / NAS.
  - The bottom-bar 雲端 tab opens the screen of the chosen cloud library. This is a call made in this plan: the 雲端 tab follows the setting, and the other source stays reachable from 資料夾.
- [ ] **Step 4: Run the test on MuMu → PASS.** Then run the full check.
- [ ] **Step 5: Commit** `Choose Google Drive or NAS as the cloud library`

---

### Task 5: Playback, streaming quality, artwork, downloads

**Files:**
- Modify: `playback/PlaybackService.kt`:
  - **Streaming client:** `graph.drive.streamingClient.newBuilder().addInterceptor(graph.nas.authInterceptor).build()`.
  - **Resolver:** chain `jellyfin://` → `graph.nas.streamUri(id, metered)` before `graph.online.resolveUri`. Blocking is acceptable inside `ResolvingDataSource`; use `runBlocking` as `DriveClient.streamingClient` does.
  - **Cache key:** `CacheDataSource.Factory.setCacheKeyFactory { spec -> if(spec.uri.scheme=="jellyfin") nasCacheKey(id, metered) else spec.key ?: spec.uri.toString() }`.
  - `metered` = `ConnectivityManager.isActiveNetworkMetered`, read once per `open`.
- Modify: `data/CacheDataSources.kt`: `RoutedDataSource` routes scheme `jellyfin` to `remote` (as well as `https`).
- Modify: `MonologueApp.kt`: a Coil `Fetcher` for `jellyfin://<id>/image` → `GET {baseUrl}/Items/{id}/Images/Primary?maxWidth=600` through the authenticated client.
- Modify: `cloud/Workers.kt`: the download branch handles `Source.Nas` via `graph.nas.download(item.trackId, net)`. The version check `require(track.source!=Source.Nas || graph.nas.version(item.trackId)==item.version)` sits next to the Drive one.
- Modify: `ui/Screens.kt:99`: the label for `Source.Nas` is `NAS · 已轉碼 320k` when metered and not downloaded; otherwise `NAS · 串流`. 已下載 wins as today.
- Test: `app/src/androidTest/java/io/hkmario/monologue/NasPlaybackDeviceTest.kt` (live; needs Mario signed in on MuMu, see Task 7).

**Interfaces:**
- Consumes:
  - `nasCacheKey` and `NAS_TRANSCODE_BPS` (Task 1);
  - `streamUri`, `authInterceptor`, `download` and `version` (Task 3).

- [ ] **Step 1: Write the failing live device test** `NasPlaybackDeviceTest`. Skip with `assumeTrue(graph.nas.signedIn)`.
  - `playsOriginalOnWifi`: play the first NAS track. Within 10 s the player reaches `STATE_READY`, and the format's `sampleMimeType` is `audio/flac` when the item's container is flac.
  - `transcodesWhenMetered`: resolve the URI with `metered=true`. Assert it contains `universal` and `MaxStreamingBitrate=320000`. Play it, seek to 60 s and assert `STATE_READY` within 10 s.
  - `downloadSavesOriginal`: enqueue one FLAC and wait for `Complete`. The file length equals `MediaSources[0].Size` and starts with `fLaC`.
- [ ] **Step 2: Run on MuMu; expect FAIL** (no route for `jellyfin://`).
- [ ] **Step 3: Implement the routing, resolver, cache key, Coil fetcher, worker branch and label.** If the seek in `transcodesWhenMetered` fails with an mp3 transcode, switch `TranscodingContainer`/`AudioCodec` to `aac` in `nasStreamPath` and update the Task 1 test.
- [ ] **Step 4: Run** the device test → PASS, then the full check.
- [ ] **Step 5: Commit** `Stream, transcode on metered networks, and download from the NAS`

---

### Task 6: NAS screen, 資料夾 row, settings

**Files:**
- Create: `app/src/main/java/io/hkmario/monologue/ui/NasScreens.kt`, mirroring `DriveScreens.kt`. It has four states:
  - **Intro and connect form:** home address prefilled `http://192.168.0.7:8096`, an away address, username and password, and a Quick Connect button that shows the code.
  - **Library list:** 音樂 and 音樂（MP3）, with role chips 主歌庫 and 後備.
  - **Track list** with search and sort, plus `InkButton` 下載未儲存的 N 首.
  - **Sign-in-again banner.**
- Modify: `domain/Models.kt`: add `data class NasLibraryUiState(val phase: Phase = Phase.Unconfigured, val connection: Connection = Connection.Unconfigured, val account: String? = null, val libraries: PersistentList<NasLibrary> = persistentListOf(), val roles: NasRoles = NasRoles(null,null), val open: String? = null, val tracks: PersistentList<Track> = persistentListOf(), val query: String = "", val quickCode: String? = null, val reachable: Boolean = true, val error: String? = null)`. Add `nas: NasLibraryUiState` to `AppUiState`.
- Add UiEvents:
  - `NasSaveAddresses(home, away)`
  - `NasSignIn(user, password)`
  - `NasQuickConnect`
  - `NasCancel`
  - `NasSignOut`
  - `NasOpen(libraryId: String?)`
  - `NasQuery(value)`
  - `NasRefresh`
  - `NasRoles(main, fallback)`
  - `NasDownloadOpen`
- Modify: `ui/AppViewModel.kt`:
  - Handle the events.
  - Refresh on screen open and on `NasRefresh`.
  - While unreachable, keep showing the rows (`reachable=false`), and undownloaded songs show 連唔到 NAS.
  - Never put the password into state; clear the field after submit.
- Modify: `ui/AppHost.kt`: route `nas`; the 雲端 tab destination per Task 4.
- Modify: `ui/LibraryScreens.kt`: when `state.nas.connection==Connected` or NAS rows exist, add a `FolderRow` NAS row under the 雲端硬碟 row: `"NAS · <main library name>"` with `"N 首 · 串流或已下載"`.
- Modify: `ui/SettingsScreen.kt`, in the 雲端與下載 group:
  - the NAS account line;
  - 連接 NAS;
  - 登出 NAS (confirm text: 「登出 NAS？永久下載會保留。」);
  - the addresses.
- Modify: `docs/PRIVACY.md`, adding one paragraph:
  - NAS is contacted only after sign-in.
  - The token is encrypted and the password is not stored.
  - Plain http is used only for the configured private or Tailscale NAS address.
- Test: `UiAcceptanceTest`:
  - `nasFormRefusesPublicHttp`: enter `http://8.8.8.8:8096` and save. The error text 「只可以經 http 連接已設定的 NAS」 or the save-time refusal message is shown, and nothing is saved.
  - `nasRowAppearsInFolders`: with a seeded NAS row, 資料夾 shows a row starting with "NAS".

- [ ] **Step 1: Write the two failing UI tests.**
- [ ] **Step 2: Run on MuMu; expect FAIL.**
- [ ] **Step 3: Implement the screen, state, events, row, settings and privacy note.**
- [ ] **Step 4: Run both tests → PASS**, then the full check.
- [ ] **Step 5: Commit** `Add NAS screen, folder row and settings`

---

### Task 7: Live verification with Mario, docs, wrap-up

**Files:**
- Modify: `tasks/todo.md` (review section), `tasks/lessons.md` (only if something went wrong).

- [ ] **Step 1: Sign in on MuMu.**
  - Install the debug build.
  - Open NAS, keep the home address and tap Quick Connect.
  - Ask Mario to approve the shown code in Jellyfin. Never type his password.
  - Expected: the 音樂 library is listed, and the song count equals Jellyfin's count for that library.
- [ ] **Step 2: Run the full device suite.**
  - `QaFixtureCleanup` first, then `am instrument -w io.hkmario.monologue.test/androidx.test.runner.AndroidJUnitRunner > scratchpad/suite-nas.txt`.
  - Expected: `OK`, with all earlier tests plus the new ones.
- [ ] **Step 3: Manual checks on MuMu, recording each result:**
  - switch 雲端歌庫 between Drive and NAS;
  - play a song; seek;
  - download one;
  - stop the network: rows remain, 連唔到 NAS is shown, and the downloaded song plays.
- [ ] **Step 4: Phone check with Mario.**
  - Install the release build.
  - Sign in via Quick Connect.
  - Wi-Fi at home: the label shows NAS · 串流.
  - Mobile data with Tailscale on: the away address is used and the label shows NAS · 已轉碼 320k.
- [ ] **Step 5: Pairing check.** Only possible once the FLAC pipeline has created both libraries and tagged the MP3s. In NAS set 主歌庫=音樂 and 後備=音樂（MP3）. Pick 3 songs that exist in both: each appears once in 單曲 and plays as FLAC. Pick 1 MP3-only song: it appears. Record the result; if the libraries don't exist yet, mark this step pending.
- [ ] **Step 6: Record and commit.**
  - Full check, lint 0.
  - Add the review section in `tasks/todo.md`.
  - Commit `Record NAS source verification`.
  - Don't bump the version or publish until Mario says "publish"/"發布".
