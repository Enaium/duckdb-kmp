/*
 * Copyright (c) 2026 Enaium
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package cn.enaium.duckdb

/**
 * Binary protocol shared with `jni/duckdb_kmp.cpp`. All integers are
 * little-endian. See `jni/include/duckdb_kmp.h` for the C-side constants.
 */
internal object DuckDBCodec {
    const val RESULT_MAGIC = 0x314B5244
    const val RESULT_VERSION = 1
    const val RESULT_HEADER_SIZE = 28

    const val RESULT_NOTHING = 0
    const val RESULT_CHANGED_ROWS = 1
    const val RESULT_QUERY = 2

    const val CELL_NULL = 0
    const val CELL_BOOL = 1
    const val CELL_TINYINT = 2
    const val CELL_SMALLINT = 3
    const val CELL_INTEGER = 4
    const val CELL_BIGINT = 5
    const val CELL_UTINYINT = 6
    const val CELL_USMALLINT = 7
    const val CELL_UINTEGER = 8
    const val CELL_UBIGINT = 9
    const val CELL_FLOAT = 10
    const val CELL_DOUBLE = 11
    const val CELL_HUGEINT = 12
    const val CELL_UHUGEINT = 13
    const val CELL_DECIMAL = 14
    const val CELL_VARCHAR = 15
    const val CELL_BLOB = 16
    const val CELL_DATE = 17
    const val CELL_TIME = 18
    const val CELL_TIMESTAMP = 19
    const val CELL_INTERVAL = 20
    const val CELL_TIMESTAMP_S = 21
    const val CELL_TIMESTAMP_MS = 22
    const val CELL_TIMESTAMP_NS = 23
    const val CELL_TIMESTAMP_TZ = 24
    const val CELL_TIME_TZ = 25
    const val CELL_TIME_NS = 26
    const val CELL_TIMESTAMP_TZ_NS = 27
    const val CELL_UUID = 28
    const val CELL_BIT = 29
    const val CELL_BIGNUM = 30
    const val CELL_ENUM = 31
    const val CELL_LIST = 32
    const val CELL_ARRAY = 33
    const val CELL_STRUCT = 34
    const val CELL_MAP = 35
    const val CELL_UNION = 36
    const val CELL_GEOMETRY = 37

    fun encodeConfig(config: Map<String, String>): ByteArray {
        val writer = Writer(16)
        writer.u32(config.size)
        for ((name, value) in config) {
            writer.str(name)
            writer.str(value)
        }
        return writer.toByteArray()
    }

