package io.hkmario.monologue

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.hkmario.monologue.cloud.NasUnreachable
import io.hkmario.monologue.cloud.httpClient
import io.hkmario.monologue.domain.*
import io.hkmario.monologue.ui.AppViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.json.JSONObject
import org.junit.runner.RunWith

/** What the app knows about whether the NAS can be reached: from the player, and after an explicit retry. */
@RunWith(AndroidJUnit4::class)
class NasReachDeviceTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val app get()=instrumentation.targetContext.applicationContext as MonologueApp
    private val graph get()=app.graph

    private fun waitFor(what: String, ms: Long = 5_000, check: () -> Boolean) {
        val end=System.currentTimeMillis()+ms
        while(!check()) { assertTrue(what,System.currentTimeMillis()<end); Thread.sleep(50) }
    }

    @Test fun aSongThatCannotReachTheNasMarksTheNasUnreachable() {
        val store=ViewModelStore(); lateinit var vm: AppViewModel
        instrumentation.runOnMainSync { vm=ViewModelProvider(store,ViewModelProvider.AndroidViewModelFactory.getInstance(app))[AppViewModel::class.java] }
        val before=graph.playback.state.value
        try {
            waitFor("NAS starts reachable") { vm.state.value.nas.reachable }
            // The player reports a NAS stream that failed as unreachable (see PlaybackRepository.onPlayerError).
            graph.playback.state.value=before.copy(phase=Phase.Error,error="播放失敗：連唔到 NAS",nasFailure=NasFailure.Unreachable)
            waitFor("rows show 連唔到 NAS") { !vm.state.value.nas.reachable }
        } finally { graph.playback.state.value=before; instrumentation.runOnMainSync { store.clear() } }
    }

    /** Live: needs the device signed in. The token is bound to the server that answers /System/Info/Public at the NAS address. */
    @Test fun theTokenIsBoundToTheSignedInServer() = runBlocking {
        assumeTrue(graph.nas.signedIn)
        // An authenticated call: an install signed in before server Ids were saved adopts its server here, still signed in.
        graph.nas.libraries()
        assertTrue(graph.nas.signedIn)
        val base=graph.nas.baseUrl()
        val id=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { httpClient().build().newCall(okhttp3.Request.Builder().url("$base/System/Info/Public").build()).execute().use { JSONObject(it.body!!.string()).getString("Id") } }
        assertEquals(id,graph.secrets.get("jellyfin-server"))
    }

    /** Live: needs the device signed in to the NAS. Points the home address at a dead private address, then back. */
    @Test fun anExplicitRetryProbesAgainInsideTheFailFastWindow() = runBlocking {
        assumeTrue(graph.nas.signedIn)
        val saved=graph.settings.snapshot(); val home=saved.text("nasHome"); val away=saved.text("nasAway")
        try {
            graph.nas.setAddresses("http://10.255.255.1:8096",null)
            assertTrue(runCatching { graph.nas.baseUrl() }.exceptionOrNull() is NasUnreachable)
            // The NAS comes back (the real address again, without setAddresses, which would reset everything).
            graph.settings.set("nasHome",home); graph.settings.set("nasAway",away); graph.nas.refreshHosts()
            val started=System.currentTimeMillis()
            assertTrue("fails fast for 30 s",runCatching { graph.nas.baseUrl() }.exceptionOrNull() is NasUnreachable)
            assertTrue(System.currentTimeMillis()-started<500)
            graph.nas.retry()
            assertTrue(graph.nas.baseUrl()==validNasAddress(home) || graph.nas.baseUrl()==validNasAddress(away))
        } finally { graph.nas.setAddresses(home,away.ifBlank { null }) }
    }
}
