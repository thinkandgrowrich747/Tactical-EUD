package eud.core.proto

import java.io.ByteArrayOutputStream

/**
 * Minimal protobuf wire-format writer/reader.
 *
 * We only need a handful of Meshtastic messages, so instead of code-generating the
 * whole Meshtastic protobuf tree we encode/decode the few fields we use by hand.
 * Unknown fields are skipped, which keeps us forward compatible with newer firmware.
 */
object WireType {
    const val VARINT = 0
    const val I64 = 1
    const val LEN = 2
    const val I32 = 5
}

class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun tag(field: Int, wire: Int) = rawVarint(((field shl 3) or wire).toLong())

    fun rawVarint(value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    private fun rawFixed32(value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    /** uint32 / int32 / bool / enum. Negative int32 is sign-extended to 10 bytes as per spec. */
    fun varint(field: Int, value: Long): ProtoWriter { tag(field, WireType.VARINT); rawVarint(value); return this }
    fun uint32(field: Int, value: Int): ProtoWriter = varint(field, value.toLong() and 0xFFFFFFFFL)
    fun int32(field: Int, value: Int): ProtoWriter = varint(field, value.toLong())
    fun sint32(field: Int, value: Int): ProtoWriter = varint(field, ((value shl 1) xor (value shr 31)).toLong() and 0xFFFFFFFFL)
    fun bool(field: Int, value: Boolean): ProtoWriter = varint(field, if (value) 1 else 0)
    fun fixed32(field: Int, value: Int): ProtoWriter { tag(field, WireType.I32); rawFixed32(value); return this }
    fun float(field: Int, value: Float): ProtoWriter = fixed32(field, java.lang.Float.floatToIntBits(value))
    fun bytes(field: Int, value: ByteArray): ProtoWriter {
        tag(field, WireType.LEN); rawVarint(value.size.toLong()); out.write(value); return this
    }
    fun string(field: Int, value: String): ProtoWriter = bytes(field, value.toByteArray(Charsets.UTF_8))
    fun message(field: Int, block: ProtoWriter.() -> Unit): ProtoWriter = bytes(field, ProtoWriter().apply(block).toByteArray())
}

class ProtoField(val number: Int, val wireType: Int, private val varintValue: Long, private val data: ByteArray?) {
    val asLong: Long get() = varintValue
    val asInt: Int get() = varintValue.toInt()
    val asUInt: Long get() = varintValue and 0xFFFFFFFFL
    val asBool: Boolean get() = varintValue != 0L
    val asSInt: Int get() { val n = varintValue.toInt(); return (n ushr 1) xor -(n and 1) }
    val asFloat: Float get() = java.lang.Float.intBitsToFloat(varintValue.toInt())
    val asBytes: ByteArray get() = data ?: ByteArray(0)
    val asString: String get() = String(asBytes, Charsets.UTF_8)
    fun asMessage(): ProtoReader = ProtoReader(asBytes)
}

class ProtoReader(private val buf: ByteArray) : Iterable<ProtoField> {
    override fun iterator(): Iterator<ProtoField> = object : Iterator<ProtoField> {
        var pos = 0
        override fun hasNext() = pos < buf.size

        private fun readVarint(): Long {
            var shift = 0
            var result = 0L
            while (shift < 64) {
                if (pos >= buf.size) throw ProtoException("truncated varint")
                val b = buf[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
            throw ProtoException("malformed varint")
        }

        private fun need(n: Int) { if (n < 0 || pos + n > buf.size) throw ProtoException("truncated field") }

        override fun next(): ProtoField {
            val key = readVarint().toInt()
            val number = key ushr 3
            return when (val wire = key and 7) {
                WireType.VARINT -> ProtoField(number, wire, readVarint(), null)
                WireType.I32 -> {
                    need(4)
                    val v = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8) or
                        ((buf[pos + 2].toInt() and 0xFF) shl 16) or ((buf[pos + 3].toInt() and 0xFF) shl 24)
                    pos += 4
                    ProtoField(number, wire, v.toLong() and 0xFFFFFFFFL, null)
                }
                WireType.I64 -> {
                    need(8)
                    var v = 0L
                    for (i in 0 until 8) v = v or ((buf[pos + i].toLong() and 0xFF) shl (8 * i))
                    pos += 8
                    ProtoField(number, wire, v, null)
                }
                WireType.LEN -> {
                    val len = readVarint().toInt()
                    need(len)
                    val d = buf.copyOfRange(pos, pos + len)
                    pos += len
                    ProtoField(number, wire, 0, d)
                }
                else -> throw ProtoException("unsupported wire type $wire")
            }
        }
    }
}

class ProtoException(msg: String) : RuntimeException(msg)