    fun encodeValue(value: DuckDBValue): ByteArray {
        val writer = Writer(16)
        when (value) {
            DuckDBValue.Null -> writer.u8(CELL_NULL)
            is DuckDBValue.Bool -> {
                writer.u8(CELL_BOOL)
                writer.u8(if (value.value) 1 else 0)
            }
            is DuckDBValue.Int8 -> {
                writer.u8(CELL_TINYINT)
                writer.u8(value.value.toInt() and 0xFF)
            }
            is DuckDBValue.Int16 -> {
                writer.u8(CELL_SMALLINT)
                writer.u16(value.value.toInt())
            }
            is DuckDBValue.Int32 -> {
                writer.u8(CELL_INTEGER)
                writer.i32(value.value)
            }
            is DuckDBValue.Int64 -> {
                writer.u8(CELL_BIGINT)
                writer.i64(value.value)
            }
            is DuckDBValue.UInt8 -> {
                writer.u8(CELL_UTINYINT)
                writer.u8(value.value.toInt())
            }
            is DuckDBValue.UInt16 -> {
                writer.u8(CELL_USMALLINT)
                writer.u16(value.value.toInt())
            }
            is DuckDBValue.UInt32 -> {
                writer.u8(CELL_UINTEGER)
                writer.u32(value.value.toInt())
            }
            is DuckDBValue.UInt64 -> {
                writer.u8(CELL_UBIGINT)
                writer.u64(value.value.toLong())
            }
            is DuckDBValue.Float32 -> {
                writer.u8(CELL_FLOAT)
                writer.f32(value.value)
            }
            is DuckDBValue.Float64 -> {
                writer.u8(CELL_DOUBLE)
                writer.f64(value.value)
            }
            is DuckDBValue.HugeInt -> {
                writer.u8(CELL_HUGEINT)
                writer.u64(value.lower.toLong())
                writer.i64(value.upper)
            }
            is DuckDBValue.UHugeInt -> {
                writer.u8(CELL_UHUGEINT)
                writer.u64(value.lower.toLong())
                writer.u64(value.upper.toLong())
            }
            is DuckDBValue.Decimal -> {
                require(value.width in 1..38) { "decimal width must be in 1..38, was ${value.width}" }
                require(value.scale in 0..value.width) {
                    "decimal scale must be in 0..${value.width}, was ${value.scale}"
                }
                writer.u8(CELL_DECIMAL)
                writer.u8(value.width)
                writer.u8(value.scale)
                writer.u64(value.lower.toLong())
                writer.i64(value.upper)
            }
            is DuckDBValue.Text -> {
                writer.u8(CELL_VARCHAR)
                writer.str(value.value)
            }
            is DuckDBValue.Blob -> {
                writer.u8(CELL_BLOB)
                writer.u32(value.value.size)
                writer.bytes(value.value)
            }
            is DuckDBValue.Date -> {
                writer.u8(CELL_DATE)
                writer.i32(value.days)
            }
            is DuckDBValue.Time -> {
                writer.u8(CELL_TIME)
                writer.i64(value.micros)
            }
            is DuckDBValue.Timestamp -> {
                writer.u8(CELL_TIMESTAMP)
                writer.i64(value.micros)
            }
            is DuckDBValue.TimestampS -> {
                writer.u8(CELL_TIMESTAMP_S)
                writer.i64(value.seconds)
            }
            is DuckDBValue.TimestampMs -> {
                writer.u8(CELL_TIMESTAMP_MS)
                writer.i64(value.millis)
            }
            is DuckDBValue.TimestampNs -> {
                writer.u8(CELL_TIMESTAMP_NS)
                writer.i64(value.nanos)
            }
            is DuckDBValue.TimestampTz -> {
                writer.u8(CELL_TIMESTAMP_TZ)
                writer.i64(value.micros)
            }
            is DuckDBValue.TimestampTzNs -> {
                writer.u8(CELL_TIMESTAMP_TZ_NS)
                writer.i64(value.nanos)
            }
            is DuckDBValue.TimeTz -> {
                writer.u8(CELL_TIME_TZ)
                writer.i64(value.micros)
                writer.i32(value.offsetSeconds)
            }
            is DuckDBValue.TimeNs -> {
                writer.u8(CELL_TIME_NS)
                writer.i64(value.nanos)
            }
            is DuckDBValue.Interval -> {
                writer.u8(CELL_INTERVAL)
                writer.i32(value.months)
                writer.i32(value.days)
                writer.i64(value.micros)
            }
            is DuckDBValue.Uuid -> {
                val (mostSignificant, leastSignificant) = parseUuid(value.value)
                writer.u8(CELL_UUID)
                writer.u64(mostSignificant.toLong())
                writer.u64(leastSignificant.toLong())
            }
            is DuckDBValue.Bit -> {
                val raw = encodeBit(value.value)
                writer.u8(CELL_BIT)
                writer.u32(raw.size)
                writer.bytes(raw)
            }
            is DuckDBValue.BigNum -> {
                val (negative, magnitude) = decimalToMagnitude(value.value)
                writer.u8(CELL_BIGNUM)
                writer.u8(if (negative) 1 else 0)
                writer.u32(magnitude.size)
                writer.bytes(magnitude)
            }
            is DuckDBValue.Enum ->
                throw IllegalArgumentException("binding ENUM values is not supported")
            is DuckDBValue.Geometry ->
                throw IllegalArgumentException("binding GEOMETRY values is not supported")
            is DuckDBValue.ListValue,
            is DuckDBValue.ArrayValue,
            is DuckDBValue.StructValue,
            is DuckDBValue.MapValue,
            is DuckDBValue.UnionValue,
            ->
                throw IllegalArgumentException("binding nested DuckDB values is not supported")
        }
        return writer.toByteArray()
    }

