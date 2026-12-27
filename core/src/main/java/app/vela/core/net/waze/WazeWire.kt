package app.vela.core.net.waze

import java.io.ByteArrayOutputStream

/** Minimal protobuf wire support for the varint and length-delimited fields used by Waze. */
object WazeWire {
    data class Field(val number: Int, val wireType: Int, val value: Long = 0L, val bytes: ByteArray? = null)

    class Writer {
        private val out = ByteArrayOutputStream()

        fun int32(number: Int, value: Int) = varint(number, value.toLong())
        fun int64(number: Int, value: Long) = varint(number, value)

        fun string(number: Int, value: String) = bytes(number, value.toByteArray(Charsets.UTF_8))

        fun bytes(number: Int, value: ByteArray): Writer {
            tag(number, 2)
            rawVarint(value.size.toLong())
            out.write(value)
            return this
        }

        fun message(number: Int, value: ByteArray) = bytes(number, value)
        fun build(): ByteArray = out.toByteArray()

        private fun varint(number: Int, value: Long): Writer {
            tag(number, 0)
            rawVarint(value)
            return this
        }

        private fun tag(number: Int, wireType: Int) {
            require(number > 0)
            rawVarint(((number shl 3) or wireType).toLong())
        }

        private fun rawVarint(value: Long) {
            var v = value
            while (v and -128L != 0L) {
                out.write(((v and 0x7f) or 0x80).toInt())
                v = v ushr 7
            }
            out.write(v.toInt())
        }
    }

    fun read(bytes: ByteArray): List<Field> {
        val out = ArrayList<Field>()
        var offset = 0
        while (offset < bytes.size) {
            val (tag, afterTag) = readVarint(bytes, offset)
            offset = afterTag
            val number = (tag ushr 3).toInt()
            val wireType = (tag and 7).toInt()
            require(number > 0) { "Invalid protobuf field number" }
            when (wireType) {
                0 -> {
                    val (value, next) = readVarint(bytes, offset)
                    out += Field(number, wireType, value)
                    offset = next
                }
                2 -> {
                    val (length, next) = readVarint(bytes, offset)
                    require(length <= Int.MAX_VALUE && length >= 0) { "Invalid protobuf length" }
                    val end = next + length.toInt()
                    require(end <= bytes.size) { "Truncated protobuf field" }
                    out += Field(number, wireType, bytes = bytes.copyOfRange(next, end))
                    offset = end
                }
                1 -> {
                    require(offset + 8 <= bytes.size) { "Truncated fixed64 field" }
                    offset += 8
                }
                5 -> {
                    require(offset + 4 <= bytes.size) { "Truncated fixed32 field" }
                    offset += 4
                }
                else -> throw IllegalArgumentException("Unsupported protobuf wire type $wireType")
            }
        }
        return out
    }

    fun first(fields: List<Field>, number: Int): Field? = fields.firstOrNull { it.number == number }
    fun all(fields: List<Field>, number: Int): List<Field> = fields.filter { it.number == number }
    fun string(field: Field?): String? = field?.bytes?.toString(Charsets.UTF_8)
    fun nested(field: Field?): List<Field> = field?.bytes?.let(::read).orEmpty()

    private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int> {
        var value = 0L
        var shift = 0
        var offset = start
        while (offset < bytes.size && shift < 64) {
            val b = bytes[offset++].toInt() and 0xff
            value = value or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return value to offset
            shift += 7
        }
        throw IllegalArgumentException("Malformed protobuf varint")
    }
}
