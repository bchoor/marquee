package dev.icaruslab.marquee.marquee

import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * A show's watched episodes as Stremio's library keeps them (stremio-core's watched bitfield):
 * "<anchor video id>:<anchor's place + 1>:<base64 of the zlib-packed bits>", one bit per episode in season,
 * episode, release order, lowest bit first. The anchor is the last watched episode, so the bits are found again
 * after episodes are added in front.
 */
object StremioWatched {
    /** The show's video ids in the order the bits stand for */
    fun order(meta: JSONObject): List<String> = meta.optJSONArray("videos").objects()
        .sortedWith(compareBy<JSONObject>({ if (it.has("season")) it.optInt("season") else Int.MIN_VALUE },
            { if (it.has("episode")) it.optInt("episode") else Int.MIN_VALUE }, { it.optString("released") }))
        .map { it.optString("id") }

    /** The videos [field] ("" = nothing watched) marks, as bits over [ids]; null when it can't be read against them */
    private fun bits(field: String, ids: List<String>): BooleanArray? {
        if (ids.isEmpty()) return null
        val bits = BooleanArray(ids.size)
        if (field.isEmpty()) return bits
        val packed = field.substringAfterLast(':')
        val head = field.substringBeforeLast(':')
        val length = head.substringAfterLast(':').toIntOrNull() ?: return null
        val old = try { InflaterInputStream(Base64.decode(packed, Base64.DEFAULT).inputStream()).readBytes() }
        catch (err: Exception) { LogFile.failed("StremioWatched.bits", err); return null } // why: an unreadable field is left as it is, never overwritten
        fun bit(i: Int) = i >= 0 && i / 8 < old.size && old[i / 8].toInt() shr (i % 8) and 1 == 1
        val anchor = ids.indexOf(head.substringBeforeLast(':'))
        // an empty field points at no episode; one that marks some must find its anchor
        if (anchor < 0) return bits.takeIf { old.all { it.toInt() == 0 } }
        for (i in ids.indices) bits[i] = bit(i + length - anchor - 1)
        return bits
    }

    /** The watched video ids of [field]; null when it can't be read against [ids] */
    fun watched(field: String, ids: List<String>): List<String>? = bits(field, ids)?.let { b -> ids.filterIndexed { i, _ -> b[i] } }

    /** [field] with [videos] on or off; null when it can't be read against [ids] */
    fun set(field: String, ids: List<String>, videos: List<String>, on: Boolean): String? {
        val bits = bits(field, ids) ?: return null
        videos.forEach { v -> ids.indexOf(v).takeIf { it >= 0 }?.let { bits[it] = on } }
        val bytes = ByteArray((ids.size + 7) / 8)
        bits.forEachIndexed { i, b -> if (b) bytes[i / 8] = (bytes[i / 8].toInt() or (1 shl (i % 8))).toByte() }
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(bytes) }
        val last = bits.indexOfLast { it }.coerceAtLeast(0)
        return "${ids[last]}:${last + 1}:${Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)}"
    }
}
