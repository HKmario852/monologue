package io.hkmario.monologue

import io.hkmario.monologue.domain.*
import kotlinx.collections.immutable.persistentListOf
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class NasTest {
    private fun item(id: String, title: String, artist: String, rec: String?, source: Source = Source.Nas) = NasItem(Track("nas:$id", title, artist, uri = "jellyfin://$id", source = source), rec)

    @Test fun normalizesTypedAddresses() {
        assertEquals("http://192.168.0.7:8096", normalizeNasAddress("192.168.0.7:8096"))
        assertEquals("http://192.168.0.7:8096", normalizeNasAddress("HTTP://192.168.0.7:8096/web/"))
        assertEquals("https://nas.tail1234.ts.net", normalizeNasAddress("https://nas.tail1234.ts.net/"))
        assertNull(normalizeNasAddress(""))
        assertNull(normalizeNasAddress("not a host"))
        assertEquals("http://nas.ts.net:8096", normalizeNasAddress("http://User:pw@NAS.ts.net:8096/x"))
        assertNull(normalizeNasAddress("ftp://192.168.0.7"))
    }

    @Test fun refusesPublicCleartext() {
        val hosts = setOf("192.168.0.7", "100.101.1.2")
        assertTrue(cleartextAllowed("http", "192.168.0.7", hosts))
        assertTrue(cleartextAllowed("http", "100.101.1.2", hosts))
        assertTrue(cleartextAllowed("http", "192.168.0.7", setOf("192.168.0.7")))
        assertFalse(cleartextAllowed("http", "192.168.0.8", hosts))
        assertFalse(cleartextAllowed("http", "192.168.0.7.evil.com", hosts))
        assertTrue(cleartextAllowed("https", "example.com", emptySet()))
        assertFalse(isPrivateNasHost("8.8.8.8"))
        assertFalse(isPrivateNasHost("010.0.0.1"))
        assertFalse(isPrivateNasHost("172.15.0.1"))
        assertTrue(isPrivateNasHost("172.16.0.1"))
        assertFalse(isPrivateNasHost("100.63.255.255"))
        assertTrue(isPrivateNasHost("100.64.0.1"))
        assertTrue(isPrivateNasHost("x.ts.net"))
        assertFalse(isPrivateNasHost("ts.net.evil.com"))
    }

    @Test fun addressOrderPrefersLastWorking() {
        assertEquals(listOf("http://b", "http://a"), nasAddressOrder("http://a", "http://b", "http://b"))
        assertEquals(listOf("http://a"), nasAddressOrder("http://a", null, "http://zzz"))
    }

    @Test fun rolesSurviveRenamedLibraries() {
        val libs = listOf(NasLibrary("1", "音樂"), NasLibrary("2", "音樂（MP3）"))
        assertEquals(NasRoles("1", "2"), chooseNasRoles(libs, null, null))
        assertEquals(NasRoles("1", "2"), chooseNasRoles(libs, "9", "2"))
        assertEquals(NasRoles("5", null), chooseNasRoles(listOf(NasLibrary("5", "Songs")), null, null))
        val same = chooseNasRoles(libs, "2", "2")
        assertNotEquals(same.main, same.fallback)
    }

    @Test fun explicitNoFallbackIsRespected() {
        val libs = listOf(NasLibrary("1", "音樂"), NasLibrary("2", "音樂（MP3）"))
        // Blank (never chosen) gets the name default; the marker means 不用 and must not bring it back.
        assertEquals(NasRoles("1", "2"), chooseNasRoles(libs, "1", null))
        assertEquals(NasRoles("1", null), chooseNasRoles(libs, "1", NAS_NO_FALLBACK))
        assertEquals(NasRoles("1", null), chooseNasRoles(libs, null, NAS_NO_FALLBACK))
    }

    @Test fun mainAndFallbackAreNeverTheSame() {
        val libs = listOf(NasLibrary("1", "音樂"), NasLibrary("2", "音樂（MP3）"), NasLibrary("3", "Other"))
        for(m in listOf(null, "1", "2", "3", "9")) for(f in listOf(null, "1", "2", "3", "9", NAS_NO_FALLBACK)) {
            val r = chooseNasRoles(libs, m, f)
            assertNotNull(r.main)
            if(r.fallback != null) assertNotEquals("main=$m fallback=$f", r.main, r.fallback)
        }
    }

    @Test fun pairsByIdThenByName() {
        val main = listOf(item("m1", "Bull's Eye", "A", "rec1"), item("m2", "Same", "B", "r2"), item("m3", "Same", "B", "r3"))
        val fallback = listOf(
            item("f1", "x", "y", "rec1"),
            item("f2", "ＢＵＬＬ'Ｓ ＥＹＥ", "a", null),
            item("f4", "Unmatched", "Z", null),
            item("f5", "Unmatched too", "Z", "rec9"),
        )
        assertEquals(listOf("nas:m1", "nas:m2", "nas:m3", "nas:f4", "nas:f5"), preferMain(main, fallback).map { it.id })
    }

    // Seen on the real NAS: the FLAC and MP3 copies of one song (same title, artist and length) carried different
    // MusicBrainz track ids, one per release. The name still pairs them, as the spec's second match key says.
    @Test fun differentIdsSameNameArePaired() {
        val main = listOf(item("m1", "ANGER/ANGER", "MYTH & ROID", "release-a"))
        val fallback = listOf(item("f1", "ANGER/ANGER", "MYTH & ROID", "release-b"))
        assertEquals(listOf("nas:m1"), preferMain(main, fallback).map { it.id })
    }

    // The MP3 copies were tagged with MusicBrainz ids and the FLAC rips were not: a recording id on one side only
    // must not stop the title and artist from pairing them.
    @Test fun recordingIdOnOneSideStillPairsByName() {
        val main = listOf(item("m1", "ALIVE", "ClariS", null), item("m2", "Fallen", "EGOIST", "rec2"))
        val fallback = listOf(item("f1", "Alive", "claris", "rec1"), item("f2", "Fallen", "EGOIST", null), item("f3", "Other", "Z", "rec3"))
        assertEquals(listOf("nas:m1", "nas:m2", "nas:f3"), preferMain(main, fallback).map { it.id })
    }

    // A release's track id differs between a single and an album; the recording id is what both copies share.
    @Test fun recordingIdPreferredOverReleaseTrackId() {
        assertEquals("rec", nasRecordingId(recording = "rec", track = "trk"))
        assertEquals("trk", nasRecordingId(recording = null, track = "trk"))
        assertNull(nasRecordingId(recording = null, track = null))
    }

    @Test fun cacheKeyDiffersByQuality() {
        assertNotEquals(nasCacheKey("abc", true), nasCacheKey("abc", false))
        for(k in listOf(nasCacheKey("abc", true), nasCacheKey("abc", false))) { assertFalse(k.contains("Token")); assertFalse(k.contains("api_key")) }
    }

    @Test fun cacheKeyCarriesVersionAndQuality() {
        assertEquals("nas:abc:v1:320k", nasCacheKey("nas:abc:v1", true))
        assertEquals("nas:abc:v1:original", nasCacheKey("nas:abc:v1", false))
        assertNotEquals(nasCacheKey("nas:abc:v1", false), nasCacheKey("nas:abc:v2", false))
        // The key comes from the quality marked on the URI, the same mark the URL is built from.
        assertEquals("nas:abc:v1:320k", nasStreamKey("jellyfin://abc?q=320k", "nas:abc:v1"))
        assertEquals("nas:abc:v1:original", nasStreamKey("jellyfin://abc?q=original", "nas:abc:v1"))
        assertEquals("nas:abc:320k", nasStreamKey("jellyfin://abc?q=320k", null))
        assertNull(nasStreamKey("jellyfin://abc?entry=e1", "nas:abc:v1"))
        assertNull(nasStreamKey("https://www.googleapis.com/drive/v3/files/x?alt=media", "drive:x:3"))
        assertEquals(setOf("nas:abc:v1:320k", "nas:abc:v1:original"), cacheKeysToPin("nas:abc:v1"))
        assertEquals(setOf("drive:x:3"), cacheKeysToPin("drive:x:3"))
        assertEquals(emptySet<String>(), cacheKeysToPin(null))
    }

    @Test fun streamRefsCarryEntryAndQuality() {
        assertEquals(NasStreamRef("abc"), nasStreamRef("jellyfin://abc"))
        val queued = NasStreamRef("abc", entry = "e-1")
        assertEquals("jellyfin://abc?entry=e-1", queued.toString())
        assertEquals(queued, nasStreamRef(queued.toString()))
        assertEquals("jellyfin://abc?q=320k", NasStreamRef("abc", metered = true).toString())
        assertEquals(NasStreamRef("abc", metered = true), nasStreamRef("jellyfin://abc?q=320k"))
        assertEquals(NasStreamRef("abc", metered = false), nasStreamRef("jellyfin://abc?q=original"))
        assertNull(nasStreamRef("jellyfin://abc?q=other")?.metered)
        assertNull(nasStreamRef("jellyfin://abc/image"))
        assertNull(nasStreamRef("jellyfin://"))
        assertNull(nasStreamRef("https://abc"))
        assertEquals("abc", nasImageId("jellyfin://abc/image"))
        assertNull(nasImageId("jellyfin://abc"))
        assertNull(nasImageId("https://abc/image"))
        assertEquals("Items/abc/Images/Primary?maxWidth=600", nasImagePath("abc"))
    }

    @Test fun qualityIsChosenOncePerQueuedSong() {
        val choices = NasStreamChoices(max = 2)
        var metered = false
        assertFalse(choices.choose("e1") { metered })
        metered = true
        // A seek, or a retry after Wi-Fi gave way to mobile data, keeps the stream the song started with.
        assertFalse(choices.choose("e1") { metered })
        assertTrue(choices.choose("e2") { metered })
        assertEquals(false, choices.of("e1"))
        assertTrue(choices.choose("e3") { metered })
        assertNull(choices.of("e1"))
        assertEquals(true, choices.of("e3"))
    }

    @Test fun qualityIsChosenAgainWhenASongPlaysAgain() {
        val choices = NasStreamChoices()
        assertFalse(choices.choose("e1") { false })                      // played on Wi-Fi
        choices.keepOnly(nasChoicesInUse(sequenceOf("e2" to 200_000L), 30_000))   // moved on to the next song
        choices.keepOnly(nasChoicesInUse(sequenceOf("e1" to 200_000L), 30_000))   // 上一首 / repeat-all back to it
        assertTrue(choices.choose("e1") { true })                        // now on mobile data: transcoded
        // Repeat-one: the same entry stays current, so it keeps the stream it started with.
        choices.keepOnly(nasChoicesInUse(sequenceOf("e1" to 200_000L, "e2" to 200_000L), 30_000))
        assertTrue(choices.choose("e1") { false })
    }

    @Test fun choicesInUseCoverWhatThePlayerMayHaveOpened() {
        // The current song, the next one, and later ones while the songs before them fit in the 30 s buffer.
        assertEquals(setOf("a", "b", "c", "d"), nasChoicesInUse(sequenceOf("a" to 200_000L, "b" to 10_000L, "c" to 15_000L, "d" to 10_000L, "e" to 5_000L), 30_000))
        assertEquals(setOf("a", "b"), nasChoicesInUse(sequenceOf("a" to 1L, "b" to 200_000L, "c" to 1L), 30_000))
        assertEquals(emptySet<String>(), nasChoicesInUse(emptySequence(), 30_000))
        // Only as much of the play order is read as needed (a whole library can be queued).
        var read = 0
        nasChoicesInUse(generateSequence(0) { it + 1 }.map { read++; "e$it" to 200_000L }, 30_000)
        assertEquals(3, read)
    }

    @Test fun meteredIsNotReadWhileHoldingTheLock() {
        val choices = NasStreamChoices()
        var heldDuringRead = true
        choices.choose("e1") { heldDuringRead = Thread.holdsLock(choices); false }
        assertFalse(heldDuringRead)
    }

    @Test fun streamUrlsAreEncodedForJellyfin() {
        val t = nasStreamPath("abc", true, "u1", "d-1")
        assertEquals("Audio/abc/universal?UserId=u1&DeviceId=d-1&Container=mp3%2Caac%2Cm4a%7Caac&TranscodingContainer=mp3&TranscodingProtocol=http&AudioCodec=mp3&MaxStreamingBitrate=320000", t)
        val url = "http://192.168.0.7:8096/$t".toHttpUrl()
        assertEquals("mp3,aac,m4a|aac", url.queryParameter("Container"))
        assertEquals("http://192.168.0.7:8096/$t", url.toString())
        assertEquals("Audio/abc/stream?static=true&DeviceId=d-1", nasStreamPath("abc", false, "u1", "d-1"))
    }

    @Test fun streamPathsCarryNoToken() {
        val o = nasStreamPath("abc", false, "u", "d")
        assertTrue(o.startsWith("Audio/abc/stream")); assertTrue(o.contains("static=true"))
        val t = nasStreamPath("abc", true, "u", "d")
        assertTrue(t.startsWith("Audio/abc/universal")); assertTrue(t.contains("MaxStreamingBitrate=320000"))
        for (p in listOf(o, t)) { assertFalse(p.contains("api_key")); assertFalse(p.contains("Token")) }
    }

    @Test fun classifiesFailures() {
        assertEquals(NasFailure.Unreachable, nasFailure(null))
        assertEquals(NasFailure.SignIn, nasFailure(401))
        assertEquals(NasFailure.Server, nasFailure(403))
        assertEquals(NasFailure.Server, nasFailure(500))
    }

    @Test fun cloudLibraryFollowsMode() {
        val drive = Track("drive:1", "t", uri = "u", source = Source.Drive)
        val nas = Track("nas:1", "t", uri = "u", source = Source.Nas)
        val local = Track("l", "t", uri = "u")
        val d = setOf("drive:1"); val n = setOf("nas:1")
        assertTrue(inCloudLibrary(drive, "drive", d, n)); assertFalse(inCloudLibrary(drive, "nas", d, n))
        assertTrue(inCloudLibrary(nas, "nas", d, n)); assertFalse(inCloudLibrary(nas, "drive", d, n))
        assertTrue(inCloudLibrary(local, "drive", d, n)); assertTrue(inCloudLibrary(local, "nas", d, n))
        assertTrue(inCloudLibrary(drive, "x", d, n)); assertFalse(inCloudLibrary(nas, "x", d, n))
    }

    @Test fun authorizationHeaderShape() {
        assertEquals("MediaBrowser Client=\"Monologue\", Device=\"Pixel\", DeviceId=\"d1\", Version=\"0.5.0\", Token=\"t\"", jellyfinAuthorization("Pixel", "d1", "0.5.0", "t"))
        assertEquals("MediaBrowser Client=\"Monologue\", Device=\"Pixel\", DeviceId=\"d1\", Version=\"0.5.0\"", jellyfinAuthorization("Pixel", "d1", "0.5.0", null))
    }

    @Test fun storedAddressesAreRevalidated() {
        assertNull(validNasAddress("http://example.com"))
        assertNull(validNasAddress("ftp://192.168.0.7"))
        assertEquals("http://192.168.0.7:8096", validNasAddress("192.168.0.7:8096"))
        assertEquals("https://example.com", validNasAddress("https://example.com/web/"))
        assertNull(validNasAddress(null))
    }

    @Test fun reachSkipsProbeWithinTtl() {
        var t = 1_000L; val r = NasReach({ t })
        assertNull(r.trusted()); r.worked("http://a"); t += 59_000
        assertEquals("http://a", r.trusted()); t += 2_000
        assertNull(r.trusted()); assertEquals("http://a", r.lastWorking)
        r.worked("http://a"); r.forget(); assertNull(r.trusted())
    }

    @Test fun anEmptyAnswerFromALibraryWithSongsKeepsItsSongs() {
        val old = listOf("nas:main", "nas:main", "nas:mp3")
        // The main library answered with nothing although the index has its songs: a NAS volume not mounted yet.
        assertEquals(setOf("main"), nasHeldLibraries(mapOf("main" to 0, "mp3" to 12), old))
        // A library that never had songs may be empty; one that answers keeps nothing back.
        assertEquals(emptySet<String>(), nasHeldLibraries(mapOf("main" to 3, "new" to 0), old))
    }

    @Test fun syncKeepsLocalStateAndADownloadedCover() {
        val fresh = Track("nas:a", "A", uri = "jellyfin://a", artwork = "jellyfin://a/image", source = Source.Nas, remoteVersion = "e2")
        assertSame(fresh, keepNasLocalState(fresh, null))
        val saved = fresh.copy(title = "old", favorite = true, offlinePath = "/x.audio", downloadedVersion = "e1", artwork = "monologue-art://embedded?audio=file%3A%2F%2F%2Fx.audio", remoteVersion = "e1")
        val kept = keepNasLocalState(fresh, saved)
        assertEquals(fresh.copy(favorite = true, offlinePath = "/x.audio", downloadedVersion = "e1", artwork = saved.artwork), kept)
        // Not downloaded (or a download without its own cover): the NAS cover.
        assertEquals("jellyfin://a/image", keepNasLocalState(fresh, saved.copy(offlinePath = null)).artwork)
        assertEquals("jellyfin://a/image", keepNasLocalState(fresh, saved.copy(artwork = null)).artwork)
        assertEquals("jellyfin://a/image", keepNasLocalState(fresh, saved.copy(artwork = "jellyfin://a/image")).artwork)
    }

    @Test fun theTokenOnlyGoesToTheServerThatIssuedIt() {
        val saved = mutableListOf<String?>()
        val b = NasServerBinding(null) { saved += it }
        // Signed out: any Jellyfin may be signed in to; the token then belongs to the server probed there.
        assertTrue(b.probed("http://192.168.0.7:8096", "home-id", signedIn = false))
        b.signedIn("http://192.168.0.7:8096", reported = "ignored")
        assertEquals("home-id", b.serverId); assertEquals(listOf<String?>("home-id"), saved)
        assertTrue(b.mayCarryToken("http://192.168.0.7:8096"))
        // Another Jellyfin (an edited or imported address, a café network with the same IP): unreachable, no token.
        assertFalse(b.probed("https://attacker.example:443", "other-id", signedIn = true))
        assertFalse(b.mayCarryToken("https://attacker.example:443"))
        assertFalse(b.probed("http://192.168.0.7:8096", "other-id", signedIn = true))
        assertFalse(b.mayCarryToken("http://192.168.0.7:8096"))
        assertFalse("no Id is no match", b.probed("http://192.168.0.7:8096", null, signedIn = true))
        // An address never probed gets no token either.
        assertFalse(b.mayCarryToken("http://100.101.1.2:8096"))
        assertTrue(b.probed("http://100.101.1.2:8096", "home-id", signedIn = true)); assertTrue(b.mayCarryToken("http://100.101.1.2:8096"))
        b.signedOut(); assertNull(b.serverId); assertEquals(null, saved.last())
    }

    @Test fun anInstallSignedInBeforeServerIdsAdoptsTheFirstServerThatWorks() {
        val saved = mutableListOf<String?>()
        val b = NasServerBinding(null) { saved += it }
        // Signed in, nothing saved yet: keep working (no forced sign-in) and adopt the server after a good call.
        assertTrue(b.probed("http://192.168.0.7:8096", "home-id", signedIn = true))
        assertTrue(b.mayCarryToken("http://192.168.0.7:8096")); assertTrue(saved.isEmpty())
        b.worked("http://192.168.0.7:8096")
        assertEquals("home-id", b.serverId); assertEquals(listOf<String?>("home-id"), saved)
        assertFalse(b.probed("http://192.168.0.8:8096", "other-id", signedIn = true))
        b.worked("http://192.168.0.7:8096"); assertEquals(1, saved.size)
        // A saved Id is used from the start.
        val restored = NasServerBinding("home-id") {}
        assertFalse(restored.probed("http://192.168.0.7:8096", "other-id", signedIn = true))
        assertTrue(restored.probed("http://192.168.0.7:8096", "home-id", signedIn = true))
    }

    @Test fun downloadAllQueuesWhatThePageCounts() {
        val shown = Track("nas:a", "A", folder = "nas:main", uri = "jellyfin://a", source = Source.Nas)
        val pairedDuplicate = Track("nas:b", "A", folder = "nas:mp3", uri = "jellyfin://b", source = Source.Nas)
        val saved = Track("nas:c", "C", folder = "nas:old", uri = "jellyfin://c", source = Source.Nas, offlinePath = "/c.audio")
        val other = Track("nas:d", "D", folder = "nas:old", uri = "jellyfin://d", source = Source.Nas)
        val state = NasLibraryUiState(libraries = persistentListOf(NasLibrary("main", "音樂"), NasLibrary("mp3", "音樂（MP3）")), tracks = persistentListOf(shown, pairedDuplicate, saved, other), visible = setOf("nas:a"))
        // No library open: what 單曲 shows, plus downloads; never hidden duplicates or other libraries' songs.
        assertEquals(listOf(shown, saved), state.songsInScope())
        assertEquals(listOf(shown), state.songsInScope().filter { it.offlinePath==null })
        assertEquals(listOf(pairedDuplicate), state.copy(open = "mp3").songsInScope())
        // A library that no longer exists shows the flat list.
        assertEquals(listOf(shown, saved), state.copy(open = "gone").songsInScope())
    }

    @Test fun aRefusedQuickConnectDoesNotBlameThePassword() {
        assertEquals("帳戶或密碼不正確", nasSignInRefused(quickConnect = false))
        assertFalse("密碼" in nasSignInRefused(quickConnect = true))
        assertTrue("Quick Connect" in nasSignInRefused(quickConnect = true))
    }

    @Test fun anExplicitRetryEndsTheFailFastWindow() {
        var t = 5_000L; val r = NasReach({ t })
        r.allFailed(); assertTrue(r.isDown())
        // 重試 or a tap on a song: probe again now, not after 30 s.
        r.retry(); assertFalse(r.isDown()); assertNull(r.trusted())
        // A retry while an address is trusted keeps it: nothing to probe.
        r.worked("http://a"); r.retry(); assertEquals("http://a", r.trusted())
    }

    @Test fun reachFailsFastWhileDown() {
        var t = 5_000L; val r = NasReach({ t })
        assertFalse(r.isDown()); r.allFailed(); assertTrue(r.isDown()); t += 29_000
        assertTrue(r.isDown()); t += 2_000
        assertFalse(r.isDown()); r.allFailed(); r.worked("http://b"); assertFalse(r.isDown())
    }
}
