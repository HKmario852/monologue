package io.hkmario.monologue

import io.hkmario.monologue.cloud.NasHosts
import io.hkmario.monologue.cloud.NasSignInNeeded
import io.hkmario.monologue.cloud.httpClient
import io.hkmario.monologue.cloud.NoToken
import io.hkmario.monologue.cloud.nasInterceptor
import io.hkmario.monologue.cloud.nasOrigin
import io.hkmario.monologue.cloud.nasTokenFor
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

/** NAS requests carry the Jellyfin header, give up connecting quickly, and a failure makes the next request probe again. */
class NasInterceptorTest {
    private class Chain(private val req: Request, private val fail: Boolean, private val call: Call = httpClient().build().newCall(req), private val code: Int = 200): Interceptor.Chain {
        var sent: Request? = null
        var connectMs = 20_000
        override fun request() = req
        override fun proceed(request: Request): Response {
            sent = request
            if(fail) throw IOException("connect timed out")
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("OK").build()
        }
        override fun connection(): Connection? = null
        override fun call(): Call = call
        override fun connectTimeoutMillis() = connectMs
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit) = also { connectMs = unit.toMillis(timeout.toLong()).toInt() }
        override fun readTimeoutMillis() = 0
        override fun withReadTimeout(timeout: Int, unit: TimeUnit) = this
        override fun writeTimeoutMillis() = 0
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit) = this
    }
    private var forgotten = 0
    private val interceptor = nasInterceptor({ "MediaBrowser Token=\"t\"" }) { forgotten++ }
    @After fun clear() { NasHosts.hosts = emptySet() }

    @Test fun aFailedNasRequestForgetsTheAddress() {
        NasHosts.hosts = setOf("192.168.0.7")
        val chain = Chain(Request.Builder().url("http://192.168.0.7:8096/Audio/abc/stream?static=true").build(), fail = true)
        assertThrows(IOException::class.java) { interceptor.intercept(chain) }
        assertEquals(1, forgotten)
        assertTrue(chain.connectMs <= 5_000)
    }

    @Test fun aNasRequestCarriesTheHeaderAndAShortConnectTimeout() {
        NasHosts.hosts = setOf("192.168.0.7")
        val chain = Chain(Request.Builder().url("http://192.168.0.7:8096/Items/abc/Images/Primary?maxWidth=600").build(), fail = false)
        assertEquals(200, interceptor.intercept(chain).code)
        assertEquals("MediaBrowser Token=\"t\"", chain.sent!!.header("Authorization"))
        assertTrue(chain.connectMs <= 5_000)
        assertEquals(0, forgotten)
    }

    @Test fun theTokenGoesOnlyToABoundAddressAndNeverToSignIn() {
        val asked = mutableListOf<String>()
        val bound = { origin: String -> asked += origin; origin=="http://192.168.0.7:8096" }
        val stream = Request.Builder().url("http://192.168.0.7:8096/Audio/abc/stream?static=true").build()
        assertEquals("t", nasTokenFor(stream, "t", bound))
        assertNull(nasTokenFor(Request.Builder().url("http://192.168.0.8:8096/Items").build(), "t", bound))
        assertNull(nasTokenFor(stream, null, bound))
        // Signing in never sends the token of the server signed in to before.
        assertNull(nasTokenFor(stream.newBuilder().url("http://192.168.0.7:8096/Users/AuthenticateByName").tag(NoToken::class.java, NoToken).build(), "t", bound))
        assertEquals("https://nas.tail1234.ts.net:443", nasOrigin("https://nas.tail1234.ts.net"))
        assertEquals("http://192.168.0.7:8096", nasOrigin("http://192.168.0.7:8096"))
    }

    @Test fun aStreamRefusedWithA401AsksToSignInAgain() {
        NasHosts.hosts = setOf("192.168.0.7")
        var refused = 0
        val player = nasInterceptor({ "MediaBrowser Token=\"t\"" }, signInNeeded = { refused++ }) { forgotten++ }
        val stream = Request.Builder().url("http://192.168.0.7:8096/Audio/abc/stream?static=true").build()
        assertThrows(NasSignInNeeded::class.java) { player.intercept(Chain(stream, fail = false, code = 401)) }
        assertEquals(1, refused); assertEquals(0, forgotten)
        // Calls that word a 401 themselves (sign-in, sync) get the response as it is.
        assertEquals(401, interceptor.intercept(Chain(stream, fail = false, code = 401)).code)
        assertEquals(200, player.intercept(Chain(stream, fail = false)).code); assertEquals(1, refused)
    }

    @Test fun otherHostsAndCancelledCallsLeaveTheAddressAlone() {
        NasHosts.hosts = setOf("192.168.0.7")
        val other = Chain(Request.Builder().url("https://www.googleapis.com/drive/v3/files/x?alt=media").build(), fail = true)
        assertThrows(IOException::class.java) { interceptor.intercept(other) }
        assertNull(other.sent!!.header("Authorization")); assertEquals(20_000, other.connectMs)
        // Skipping a song cancels its request: that says nothing about the NAS.
        val request = Request.Builder().url("http://192.168.0.7:8096/Audio/abc/stream?static=true").build()
        val call = httpClient().build().newCall(request).also { it.cancel() }
        assertThrows(IOException::class.java) { interceptor.intercept(Chain(request, fail = true, call = call)) }
        assertEquals(0, forgotten)
    }
}
