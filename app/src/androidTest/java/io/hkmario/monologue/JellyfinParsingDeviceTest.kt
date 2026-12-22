package io.hkmario.monologue

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.hkmario.monologue.cloud.JellyfinClient
import io.hkmario.monologue.cloud.NasHosts
import io.hkmario.monologue.cloud.jellyfinTrack
import io.hkmario.monologue.cloud.nasDeviceName
import io.hkmario.monologue.data.*
import io.hkmario.monologue.domain.Source
import io.hkmario.monologue.domain.Track
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class JellyfinParsingDeviceTest {
    private val item="""{"Id":"abc123","Name":"Song","Album":"Disc","AlbumArtist":"Band","Artists":["Solo"],"RunTimeTicks":2450000000,"Container":"flac","MediaSources":[{"Size":31457280,"Container":"flac"}],"ProviderIds":{"MusicBrainzTrack":"mb-track-1"},"Etag":"etag-1","DateCreated":"2024-05-06T07:08:09.1234567Z"}"""
    @Test fun mapsAudioItem() {
        val n=jellyfinTrack(JSONObject(item),"lib1",null); val t=n.track
        assertEquals("nas:abc123",t.id); assertEquals("jellyfin://abc123",t.uri); assertEquals("nas:lib1",t.folder); assertEquals(Source.Nas,t.source)
        assertEquals("Song",t.title); assertEquals("Band",t.artist); assertEquals("Disc",t.album)
        assertEquals(245_000L,t.durationMs); assertEquals(31457280L,t.bytes); assertEquals("etag-1",t.remoteVersion)
        assertEquals("audio/flac",t.mime); assertEquals("jellyfin://abc123/image",t.artwork); assertEquals(1714979289123L,t.addedMs)
        assertEquals("mb-track-1",n.recordingId)
    }
    @Test fun blankOrMissingRecordingIdIsNull() {
        assertNull(jellyfinTrack(JSONObject("""{"Id":"a","Name":"n","ProviderIds":{"MusicBrainzTrack":""}}"""),"l",null).recordingId)
        assertNull(jellyfinTrack(JSONObject("""{"Id":"a","Name":"n"}"""),"l",null).recordingId)
        assertEquals("rec",jellyfinTrack(JSONObject("""{"Id":"a","Name":"n","ProviderIds":{"MusicBrainzTrack":" ","MusicBrainzRecording":"rec"}}"""),"l",null).recordingId)
    }
    @Test fun keepsFavoriteAndDownload() {
        val old=Track("nas:abc123","Old",uri="jellyfin://abc123",source=Source.Nas,favorite=true,offlinePath="/data/x.flac",downloadedVersion="etag-0")
        val t=jellyfinTrack(JSONObject(item),"lib1",old).track
        assertTrue(t.favorite); assertEquals("/data/x.flac",t.offlinePath); assertEquals("etag-0",t.downloadedVersion); assertEquals("etag-1",t.remoteVersion)
    }
    @Test fun missingFieldsFallBack() {
        val t=jellyfinTrack(JSONObject("""{"Id":"z","Name":"Bare","AlbumArtist":null,"Artists":[]}"""),"lib1",null).track
        assertEquals("未知歌手",t.artist); assertEquals("未知專輯",t.album); assertEquals(0L,t.durationMs)
        assertEquals("Solo",jellyfinTrack(JSONObject("""{"Id":"z","Name":"B","Artists":["Solo"]}"""),"l",null).track.artist)
    }
    @Test fun deviceNameIsHeaderSafe() {
        assertEquals("Pixel 8",nasDeviceName("Pixel 8")); assertEquals("Mi 10",nasDeviceName("M\"i \\10\u00e9")); assertEquals("Android",nasDeviceName("\u4e2d\u6587")); assertEquals("Android",nasDeviceName(null))
    }
    /** Runs [block] against a client on a throwaway database, then restores the app's real sign-in (token, account, server), library ids and NAS addresses. */
    private fun withClient(block: suspend (JellyfinClient, MusicDao, SecretStore, SettingsRepository) -> Unit) = runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="qa-nas-${UUID.randomUUID()}.db"
        val db=Room.databaseBuilder(context,MusicDatabase::class.java,name).build()
        val secrets=SecretStore(context); val settings=SettingsRepository(context); val client=JellyfinClient(context,db.dao(),secrets,settings)
        val token=secrets.get("jellyfin-token"); val user=secrets.get("jellyfin-user"); val server=secrets.get("jellyfin-server"); val ids=client.libraryIds
        val s=settings.snapshot(); val home=s.text("nasHome"); val away=s.text("nasAway")
        try { block(client,db.dao(),secrets,settings) } finally {
            secrets.put("jellyfin-token",token); secrets.put("jellyfin-user",user); secrets.put("jellyfin-server",server); client.saveLibrary(ids)
            settings.set("nasHome",home); settings.set("nasAway",away); client.refreshHosts()
            db.close(); context.deleteDatabase(name)
        }
    }
    @Test fun unauthorizedKeepsIndex() = withClient { client,dao,secrets,_ ->
        dao.putTrack(Track("nas:keep","Kept",uri="jellyfin://keep",source=Source.Nas).row(1))
        secrets.put("jellyfin-token","test-token"); assertTrue(client.signedIn)
        client.saveLibrary(setOf("nas:keep")); assertEquals(setOf("nas:keep"),client.libraryIds)
        client.signOut()
        assertFalse(client.signedIn); assertNull(secrets.get("jellyfin-token"))
        assertEquals(listOf("nas:keep"),dao.tracks().map { it.id })
    }
    @Test fun storedPublicHttpAddressIsIgnored() = withClient { client,_,_,settings ->
        settings.set("nasHome","192.168.0.7:8096"); settings.set("nasAway","http://example.com")
        client.refreshHosts()
        assertEquals(setOf("192.168.0.7"),NasHosts.hosts)
    }
}
