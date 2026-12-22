# NAS music source via Jellyfin — design

Date: 2026-12-22 · Status: draft for approval · Branch: `feature/nas-source`

## Intent

Mario keeps his music on a UGREEN NAS (DXP4800, LAN `192.168.0.7`). Jellyfin (12.4.0, Docker, port 8096) serves it. The library is being split into two folders:
- `02_Songs/FLAC`: lossless copies, tagged from MusicBrainz.
- `02_Songs/MP3`: YouTube rips. Some songs exist only here.

Monologue today plays phone files, Google Drive, and online sources. The goal is to hear the FLAC copies in Monologue, at home and away (over Tailscale), without giving up Monologue's lyrics, translations, statistics and UI. He does not want to switch to the Jellyfin app, and he does not want to copy the whole library to the phone up front.

## Goals

- A new source, **NAS**, sits alongside Google Drive. Drive stays; nothing about it is removed.
- A setting chooses which cloud source is the **main library**: Google Drive or NAS. Its songs join 單曲／歌手／專輯 like Drive songs do today. Only one is merged at a time, so a song never appears twice.
- 資料夾 shows both a 雲端硬碟 row and a NAS row. Either can be opened and played at any time, whichever is the main library.
- When a song is in both the FLAC and the MP3 library, the main library shows it once and plays the FLAC. Songs found only in the MP3 library still appear.
- Streaming quality:
  - On Wi-Fi (an unmetered network), stream the original file.
  - On mobile data (a metered network), Jellyfin transcodes to 320 kbps.
- Downloads always save the **original file** (FLAC when there is one). They follow the existing 只用 Wi-Fi 下載 setting, and the NAS screen gets the same 下載未儲存的 N 首 button as Drive.
- Works at home on the LAN and away over Tailscale, without Mario switching anything.

## Non-goals (this version)

- Sharing favourites, play counts and statistics between the Drive copy and the NAS copy of a song. They count as different songs, because the Drive MP3s have YouTube titles that can't be matched reliably. Possible phase 2.
- Writing anything to Jellyfin: no playback reporting, favourites sync or deletes.
- Lyrics from Jellyfin. NAS songs go through Monologue's existing lyrics lookup by title and artist, like any other song.
- Video, playlists stored in Jellyfin, or any Jellyfin library other than the two music ones.
- Any Jellyfin server other than Mario's, or multiple servers.

## Anti-goals (failure even if it "works")

- Storing Mario's Jellyfin password on the phone.
- Allowing plain-http traffic to anything other than the configured NAS, or relaxing HTTPS for the lyrics, Drive or online clients.
- The NAS source making the app slow or broken when the NAS can't be reached. Browsing must work from the saved index, and downloaded songs must still play.
- Turning on mobile-data downloads behind Mario's back, or downloading the transcoded copy instead of the original.
- Changing the signing key (`~/.android/debug.keystore`, SHA-256 0ccfb3…ce19).

## Constraints

- **HTTPS rule:** the app currently sets `usesCleartextTraffic="false"`, but Jellyfin speaks plain http.
- **Credentialed providers:** `docs/PROVIDER_PROTOCOL.md` requires them to use a dedicated native adapter with isolated credential storage. Use the existing `SecretStore`.
- **No new third-party dependencies:** use the OkHttp 4.12, Media3 1.7.1 and Coil 2.7 libraries already in the app. Builds run `--offline`.
- **FLAC pipeline not running yet:** checked 2026-12-22, `02_Songs/MP3` exists but is empty, `02_Songs/FLAC` doesn't exist yet, and Jellyfin still has the single library 音樂. The code must not hard-code the library layout (see "Library roles").

## Approaches considered

1. **A native Jellyfin connector in the app (chosen).** A `JellyfinClient` modelled on `DriveClient` calls about 7 REST endpoints over the app's existing OkHttp:
   - `/Users/AuthenticateByName`
   - `/QuickConnect/*`
   - `/UserViews`
   - `/Items`
   - `/Audio/{id}/universal`
   - `/Items/{id}/Download`
   - `/Items/{id}/Images/Primary`

   All of these exist on the server (checked against its `/api-docs/openapi.json`). It needs no new dependency and keeps full control. The cost is following API changes ourselves; these endpoints have been stable for years.