    fun decodeResult(bytes: ByteArray): DuckDBResult {
        if (bytes.size < RESULT_HEADER_SIZE) {
            throw DuckDBException("invalid result buffer (too short)")
        }
        val reader = Reader(bytes)
        val magic = reader.u32()
        if (magic != RESULT_MAGIC) {
            throw DuckDBException("invalid result buffer (bad magic)")
        }
        val version = reader.u32()
        if (version != RESULT_VERSION) {
            throw DuckDBException("unsupported result buffer version $version")
        }
        val kind = reader.u32()
        val returnType = when (kind) {
            RESULT_NOTHING -> DuckDBResultType.NOTHING
            RESULT_CHANGED_ROWS -> DuckDBResultType.CHANGED_ROWS
            RESULT_QUERY -> DuckDBResultType.QUERY_RESULT
            else -> throw DuckDBException("invalid result type $kind")
        }
        val columnCount = reader.u32()
        val rowCount = reader.u32()
        if (columnCount < 0 || rowCount < 0) {
            throw DuckDBException("invalid result buffer (negative count)")
        }
        val rowsChanged = reader.u64()
        val columns = ArrayList<DuckDBColumn>(columnCount)
        repeat(columnCount) {
            val name = reader.str()
            val type = DuckDBType.fromCode(reader.u32())
            columns += DuckDBColumn(name, type)
        }
        val rows = ArrayList<List<DuckDBValue>>(rowCount)
        repeat(rowCount) {
            val row = ArrayList<DuckDBValue>(columnCount)
            repeat(columnCount) {
                row += decodeValue(reader)
            }
            rows += row
        }
        if (reader.remaining() != 0) {
            throw DuckDBException("invalid result buffer (trailing bytes)")
        }
        return DuckDBResult(returnType, columns, rows, rowsChanged)
    }

