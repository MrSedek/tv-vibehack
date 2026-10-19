package com.gathin.tvcompanion.bridge

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64

/** What the TV is playing, as the bridge reports it; `pos` was current when the message left the TV. */
data class NowInfo(
    val state: String,
    val app: String?,
    val label: String?,
    val title: String?,
    val subtitle: String?,
    val pos: Long,
    val dur: Long,
    val speed: Float,
    val art: String?,
    val can: Set<String>,
    /** A player without a media session: the phone drives it with media keys through the Remote service. */
    val keys: Boolean = false,
) {
    companion object {
        val IDLE = NowInfo("idle", null, null, null, null, 0, 0, 0f, null, emptySet())
    }
}

/** One item of the TV's "continue watching" shelf; [key] reopens it through [Links.openKey]. */
data class ShelfItem(
    val key: String,
    val app: String,
    val title: String?,
    val subtitle: String?,
    val pos: Long,
    val dur: Long,
    val art: String?,
)

data class AppItem(val pkg: String, val label: String, val art: String?)

/** A player command: play, pause, toggle, seek (to [ms]), skip (by [ms], signed), next, prev. */
data class Ctl(val action: String, val ms: Long? = null)

/** A message from the bridge; [BridgeWire.parse] makes them. */
sealed interface FromBridge {
    data object Welcome : FromBridge
    data class Nonce(val nonce: String) : FromBridge
    data class Paired(val token: String) : FromBridge
    data class Now(val info: NowInfo) : FromBridge

    /** Not a data class: an array would make equals compare identities. */
    class Art(val id: String, val jpeg: ByteArray) : FromBridge

    data class Shelf(val items: List<ShelfItem>) : FromBridge
    data class Apps(val items: List<AppItem>) : FromBridge
    /** Whether the TV is on, as far as the bridge can tell; it says once the phone is in and on every change. */
    data class Tv(val on: Boolean) : FromBridge
    data object Pong : FromBridge
    data class Err(val code: String) : FromBridge
}

/**
 * The companion protocol on the wire, phone side: one JSON object per line, UTF-8, its type in "t".
 * The TV side is launcher/bridge's Wire; the message tables are in
 * docs/superpowers/specs/2026-10-19-phone-companion-design.md.
 */
object BridgeWire {

    const val VERSION = 1

    /** Longest line accepted from the bridge, in bytes; an art message is the long one. */
    const val MAX_LINE = 1_048_576

    // ---- phone to TV -----------------------------------------------------------------------------

    /** Without a [token] the key is left out altogether, which is what the bridge reads as "pair me". */
    fun hello(id: String, name: String, token: String?): String {
        val o = message("hello").put("v", VERSION).put("id", id).put("name", name)
        if (token != null) o.put("token", token)
        return o.toString()
    }

    fun ctl(c: Ctl): String {
        val o = message("ctl").put("a", c.action)
        if (c.ms != null) o.put("ms", c.ms)
        return o.toString()
    }

    /** Asks for "apps", "shelf" or, with [artId], "art". */
    fun get(what: String, artId: String? = null): String {
        val o = message("get").put("what", what)
        if (artId != null) o.put("id", artId)
        return o.toString()
    }

    fun ping(): String = message("ping").toString()

    /** Tells the bridge this phone has just turned the TV on. */
    fun tv(on: Boolean): String = message("tv").put("on", on).toString()

    private fun message(type: String) = JSONObject().put("t", type)

    // ---- TV to phone -----------------------------------------------------------------------------

    /** The message on [line], or null for a type this version does not know and for anything malformed. */
    fun parse(line: String): FromBridge? = try {
        val o = JSONObject(line)
        when (o.optString("t")) {
            "welcome" -> FromBridge.Welcome
            "pong" -> FromBridge.Pong
            "pair" -> o.str("nonce")?.let { FromBridge.Nonce(it) }
            "paired" -> o.str("token")?.let { FromBridge.Paired(it) }
            "err" -> o.str("code")?.let { FromBridge.Err(it) }
            "now" -> nowInfo(o)?.let { FromBridge.Now(it) }
            "art" -> art(o)
            "shelf" -> FromBridge.Shelf(objects(o.optJSONArray("items")).mapNotNull(::shelfItem))
            "apps" -> FromBridge.Apps(objects(o.optJSONArray("items")).mapNotNull(::appItem))
            "tv" -> (o.opt("on") as? Boolean)?.let { FromBridge.Tv(it) }
            else -> null
        }
    } catch (e: JSONException) {
        null
    }

    private fun nowInfo(o: JSONObject): NowInfo? {
        val state = o.str("state") ?: return null
        val can = o.optJSONArray("can")
        return NowInfo(
            state = state,
            app = o.str("app"),
            label = o.str("label"),
            title = o.str("title"),
            subtitle = o.str("subtitle"),
            pos = o.long("pos"),
            dur = o.long("dur"),
            speed = (o.opt("speed") as? Number)?.toFloat() ?: 0f,
            art = o.str("art"),
            can = if (can == null) emptySet() else (0 until can.length()).mapNotNull { can.opt(it) as? String }.toSet(),
            keys = o.opt("keys") == true,
        )
    }

    private fun art(o: JSONObject): FromBridge.Art? {
        val id = o.str("id") ?: return null
        val data = o.str("data") ?: return null
        return try {
            FromBridge.Art(id, Base64.getDecoder().decode(data))
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** An item without its key or app is skipped. */
    private fun shelfItem(o: JSONObject): ShelfItem? {
        val key = o.str("key") ?: return null
        val app = o.str("app") ?: return null
        return ShelfItem(key, app, o.str("title"), o.str("subtitle"), o.long("pos"), o.long("dur"), o.str("art"))
    }

    /** An item without its package or label is skipped. */
    private fun appItem(o: JSONObject): AppItem? {
        val pkg = o.str("pkg") ?: return null
        val label = o.str("label") ?: return null
        return AppItem(pkg, label, o.str("art"))
    }

    /** The objects of [a], skipping anything else; a missing array is an empty one. */
    private fun objects(a: JSONArray?): List<JSONObject> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    /** A string field, or null when it is missing, JSON null or not a string (optString makes "" or "null"). */
    private fun JSONObject.str(key: String): String? = opt(key) as? String

    /** A number field, or 0 when it is missing or not a number. */
    private fun JSONObject.long(key: String): Long = (opt(key) as? Number)?.toLong() ?: 0

    /**
     * One line without its newline (and a "\r" before it), or null at the end of the stream; a last
     * line without a newline still counts. Reads a byte at a time, so [input] should be buffered.
     * Throws [IOException] on a line longer than [MAX_LINE] bytes.
     */
    fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else decode(buf)
            if (b == '\n'.code) return decode(buf)
            buf.write(b)
            if (buf.size() > MAX_LINE) throw IOException("line longer than $MAX_LINE bytes")
        }
    }

    private fun decode(buf: ByteArrayOutputStream) = String(buf.toByteArray(), Charsets.UTF_8).removeSuffix("\r")
}
