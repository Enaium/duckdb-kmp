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

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package cn.enaium.duckdb

import duckdb_kmp.*
import kotlinx.cinterop.*

private const val ERR_LEN = 4096

private fun Long.toHandle(): COpaquePointer? =
    if (this == 0L) null else this.toCPointer<COpaque>()

private fun COpaquePointer?.toHandleLong(): Long = this?.rawValue?.toLong() ?: 0L

private fun errorMessage(err: CPointer<ByteVar>?): String =
    err?.toKString()?.takeIf { it.isNotEmpty() } ?: "DuckDB error"

private inline fun <T> ByteArray.withBytes(block: (CPointer<ByteVar>?, Int) -> T): T =
    if (isEmpty()) block(null, 0) else usePinned { block(it.addressOf(0), size) }

private fun CPointer<UByteVar>.readBytes(size: Int): ByteArray {
    if (size <= 0) return ByteArray(0)
    val result = ByteArray(size)
    result.usePinned { pinned ->
        duckdb_kmp_copy_bytes(pinned.addressOf(0), this, size)
    }
    return result
}

internal actual object PlatformDuckDB {
    actual fun libraryVersion(): String =
        duckdb_kmp_library_version()?.toKString() ?: ""

    actual fun open(path: ByteArray, config: ByteArray): Long = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        val out = alloc<COpaquePointerVar>()
        val rc = path.withBytes { pathPtr, pathLen ->
            config.withBytes { configPtr, configLen ->
                duckdb_kmp_open(
                    pathPtr,
                    pathLen,
                    configPtr?.reinterpret(),
                    configLen,
                    out.ptr,
                    err,
                    ERR_LEN,
                )
            }
        }
        if (rc != 0) throw DuckDBException(errorMessage(err))
        out.value.toHandleLong()
    }

    actual fun close(database: Long) {
        duckdb_kmp_close(database.toHandle())
    }

    actual fun connect(database: Long): Long = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        val out = alloc<COpaquePointerVar>()
        if (duckdb_kmp_connect(database.toHandle(), out.ptr, err, ERR_LEN) != 0) {
            throw DuckDBException(errorMessage(err))
        }
        out.value.toHandleLong()
    }

    actual fun disconnect(connection: Long) {
        duckdb_kmp_disconnect(connection.toHandle())
    }

    actual fun interrupt(connection: Long) {
        duckdb_kmp_interrupt(connection.toHandle())
    }

    actual fun query(connection: Long, sql: ByteArray): ByteArray = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        val size = alloc<LongVar>()
        val result = sql.withBytes { sqlPtr, sqlLen ->
            duckdb_kmp_query(connection.toHandle(), sqlPtr, sqlLen, size.ptr, err, ERR_LEN)
        }
        if (result == null) throw DuckDBException(errorMessage(err))
        try {
            result.readBytes(size.value.toInt())
        } finally {
            duckdb_kmp_free(result)
        }
    }

    actual fun prepare(connection: Long, sql: ByteArray): Long = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        val out = alloc<COpaquePointerVar>()
        val rc = sql.withBytes { sqlPtr, sqlLen ->
            duckdb_kmp_prepare(connection.toHandle(), sqlPtr, sqlLen, out.ptr, err, ERR_LEN)
        }
        if (rc != 0) throw DuckDBException(errorMessage(err))
        out.value.toHandleLong()
    }

    actual fun preparedParameterCount(prepared: Long): Int =
        duckdb_kmp_prepared_parameter_count(prepared.toHandle())

    actual fun clearBindings(prepared: Long) = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        if (duckdb_kmp_clear_bindings(prepared.toHandle(), err, ERR_LEN) != 0) {
            throw DuckDBException(errorMessage(err))
        }
    }

    actual fun bindValue(prepared: Long, index: Int, value: ByteArray) = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        val rc = value.withBytes { valuePtr, valueLen ->
            duckdb_kmp_bind_value(
                prepared.toHandle(),
                index,
                valuePtr?.reinterpret(),
                valueLen,
                err,
                ERR_LEN,
            )
        }
        if (rc != 0) throw DuckDBException(errorMessage(err))
    }

    actual fun executePrepared(prepared: Long): ByteArray = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        val size = alloc<LongVar>()
        val result = duckdb_kmp_execute_prepared(prepared.toHandle(), size.ptr, err, ERR_LEN)
        if (result == null) throw DuckDBException(errorMessage(err))
        try {
            result.readBytes(size.value.toInt())
        } finally {
            duckdb_kmp_free(result)
        }
    }

    actual fun destroyPrepared(prepared: Long) {
        duckdb_kmp_prepared_destroy(prepared.toHandle())
    }

    actual fun appenderCreate(connection: Long, schema: ByteArray, table: ByteArray): Long =
        memScoped {
            val err = allocArray<ByteVar>(ERR_LEN)
            val out = alloc<COpaquePointerVar>()
            val rc = schema.withBytes { schemaPtr, schemaLen ->
                table.withBytes { tablePtr, tableLen ->
                    duckdb_kmp_appender_create(
                        connection.toHandle(),
                        schemaPtr,
                        schemaLen,
                        tablePtr,
                        tableLen,
                        out.ptr,
                        err,
                        ERR_LEN,
                    )
                }
            }
            if (rc != 0) throw DuckDBException(errorMessage(err))
            out.value.toHandleLong()
        }

    actual fun appendValue(appender: Long, value: ByteArray) = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        val rc = value.withBytes { valuePtr, valueLen ->
            duckdb_kmp_append_value(
                appender.toHandle(),
                valuePtr?.reinterpret(),
                valueLen,
                err,
                ERR_LEN,
            )
        }
        if (rc != 0) throw DuckDBException(errorMessage(err))
    }

    actual fun appendDefault(appender: Long) = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        if (duckdb_kmp_append_default(appender.toHandle(), err, ERR_LEN) != 0) {
            throw DuckDBException(errorMessage(err))
        }
    }

    actual fun appenderEndRow(appender: Long) = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        if (duckdb_kmp_appender_end_row(appender.toHandle(), err, ERR_LEN) != 0) {
            throw DuckDBException(errorMessage(err))
        }
    }

    actual fun appenderFlush(appender: Long) = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        if (duckdb_kmp_appender_flush(appender.toHandle(), err, ERR_LEN) != 0) {
            throw DuckDBException(errorMessage(err))
        }
    }

    actual fun appenderClose(appender: Long) = memScoped {
        val err = allocArray<ByteVar>(ERR_LEN)
        if (duckdb_kmp_appender_close(appender.toHandle(), err, ERR_LEN) != 0) {
            throw DuckDBException(errorMessage(err))
        }
    }

    actual fun configCount(): Int = duckdb_kmp_config_count()

    actual fun configFlag(index: Int): Pair<String, String>? = memScoped {
        val name = alloc<CPointerVar<ByteVar>>()
        val description = alloc<CPointerVar<ByteVar>>()
        if (duckdb_kmp_config_flag(index, name.ptr, description.ptr) != 0) {
            null
        } else {
            (name.value?.toKString() ?: "") to (description.value?.toKString() ?: "")
        }
    }
}