    private fun decodeValue(reader: Reader): DuckDBValue {
        val tag = reader.u8()
        return when (tag) {
            CELL_NULL -> DuckDBValue.Null
            CELL_BOOL -> DuckDBValue.Bool(reader.u8() != 0)
            CELL_TINYINT -> DuckDBValue.Int8(reader.u8().toByte())
            CELL_SMALLINT -> DuckDBValue.Int16(reader.u16().toShort())
            CELL_INTEGER -> DuckDBValue.Int32(reader.i32())
            CELL_BIGINT -> DuckDBValue.Int64(reader.i64())
            CELL_UTINYINT -> DuckDBValue.UInt8(reader.u8().toUByte())
            CELL_USMALLINT -> DuckDBValue.UInt16(reader.u16().toUShort())
            CELL_UINTEGER -> DuckDBValue.UInt32(reader.u32().toUInt())
            CELL_UBIGINT -> DuckDBValue.UInt64(reader.u64().toULong())
            CELL_FLOAT -> DuckDBValue.Float32(reader.f32())
            CELL_DOUBLE -> DuckDBValue.Float64(reader.f64())
            CELL_HUGEINT -> {
                val lower = reader.u64().toULong()
                val upper = reader.i64()
                DuckDBValue.HugeInt(lower, upper)
            }
            CELL_UHUGEINT -> {
                val lower = reader.u64().toULong()
                val upper = reader.u64().toULong()
                DuckDBValue.UHugeInt(lower, upper)
            }
            CELL_DECIMAL -> {
                val width = reader.u8()
                val scale = reader.u8()
                val lower = reader.u64().toULong()
                val upper = reader.i64()
                DuckDBValue.Decimal(width, scale, lower, upper)
            }
            CELL_VARCHAR -> DuckDBValue.Text(reader.str())
            CELL_BLOB -> DuckDBValue.Blob(reader.bytes(reader.length()))
            CELL_DATE -> DuckDBValue.Date(reader.i32())
            CELL_TIME -> DuckDBValue.Time(reader.i64())
            CELL_TIMESTAMP -> DuckDBValue.Timestamp(reader.i64())
            CELL_INTERVAL -> DuckDBValue.Interval(reader.i32(), reader.i32(), reader.i64())
            CELL_TIMESTAMP_S -> DuckDBValue.TimestampS(reader.i64())
            CELL_TIMESTAMP_MS -> DuckDBValue.TimestampMs(reader.i64())
            CELL_TIMESTAMP_NS -> DuckDBValue.TimestampNs(reader.i64())
            CELL_TIMESTAMP_TZ -> DuckDBValue.TimestampTz(reader.i64())
            CELL_TIME_TZ -> DuckDBValue.TimeTz(reader.i64(), reader.i32())
            CELL_TIME_NS -> DuckDBValue.TimeNs(reader.i64())
            CELL_TIMESTAMP_TZ_NS -> DuckDBValue.TimestampTzNs(reader.i64())
            CELL_UUID -> {
                val mostSignificant = reader.u64().toULong()
                val leastSignificant = reader.u64().toULong()
                DuckDBValue.Uuid(formatUuid(mostSignificant, leastSignificant))
            }
            CELL_BIT -> {
                val raw = reader.bytes(reader.length())
                DuckDBValue.Bit(decodeBit(raw))
            }
            CELL_BIGNUM -> {
                val negative = reader.u8() != 0
                val magnitude = reader.bytes(reader.length())
                val text = magnitudeToDecimal(magnitude)
                DuckDBValue.BigNum(if (negative && text != "0") "-$text" else text)
            }
            CELL_ENUM -> DuckDBValue.Enum(reader.str())
            CELL_LIST -> {
                val count = reader.length()
                val values = ArrayList<DuckDBValue>(count)
                repeat(count) { values += decodeValue(reader) }
                DuckDBValue.ListValue(values)
            }
            CELL_ARRAY -> {
                val count = reader.length()
                val values = ArrayList<DuckDBValue>(count)
                repeat(count) { values += decodeValue(reader) }
                DuckDBValue.ArrayValue(values)
            }
            CELL_STRUCT -> {
                val count = reader.length()
                val fields = ArrayList<DuckDBField>(count)
                repeat(count) {
                    val name = reader.str()
                    fields += DuckDBField(name, decodeValue(reader))
                }
                DuckDBValue.StructValue(fields)
            }
            CELL_MAP -> {
                val count = reader.length()
                val entries = ArrayList<Pair<DuckDBValue, DuckDBValue>>(count)
                repeat(count) {
                    val key = decodeValue(reader)
                    val value = decodeValue(reader)
                    entries += key to value
                }
                DuckDBValue.MapValue(entries)
            }
            CELL_UNION -> {
                val tagIndex = reader.u8()
                val member = reader.str()
                val value = decodeValue(reader)
                DuckDBValue.UnionValue(tagIndex, member, value)
            }
            CELL_GEOMETRY -> DuckDBValue.Geometry(reader.bytes(reader.length()))
            else -> throw DuckDBException("unknown value tag $tag in result buffer")
        }
    }

    private fun Reader.length(): Int {
        val length = u32()
        if (length < 0) {
            throw DuckDBException("invalid length in result buffer")
        }
        return length
    }

    // ==================== UUID ====================

