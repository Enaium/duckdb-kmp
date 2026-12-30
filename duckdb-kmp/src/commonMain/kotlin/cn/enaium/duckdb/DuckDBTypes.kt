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

@file:OptIn(kotlin.ExperimentalUnsignedTypes::class)

package cn.enaium.duckdb

/** Raised when DuckDB rejects an operation or fails to execute a query. */
class DuckDBException(message: String) : Exception(message)

/** Logical SQL types reported by DuckDB. [code] matches `duckdb_type`. */
enum class DuckDBType(val code: Int) {
    INVALID(0),
    BOOLEAN(1),
    TINYINT(2),
    SMALLINT(3),
    INTEGER(4),
    BIGINT(5),
    UTINYINT(6),
    USMALLINT(7),
    UINTEGER(8),
    UBIGINT(9),
    FLOAT(10),
    DOUBLE(11),
    TIMESTAMP(12),
    DATE(13),
    TIME(14),
    INTERVAL(15),
    HUGEINT(16),
    VARCHAR(17),
    BLOB(18),
    DECIMAL(19),
    TIMESTAMP_S(20),
    TIMESTAMP_MS(21),
    TIMESTAMP_NS(22),
    ENUM(23),
    LIST(24),
    STRUCT(25),
    MAP(26),
    UUID(27),
    UNION(28),
    BIT(29),
    TIME_TZ(30),
    TIMESTAMP_TZ(31),
    UHUGEINT(32),
    ARRAY(33),
    ANY(34),
    BIGNUM(35),
    SQLNULL(36),
    STRING_LITERAL(37),
    INTEGER_LITERAL(38),
    TIME_NS(39),
    GEOMETRY(40),
    VARIANT(41),
    TIMESTAMP_TZ_NS(42);

    companion object {
        fun fromCode(code: Int): DuckDBType =
            entries.firstOrNull { it.code == code } ?: INVALID
    }
}

/** One column of a [DuckDBResult]. */
data class DuckDBColumn(val name: String, val type: DuckDBType)

/** One named field of a [DuckDBValue.StructValue]. */
data class DuckDBField(val name: String, val value: DuckDBValue)

/** A configuration option reported by [DuckDB.configOptions]. */
data class DuckDBConfigOption(val name: String, val description: String)

/**
 * A materialized DuckDB value.
 *
 * Temporal values use DuckDB's native units: [Date] stores days since
 * 1970-01-01, [Time]/[Timestamp]/[TimestampTz] store microseconds, and the
 * suffixed timestamp/time variants store their respective units.
 * 128-bit values and [Decimal] keep the raw two's-complement halves; their
 * `toString()` produces the decimal representation.
 */
sealed class DuckDBValue {
    object Null : DuckDBValue()

    data class Bool(val value: Boolean) : DuckDBValue()

    data class Int8(val value: Byte) : DuckDBValue()

    data class Int16(val value: Short) : DuckDBValue()

    data class Int32(val value: Int) : DuckDBValue()

    data class Int64(val value: Long) : DuckDBValue()

    data class UInt8(val value: UByte) : DuckDBValue()

    data class UInt16(val value: UShort) : DuckDBValue()

    data class UInt32(val value: UInt) : DuckDBValue()

    data class UInt64(val value: ULong) : DuckDBValue()

    data class HugeInt(val lower: ULong, val upper: Long) : DuckDBValue() {
        override fun toString(): String = signedHugeIntToString(lower, upper)
    }

    data class UHugeInt(val lower: ULong, val upper: ULong) : DuckDBValue() {
        override fun toString(): String = unsigned128ToDecimal(lower, upper)
    }

    data class Float32(val value: Float) : DuckDBValue()

    data class Float64(val value: Double) : DuckDBValue()

    data class Decimal(val width: Int, val scale: Int, val lower: ULong, val upper: Long) : DuckDBValue() {
        /** Unscaled integer value as a decimal string. */
        val unscaled: String get() = signedHugeIntToString(lower, upper)

        override fun toString(): String = decimalToString(lower, upper, scale)
    }

    data class Text(val value: String) : DuckDBValue()

    class Blob(val value: ByteArray) : DuckDBValue() {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Blob && value.contentEquals(other.value))

