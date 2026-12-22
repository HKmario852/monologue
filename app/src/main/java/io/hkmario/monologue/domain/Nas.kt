package io.hkmario.monologue.domain

import java.net.URI
import java.util.Locale

data class NasLibrary(val id: String, val name: String)
data class NasRoles(val main: String?, val fallback: String?)
/** A listed audio item before pairing; recordingId = ProviderIds MusicBrainzTrack/MusicBrainzRecording, null if absent. */
data class NasItem(val track: Track, val recordingId: String?)
enum class NasFailure { SignIn, Unreachable, Server }
const val NAS_TRANSCODE_BPS = 320_000
/** Saved as nasFallback when the user chose 不用 (blank means "not chosen yet": use the name default). */
const val NAS_NO_FALLBACK = "-"
private const val NAS_MAIN_NAME = "音樂"
private const val NAS_FALLBACK_NAME = "音樂（MP3）"

/** "scheme://host[:port]" with lower-case scheme and host and no path; null if unparsable. */
fun normalizeNasAddress(input: String): String? {
    val text = input.trim().ifEmpty { return null }
    val uri = runCatching { URI(if("://" in text) text else "http://$text") }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT)?.takeIf { it=="http" || it=="https" } ?: return null
    val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { Regex("[a-z0-9.-]+").matches(it) } ?: return null
    return "$scheme://$host" + if(uri.port>=0) ":${uri.port}" else ""
}

fun isPrivateNasHost(host: String): Boolean {
    val h = host.lowercase(Locale.ROOT)
    if(h.endsWith(".ts.net")) return true
    val p = h.split('.').map { it.takeIf { s -> s.isNotEmpty() && s.all { c -> c in '0'..'9' } && (s.length==1 || s[0]!='0') }?.toIntOrNull() }
    if(p.size!=4 || p.any { it==null || it>255 }) return false
    val a = p[0]!!; val b = p[1]!!
    return a==10 || a==172 && b in 16..31 || a==192 && b==168 || a==100 && b in 64..127 // 100.64.0.0/10 (Tailscale)
}

fun cleartextAllowed(scheme: String, host: String, nasHosts: Set<String>): Boolean = when(scheme.lowercase(Locale.ROOT)) {
    "https" -> true
    "http" -> host.lowercase(Locale.ROOT).let { h -> nasHosts.any { it.lowercase(Locale.ROOT)==h } && isPrivateNasHost(h) }
    else -> false
}

fun nasAddressOrder(home: String?, away: String?, lastWorking: String?): List<String> =
    listOfNotNull(lastWorking?.takeIf { it==home || it==away }, home, away).distinct()

fun chooseNasRoles(libraries: List<NasLibrary>, savedMain: String?, savedFallback: String?): NasRoles {
    val ids = libraries.map { it.id }.toSet()
    val main = savedMain?.takeIf { it in ids } ?: libraries.firstOrNull { it.name==NAS_MAIN_NAME }?.id ?: libraries.singleOrNull()?.id
    // NAS_NO_FALLBACK is the user's explicit "不用": no fallback, and no name default either.
    val fallback = if(savedFallback==NAS_NO_FALLBACK) null else (savedFallback?.takeIf { it in ids } ?: libraries.firstOrNull { it.name==NAS_FALLBACK_NAME }?.id)?.takeIf { it!=main }
    return NasRoles(main, fallback)
}

private fun nasKey(t: Track) = normalize(t.title) + "\u0000" + normalize(t.artist)

/** The id two copies of one recording share: MusicBrainz's recording id, else its release track id (which differs between a single and an album). */
fun nasRecordingId(recording: String?, track: String?): String? = recording ?: track

/**
 * All main items, plus fallback items not paired with one: the same recording id, or else the same normalized title
 * and artist. Differing ids don't block a name match: the ids may be release track ids, which differ between copies
 * of one recording on a single and an album.
 */