    private fun parseUuid(value: String): Pair<ULong, ULong> {
        val compact = value.replace("-", "")
        require(compact.length == 32) { "invalid UUID '$value'" }
        val most = compact.substring(0, 16).toULongOrNull(16)
            ?: throw IllegalArgumentException("invalid UUID '$value'")
        val least = compact.substring(16).toULongOrNull(16)
            ?: throw IllegalArgumentException("invalid UUID '$value'")
        return most to least
    }

    private fun formatUuid(mostSignificant: ULong, leastSignificant: ULong): String {
        fun hex(value: ULong): String = value.toString(16).padStart(16, '0')
        val hex = hex(mostSignificant) + hex(leastSignificant)
        return buildString(36) {
            append(hex, 0, 8)
            append('-')
            append(hex, 8, 12)
            append('-')
            append(hex, 12, 16)
            append('-')
            append(hex, 16, 20)
            append('-')
            append(hex, 20, 32)
        }
    }

    // ==================== BIT ====================

    private fun decodeBit(raw: ByteArray): String {
        if (raw.size < 2) {
            throw DuckDBException("invalid BIT payload")
        }
        val padding = raw[0].toInt() and 0xFF
        if (padding > 7) {
            throw DuckDBException("invalid BIT padding")
        }
        val result = StringBuilder((raw.size - 1) * 8 - padding)
        for (bitIndex in padding until 8) {
            val byte = raw[1].toInt() and 0xFF
            result.append(if (byte and (1 shl (7 - bitIndex)) != 0) '1' else '0')
        }
        for (byteIndex in 2 until raw.size) {
            val byte = raw[byteIndex].toInt() and 0xFF
            for (bitIndex in 0 until 8) {
                result.append(if (byte and (1 shl (7 - bitIndex)) != 0) '1' else '0')
            }
        }
        return result.toString()
    }

    private fun encodeBit(bits: String): ByteArray {
        require(bits.isNotEmpty()) { "BIT value must not be empty" }
        require(bits.all { it == '0' || it == '1' }) { "BIT value must contain only '0' and '1'" }
        val padding = (8 - bits.length % 8) % 8
        val byteCount = (bits.length + 7) / 8
        val raw = ByteArray(1 + byteCount)
        raw[0] = padding.toByte()
        val totalBits = byteCount * 8
        for (index in 0 until totalBits) {
            val bit = if (index < padding) '1' else bits[index - padding]
            if (bit == '1') {
                val byteIndex = 1 + index / 8
                raw[byteIndex] = (raw[byteIndex].toInt() or (1 shl (7 - index % 8))).toByte()
            }
        }
        return raw
    }

    // ==================== BIGNUM ====================

    private fun magnitudeToDecimal(magnitude: ByteArray): String {
        if (magnitude.isEmpty()) {
            return "0"
        }
        val work = magnitude.copyOf()
        val digits = StringBuilder()
        while (true) {
            var remainder = 0
            var allZero = true
            for (index in work.indices) {
                val current = remainder * 256 + (work[index].toInt() and 0xFF)
                val quotient = current / 10
                work[index] = quotient.toByte()
                remainder = current % 10
                if (quotient != 0) {
                    allZero = false
                }
            }
            digits.append(('0'.code + remainder).toChar())
            if (allZero) {
                break
            }
        }
        return digits.reverse().toString().trimStart('0').ifEmpty { "0" }
    }

    private fun decimalToMagnitude(value: String): Pair<Boolean, ByteArray> {
        require(value.isNotEmpty()) { "BIGNUM value must not be empty" }
        var digits = value
        var negative = false
        if (digits.startsWith("-")) {
            negative = true
            digits = digits.substring(1)
        } else if (digits.startsWith("+")) {
            digits = digits.substring(1)
        }
        require(digits.isNotEmpty() && digits.all { it in '0'..'9' }) {
            "invalid BIGNUM value '$value'"
        }
        digits = digits.trimStart('0').ifEmpty { "0" }
        if (digits == "0") {
            return false to byteArrayOf(0)
        }
        val littleEndian = ArrayList<Byte>()
        var current = digits
        while (current != "0") {
            var remainder = 0
            val quotient = StringBuilder()
            for (character in current) {
                val digit = remainder * 10 + (character - '0')
                val q = digit / 256
                remainder = digit % 256
                if (quotient.isNotEmpty() || q != 0) {
                    quotient.append(('0'.code + q).toChar())
                }
            }
            littleEndian += remainder.toByte()
            current = quotient.toString().ifEmpty { "0" }
        }
        return negative to littleEndian.reversed().toByteArray()
    }

