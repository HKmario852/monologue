package io.hkmario.monologue.cloud

import android.content.Context
import android.net.Network
import android.net.Uri
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import io.hkmario.monologue.BuildConfig
import io.hkmario.monologue.data.MusicDao
import io.hkmario.monologue.data.SecretStore
import io.hkmario.monologue.data.SettingsRepository
import io.hkmario.monologue.data.row
import io.hkmario.monologue.domain.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

class NasSignInNeeded: IOException("需要重新登入 NAS")
class NasUnreachable(cause: Throwable? = null): IOException("連唔到 NAS",cause)

/** Device name for the Authorization header: printable ASCII only (OkHttp rejects anything else), without the quote and backslash that would break the header. */
internal fun nasDeviceName(model: String?): String = model.orEmpty().filter { it in ' '..'~' && it!='"' && it!='\\' }.trim().ifEmpty { "Android" }
private fun JSONObject.text(key: String): String? = if(has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null
private fun mimeOf(container: String?): String = container.orEmpty().lowercase().split(',').firstNotNullOfOrNull { when(it.trim()) {
    "flac" -> "audio/flac"; "mp3" -> "audio/mpeg"; "m4a","mp4","alac" -> "audio/mp4"; "aac" -> "audio/aac"; "ogg","oga" -> "audio/ogg"; "opus" -> "audio/opus"; "wav" -> "audio/wav"; "wma","asf" -> "audio/x-ms-wma"; else -> null } } ?: "audio/mpeg"

/** Maps one Jellyfin Audio item to a [Track]; favorite and download state come from [old]. */
internal fun jellyfinTrack(item: JSONObject, libraryId: String, old: Track?): NasItem {
    val id=item.getString("Id")
    val source=item.optJSONArray("MediaSources")?.optJSONObject(0)
    val artist=item.text("AlbumArtist") ?: item.optJSONArray("Artists")?.let { a -> (0 until a.length()).firstNotNullOfOrNull { a.optString(it).takeIf { s -> s.isNotBlank() } } } ?: "未知歌手"
    val track=Track("nas:$id",item.text("Name") ?: id,artist,item.text("Album") ?: "未知專輯","nas:$libraryId","jellyfin://$id",item.optLong("RunTimeTicks")/10_000,"jellyfin://$id/image",Source.Nas,old?.favorite ?: false,old?.offlinePath,item.text("Etag"),old?.downloadedVersion,source?.optLong("Size") ?: 0,null,mimeOf(item.text("Container") ?: source?.text("Container")),driveTimeMs(item.text("DateCreated")).takeIf { it>0 } ?: old?.addedMs ?: 0)
    val ids=item.optJSONObject("ProviderIds")
    return NasItem(track,nasRecordingId(recording=ids?.text("MusicBrainzRecording"),track=ids?.text("MusicBrainzTrack")))
}

/** Marks a sign-in request: it carries the Jellyfin header without a token, whatever server it goes to. */
internal object NoToken
/** "scheme://host:port" of a NAS address or request, the key [NasServerBinding] knows addresses by. */
internal fun nasOrigin(url: HttpUrl): String = "${url.scheme}://${url.host}:${url.port}"
internal fun nasOrigin(address: String): String = nasOrigin(address.toHttpUrl())
/** The token for [request]: none for a sign-in, and none for an address not probed as the token's server ([bound]). */
internal fun nasTokenFor(request: Request, token: String?, bound: (String) -> Boolean): String? =
    token?.takeIf { request.tag(NoToken::class.java)==null && bound(nasOrigin(request.url)) }

/**
 * Adds the Jellyfin header to requests for the NAS hosts only, with a 5 s connect timeout so a dead home or away
 * address fails in seconds rather than the client's usual 20. A NAS request that fails (not one cancelled, as when a
 * song is skipped) calls [unreachable], so the next request probes the addresses again instead of trusting this one.
 * With [signInNeeded] (the player's streams), a 401 calls it and fails as [NasSignInNeeded], so playback says to
 * sign in again rather than showing a bare HTTP error; other callers word a 401 themselves.
 */
internal fun nasInterceptor(authorization: (Request) -> String, signInNeeded: (() -> Unit)? = null, unreachable: () -> Unit) = Interceptor { chain ->
    val request=chain.request()
    if(request.url.host !in NasHosts.hosts) return@Interceptor chain.proceed(request)
    val response=try { chain.withConnectTimeout(5,TimeUnit.SECONDS).proceed(request.newBuilder().header("Authorization",authorization(request)).build()) }
    catch(e: IOException) { if(!chain.call().isCanceled()) unreachable(); throw e }
    if(response.code==401 && signInNeeded!=null) { response.body?.close(); signInNeeded(); throw NasSignInNeeded() }
    response
}

class JellyfinClient(private val context: Context, private val dao: MusicDao, private val secrets: SecretStore, private val settings: SettingsRepository) {
    private val json="application/json".toMediaType()
    private val prefs=context.getSharedPreferences("nas-library",Context.MODE_PRIVATE)
    private val device=nasDeviceName(android.os.Build.MODEL)
    @Volatile private var token: String? = null
    @Volatile private var user: String? = null   // "<userId>|<name>"
    private val loaded by lazy { token=secrets.get("jellyfin-token"); user=secrets.get("jellyfin-user"); true }
    private val deviceId by lazy { secrets.get("jellyfin-device") ?: UUID.randomUUID().toString().also { secrets.put("jellyfin-device",it) } }
    @Volatile private var lastWorking: String? = null
    @Volatile private var quickSecret: String? = null
    val signedIn: Boolean get() { loaded; return token!=null }
    val userName: String? get() { loaded; return user?.substringAfter('|')?.takeIf { it.isNotBlank() } }
    private val userId: String get() { loaded; return user?.substringBefore('|') ?: throw NasSignInNeeded() }
    /** Track IDs shown in 媒體庫 after preferMain, remembered so they appear before the NAS is reached on the next launch. */
    @Volatile var libraryIds: Set<String> = prefs.getStringSet("ids",emptySet())!!.toSet(); private set
    fun saveLibrary(ids: Set<String>) { libraryIds=ids; prefs.edit().putStringSet("ids",ids).apply() }
    private val reach=NasReach(System::currentTimeMillis)
    /** The server the token belongs to; kept with the credentials (no-backup storage), so a backup can't carry or change it. */
    private val binding by lazy { NasServerBinding(secrets.get("jellyfin-server")) { secrets.put("jellyfin-server",it) } }
    private fun authorization(request: Request): String { loaded; return jellyfinAuthorization(device,deviceId,BuildConfig.VERSION_NAME,nasTokenFor(request,token,binding::mayCarryToken)) }
    /** On the player's streaming client: a stream that fails makes the next request probe again, and a 401 (the server, already matched by its Id, refused the token) signs out like a refused call. */
    val authInterceptor=nasInterceptor(::authorization,signInNeeded={ dropToken() }) { reach.forget() }
    private val plain=httpClient().connectTimeout(20,TimeUnit.SECONDS).readTimeout(60,TimeUnit.SECONDS).addInterceptor(nasInterceptor(::authorization) { reach.forget() }).build()
    /** No auth interceptor: /System/Info/Public needs no token, and a probe must never carry it. */
    private val probe=httpClient().connectTimeout(2,TimeUnit.SECONDS).callTimeout(2,TimeUnit.SECONDS).build()
    init { CoroutineScope(SupervisorJob()+Dispatchers.IO).launch { runCatching { refreshHosts() } } }
    private fun hostOf(address: String) = runCatching { java.net.URI(address).host }.getOrNull()
    /** Saved addresses are re-checked on every read, so an imported setting can't enable plain http to a public host. */
    private suspend fun addresses(): Pair<String?,String?> = settings.snapshot().let { s -> validNasAddress(s.text("nasHome")) to validNasAddress(s.text("nasAway")) }
    internal suspend fun refreshHosts(): Pair<String?,String?> = addresses().also { (h,a) -> NasHosts.hosts=listOfNotNull(h,a).mapNotNull(::hostOf).toSet() }
    private fun checked(address: String, what: String): String {
        val n=normalizeNasAddress(address) ?: throw IllegalArgumentException("$what NAS 地址不正確")
        return validNasAddress(n) ?: throw IllegalArgumentException("只可以用 http 連接私人網絡或 Tailscale 嘅 NAS；其他地址請用 https")
    }
    suspend fun setAddresses(home: String, away: String?) {
        val h=checked(home,"家中"); val a=away?.takeIf { it.isNotBlank() }?.let { checked(it,"外出") }
        settings.set("nasHome",h); settings.set("nasAway",a.orEmpty())
        reach.reset(); refreshHosts()
    }
    private inline fun <T> parsed(block: () -> T): T = try { block() } catch(e: org.json.JSONException) { throw IOException("NAS 回應格式不正確",e) }
    /** Runs a request on the IO dispatcher. 401 on a normal call drops only the token ([auth]=true: the caller words it, token kept); 403 is a plain failure; network errors become [NasUnreachable]. */
    private suspend fun <T> send(request: Request, auth: Boolean = false, use: (Response) -> T): T = withContext(Dispatchers.IO) {
        try { plain.newCall(request).execute().use { r -> if(!r.isSuccessful) throw failure(r.code,auth); if(!auth) binding.worked(nasOrigin(request.url)); parsed { use(r) } } }
        catch(e: IOException) { if(e is HttpFailure || e is NasSignInNeeded || e.cause is org.json.JSONException) throw e; reach.forget(); throw NasUnreachable(e) }
    }
    private fun failure(code: Int, auth: Boolean = false): IOException = if(nasFailure(code)==NasFailure.SignIn) { if(!auth) dropToken(); NasSignInNeeded() } else HttpFailure(code)
    /** Jellyfin refused the token: forget it (the account and server stay, so the page asks to sign in again). */
    private fun dropToken() { token=null; secrets.put("jellyfin-token",null) }
    private fun Request.Builder.signIn(auth: Boolean) = apply { if(auth) tag(NoToken::class.java,NoToken) }
    private suspend fun get(base: String, path: String, params: Map<String,String> = emptyMap(), auth: Boolean = false): JSONObject = send(Request.Builder().url("$base/$path".toHttpUrl().newBuilder().apply { params.forEach { (k,v) -> addQueryParameter(k,v) } }.build()).signIn(auth).build(),auth) { JSONObject(it.body?.string() ?: "{}") }
    private suspend fun post(base: String, path: String, body: JSONObject?, auth: Boolean = false): JSONObject = send(Request.Builder().url("$base/$path").post((body?.toString() ?: "{}").toRequestBody(json)).signIn(auth).build(),auth) { JSONObject(it.body?.string().orEmpty().ifBlank { "{}" }) }
    /**
     * The address to use: the remembered one for 60 s, else the first that answers /System/Info/Public within 2 s as the
     * server the token belongs to (any server while signed out; see [NasServerBinding]). Another server counts as
     * unreachable: no token goes there, and nothing signs out. After all fail, calls fail fast for 30 s. A [network]
     * always probes, on that network.
     */
    suspend fun baseUrl(network: Network? = null): String {
        if(network==null) { reach.trusted()?.let { return it }; if(reach.isDown()) throw NasUnreachable() }
        val (home,away)=refreshHosts(); val client=network?.let(probe::on) ?: probe
        for(address in nasAddressOrder(home,away,reach.lastWorking)) {
            // null: no answer; "": answered without an Id.
            val found=withContext(Dispatchers.IO) { runCatching { client.newCall(Request.Builder().url("$address/System/Info/Public").build()).execute().use { r ->
                if(!r.isSuccessful) null else runCatching { JSONObject(r.body?.string().orEmpty()).text("Id") }.getOrNull().orEmpty()
            } }.getOrNull() }
            if(found!=null && binding.probed(nasOrigin(address),found.ifEmpty { null },signedIn)) { reach.worked(address); return address }
        }
        if(network==null) reach.allFailed()
        throw NasUnreachable()
    }
    /** For a request the user made (重試, playing a song): the next call probes the NAS now, even inside the fail-fast window. Automatic loads (covers, opening the page) keep failing fast. */
    fun retry() = reach.retry()
    /** Sign-in answers 401 for a wrong password, which is not "sign in again" and must not clear a valid token. */
    private suspend fun authenticate(path: String, body: JSONObject, quickConnect: Boolean) {
        val base=baseUrl()
        val result=try { post(base,path,body,auth=true) } catch(e: NasSignInNeeded) { throw IOException(nasSignInRefused(quickConnect)) }
        parsed {
            val t=result.getString("AccessToken"); val u=result.getJSONObject("User"); val info="${u.getString("Id")}|${u.optString("Name")}"
            // The token belongs to the server that issued it: bind first, so it never goes anywhere else.
            binding.signedIn(nasOrigin(base),result.text("ServerId"))
            token=t; user=info; secrets.put("jellyfin-token",t); secrets.put("jellyfin-user",info)
        }
    }
    suspend fun signIn(user: String, password: String) = authenticate("Users/AuthenticateByName",JSONObject().put("Username",user).put("Pw",password),quickConnect=false)
    suspend fun quickConnectStart(): String {
        val r=try { post(baseUrl(),"QuickConnect/Initiate",null,auth=true) } catch(e: NasSignInNeeded) { throw IOException("無法開始 Quick Connect：請確認 Jellyfin 已啟用 Quick Connect") }
        return parsed { quickSecret=r.getString("Secret"); r.getString("Code") }
    }
    /** One check: true once the code was approved in Jellyfin and the sign-in completed; call again while it returns false. */
    suspend fun quickConnectFinish(): Boolean {
        val secret=quickSecret ?: throw IOException("請先開始 Quick Connect")
        val state=try { get(baseUrl(),"QuickConnect/Connect",mapOf("secret" to secret),auth=true) } catch(e: NasSignInNeeded) { throw IOException(nasSignInRefused(quickConnect=true)) }
        if(!state.optBoolean("Authenticated")) return false
        authenticate("Users/AuthenticateWithQuickConnect",JSONObject().put("Secret",secret),quickConnect=true); quickSecret=null; return true
    }
    /** Clears the credentials only; the index and downloads stay. */
    fun signOut() { token=null; user=null; quickSecret=null; secrets.put("jellyfin-token",null); secrets.put("jellyfin-user",null); binding.signedOut() }
    suspend fun libraries(): List<NasLibrary> {
        val items=get(baseUrl(),"UserViews",mapOf("userId" to userId)).optJSONArray("Items") ?: return emptyList()
        return parsed { (0 until items.length()).map { items.getJSONObject(it) }.filter { it.optString("CollectionType")=="music" }.map { NasLibrary(it.getString("Id"),it.optString("Name")) } }
    }
    private suspend fun items(base: String, library: String, old: Map<String,Track>): List<NasItem> {
        val out=mutableListOf<NasItem>(); var start=0
        while(true) {
            val page=get(base,"Items",mapOf("ParentId" to library,"Recursive" to "true","IncludeItemTypes" to "Audio","Fields" to "ProviderIds,Etag,DateCreated,MediaSources,ParentId","StartIndex" to "$start","Limit" to "500","userId" to userId))
            val list=page.optJSONArray("Items") ?: break
            parsed { for(i in 0 until list.length()) { val o=list.getJSONObject(i); out+=jellyfinTrack(o,library,old["nas:${o.getString("Id")}"]) } }
            start+=list.length()
            if(list.length()==0 || start>=page.optInt("TotalRecordCount",start)) break
        }
        return out
    }
    /**
     * Re-reads the chosen libraries, replaces the NAS index and returns how many tracks are visible. Nothing changes if
     * any request fails. Favourites, songs in a playlist and downloads are never removed. A chosen library that lists
     * nothing although it had songs (see [nasHeldLibraries]) keeps its songs, and 單曲 keeps showing what it showed.
     */
    suspend fun sync(roles: NasRoles): Int {
        if(roles.main==null && roles.fallback==null) return 0
        val base=baseUrl()
        val old=dao.tracks().filter { it.source==Source.Nas.name }.associate { it.id to it.model() }
        val main=roles.main?.let { items(base,it,old) }.orEmpty(); val fallback=roles.fallback?.let { items(base,it,old) }.orEmpty()
        val held=nasHeldLibraries(listOfNotNull(roles.main?.let { it to main.size },roles.fallback?.let { it to fallback.size }).toMap(),old.values.map { it.folder })
        val generation=System.currentTimeMillis()
        // Re-read right before writing: a favourite or download finished during the sync must survive.
        val latest=dao.tracks().filter { it.source==Source.Nas.name }.associateBy { it.id }
        dao.putTracks((main+fallback).distinctBy { it.track.id }.map { n -> keepNasLocalState(n.track,latest[n.track.id]?.model()).row(generation) })
        dao.finishNasSync(generation,held.map { "nas:$it" })
        if(held.isNotEmpty()) return libraryIds.size
        val visible=preferMain(main,fallback).map { it.id }.toSet()
        saveLibrary(visible); return visible.size
    }
    suspend fun streamUri(itemId: String, metered: Boolean): Uri { if(!signedIn) throw NasSignInNeeded(); val base=baseUrl(); return Uri.parse("$base/"+nasStreamPath(itemId,metered,userId,deviceId)) }
    /** The cover of [itemId] (jellyfin://<id>/image), at most 600 px wide. */
    suspend fun image(itemId: String): ByteArray = send(Request.Builder().url("${baseUrl()}/"+nasImagePath(itemId)).build()) { it.body?.bytes() ?: ByteArray(0) }
    suspend fun version(trackId: String): String {
        val id=trackId.removePrefix("nas:")
        return parsed { get(baseUrl(),"Items",mapOf("Ids" to id,"Fields" to "Etag","userId" to userId)).optJSONArray("Items")?.optJSONObject(0)?.text("Etag") } ?: throw HttpFailure(404)
    }
    /** Opens the original file, kept on [network] when given (the download worker's Wi-Fi). */
    suspend fun download(trackId: String, network: Network? = null): Response = withContext(Dispatchers.IO) {
        val id=trackId.removePrefix("nas:"); val request=Request.Builder().url("${baseUrl(network)}/Items/$id/Download").build()
        val response=try { (network?.let(plain::on) ?: plain).newCall(request).execute() } catch(e: IOException) { throw NasUnreachable(e) }
        if(!response.isSuccessful) { val code=response.code; response.close(); throw failure(code) }
        response
    }
}