fun preferMain(main: List<NasItem>, fallback: List<NasItem>): List<Track> {
    val recordings = main.mapNotNull { it.recordingId }.toSet()
    val keys = main.map { nasKey(it.track) }.toSet()
    return main.map { it.track } + fallback.filterNot { f -> f.recordingId in recordings || nasKey(f.track) in keys }.map { it.track }
}

/**
 * Chosen libraries (id to how many songs they just listed) that answered with nothing although the index has songs
 * from them ([oldFolders]: the folder of every NAS row): a NAS volume not mounted yet after a reboot, or a library
 * being rebuilt, not an emptied library. A sync keeps their songs as they are.
 */
fun nasHeldLibraries(listed: Map<String, Int>, oldFolders: Collection<String>): Set<String> =
    listed.filter { (id, count) -> count==0 && "nas:$id" in oldFolders }.keys

/**
 * A song as the NAS just listed it, with what only this phone knows from [saved] (its row before the sync): favourite,
 * download, and the downloaded file's own cover, so a downloaded song keeps its cover while the NAS is unreachable.
 */
fun keepNasLocalState(fresh: Track, saved: Track?): Track {
    saved ?: return fresh
    val ownCover = saved.artwork?.takeIf { saved.offlinePath!=null && !it.startsWith("jellyfin://") }
    return fresh.copy(favorite = saved.favorite, offlinePath = saved.offlinePath, downloadedVersion = saved.downloadedVersion, artwork = ownCover ?: fresh.artwork)
}

/** The library the NAS page shows: the one opened, while it still exists (or before the list has loaded). */
val NasLibraryUiState.shownLibrary: String? get() = open?.takeIf { id -> libraries.any { it.id==id } || libraries.isEmpty() }
/** The songs the NAS page lists: the open library's, or else what 單曲 shows plus downloads (no hidden duplicates). 下載未儲存的 N 首 counts and queues these. */
fun NasLibraryUiState.songsInScope(): List<Track> = shownLibrary.let { open -> if(open==null) tracks.filter { it.id in visible || it.offlinePath!=null } else tracks.filter { it.folder=="nas:$open" } }

/** What a refused sign-in (401) says: a wrong account or password, or a Quick Connect code that wasn't approved or has expired. */
fun nasSignInRefused(quickConnect: Boolean): String = if(quickConnect) "Quick Connect 未獲批准或已過期，請再試一次" else "帳戶或密碼不正確"

private fun encoded(value: Any) = java.net.URLEncoder.encode(value.toString(), "UTF-8")
private fun query(vararg params: Pair<String, Any>) = params.joinToString("&") { (k, v) -> "$k=" + encoded(v) }

/** Path and query (no leading slash, no token) of the original, or of a 320 kbps transcode on a metered network; values are percent-encoded ("|" as %7C). */
fun nasStreamPath(itemId: String, metered: Boolean, userId: String, deviceId: String): String = "Audio/${encoded(itemId)}/" +
    if(metered) "universal?" + query("UserId" to userId, "DeviceId" to deviceId, "Container" to "mp3,aac,m4a|aac", "TranscodingContainer" to "mp3", "TranscodingProtocol" to "http", "AudioCodec" to "mp3", "MaxStreamingBitrate" to NAS_TRANSCODE_BPS)
    else "stream?" + query("static" to "true", "DeviceId" to deviceId)

/** Cache key of one quality of one version of a song: [trackKey] is the song's own key ("nas:<itemId>:<Etag>"). */
fun nasCacheKey(trackKey: String, metered: Boolean): String = "$trackKey:" + if(metered) "320k" else "original"

/**
 * A jellyfin://<itemId> stream: queued as `?entry=<queue entry>`, then marked `?q=320k` or `?q=original` when the
 * player opens it. The cache key and the URL are both read from that one mark, so a network change between the two
 * can never file a transcode under the original's key. [metered] is null until the quality is chosen.
 */