    // ==================== Byte plumbing ====================

    private class Writer(initialCapacity: Int = 32) {
        private var buffer = ByteArray(initialCapacity)
        private var size = 0

        private fun ensure(extra: Int) {
            val required = size + extra
            if (required <= buffer.size) {
                return
            }
            var capacity = buffer.size
            while (capacity < required) {
                capacity *= 2
            }
            buffer = buffer.copyOf(capacity)
        }

        fun u8(value: Int) {
            ensure(1)
            buffer[size++] = value.toByte()
        }

        fun u16(value: Int) {
            ensure(2)
            buffer[size++] = value.toByte()
            buffer[size++] = (value ushr 8).toByte()
        }

        fun u32(value: Int) {
            ensure(4)
            buffer[size++] = value.toByte()
            buffer[size++] = (value ushr 8).toByte()
            buffer[size++] = (value ushr 16).toByte()
            buffer[size++] = (value ushr 24).toByte()
        }

        fun u64(value: Long) {
            ensure(8)
            for (shift in 0 until 64 step 8) {
                buffer[size++] = (value ushr shift).toByte()
            }
        }

        fun i32(value: Int) = u32(value)

        fun i64(value: Long) = u64(value)

        fun f32(value: Float) = u32(value.toRawBits())

        fun f64(value: Double) = u64(value.toRawBits())

        fun bytes(value: ByteArray) {
            ensure(value.size)
            value.copyInto(buffer, size)
            size += value.size
        }

        fun str(value: String) {
            val encoded = value.encodeToByteArray()
            u32(encoded.size)
            bytes(encoded)
        }

        fun toByteArray(): ByteArray = buffer.copyOf(size)
    }

    private class Reader(private val data: ByteArray) {
        var position = 0
            private set

        fun remaining(): Int = data.size - position

        private fun require(count: Int) {
            if (count < 0 || position > data.size - count) {
                throw DuckDBException("truncated result buffer")
            }
        }

        fun u8(): Int {
            require(1)
            return data[position++].toInt() and 0xFF
        }

        fun u16(): Int {
            require(2)
            val value = (data[position].toInt() and 0xFF) or
                ((data[position + 1].toInt() and 0xFF) shl 8)
            position += 2
            return value
        }

        fun u32(): Int {
            require(4)
            val value = (data[position].toInt() and 0xFF) or
                ((data[position + 1].toInt() and 0xFF) shl 8) or
                ((data[position + 2].toInt() and 0xFF) shl 16) or
                ((data[position + 3].toInt() and 0xFF) shl 24)
            position += 4
            return value
        }

        fun u64(): Long {
            require(8)
            var value = 0L
            for (index in 0 until 8) {
                value = value or ((data[position + index].toLong() and 0xFFL) shl (8 * index))
            }
            position += 8
            return value
        }

        fun i32(): Int = u32()

        fun i64(): Long = u64()

        fun f32(): Float = Float.fromBits(u32())

        fun f64(): Double = Double.fromBits(u64())

        fun bytes(count: Int): ByteArray {
            require(count)
            val result = data.copyOfRange(position, position + count)
            position += count
            return result
        }

        fun str(): String {
            val length = u32()
            if (length < 0) {
                throw DuckDBException("invalid string length in result buffer")
            }
            return bytes(length).decodeToString()
        }
    }
}
