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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DuckDBTest {

    private inline fun <T> withDatabase(
        config: Map<String, String> = emptyMap(),
        block: (DuckDB) -> T,
    ): T {
        val database = DuckDB.open(config = config)
        try {
            return block(database)
        } finally {
            database.close()
        }
    }

    private inline fun <T> withConnection(block: (DuckDBConnection) -> T): T =
        withDatabase { database ->
            val connection = database.connect()
            try {
                block(connection)
            } finally {
                connection.close()
            }
        }

    @Test
    fun versionIsReported() {
        val version = DuckDB.version()
        assertTrue(version.isNotBlank(), "empty version")
        assertEquals("2.0.1", version.trimStart('v').substringBefore('-'))
    }

    @Test
    fun simpleQuery() {
        withConnection { connection ->
            val result = connection.query(
                "SELECT 42 AS answer, 'hello' AS greeting, 3.5::DOUBLE AS ratio, TRUE AS flag, NULL AS nothing",
            )
            assertEquals(DuckDBResultType.QUERY_RESULT, result.returnType)
            assertEquals(1, result.rowCount)
            assertEquals(5, result.columnCount)
            assertEquals(
                listOf("answer", "greeting", "ratio", "flag", "nothing"),
                result.columns.map { it.name },
            )
            assertEquals(DuckDBType.INTEGER, result.columns[0].type)
            assertEquals(DuckDBType.VARCHAR, result.columns[1].type)
            assertEquals(DuckDBType.DOUBLE, result.columns[2].type)
            assertEquals(DuckDBType.BOOLEAN, result.columns[3].type)

            val row = result.rows.single()
            assertEquals(DuckDBValue.Int32(42), row[0])
            assertEquals(DuckDBValue.Text("hello"), row[1])
            assertEquals(DuckDBValue.Float64(3.5), row[2])
            assertEquals(DuckDBValue.Bool(true), row[3])
            assertEquals(DuckDBValue.Null, row[4])
            assertEquals(DuckDBValue.Text("hello"), result.value(0, "greeting"))
        }
    }

    @Test
    fun emptyAndNumericColumns() {
        withConnection { connection ->
            val empty = connection.query("SELECT 1 AS one WHERE FALSE")
            assertEquals(0, empty.rowCount)
            assertEquals(1, empty.columnCount)

            val negative = connection.query("SELECT '-2147483648'::INTEGER AS a, 9223372036854775807::BIGINT AS b")
            assertEquals(DuckDBValue.Int32(Int.MIN_VALUE), negative.rows[0][0])
            assertEquals(DuckDBValue.Int64(Long.MAX_VALUE), negative.rows[0][1])
        }
    }

    @Test
    fun createInsertSelect() {
        withConnection { connection ->
            val create = connection.query(
                "CREATE TABLE people (id INTEGER, name VARCHAR, score DOUBLE, active BOOLEAN)",
            )
            assertEquals(DuckDBResultType.NOTHING, create.returnType)
            assertEquals(0, create.rowCount)

            val changed = connection.execute(
                "INSERT INTO people VALUES " +
                    "(1, 'Alice', 9.5, TRUE), (2, 'Bob', NULL, FALSE), (3, 'Carol', 7.25, TRUE)",
            )
            assertEquals(3, changed)

            val select = connection.query(
                "SELECT id, name, score, active FROM people ORDER BY id",
            )
            assertEquals(3, select.rowCount)
            assertEquals(
                listOf(
                    DuckDBValue.Int32(1),
                    DuckDBValue.Text("Alice"),
                    DuckDBValue.Float64(9.5),
                    DuckDBValue.Bool(true),
                ),
                select.rows[0],
            )
            assertEquals(DuckDBValue.Null, select.value(1, "score"))
            assertEquals(DuckDBValue.Text("Carol"), select.value(2, 1))

            val updated = connection.execute("UPDATE people SET score = 1.0 WHERE id = 2")
            assertEquals(1, updated)
            val deleted = connection.execute("DELETE FROM people WHERE id = 3")
            assertEquals(1, deleted)
            val count = connection.query("SELECT count(*) FROM people")
            assertEquals(DuckDBValue.Int64(2), count.rows[0][0])
        }
    }

    @Test
    fun chunkedResultIteration() {
        withConnection { connection ->
            val result = connection.query("SELECT i FROM range(5000) t(i) ORDER BY i")
            assertEquals(5000, result.rowCount)
            assertEquals(DuckDBValue.Int64(0), result.rows.first()[0])
            assertEquals(DuckDBValue.Int64(2048), result.rows[2048][0])
            assertEquals(DuckDBValue.Int64(4999), result.rows.last()[0])
        }
    }

    @Test
    fun integerAndHugeIntegerValues() {
        withConnection { connection ->
            val result = connection.query(
                "SELECT 1::TINYINT, 2::SMALLINT, 3::INTEGER, 4::BIGINT, " +
                    "5::UTINYINT, 6::USMALLINT, 7::UINTEGER, 8::UBIGINT, " +
                    "1.5::FLOAT, 2.5::DOUBLE, 123456789012345678901234567890::HUGEINT, " +
                    "18446744073709551615::UBIGINT",
            )
            val row = result.rows.single()
            assertEquals(DuckDBValue.Int8(1), row[0])
            assertEquals(DuckDBValue.Int16(2), row[1])
            assertEquals(DuckDBValue.Int32(3), row[2])
            assertEquals(DuckDBValue.Int64(4), row[3])
            assertEquals(DuckDBValue.UInt8(5u.toUByte()), row[4])
            assertEquals(DuckDBValue.UInt16(6u.toUShort()), row[5])
            assertEquals(DuckDBValue.UInt32(7u), row[6])
            assertEquals(DuckDBValue.UInt64(8uL), row[7])
            assertEquals(DuckDBValue.Float32(1.5f), row[8])
            assertEquals(DuckDBValue.Float64(2.5), row[9])
            assertEquals("123456789012345678901234567890", row[10].toString())
            assertEquals(
                DuckDBValue.UInt64(ULong.MAX_VALUE),
                row[11],
            )

            val negative = connection.query("SELECT -123456789012345678901234567890::HUGEINT, -1::HUGEINT")
            assertEquals("-123456789012345678901234567890", negative.rows[0][0].toString())
            assertEquals("-1", negative.rows[0][1].toString())

            val huge = connection.query("SELECT '170141183460469231731687303715884105727'::HUGEINT")
            assertEquals(
                "170141183460469231731687303715884105727",
                huge.rows[0][0].toString(),
            )

            val uhuge = connection.query("SELECT '340282366920938463463374607431768211455'::UHUGEINT")
            assertEquals(
                DuckDBValue.UHugeInt(ULong.MAX_VALUE, ULong.MAX_VALUE),
                uhuge.rows[0][0],
            )
            assertEquals(
                "340282366920938463463374607431768211455",
                uhuge.rows[0][0].toString(),
            )
        }
    }

    @Test
    fun decimalValues() {
        withConnection { connection ->
            val result = connection.query(
                "SELECT 123.45::DECIMAL(10, 2), (-0.05)::DECIMAL(6, 3), 0.00::DECIMAL(5, 2)",
            )
            val row = result.rows.single()
            val positive = row[0] as DuckDBValue.Decimal
            assertEquals(10, positive.width)
            assertEquals(2, positive.scale)
            assertEquals("123.45", positive.toString())
            assertEquals("12345", positive.unscaled)

            val negative = row[1] as DuckDBValue.Decimal
            assertEquals(6, negative.width)
            assertEquals(3, negative.scale)
            assertEquals("-0.050", negative.toString())

            assertEquals("0.00", row[2].toString())
        }
    }

    @Test
    fun temporalAndBinaryValues() {
        withConnection { connection ->
            val result = connection.query(
                "SELECT DATE '1970-01-02', TIME '01:02:03.000004', " +
                    "TIMESTAMP '1970-01-01 00:00:01.5', INTERVAL 1 MONTH, " +
                    "'\\xDE\\xAD\\xBE\\xEF'::BLOB, " +
                    "'00000000-0000-0000-0000-000000000001'::UUID, " +
                    "'10101'::BIT, " +
                    "'123456789012345678901234567890'::BIGNUM, " +
                    "'2024-01-02T03:04:05'::TIMESTAMP_S, " +
                    "'2024-01-02T03:04:05.123'::TIMESTAMP_MS, " +
                    "'2024-01-02T03:04:05.123456'::TIMESTAMPTZ",
            )
            val row = result.rows.single()
            assertEquals(DuckDBValue.Date(1), row[0])
            assertEquals(DuckDBValue.Time(3_723_000_004L), row[1])
            assertEquals(DuckDBValue.Timestamp(1_500_000L), row[2])
            assertEquals(DuckDBValue.Interval(1, 0, 0), row[3])
            assertEquals(DuckDBValue.Blob(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte())), row[4])
            assertEquals(DuckDBValue.Uuid("00000000-0000-0000-0000-000000000001"), row[5])
            assertEquals(DuckDBValue.Bit("10101"), row[6])
            assertEquals(DuckDBValue.BigNum("123456789012345678901234567890"), row[7])
            assertTrue(row[8] is DuckDBValue.TimestampS)
            assertTrue(row[9] is DuckDBValue.TimestampMs)
            assertTrue(row[10] is DuckDBValue.TimestampTz)

            val negativeBigNum = connection.query("SELECT '-98765432109876543210'::BIGNUM, '0'::BIGNUM")
            assertEquals(DuckDBValue.BigNum("-98765432109876543210"), negativeBigNum.rows[0][0])
            assertEquals(DuckDBValue.BigNum("0"), negativeBigNum.rows[0][1])
        }
    }

    @Test
    fun enumValues() {
        withConnection { connection ->
            connection.execute("CREATE TYPE mood AS ENUM ('sad', 'ok', 'happy')")
            connection.execute("CREATE TABLE moods (m mood)")
            connection.execute("INSERT INTO moods VALUES ('happy'), ('sad')")
            val result = connection.query("SELECT m FROM moods ORDER BY m DESC")
            assertEquals(DuckDBType.ENUM, result.columns[0].type)
            assertEquals(DuckDBValue.Enum("happy"), result.rows[0][0])
            assertEquals(DuckDBValue.Enum("sad"), result.rows[1][0])
        }
    }

    @Test
    fun nestedValues() {
        withConnection { connection ->
            val result = connection.query(
                "SELECT [1, NULL, 3] AS list_value, " +
                    "{'a': 1, 'b': 'x'} AS struct_value, " +
                    "MAP([1, 2], ['one', 'two']) AS map_value, " +
                    "[10, 20]::INTEGER[2] AS array_value",
            )
            assertEquals(DuckDBType.LIST, result.columns[0].type)
            assertEquals(DuckDBType.STRUCT, result.columns[1].type)
            assertEquals(DuckDBType.MAP, result.columns[2].type)
            assertEquals(DuckDBType.ARRAY, result.columns[3].type)

            val row = result.rows.single()
            assertEquals(
                DuckDBValue.ListValue(
                    listOf(DuckDBValue.Int32(1), DuckDBValue.Null, DuckDBValue.Int32(3)),
                ),
                row[0],
            )
            assertEquals(
                DuckDBValue.StructValue(
                    listOf(
                        DuckDBField("a", DuckDBValue.Int32(1)),
                        DuckDBField("b", DuckDBValue.Text("x")),
                    ),
                ),
                row[1],
            )
            assertEquals(
                DuckDBValue.Int32(1),
                (row[1] as DuckDBValue.StructValue)["a"],
            )
            assertEquals(
                DuckDBValue.MapValue(
                    listOf(
                        DuckDBValue.Int32(1) to DuckDBValue.Text("one"),
                        DuckDBValue.Int32(2) to DuckDBValue.Text("two"),
                    ),
                ),
                row[2],
            )
            assertEquals(
                DuckDBValue.ArrayValue(listOf(DuckDBValue.Int32(10), DuckDBValue.Int32(20))),
                row[3],
            )

            val nested = connection.query("SELECT {'nums': [1, 2], 'flag': true} AS s")
            assertEquals(
                DuckDBValue.StructValue(
                    listOf(
                        DuckDBField(
                            "nums",
                            DuckDBValue.ListValue(listOf(DuckDBValue.Int32(1), DuckDBValue.Int32(2))),
                        ),
                        DuckDBField("flag", DuckDBValue.Bool(true)),
                    ),
                ),
                nested.rows[0][0],
            )
        }
    }

    @Test
    fun unionValues() {
        withConnection { connection ->
            connection.execute("CREATE TABLE unions (v UNION(a INTEGER, b VARCHAR))")
            connection.execute("INSERT INTO unions VALUES (union_value(a := 42)), (union_value(b := 'text'))")
            val result = connection.query("SELECT v FROM unions")
            assertEquals(DuckDBType.UNION, result.columns[0].type)
            assertEquals(
                DuckDBValue.UnionValue(0, "a", DuckDBValue.Int32(42)),
                result.rows[0][0],
            )
            assertEquals(
                DuckDBValue.UnionValue(1, "b", DuckDBValue.Text("text")),
                result.rows[1][0],
            )
        }
    }

    @Test
    fun preparedStatementInsertAndQuery() {
        withConnection { connection ->
            connection.execute("CREATE TABLE items (id INTEGER, name VARCHAR, price DECIMAL(8, 2), tag VARCHAR)")
            connection.prepare("INSERT INTO items VALUES (?, ?, ?, ?)").let { statement ->
                try {
                    assertEquals(4, statement.parameterCount)
                    statement.bind(1, 1)
                    statement.bind(2, "alpha")
                    statement.bind(3, DuckDBValue.Decimal(8, 2, 1234uL, 0))
                    statement.bindNull(4)
                    assertEquals(1, statement.execute().rowsChanged)

                    statement.bind(1, 2)
                    statement.bind(2, "beta")
                    statement.bind(3, DuckDBValue.Decimal(8, 2, 50uL, 0))
                    statement.bind(4, "tagged")
                    assertEquals(1, statement.execute().rowsChanged)
                } finally {
                    statement.close()
                }
            }

            connection.prepare("SELECT name, price, tag FROM items WHERE id = ?").let { statement ->
                try {
                    statement.bind(1, 2L)
                    val result = statement.execute()
                    assertEquals(1, result.rowCount)
                    assertEquals(DuckDBValue.Text("beta"), result.value(0, 0))
                    assertEquals("0.50", result.value(0, 1).toString())
                    assertEquals(DuckDBValue.Text("tagged"), result.value(0, 2))

                    statement.clearBindings()
                    statement.bind(1, 1)
                    val first = statement.execute()
                    assertEquals(DuckDBValue.Text("alpha"), first.value(0, 0))
                    assertEquals("12.34", first.value(0, 1).toString())
                    assertEquals(DuckDBValue.Null, first.value(0, 2))
                } finally {
                    statement.close()
                }
            }
        }
    }

    @Test
    fun preparedStatementParameterTypes() {
        withConnection { connection ->
            connection.prepare(
                "SELECT ?::BOOLEAN, ?::TINYINT, ?::SMALLINT, ?::INTEGER, ?::BIGINT, " +
                    "?::DOUBLE, ?::VARCHAR, ?::BLOB, ?::DATE, ?::TIMESTAMP, ?::INTERVAL",
            ).let { statement ->
                try {
                    assertEquals(11, statement.parameterCount)
                    statement.bind(1, true)
                    statement.bind(2, 7.toByte())
                    statement.bind(3, 300.toShort())
                    statement.bind(4, 40_000)
                    statement.bind(5, 9_000_000_000L)
                    statement.bind(6, 2.5)
                    statement.bind(7, "text")
                    statement.bind(8, byteArrayOf(1, 2, 3))
                    statement.bind(9, DuckDBValue.Date(1))
                    statement.bind(10, DuckDBValue.Timestamp(1_500_000L))
                    statement.bind(11, DuckDBValue.Interval(1, 2, 3_000_000L))
                    val row = statement.execute().rows.single()
                    assertEquals(DuckDBValue.Bool(true), row[0])
                    assertEquals(DuckDBValue.Int8(7), row[1])
                    assertEquals(DuckDBValue.Int16(300), row[2])
                    assertEquals(DuckDBValue.Int32(40_000), row[3])
                    assertEquals(DuckDBValue.Int64(9_000_000_000L), row[4])
                    assertEquals(DuckDBValue.Float64(2.5), row[5])
                    assertEquals(DuckDBValue.Text("text"), row[6])
                    assertEquals(DuckDBValue.Blob(byteArrayOf(1, 2, 3)), row[7])
                    assertEquals(DuckDBValue.Date(1), row[8])
                    assertEquals(DuckDBValue.Timestamp(1_500_000L), row[9])
                    assertEquals(DuckDBValue.Interval(1, 2, 3_000_000L), row[10])
                } finally {
                    statement.close()
                }
            }
        }
    }

    @Test
    fun preparedStatementSpecialBindings() {
        withConnection { connection ->
            connection.prepare(
                "SELECT ?::UUID, ?::BIT, ?::BIGNUM, ?::HUGEINT, ?::UHUGEINT, ?::TIMESTAMPTZ",
            ).let { st ->
                try {
                    st.bind(1, DuckDBValue.Uuid("12345678-1234-5678-1234-567812345678"))
                    st.bind(2, DuckDBValue.Bit("10101"))
                    st.bind(3, DuckDBValue.BigNum("-98765432109876543210"))
                    st.bind(4, DuckDBValue.HugeInt(123uL, 0L))
                    st.bind(5, DuckDBValue.UHugeInt(456uL, 0uL))
                    st.bind(6, DuckDBValue.TimestampTz(1_000_000L))
                    val row = st.execute().rows.single()
                    assertEquals(DuckDBValue.Uuid("12345678-1234-5678-1234-567812345678"), row[0])
                    assertEquals(DuckDBValue.Bit("10101"), row[1])
                    assertEquals(DuckDBValue.BigNum("-98765432109876543210"), row[2])
                    assertEquals("123", row[3].toString())
                    assertEquals("456", row[4].toString())
                    assertEquals(DuckDBValue.TimestampTz(1_000_000L), row[5])
                } finally {
                    st.close()
                }
            }
        }
    }

    @Test
    fun preparedStatementErrorsAndLifecycle() {
        withConnection { connection ->
            assertFailsWith<DuckDBException> {
                connection.prepare("SELECT * FROM missing_table")
            }
            connection.prepare("SELECT ?").let { statement ->
                assertFailsWith<IllegalArgumentException> { statement.bind(0, 1) }
                assertFailsWith<DuckDBException> { statement.bind(5, 1) }
                statement.close()
                assertFailsWith<DuckDBException> { statement.execute() }
                // Closing twice is a no-op.
                statement.close()
            }
        }
    }

    @Test
    fun appender() {
        withConnection { connection ->
            connection.execute("CREATE TABLE appended (id INTEGER, name VARCHAR, score DOUBLE)")
            connection.appender("appended").let { appender ->
                try {
                    appender.append(1)
                    appender.append("one")
                    appender.append(1.5)
                    appender.endRow()
                    appender.append(2)
                    appender.append("two")
                    appender.appendNull()
                    appender.endRow()
                    appender.flush()
                } finally {
                    appender.close()
                }
            }
            val result = connection.query("SELECT id, name, score FROM appended ORDER BY id")
            assertEquals(
                listOf(
                    listOf(
                        DuckDBValue.Int32(1),
                        DuckDBValue.Text("one"),
                        DuckDBValue.Float64(1.5),
                    ),
                    listOf(
                        DuckDBValue.Int32(2),
                        DuckDBValue.Text("two"),
                        DuckDBValue.Null,
                    ),
                ),
                result.rows,
            )
        }
    }

    @Test
    fun appenderDefaultAndAppendValue() {
        withConnection { connection ->
            connection.execute("CREATE TABLE defaults (id INTEGER, value INTEGER DEFAULT 7)")
            connection.appender("defaults").let { appender ->
                try {
                    appender.append(DuckDBValue.Int32(1))
                    appender.appendDefault()
                    appender.endRow()
                    appender.append(DuckDBValue.Int32(2))
                    appender.append(DuckDBValue.Int32(9))
                    appender.endRow()
                } finally {
                    appender.close()
                }
            }
            val result = connection.query("SELECT id, value FROM defaults ORDER BY id")
            assertEquals(
                listOf(
                    listOf(DuckDBValue.Int32(1), DuckDBValue.Int32(7)),
                    listOf(DuckDBValue.Int32(2), DuckDBValue.Int32(9)),
                ),
                result.rows,
            )
        }
    }

    @Test
    fun queriesAndErrors() {
        withConnection { connection ->
            val error = assertFailsWith<DuckDBException> {
                connection.query("SELECT * FROM this_table_does_not_exist")
            }
            assertTrue(error.message?.isNotBlank() == true, "empty error message")

            val syntaxError = assertFailsWith<DuckDBException> {
                connection.query("SELEC 1")
            }
            assertTrue(syntaxError.message?.isNotBlank() == true, "empty syntax error message")
        }
    }

    @Test
    fun databaseConfigurationAndOptions() {
        val options = DuckDB.configOptions()
        assertTrue(options.isNotEmpty(), "expected config options")
        assertTrue(options.any { it.name == "threads" }, "expected the threads config option")
        assertTrue(options.first { it.name == "threads" }.description.isNotBlank())

        withDatabase(config = mapOf("threads" to "1")) { database ->
            database.connect().let { connection ->
                try {
                    val result = connection.query("SELECT 1")
                    assertEquals(DuckDBValue.Int32(1), result.rows[0][0])
                } finally {
                    connection.close()
                }
            }
        }

        assertFailsWith<DuckDBException> {
            DuckDB.open(":memory:", mapOf("this_option_does_not_exist" to "1"))
        }
    }

    @Test
    fun closedHandlesThrowAndCloseIsIdempotent() {
        val database = DuckDB.open()
        val connection = database.connect()
        connection.close()
        assertFailsWith<DuckDBException> { connection.query("SELECT 1") }
        assertFailsWith<DuckDBException> { connection.prepare("SELECT 1") }
        assertFalse(connection.isOpen)
        connection.close()

        val connection2 = database.connect()
        database.close()
        assertFalse(database.isOpen)
        assertFalse(connection2.isOpen)
        assertFailsWith<DuckDBException> { connection2.query("SELECT 1") }
        assertFailsWith<DuckDBException> { database.connect() }
        database.close()
    }

    @Test
    fun databaseStateIsSharedAcrossConnections() {
        withDatabase { database ->
            database.connect().use { connection ->
                connection.execute("CREATE TABLE shared (value INTEGER)")
                connection.execute("INSERT INTO shared VALUES (7)")
            }
            database.connect().use { connection ->
                val result = connection.query("SELECT value FROM shared")
                assertEquals(DuckDBValue.Int32(7), result.rows.single().single())
            }
        }
    }

    @Test
    fun autoCloseableUse() {
        val database = DuckDB.open()
        database.use { db ->
            db.connect().use { connection ->
                assertEquals(DuckDBValue.Int32(1), connection.query("SELECT 1").rows[0][0])
                connection.prepare("SELECT 1").use { statement ->
                    assertEquals(1, statement.execute().rows[0][0].let { (it as DuckDBValue.Int32).value })
                }
            }
        }
        assertFalse(database.isOpen)
    }

    @Test
    fun resultAccessors() {
        withConnection { connection ->
            val result = connection.query("SELECT 1 AS first, 'two' AS second")
            assertEquals(DuckDBValue.Int32(1), result.value(0, 0))
            assertEquals(DuckDBValue.Text("two"), result.value(0, "second"))
            assertEquals(listOf(DuckDBValue.Int32(1), DuckDBValue.Text("two")), result[0])
            assertFailsWith<DuckDBException> { result.value(0, "missing") }
            assertNotNull(result.columns)
        }
    }
}