data class NasStreamRef(val itemId: String, val entry: String? = null, val metered: Boolean? = null) {
    override fun toString() = "jellyfin://$itemId" + listOfNotNull(entry?.let { "entry=$it" }, metered?.let { "q=" + if(it) "320k" else "original" }).joinToString("&").let { if(it.isEmpty()) "" else "?$it" }
}
fun nasStreamRef(uri: String): NasStreamRef? {
    if(!uri.startsWith("jellyfin://")) return null
    val rest = uri.removePrefix("jellyfin://"); val id = rest.substringBefore('?')
    if(id.isEmpty() || '/' in id || '#' in id) return null
    val q = rest.substringAfter('?', "").split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    return NasStreamRef(id, q["entry"], when(q["q"]) { "320k" -> true; "original" -> false; else -> null })
}
/** The cache key of a marked NAS stream (null for anything else): [trackKey] plus the marked quality. */
fun nasStreamKey(uri: String, trackKey: String?): String? = nasStreamRef(uri)?.let { r -> r.metered?.let { nasCacheKey(trackKey ?: "nas:${r.itemId}", it) } }
/** Cache keys to protect while a song with [key] (its MediaItem cache key) plays: a NAS song is stored under one key per quality. */
fun cacheKeysToPin(key: String?): Set<String> = when { key==null -> emptySet(); key.startsWith("nas:") -> setOf(nasCacheKey(key, true), nasCacheKey(key, false)); else -> setOf(key) }
/** The item of a cover URI "jellyfin://<itemId>/image", or null. */
fun nasImageId(uri: String): String? = uri.takeIf { it.startsWith("jellyfin://") && it.endsWith("/image") }?.removePrefix("jellyfin://")?.removeSuffix("/image")?.takeIf { it.isNotEmpty() && '/' !in it && '?' !in it }
fun nasImagePath(itemId: String): String = "Items/${encoded(itemId)}/Images/Primary?maxWidth=600"

/**
 * The quality each queued song streams at (true: 320k transcode), chosen the first time it opens and kept while it
 * plays, so a seek or a retry after Wi-Fi gave way to mobile data reads the same stream. On every song change the
 * player keeps only the choices still in use ([keepOnly] with [nasChoicesInUse]), so a song played again chooses again.
 */
class NasStreamChoices(private val max: Int = 256) {
    private val chosen = LinkedHashMap<String, Boolean>()
    /** Tests only: stands in for the network's metered state, so the 320k path can run end to end on Wi-Fi. Not a setting. */
    @androidx.annotation.VisibleForTesting @Volatile var meteredOverride: Boolean? = null
    fun choose(entry: String, metered: () -> Boolean): Boolean {
        of(entry)?.let { return it }
        val fresh = meteredOverride ?: metered()   // a Binder call: read outside the lock that publish() on the main thread takes
        return synchronized(this) { chosen[entry] ?: fresh.also { chosen[entry] = it; if(chosen.size>max) chosen.remove(chosen.keys.first()) } }
    }
    @Synchronized fun of(entry: String): Boolean? = chosen[entry]
    @Synchronized fun keepOnly(entries: Set<String>) { chosen.keys.retainAll(entries) }
}

/**
 * Queue entries whose stream the player may have open, from [order] (entry and duration, the current song first,
 * then the play order): the current song, the next one, and later ones while the songs before them fit in the
 * player's buffer of [bufferMs]. Reads only as much of [order] as it needs.
 */
fun nasChoicesInUse(order: Sequence<Pair<String, Long>>, bufferMs: Long): Set<String> {
    val keep = mutableSetOf<String>(); var ahead = 0L
    for((i, song) in order.withIndex()) {
        if(ahead>=bufferMs) break
        keep += song.first; if(i>0) ahead += song.second
    }
    return keep
}

fun jellyfinAuthorization(device: String, deviceId: String, version: String, token: String?): String =
    "MediaBrowser Client=\"Monologue\", Device=\"$device\", DeviceId=\"$deviceId\", Version=\"$version\"" + if(token!=null) ", Token=\"$token\"" else ""

