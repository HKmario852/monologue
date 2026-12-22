package io.hkmario.monologue.domain

import java.net.URI
import java.util.Locale

data class NasLibrary(val id: String, val name: String)
data class NasRoles(val main: String?, val fallback: String?)
/** A listed audio item before pairing; recordingId = ProviderIds MusicBrainzTrack/MusicBrainzRecording, null if absent. */
data class NasItem(val track: Track, val recordingId: String?)
enum class NasFailure { SignIn, Unreachable, Server }
const val NAS_TRANSCODE_BPS = 320_000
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
    val fallback = (savedFallback?.takeIf { it in ids } ?: libraries.firstOrNull { it.name==NAS_FALLBACK_NAME }?.id)?.takeIf { it!=main }
    return NasRoles(main, fallback)
}

private fun nasKey(t: Track) = normalize(t.title) + "\u0000" + normalize(t.artist)

/** All main items, plus fallback items not paired with one: same recording id, or (when the fallback has none) same normalized title and artist. */
fun preferMain(main: List<NasItem>, fallback: List<NasItem>): List<Track> {
    val recordings = main.mapNotNull { it.recordingId }.toSet()
    val keys = main.map { nasKey(it.track) }.toSet()
    return main.map { it.track } + fallback.filter { f -> if(f.recordingId!=null) f.recordingId !in recordings else nasKey(f.track) !in keys }.map { it.track }
}

fun nasStreamPath(itemId: String, metered: Boolean, userId: String, deviceId: String): String =
    if(metered) "Audio/$itemId/universal?UserId=$userId&DeviceId=$deviceId&Container=mp3,aac,m4a|aac&TranscodingContainer=mp3&TranscodingProtocol=http&AudioCodec=mp3&MaxStreamingBitrate=$NAS_TRANSCODE_BPS"
    else "Audio/$itemId/stream?static=true&DeviceId=$deviceId"

fun nasCacheKey(itemId: String, metered: Boolean): String = "nas:$itemId:" + if(metered) "320k" else "original"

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
}
