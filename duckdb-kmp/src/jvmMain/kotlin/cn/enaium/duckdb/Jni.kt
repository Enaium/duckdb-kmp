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
 * JNI bridge shared by the JVM and Android targets.
 *
 * Every `external fun` maps 1:1 to a `Java_cn_enaium_duckdb_Jni_<name>`
 * function in `jni/duckdb_jni.cpp`.
 */
internal object Jni {
    init {
        NativeLoader.load()
    }

    external fun nativeLibraryVersion(): String

    external fun nativeOpen(path: ByteArray, config: ByteArray): Long

    external fun nativeClose(database: Long)

    external fun nativeConnect(database: Long): Long

    external fun nativeDisconnect(connection: Long)

    external fun nativeInterrupt(connection: Long)

    external fun nativeQuery(connection: Long, sql: ByteArray): ByteArray

    external fun nativePrepare(connection: Long, sql: ByteArray): Long

    external fun nativePreparedParameterCount(prepared: Long): Int

    external fun nativeClearBindings(prepared: Long)

    external fun nativeBindValue(prepared: Long, index: Int, value: ByteArray)

    external fun nativeExecutePrepared(prepared: Long): ByteArray

    external fun nativeDestroyPrepared(prepared: Long)

    external fun nativeAppenderCreate(connection: Long, schema: ByteArray, table: ByteArray): Long

    external fun nativeAppendValue(appender: Long, value: ByteArray)

    external fun nativeAppendDefault(appender: Long)

    external fun nativeAppenderEndRow(appender: Long)

    external fun nativeAppenderFlush(appender: Long)

    external fun nativeAppenderClose(appender: Long)

    external fun nativeConfigCount(): Int

    external fun nativeConfigFlag(index: Int): Array<String>?
}