fun nasFailure(httpCode: Int?): NasFailure = when(httpCode) { null -> NasFailure.Unreachable; 401 -> NasFailure.SignIn; else -> NasFailure.Server }

fun inCloudLibrary(track: Track, mode: String, driveIds: Set<String>, nasIds: Set<String>): Boolean = when(track.source) {
    // Anything but "nas" (an old or imported value) means Google Drive, so songs never disappear.
    Source.Drive -> mode!="nas" && track.id in driveIds
    Source.Nas -> mode=="nas" && track.id in nasIds
    else -> true
}

/** A stored or typed address ready to use: normalized, and plain http only for a private or Tailscale host; null otherwise. */
fun validNasAddress(input: String?): String? {
    val n = normalizeNasAddress(input.orEmpty()) ?: return null
    val u = runCatching { URI(n) }.getOrNull() ?: return null
    return n.takeUnless { u.scheme=="http" && !isPrivateNasHost(u.host) }
}

/**
 * Which Jellyfin server the token belongs to ([serverId], the Id from /System/Info/Public, kept with the token by
 * [save]), and which addresses ("scheme://host:port") were last probed as that server. While signed in, an address
 * answering as another server is not used and never gets the token: an edited or imported address, or another
 * Jellyfin at the same private address on someone else's network. An install signed in before Ids were saved keeps
 * working and adopts the server of its first call that worked with the token.
 */
class NasServerBinding(saved: String?, private val save: (String?) -> Unit) {
    @Volatile var serverId: String? = saved; private set
    /** Origin -> Id its last accepted probe answered with ("" when it gave none). */
    private val probedAs = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** A probe of [origin] answered as server [found]: whether to use that address. Any server while signed out (there is no token to leak). */
    fun probed(origin: String, found: String?, signedIn: Boolean): Boolean {
        val bound = serverId
        val ok = !signedIn || bound==null || found==bound
        if(ok) probedAs[origin] = found.orEmpty() else probedAs.remove(origin)
        return ok
    }
    /** Whether a request to [origin] may carry the token: only after a probe there matched the token's server. */
    fun mayCarryToken(origin: String): Boolean = probedAs[origin]?.let { found -> serverId.let { it==null || it==found } } ?: false
    /** Signed in at [origin]: the new token belongs to the server probed there (or the one the sign-in [reported]). */
    fun signedIn(origin: String, reported: String?) { serverId = probedAs[origin]?.ifEmpty { null } ?: reported; save(serverId) }
    /** A call with the token worked at [origin]: adopts its server when none is saved yet. */
    fun worked(origin: String) { if(serverId==null) probedAs[origin]?.ifEmpty { null }?.let { serverId = it; save(it) } }
    fun signedOut() { serverId = null; save(null) }
}

/** Which NAS address worked lately: trusted for [trustMs] without probing; after every address failed, calls fail fast for [downMs]. */
class NasReach(private val now: () -> Long, private val trustMs: Long = 60_000, private val downMs: Long = 30_000) {
    @Volatile private var last: String? = null
    @Volatile private var lastAt = 0L
    @Volatile private var downAt = -1L
    /** Last address that worked, even when its trust has expired; only used to order the next probe. */
    val lastWorking: String? get() = last
    /** The address to use without probing, or null when it has to be probed. */
    fun trusted(): String? = last?.takeIf { now()-lastAt < trustMs }
    fun isDown(): Boolean = downAt>=0 && now()-downAt < downMs
    fun worked(address: String) { last=address; lastAt=now(); downAt=-1 }
    fun allFailed() { last=null; downAt=now() }
    /** A real request failed as unreachable: probe again next time. */
    fun forget() { lastAt=0 }
    fun reset() { last=null; lastAt=0; downAt=-1 }
    /** The user asked (重試, or a tap on a song): probe now instead of failing fast; a trusted address stays trusted. */
    fun retry() { downAt=-1 }
}
