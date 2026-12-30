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
 * Low-level platform bridge to the shared C facade (`jni/duckdb_kmp.cpp`).
 *
 * Handles are opaque native addresses stored as [Long]; 0 means null/closed.
 * Every method throws [DuckDBException] on failure with the native error
 * message.
 */
internal expect object PlatformDuckDB {
    fun libraryVersion(): String

    fun open(path: ByteArray, config: ByteArray): Long

    fun close(database: Long)

    fun connect(database: Long): Long

    fun disconnect(connection: Long)

    fun interrupt(connection: Long)

    fun query(connection: Long, sql: ByteArray): ByteArray

    fun prepare(connection: Long, sql: ByteArray): Long

    fun preparedParameterCount(prepared: Long): Int

    fun clearBindings(prepared: Long)

    fun bindValue(prepared: Long, index: Int, value: ByteArray)

    fun executePrepared(prepared: Long): ByteArray

    fun destroyPrepared(prepared: Long)

    fun appenderCreate(connection: Long, schema: ByteArray, table: ByteArray): Long

    fun appendValue(appender: Long, value: ByteArray)

    fun appendDefault(appender: Long)

    fun appenderEndRow(appender: Long)

    fun appenderFlush(appender: Long)

    fun appenderClose(appender: Long)

    fun configCount(): Int

    fun configFlag(index: Int): Pair<String, String>?
}
