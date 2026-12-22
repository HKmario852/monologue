package io.hkmario.monologue.cloud

import io.hkmario.monologue.domain.cleartextAllowed
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.net.UnknownServiceException

/** Hosts (home and away NAS addresses) that may be reached over plain http; set by the NAS settings. */
object NasHosts { @Volatile var hosts: Set<String> = emptySet() }

internal object CleartextGuard: Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        if(!cleartextAllowed(url.scheme, url.host, NasHosts.hosts)) throw UnknownServiceException("只可以經 http 連接已設定的 NAS")
        return chain.proceed(chain.request())
    }
}

/** The only place an OkHttp client is built. The manifest allows cleartext, so this guard is what limits plain http to the NAS. */
fun httpClient(): OkHttpClient.Builder = OkHttpClient.Builder().addNetworkInterceptor(CleartextGuard)