2. **The official Jellyfin Kotlin SDK.** It brings ready-made types and login, but also a large dependency tree that `--offline` builds would have to fetch, and a bigger APK. We'd use a small slice of it. Rejected.
3. **Reading the NAS directly over SMB.** It needs no Jellyfin, but has four problems:
   - It needs a new SMB library.
   - Monologue would have to read every file's tags itself, which makes the first scan slow.
   - There's no transcoding, so mobile data streams full FLAC.
   - It needs a NAS account that can delete files, and SMB is chatty over Tailscale.

   Rejected (discussed with Mario 2026-12-22).
4. **The existing "monologue HTTP provider v1" plugin protocol.** It has no login and requires HTTPS. Rejected.
5. **Not building anything:** use the Jellyfin app or Finamp, or copy the FLACs to the phone. Mario chose to build the source (2026-12-22).

## Design

### Setup and login (decided)

- A new NAS screen, reached from the 資料夾 NAS row and from Settings. It mirrors the Drive intro, connect and library flow (`ui/DriveScreens.kt`).
- Mario enters:
  - **Home address:** default `http://192.168.0.7:8096`.
  - **Away address:** optional, his Tailscale address or MagicDNS name for the NAS.
- **Sign-in:**
  - **Primary:** username and password. The password goes once to `/Users/AuthenticateByName` and is never stored.
  - **Alternative:** Quick Connect, which is enabled on the server. Monologue shows a code, and Mario approves it in Jellyfin.

  Either way, the token, user ID and a generated device ID go into `SecretStore`.
- Every request sends `Authorization: MediaBrowser Client="Monologue", Device="<model>", DeviceId="<id>", Version="<versionName>", Token="<token>"` as a header. The token never goes in a URL, including stream and image URLs (an interceptor adds the header, like `DriveClient.streamingClient`).
- A 401 marks the source "needs sign-in again". The saved index stays.
- Disconnecting removes the token and stops new requests. Downloaded files stay, as with Drive.

### Which address to use (builder's call on details)

- Try the home address with a short timeout first. If it fails, try the away address. Remember the last one that worked and try it first next time.
- Re-check when the phone's network changes.
- A song already playing keeps its URL; the next song uses whichever address works.

### Plain-http guard (decided)

- Allow cleartext at the platform level, but enforce in code: every OkHttp client the app builds refuses `http://` unless both of these hold:
  - The host equals the configured NAS home or away host.
  - That host is a private address (`10/8`, `172.16/12`, `192.168/16`), a Tailscale address (`100.64/10`) or a `*.ts.net` name.
- Every other client behaves as today. Saving an address that fails the rule is refused with a clear message.
- Unit-test the guard.

### Library roles

- After sign-in, list the user's music libraries (`/UserViews`, CollectionType `music`) and assign two roles:
  - **Main:** the default is the library named 音樂.
  - **Fallback:** the default is the one named 音樂（MP3）. It is optional, because today there is only one library.

  Mario can change both choices on the NAS screen. This lets the source work now and keep working after the FLAC split, without code changes.

### Index and FLAC-over-MP3 preference

- Fetch every `Audio` item in both libraries (`/Items?ParentId=<lib>&Recursive=true&IncludeItemTypes=Audio`) with `Fields=ProviderIds,Etag,DateCreated,MediaSources,ParentId`. Page through the results, store them in Room as tracks, and refresh in the background. Refresh when the NAS screen opens, on pull-to-refresh, and on the app's existing periodic refresh. Never block the UI on it.
- Track mapping:
  - `source = Source.Nas`, a new enum value; every existing `Source.Drive` branch must be reviewed.
  - `id = "nas:<itemId>"`
  - `remoteVersion = Etag`
  - Album, artist, duration, bytes and container come from the item and its media source.
  - Artwork comes from `/Items/{id}/Images/Primary`, loaded by Coil through the authenticated client.
