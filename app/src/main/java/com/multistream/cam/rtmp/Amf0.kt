package com.multistream.cam.rtmp

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException

/** Minimal AMF0 encoder / decoder – enough for RTMP publishing. */
object Amf0 {
    class EcmaArray(val map: Map<String, Any?>)

    fun encode(vararg values: Any?): ByteArray {
        val out = ByteArrayOutputStream()
        values.forEach { write(out, it) }
        return out.toByteArray()
    }

    private fun writeU16(out: ByteArrayOutputStream, v: Int) {
        out.write((v shr 8) and 0xff); out.write(v and 0xff)
    }

    private fun writeU32(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xff); out.write((v shr 16) and 0xff)
        out.write((v shr 8) and 0xff); out.write(v and 0xff)
    }

    private fun writeKey(out: ByteArrayOutputStream, k: String) {
        val b = k.toByteArray(Charsets.UTF_8)
        writeU16(out, b.size); out.write(b)
    }

    private fun writeProps(out: ByteArrayOutputStream, map: Map<String, Any?>) {
        map.forEach { (k, v) -> writeKey(out, k); write(out, v) }
        out.write(0); out.write(0); out.write(9)
    }

    private fun write(out: ByteArrayOutputStream, v: Any?) {
        when (v) {
            null -> out.write(0x05)
            is Number -> {
                out.write(0x00)
                val bits = v.toDouble().toRawBits()
                for (i in 7 downTo 0) out.write(((bits shr (i * 8)) and 0xff).toInt())
            }
            is Boolean -> { out.write(0x01); out.write(if (v) 1 else 0) }
            is String -> {
                val b = v.toByteArray(Charsets.UTF_8)
                if (b.size > 0xffff) {
                    out.write(0x0C); writeU32(out, b.size)
                } else {
                    out.write(0x02); writeU16(out, b.size)
                }
                out.write(b)
            }
            is EcmaArray -> { out.write(0x08); writeU32(out, v.map.size); writeProps(out, v.map) }
            is Map<*, *> -> {
                out.write(0x03)
                @Suppress("UNCHECKED_CAST")
                writeProps(out, v as Map<String, Any?>)
            }
            else -> throw IllegalArgumentException("unsupported AMF type ${v::class.java}")
        }
    }

    /** Decodes all values in [data]. Unknown types stop decoding. */
    fun decodeAll(data: ByteArray): List<Any?> {
        val input = DataInputStream(data.inputStream())
        val list = ArrayList<Any?>()
        try {
            while (input.available() > 0) list.add(read(input))
        } catch (_: EOFException) {
        } catch (_: IllegalStateException) {
        }
        return list
    }

    private fun readStr(input: DataInputStream, len: Int): String {
        val b = ByteArray(len); input.readFully(b); return String(b, Charsets.UTF_8)
    }

    private fun readProps(input: DataInputStream): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        while (true) {
            val kl = input.readUnsignedShort()
            if (kl == 0) {
                val end = input.readUnsignedByte()
                if (end == 9) return m
                throw IllegalStateException("bad object end")
            }
            val k = readStr(input, kl)
            m[k] = read(input)
        }
    }

    private fun read(input: DataInputStream): Any? {
        return when (val t = input.readUnsignedByte()) {
            0x00 -> input.readDouble()
            0x01 -> input.readUnsignedByte() != 0
            0x02 -> readStr(input, input.readUnsignedShort())
            0x03 -> readProps(input)
            0x05, 0x06 -> null
            0x08 -> { input.readInt(); readProps(input) }
            0x0A -> { val n = input.readInt(); List(n) { read(input) } }
            0x0B -> { input.readDouble(); input.readShort(); null }
            0x0C -> readStr(input, input.readInt())
            else -> throw IllegalStateException("unsupported AMF0 type $t")
        }
    }
}
