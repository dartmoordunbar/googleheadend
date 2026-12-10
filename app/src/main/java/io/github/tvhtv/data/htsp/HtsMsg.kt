package io.github.tvhtv.data.htsp

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An HTSMSG map (tvheadend's binary message format). Values: Long, String, ByteArray, HtsMsg, List<Any>, Double, Boolean. */
class HtsMsg(val fields: LinkedHashMap<String, Any> = LinkedHashMap()) {
    operator fun set(key: String, value: Any) { fields[key] = value }
    operator fun get(key: String): Any? = fields[key]

    fun str(key: String): String? = fields[key] as? String
    fun long(key: String): Long? = when (val v = fields[key]) {
        is Long -> v
        is Boolean -> if (v) 1L else 0L
        else -> null
    }
    fun int(key: String): Int? = long(key)?.toInt()
    fun bin(key: String): ByteArray? = fields[key] as? ByteArray
    fun map(key: String): HtsMsg? = fields[key] as? HtsMsg
    @Suppress("UNCHECKED_CAST")
    fun list(key: String): List<Any>? = fields[key] as? List<Any>

    val method: String? get() = str("method")

    override fun toString(): String = fields.entries.joinToString(prefix = "{", postfix = "}") { (k, v) ->
        "$k=" + when (v) { is ByteArray -> "bin[${v.size}]"; else -> v.toString() }
    }

    companion object {
        fun of(vararg pairs: Pair<String, Any>) = HtsMsg().apply { pairs.forEach { (k, v) -> this[k] = v } }
    }
}

object HtsCodec {
    private const val MAP = 1
    private const val S64 = 2
    private const val STR = 3
    private const val BIN = 4
    private const val LIST = 5
    private const val DBL = 6
    private const val BOOL = 7
    private const val UUID = 8

    /** Encodes a root message including its 4-byte big-endian length prefix. */
    fun encode(msg: HtsMsg): ByteArray {
        val body = fieldsToBytes(msg.fields.entries.map { it.key to it.value })
        return ByteBuffer.allocate(4 + body.size).putInt(body.size).put(body).array()
    }

    private fun fieldsToBytes(entries: List<Pair<String, Any>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((name, value) in entries) {
            val (type, data) = when (value) {
                is HtsMsg -> MAP to fieldsToBytes(value.fields.entries.map { it.key to it.value })
                is Long -> S64 to s64(value)
                is Int -> S64 to s64(value.toLong())
                is Boolean -> S64 to s64(if (value) 1 else 0)
                is String -> STR to value.toByteArray(Charsets.UTF_8)
                is ByteArray -> BIN to value
                is List<*> -> LIST to fieldsToBytes(value.map { "" to it!! })
                is Double -> DBL to ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array()
                else -> error("Unsupported HTSMSG value ${value::class}")
            }
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            out.write(type)
            out.write(nameBytes.size)
            out.write(ByteBuffer.allocate(4).putInt(data.size).array())
            out.write(nameBytes)
            out.write(data)
        }
        return out.toByteArray()
    }

    /** Little-endian, leading zero bytes dropped; negative numbers use all 8 bytes. */
    private fun s64(v: Long): ByteArray {
        val out = ByteArrayOutputStream(8)
        var x = v
        while (x != 0L) {
            out.write((x and 0xff).toInt())
            x = x ushr 8
        }
        return out.toByteArray()
    }

    /** Decodes a root message body (without the length prefix). */
    fun decode(buf: ByteArray, offset: Int = 0, length: Int = buf.size): HtsMsg {
        val msg = HtsMsg()
        parseFields(buf, offset, length) { name, value -> msg[name] = value }
        return msg
    }

    private fun parseFields(buf: ByteArray, offset: Int, length: Int, sink: (String, Any) -> Unit) {
        var p = offset
        val end = offset + length
        while (p + 6 <= end) {
            val type = buf[p].toInt() and 0xff
            val nameLen = buf[p + 1].toInt() and 0xff
            val dataLen = ((buf[p + 2].toInt() and 0xff) shl 24) or ((buf[p + 3].toInt() and 0xff) shl 16) or
                ((buf[p + 4].toInt() and 0xff) shl 8) or (buf[p + 5].toInt() and 0xff)
            p += 6
            val name = if (nameLen > 0) String(buf, p, nameLen, Charsets.UTF_8) else ""
            p += nameLen
            val value: Any? = when (type) {
                MAP -> decode(buf, p, dataLen)
                LIST -> ArrayList<Any>().also { l -> parseFields(buf, p, dataLen) { _, v -> l.add(v) } }
                S64 -> {
                    var v = 0L
                    for (i in dataLen - 1 downTo 0) v = (v shl 8) or (buf[p + i].toLong() and 0xff)
                    v
                }
                STR -> String(buf, p, dataLen, Charsets.UTF_8)
                BIN, UUID -> buf.copyOfRange(p, p + dataLen)
                DBL -> if (dataLen == 8) ByteBuffer.wrap(buf, p, 8).order(ByteOrder.LITTLE_ENDIAN).double else null
                BOOL -> dataLen > 0 && buf[p].toInt() != 0
                else -> null
            }
            if (value != null) sink(name, value)
            p += dataLen
        }
    }
}
