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

// JVM and Android JVM implementation backed by the JNI bridge.

internal actual object PlatformDuckDB {
    actual fun libraryVersion(): String = Jni.nativeLibraryVersion()

    actual fun open(path: ByteArray, config: ByteArray): Long = Jni.nativeOpen(path, config)

    actual fun close(database: Long) = Jni.nativeClose(database)

    actual fun connect(database: Long): Long = Jni.nativeConnect(database)

    actual fun disconnect(connection: Long) = Jni.nativeDisconnect(connection)

    actual fun interrupt(connection: Long) = Jni.nativeInterrupt(connection)

    actual fun query(connection: Long, sql: ByteArray): ByteArray =
        Jni.nativeQuery(connection, sql)

    actual fun prepare(connection: Long, sql: ByteArray): Long =
        Jni.nativePrepare(connection, sql)

    actual fun preparedParameterCount(prepared: Long): Int =
        Jni.nativePreparedParameterCount(prepared)

    actual fun clearBindings(prepared: Long) = Jni.nativeClearBindings(prepared)

    actual fun bindValue(prepared: Long, index: Int, value: ByteArray) =
        Jni.nativeBindValue(prepared, index, value)

    actual fun executePrepared(prepared: Long): ByteArray =
        Jni.nativeExecutePrepared(prepared)

    actual fun destroyPrepared(prepared: Long) = Jni.nativeDestroyPrepared(prepared)

    actual fun appenderCreate(connection: Long, schema: ByteArray, table: ByteArray): Long =
        Jni.nativeAppenderCreate(connection, schema, table)

    actual fun appendValue(appender: Long, value: ByteArray) =
        Jni.nativeAppendValue(appender, value)

    actual fun appendDefault(appender: Long) = Jni.nativeAppendDefault(appender)

    actual fun appenderEndRow(appender: Long) = Jni.nativeAppenderEndRow(appender)

    actual fun appenderFlush(appender: Long) = Jni.nativeAppenderFlush(appender)

    actual fun appenderClose(appender: Long) = Jni.nativeAppenderClose(appender)

    actual fun configCount(): Int = Jni.nativeConfigCount()

    actual fun configFlag(index: Int): Pair<String, String>? {
        val flag = Jni.nativeConfigFlag(index) ?: return null
        return (flag.getOrNull(0) ?: "") to (flag.getOrNull(1) ?: "")
    }
}
