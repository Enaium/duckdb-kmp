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

@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package cn.enaium.duckdb

import kotlin.JsFun
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import org.khronos.webgl.toInt8Array

private val webInitialized: Unit by lazy {
    initDuckDBWeb(DUCKDB_WASM_BASE64)
}

@JsFun(DUCKDB_WEB_INIT_JS)
private external fun initDuckDBWeb(wasmBase64: String)

@JsFun("() => globalThis.__duckdbWebLibraryVersion()")
private external fun jsLibraryVersion(): String

@JsFun("() => globalThis.__duckdbWebLastError()")
private external fun jsLastError(): String

@JsFun("(path, config) => globalThis.__duckdbWebOpen(path, config)")
private external fun jsOpen(path: Int8Array, config: Int8Array): Int

@JsFun("(database) => globalThis.__duckdbWebClose(database)")
private external fun jsClose(database: Int)

@JsFun("(database) => globalThis.__duckdbWebConnect(database)")
private external fun jsConnect(database: Int): Int

@JsFun("(connection) => globalThis.__duckdbWebDisconnect(connection)")
private external fun jsDisconnect(connection: Int)

@JsFun("(connection) => globalThis.__duckdbWebInterrupt(connection)")
private external fun jsInterrupt(connection: Int)

@JsFun("(connection, sql) => globalThis.__duckdbWebQuery(connection, sql)")
private external fun jsQuery(connection: Int, sql: Int8Array): Int8Array

@JsFun("(connection, sql) => globalThis.__duckdbWebPrepare(connection, sql)")
private external fun jsPrepare(connection: Int, sql: Int8Array): Int

@JsFun("(prepared) => globalThis.__duckdbWebPreparedParameterCount(prepared)")
private external fun jsPreparedParameterCount(prepared: Int): Int

@JsFun("(prepared) => globalThis.__duckdbWebClearBindings(prepared)")
private external fun jsClearBindings(prepared: Int): Boolean

@JsFun("(prepared, index, value) => globalThis.__duckdbWebBindValue(prepared, index, value)")
private external fun jsBindValue(prepared: Int, index: Int, value: Int8Array): Boolean

@JsFun("(prepared) => globalThis.__duckdbWebExecutePrepared(prepared)")
private external fun jsExecutePrepared(prepared: Int): Int8Array

@JsFun("(prepared) => globalThis.__duckdbWebDestroyPrepared(prepared)")
private external fun jsDestroyPrepared(prepared: Int)

@JsFun("(connection, schema, table) => globalThis.__duckdbWebAppenderCreate(connection, schema, table)")
private external fun jsAppenderCreate(connection: Int, schema: Int8Array, table: Int8Array): Int

@JsFun("(appender, value) => globalThis.__duckdbWebAppendValue(appender, value)")
private external fun jsAppendValue(appender: Int, value: Int8Array): Boolean

@JsFun("(appender) => globalThis.__duckdbWebAppendDefault(appender)")
private external fun jsAppendDefault(appender: Int): Boolean

@JsFun("(appender) => globalThis.__duckdbWebAppenderEndRow(appender)")
private external fun jsAppenderEndRow(appender: Int): Boolean

@JsFun("(appender) => globalThis.__duckdbWebAppenderFlush(appender)")
private external fun jsAppenderFlush(appender: Int): Boolean

@JsFun("(appender) => globalThis.__duckdbWebAppenderClose(appender)")
private external fun jsAppenderClose(appender: Int): Boolean

@JsFun("() => globalThis.__duckdbWebConfigCount()")
private external fun jsConfigCount(): Int

@JsFun("(index) => globalThis.__duckdbWebConfigFlag(index)")
private external fun jsConfigFlag(index: Int): String

private fun pointer(value: Int): Long = value.toLong() and 0xFFFFFFFFL

internal actual fun webLibraryVersion(): String {
    webInitialized
    return jsLibraryVersion()
}

internal actual fun webOpen(path: ByteArray, config: ByteArray): Long {
    webInitialized
    return pointer(jsOpen(path.toInt8Array(), config.toInt8Array()))
}

internal actual fun webClose(database: Long) {
    webInitialized
    jsClose(database.toInt())
}

internal actual fun webConnect(database: Long): Long {
    webInitialized
    return pointer(jsConnect(database.toInt()))
}

internal actual fun webDisconnect(connection: Long) {
    webInitialized
    jsDisconnect(connection.toInt())
}

internal actual fun webInterrupt(connection: Long) {
    webInitialized
    jsInterrupt(connection.toInt())
}

internal actual fun webQuery(connection: Long, sql: ByteArray): ByteArray {
    webInitialized
    return jsQuery(connection.toInt(), sql.toInt8Array()).toByteArray()
}

internal actual fun webPrepare(connection: Long, sql: ByteArray): Long {
    webInitialized
    return pointer(jsPrepare(connection.toInt(), sql.toInt8Array()))
}

internal actual fun webPreparedParameterCount(prepared: Long): Int {
    webInitialized
    return jsPreparedParameterCount(prepared.toInt())
}

internal actual fun webClearBindings(prepared: Long): Boolean {
    webInitialized
    return jsClearBindings(prepared.toInt())
}

internal actual fun webBindValue(prepared: Long, index: Int, value: ByteArray): Boolean {
    webInitialized
    return jsBindValue(prepared.toInt(), index, value.toInt8Array())
}

internal actual fun webExecutePrepared(prepared: Long): ByteArray {
    webInitialized
    return jsExecutePrepared(prepared.toInt()).toByteArray()
}

internal actual fun webDestroyPrepared(prepared: Long) {
    webInitialized
    jsDestroyPrepared(prepared.toInt())
}

internal actual fun webAppenderCreate(
    connection: Long,
    schema: ByteArray,
    table: ByteArray,
): Long {
    webInitialized
    return pointer(
        jsAppenderCreate(connection.toInt(), schema.toInt8Array(), table.toInt8Array()),
    )
}

internal actual fun webAppendValue(appender: Long, value: ByteArray): Boolean {
    webInitialized
    return jsAppendValue(appender.toInt(), value.toInt8Array())
}

internal actual fun webAppendDefault(appender: Long): Boolean {
    webInitialized
    return jsAppendDefault(appender.toInt())
}

internal actual fun webAppenderEndRow(appender: Long): Boolean {
    webInitialized
    return jsAppenderEndRow(appender.toInt())
}

internal actual fun webAppenderFlush(appender: Long): Boolean {
    webInitialized
    return jsAppenderFlush(appender.toInt())
}

internal actual fun webAppenderClose(appender: Long): Boolean {
    webInitialized
    return jsAppenderClose(appender.toInt())
}

internal actual fun webConfigCount(): Int {
    webInitialized
    return jsConfigCount()
}

internal actual fun webConfigFlag(index: Int): String? {
    webInitialized
    return jsConfigFlag(index).ifEmpty { null }
}

internal actual fun webLastError(): String {
    webInitialized
    return jsLastError()
}
