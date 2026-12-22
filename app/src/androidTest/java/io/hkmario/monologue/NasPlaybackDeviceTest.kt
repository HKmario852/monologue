package io.hkmario.monologue

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.hkmario.monologue.data.*
import io.hkmario.monologue.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * NAS playback. The live tests need Mario signed in to Jellyfin on the device and skip otherwise; the others check
 * the stream routing and the one quality decision per queued song without a NAS.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(markerClass=[androidx.media3.common.util.UnstableApi::class])
class NasPlaybackDeviceTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MonologueApp
    private val graph get()=app.graph
    private val metered get()=app.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered

    /** NAS songs in the index, synced from the default libraries first if there are none yet. */
    private fun nasTracks(): List<Track> = runBlocking {
        suspend fun rows() = graph.db.dao().tracks().filter { it.source==Source.Nas.name }.map { it.model() }
        rows().ifEmpty { graph.nas.sync(chooseNasRoles(graph.nas.libraries(),null,null)); rows() }
    }
    private fun play(track: Track) {
        compose.waitUntil(10_000) { graph.playback.state.value.phase!=Phase.Loading }
        compose.runOnUiThread { graph.playback.play(listOf(track)) }
    }
    private fun waitPlaying(ms: Long) = compose.waitUntil(ms) { graph.playback.state.value.let { it.isPlaying && !it.buffering } }
    private fun stop() = compose.runOnUiThread { if(graph.playback.state.value.isPlaying) graph.playback.toggle() }

    @Test fun playsOriginalOnWifi() {
        assumeTrue(graph.nas.signedIn); assumeFalse(metered)
        val tracks=nasTracks().filter { it.offlinePath==null }
        val track=tracks.firstOrNull { it.mime=="audio/flac" } ?: tracks.first()
        play(track)
        try {
            waitPlaying(10_000)
            if(track.mime=="audio/flac") assertTrue(graph.playback.state.value.audioFormat.orEmpty().startsWith("audio/flac"))
            assertFalse(graph.playback.state.value.nasTranscoded)
        } finally { stop() }
    }

    @Test fun transcodesWhenMetered() {
        assumeTrue(graph.nas.signedIn)
        val track=nasTracks().first { it.durationMs>90_000 }
        val uri=runBlocking { graph.nas.streamUri(track.id.removePrefix("nas:"),true) }.toString()
        assertTrue(uri,"universal" in uri); assertTrue(uri,"MaxStreamingBitrate=320000" in uri)
        assertFalse(uri,"api_key" in uri || "Token" in uri)
        play(Track("nas-transcode-test",track.title,track.artist,track.album,uri=uri,durationMs=track.durationMs))
        try {
            waitPlaying(10_000)
            compose.runOnUiThread { graph.playback.seekPreview(60_000); graph.playback.seekCommit() }
            compose.waitUntil(10_000) { graph.playback.progress.value.positionMs>=60_000 && graph.playback.state.value.let { it.isPlaying && !it.buffering } }
        } finally { stop() }
    }

    @Test fun downloadSavesOriginal() {
        assumeTrue(graph.nas.signedIn)
        val track=nasTracks().firstOrNull { it.mime=="audio/flac" && it.offlinePath==null }
        assumeTrue("no FLAC left to download",track!=null); track!!
        val dao=graph.db.dao()
        runBlocking { graph.downloads.enqueue(listOf(track)) }
        compose.waitUntil(300_000) { runBlocking { dao.downloads().any { it.trackId==track.id && it.status in setOf(DownloadStatus.Complete.name,DownloadStatus.Failed.name) } } }
        val row=runBlocking { dao.downloads().last { it.trackId==track.id } }
        assertEquals(row.error,DownloadStatus.Complete.name,row.status)
        val file=File(runBlocking { dao.track(track.id) }!!.offlinePath!!)
        assertEquals(track.bytes,file.length())
        assertEquals("fLaC",String(file.inputStream().use { s -> ByteArray(4).also { s.read(it) } }))
    }

    @Test fun coversLoadThroughTheSignedInClient() {
        assumeTrue(graph.nas.signedIn)
        val track=nasTracks().first()
        val bytes=runBlocking { graph.nas.image(track.id.removePrefix("nas:")) }
        assertNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
        val bitmap=EmbeddedArtworkBitmapLoader(app,androidx.media3.datasource.DataSourceBitmapLoader(app),graph.nas::image).loadBitmap(Uri.parse(track.artwork)).get(20,java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(bitmap.width>0)
    }

    private class Recorder(val name: String, val opened: MutableList<String>): DataSource {
        override fun addTransferListener(transferListener: TransferListener) {}
        override fun open(dataSpec: DataSpec): Long { opened+=name; return 0 }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = androidx.media3.common.C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = null
        override fun close() {}
    }

    @Test fun nasStreamsGoThroughTheStreamCache() {
        val opened=mutableListOf<String>()
        val routed=RoutedDataSource({ Recorder("local",opened) },{ Recorder("remote",opened) })
        for(uri in listOf("jellyfin://abc?entry=e1","https://example.com/a.mp3","file:///sdcard/a.mp3")) { routed.open(DataSpec(Uri.parse(uri))); routed.close() }
        assertEquals(listOf("remote","remote","local"),opened)
    }

    @Test fun resolverReportsTheJellyfinUriInsteadOfTheAddress() {
        val asked=mutableListOf<NasStreamRef>()
        val resolver=StreamResolver({ asked+=it; Uri.parse("http://192.168.0.7:8096/Audio/${it.itemId}/stream?static=true") },{ it })
        val spec=resolver.resolveDataSpec(DataSpec.Builder().setUri("jellyfin://abc?q=original").setKey("nas:abc:v1").build())
        assertEquals("http://192.168.0.7:8096/Audio/abc/stream?static=true",spec.uri.toString())
        assertEquals("nas:abc:v1",spec.key)
        assertEquals(listOf(NasStreamRef("abc",metered=false)),asked)
        // CacheDataSource stores the URI a source reports for later opens: report jellyfin://, not the home or away address.
        assertEquals("jellyfin://abc?q=original",resolver.resolveReportedUri(spec.uri).toString())
        val other=resolver.resolveDataSpec(DataSpec(Uri.parse("https://example.com/a.mp3")))
        assertEquals("https://example.com/a.mp3",resolver.resolveReportedUri(other.uri).toString())
    }

    @Test fun qualityIsChosenOnceAndKeysTheCache() {
        val choices=NasStreamChoices()
        val spec=DataSpec.Builder().setUri("jellyfin://abc?entry=e1").setKey("nas:abc:v1").build()
        val first=nasChosen(spec,choices) { false }
        assertEquals("jellyfin://abc?q=original",first.uri.toString())
        assertEquals("nas:abc:v1:original",streamCacheKey(first))
        // Wi-Fi gave way to mobile data: a seek or retry of the same queued song keeps its stream and cache entry.
        val again=nasChosen(spec.subrange(1_000),choices) { true }
        assertEquals("nas:abc:v1:original",streamCacheKey(again))
        val next=nasChosen(DataSpec.Builder().setUri("jellyfin://abc?entry=e2").setKey("nas:abc:v1").build(),choices) { true }
        assertEquals("jellyfin://abc?q=320k",next.uri.toString())
        assertEquals("nas:abc:v1:320k",streamCacheKey(next))
        // Other streams keep Media3's default key.
        val drive=DataSpec.Builder().setUri("https://www.googleapis.com/drive/v3/files/x?alt=media").setKey("drive:x:3").build()
        assertSame(drive,nasChosen(drive,choices) { true }); assertEquals("drive:x:3",streamCacheKey(drive))
        assertEquals("https://a.example/b",streamCacheKey(DataSpec(Uri.parse("https://a.example/b"))))
    }
}
