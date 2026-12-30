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

import kotlin.js.js

private val webInitialized: Unit by lazy {
    js(DUCKDB_WEB_INIT_JS)(DUCKDB_WASM_BASE64)
}

private external fun __duckdbWebLibraryVersion(): String

private external fun __duckdbWebLastError(): String

private external fun __duckdbWebOpen(path: ByteArray, config: ByteArray): Int

private external fun __duckdbWebClose(database: Int)

private external fun __duckdbWebConnect(database: Int): Int

private external fun __duckdbWebDisconnect(connection: Int)

private external fun __duckdbWebInterrupt(connection: Int)

private external fun __duckdbWebQuery(connection: Int, sql: ByteArray): ByteArray

private external fun __duckdbWebPrepare(connection: Int, sql: ByteArray): Int

private external fun __duckdbWebPreparedParameterCount(prepared: Int): Int

private external fun __duckdbWebClearBindings(prepared: Int): Boolean

private external fun __duckdbWebBindValue(prepared: Int, index: Int, value: ByteArray): Boolean

private external fun __duckdbWebExecutePrepared(prepared: Int): ByteArray

private external fun __duckdbWebDestroyPrepared(prepared: Int)

private external fun __duckdbWebAppenderCreate(
    connection: Int,
    schema: ByteArray,
    table: ByteArray,
): Int

private external fun __duckdbWebAppendValue(appender: Int, value: ByteArray): Boolean

private external fun __duckdbWebAppendDefault(appender: Int): Boolean

private external fun __duckdbWebAppenderEndRow(appender: Int): Boolean

private external fun __duckdbWebAppenderFlush(appender: Int): Boolean

private external fun __duckdbWebAppenderClose(appender: Int): Boolean

private external fun __duckdbWebConfigCount(): Int

private external fun __duckdbWebConfigFlag(index: Int): String

private fun pointer(value: Int): Long = value.toLong() and 0xFFFFFFFFL

internal actual fun webLibraryVersion(): String {
    webInitialized
    return __duckdbWebLibraryVersion()
}

internal actual fun webOpen(path: ByteArray, config: ByteArray): Long {
    webInitialized
    return pointer(__duckdbWebOpen(path, config))
}

internal actual fun webClose(database: Long) {
    webInitialized
    __duckdbWebClose(database.toInt())
}

internal actual fun webConnect(database: Long): Long {
    webInitialized
    return pointer(__duckdbWebConnect(database.toInt()))
}

internal actual fun webDisconnect(connection: Long) {
    webInitialized
    __duckdbWebDisconnect(connection.toInt())
}

internal actual fun webInterrupt(connection: Long) {
    webInitialized
    __duckdbWebInterrupt(connection.toInt())
}

internal actual fun webQuery(connection: Long, sql: ByteArray): ByteArray {
    webInitialized
    return __duckdbWebQuery(connection.toInt(), sql)
}

internal actual fun webPrepare(connection: Long, sql: ByteArray): Long {
    webInitialized
    return pointer(__duckdbWebPrepare(connection.toInt(), sql))
}

internal actual fun webPreparedParameterCount(prepared: Long): Int {
    webInitialized
    return __duckdbWebPreparedParameterCount(prepared.toInt())
}

internal actual fun webClearBindings(prepared: Long): Boolean {
    webInitialized
    return __duckdbWebClearBindings(prepared.toInt())
}

internal actual fun webBindValue(prepared: Long, index: Int, value: ByteArray): Boolean {
    webInitialized
    return __duckdbWebBindValue(prepared.toInt(), index, value)
}

internal actual fun webExecutePrepared(prepared: Long): ByteArray {
    webInitialized
    return __duckdbWebExecutePrepared(prepared.toInt())
}

internal actual fun webDestroyPrepared(prepared: Long) {
    webInitialized
    __duckdbWebDestroyPrepared(prepared.toInt())
}

internal actual fun webAppenderCreate(
    connection: Long,
    schema: ByteArray,
    table: ByteArray,
): Long {
    webInitialized
    return pointer(__duckdbWebAppenderCreate(connection.toInt(), schema, table))
}

internal actual fun webAppendValue(appender: Long, value: ByteArray): Boolean {
    webInitialized
    return __duckdbWebAppendValue(appender.toInt(), value)
}

internal actual fun webAppendDefault(appender: Long): Boolean {
    webInitialized
    return __duckdbWebAppendDefault(appender.toInt())
}

internal actual fun webAppenderEndRow(appender: Long): Boolean {
    webInitialized
    return __duckdbWebAppenderEndRow(appender.toInt())
}

internal actual fun webAppenderFlush(appender: Long): Boolean {
    webInitialized
    return __duckdbWebAppenderFlush(appender.toInt())
}

internal actual fun webAppenderClose(appender: Long): Boolean {
    webInitialized
    return __duckdbWebAppenderClose(appender.toInt())
}

internal actual fun webConfigCount(): Int {
    webInitialized
    return __duckdbWebConfigCount()
}

internal actual fun webConfigFlag(index: Int): String? {
    webInitialized
    return __duckdbWebConfigFlag(index).ifEmpty { null }
}

internal actual fun webLastError(): String {
    webInitialized
    return __duckdbWebLastError()
}
