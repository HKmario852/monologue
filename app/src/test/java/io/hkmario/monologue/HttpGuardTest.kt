package io.hkmario.monologue

import io.hkmario.monologue.cloud.CleartextGuard
import io.hkmario.monologue.cloud.httpClient
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.UnknownServiceException
import java.util.concurrent.TimeUnit

class HttpGuardTest {
    @Test fun onlyHttpKtBuildsClients() {
        val root = File("src/main/java")
        assertTrue("expected ${root.absolutePath} to exist", root.isDirectory)
        val offenders = root.walkTopDown().filter { it.isFile && it.extension=="kt" && it.name!="Http.kt" }
            .filter { f -> f.readText().let { "OkHttpClient.Builder()" in it || "OkHttpClient()" in it } }
            .map { it.name }.sorted().toList()
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun guardIsANetworkInterceptorSoRedirectsAreChecked() {
        val client = httpClient().build()
        assertTrue(CleartextGuard in client.networkInterceptors)
        assertFalse(CleartextGuard in client.interceptors)
    }

    private class FakeChain(private val req: Request): Interceptor.Chain {
        var proceeded = false
        override fun request() = req
        override fun proceed(request: Request): Response { proceeded = true; return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").build() }
        override fun connection(): Connection? = null
        override fun call(): Call = throw UnsupportedOperationException()
        override fun connectTimeoutMillis() = 0
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit) = this
        override fun readTimeoutMillis() = 0
        override fun withReadTimeout(timeout: Int, unit: TimeUnit) = this
        override fun writeTimeoutMillis() = 0
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit) = this
    }

    @Test fun guardRefusesCleartextButPassesHttps() {
        val http = FakeChain(Request.Builder().url("http://example.com/").build())
        assertThrows(UnknownServiceException::class.java) { CleartextGuard.intercept(http) }
        assertFalse(http.proceeded)
        val https = FakeChain(Request.Builder().url("https://example.com/").build())
        assertEquals(200, CleartextGuard.intercept(https).code)
        assertTrue(https.proceeded)
    }
}