- **Pairing:** a fallback-library song is hidden from the main library when a main-library song is the same recording. Match keys, in order:
  1. The same MusicBrainz recording/track ID in `ProviderIds`.
  2. The same normalized title and artist (existing `normalize`, exact match only, no fuzzy matching).

  **Decided (Mario, 2026-12-22):** the FLAC pipeline (the "NAS music storage setup" session) writes the matched MusicBrainz recording ID into each paired MP3's tags. It uses the same tag the FLAC carries, so Jellyfin exposes both in `ProviderIds`. This is a tag-only edit; the audio is untouched. Key 2 remains as a fallback for MP3s the pipeline didn't match.
- Unpaired fallback songs appear in the main library as normal songs.

### Main-library setting (decided)

- Setting 雲端歌庫: Google Drive (default, today's behaviour) / NAS. It is stored as `cloudLibrary` = `drive` | `nas` in `allowedSettings`.
- `AppViewModel.libraryTracks()` merges only the chosen source's songs. Downloaded songs (`offlinePath != null`) from either source still show, as today.
- 資料夾 shows the 雲端硬碟 row and the NAS row whenever each is connected.
- **NAS browsing:** the top level lists the libraries (音樂, 音樂（MP3）). Inside, songs are a flat list (the folders are flat on disk), with search and sort like the Drive screen. The fallback library shows **all** its songs, including paired ones.

### Playback and streaming quality (decided)

- A NAS track's `uri` is a stable internal form (e.g. `jellyfin://<itemId>`). It is resolved to a real URL when playback starts.
- **Unmetered network:** the original file (`/Audio/{id}/universal` with direct-play containers including flac, or `/Audio/{id}/stream?static=true`).
- **Metered network:** `/Audio/{id}/universal` with `maxStreamingBitrate=320000` and a 320 kbps transcode target. Builder: pick the codec and container that Media3 can seek in reliably (AAC or MP3 over http progressive), and confirm on device. A source that is already MP3 at 320 kbps or less should direct-play.
- The stream cache must key the original and the transcoded copy differently, so a transcoded copy is never served as lossless or saved as a download.
- The Now Playing source label reads e.g. 「NAS · 串流」 or 「NAS · 已轉碼 320k」, so it's visible when a song isn't lossless.

### Downloads (decided)

- Use the existing `DownloadCoordinator` and `DownloadWorker` with `/Items/{id}/Download` (the original file). Respect 只用 Wi-Fi 下載. Use `Etag` as the version.
- The NAS library screen has 下載未儲存的 N 首, like Drive.

### When the NAS can't be reached

- Lists come from the saved index.
- Undownloaded songs show as unavailable, with a short reason ("連唔到 NAS"), instead of failing at play time.
- Downloaded songs play normally.
- No retry storms: back off like the Drive client.

## Testing

- **Unit tests:**
  - the http guard;
  - the address fallback order;
  - pairing (by ID, by title and artist, no false pairs);
  - stream URL choice for metered and unmetered networks;
  - parsing `/Items` and `/UserViews` from fixtures captured from the real server, with tokens removed;
  - the `cloudLibrary` merge.
- **Device tests (MuMu, on the same LAN as the NAS):**
  - sign in;
  - browse;
  - play FLAC on Wi-Fi;
  - force a metered network and confirm the transcode with a seek;
  - download a FLAC;
  - switch the main library between Drive and NAS;
  - turn the NAS off: confirm offline behaviour.
- **Phone check:** Tailscale on and off, with Mario.
- Full suite, lint 0, and the signing check as usual.

## Left to the builder

- The exact Jellyfin query parameters, paging size and refresh interval.
- The schema migration for `Source.Nas`.
- The Room columns needed, if any.
- The NAS screen layout within the existing design system (`docs/DESIGN_SYSTEM.md`).
- Whether Quick Connect ships in the first build or right after.

## Sequencing

- The code can be built and tested now against the current single 音樂 library.
- Pairing and the FLAC preference can only be verified end to end once the FLAC pipeline has run and Jellyfin has the two libraries.