        override fun hashCode(): Int = value.contentHashCode()

        override fun toString(): String = "Blob(${value.size} bytes)"
    }

    data class Date(val days: Int) : DuckDBValue()

    data class Time(val micros: Long) : DuckDBValue()

    data class Timestamp(val micros: Long) : DuckDBValue()

    data class TimestampS(val seconds: Long) : DuckDBValue()

    data class TimestampMs(val millis: Long) : DuckDBValue()

    data class TimestampNs(val nanos: Long) : DuckDBValue()

    data class TimestampTz(val micros: Long) : DuckDBValue()

    data class TimestampTzNs(val nanos: Long) : DuckDBValue()

    data class TimeTz(val micros: Long, val offsetSeconds: Int) : DuckDBValue()

    data class TimeNs(val nanos: Long) : DuckDBValue()

    data class Interval(val months: Int, val days: Int, val micros: Long) : DuckDBValue()

    /** Canonical UUID string, e.g. `"00000000-0000-0000-0000-000000000000"`. */
    data class Uuid(val value: String) : DuckDBValue()

    /** BIT value as a string of `'0'` and `'1'` characters. */
    data class Bit(val value: String) : DuckDBValue()

    /** Arbitrary-precision integer as a decimal string. */
    data class BigNum(val value: String) : DuckDBValue()

    data class Enum(val value: String) : DuckDBValue()

    class Geometry(val wkb: ByteArray) : DuckDBValue() {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Geometry && wkb.contentEquals(other.wkb))

        override fun hashCode(): Int = wkb.contentHashCode()

        override fun toString(): String = "Geometry(${wkb.size} bytes)"
    }

    data class ListValue(val values: List<DuckDBValue>) : DuckDBValue()

    data class ArrayValue(val values: List<DuckDBValue>) : DuckDBValue()

    data class StructValue(val fields: List<DuckDBField>) : DuckDBValue() {
        operator fun get(name: String): DuckDBValue? = fields.firstOrNull { it.name == name }?.value
    }

    data class MapValue(val entries: List<Pair<DuckDBValue, DuckDBValue>>) : DuckDBValue()

    data class UnionValue(val tag: Int, val member: String, val value: DuckDBValue) : DuckDBValue()
}

// ============================================================================
// 128-bit and decimal string helpers
// ============================================================================

private fun unsigned128ToDecimal(lower: ULong, upper: ULong): String {
    if (lower == 0uL && upper == 0uL) {
        return "0"
    }
    val limbs = uintArrayOf(
        (lower and 0xFFFFFFFFuL).toUInt(),
        (lower shr 32).toUInt(),
        (upper and 0xFFFFFFFFuL).toUInt(),
        (upper shr 32).toUInt(),
    )
    val digits = StringBuilder()
    while (limbs[0] != 0u || limbs[1] != 0u || limbs[2] != 0u || limbs[3] != 0u) {
        var remainder = 0uL
        for (i in 3 downTo 0) {
            val current = (remainder shl 32) or limbs[i].toULong()
            limbs[i] = (current / 10uL).toUInt()
            remainder = current % 10uL
        }
        digits.append(('0'.code + remainder.toInt()).toChar())
    }
    return digits.reverse().toString()
}

private fun signedHugeIntToString(lower: ULong, upper: Long): String {
    if (upper >= 0L) {
        return unsigned128ToDecimal(lower, upper.toULong())
    }
    // Two's-complement magnitude.
    val negatedLower = lower.inv() + 1uL
    val carry = if (negatedLower == 0uL) 1uL else 0uL
    val negatedUpper = upper.toULong().inv() + carry
    return "-" + unsigned128ToDecimal(negatedLower, negatedUpper)
}

private fun decimalToString(lower: ULong, upper: Long, scale: Int): String {
    val raw = signedHugeIntToString(lower, upper)
    if (scale <= 0) {
        return raw
    }
    val negative = raw.startsWith("-")
    val digits = if (negative) raw.substring(1) else raw
    val padded = if (digits.length <= scale) {
        "0".repeat(scale - digits.length + 1) + digits
    } else {
        digits
    }
    val split = padded.length - scale
    val formatted = padded.substring(0, split) + "." + padded.substring(split)
    return if (negative) "-$formatted" else formatted
}
