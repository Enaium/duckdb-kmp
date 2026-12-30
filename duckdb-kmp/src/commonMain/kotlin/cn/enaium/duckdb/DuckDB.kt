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

/** Kind of a [DuckDBResult]. */
enum class DuckDBResultType {
    /** A statement that produces neither rows nor a row count. */
    NOTHING,

    /** A statement that changed [DuckDBResult.rowsChanged] rows. */
    CHANGED_ROWS,

    /** A query that produced a result set. */
    QUERY_RESULT,
}

/** A materialized query result. */
class DuckDBResult internal constructor(
    val returnType: DuckDBResultType,
    val columns: List<DuckDBColumn>,
    val rows: List<List<DuckDBValue>>,
    val rowsChanged: Long,
) {
    val columnCount: Int get() = columns.size

    val rowCount: Int get() = rows.size

    fun value(row: Int, column: Int): DuckDBValue = rows[row][column]

    fun value(row: Int, column: String): DuckDBValue {
        val index = columns.indexOfFirst { it.name == column }
        if (index < 0) {
            throw DuckDBException("unknown column '$column'")
        }
        return rows[row][index]
    }

    operator fun get(row: Int): List<DuckDBValue> = rows[row]

    override fun toString(): String =
        "DuckDBResult(columns=${columns.map { it.name }}, rows=$rowCount, rowsChanged=$rowsChanged)"
}

/**
 * An open DuckDB database instance.
 *
 * Use [open] to create one and [close] to release it. Closing the database
 * also closes every open [DuckDBConnection]. In-memory databases (`":memory:"`)
 * live as long as the [DuckDB] instance.
 */
class DuckDB private constructor(private var handle: Long) : AutoCloseable {
    private val connections = mutableListOf<DuckDBConnection>()

    val isOpen: Boolean get() = handle != 0L

    /** Opens a new connection to this database. */
    fun connect(): DuckDBConnection {
        val databaseHandle = requireHandle()
        val connectionHandle = PlatformDuckDB.connect(databaseHandle)
        val connection = DuckDBConnection(this, connectionHandle)
        connections += connection
        return connection
    }

    internal fun onConnectionClosed(connection: DuckDBConnection) {
        connections.remove(connection)
    }

    override fun close() {
        if (handle == 0L) {
            return
        }
        val databaseHandle = handle
        handle = 0L
        var failure: Throwable? = null
        // Disconnect live connections before closing the database instance.
        for (connection in connections.toList()) {
            try {
                connection.close()
            } catch (t: Throwable) {
                if (failure == null) failure = t
            }
        }
        connections.clear()
        PlatformDuckDB.close(databaseHandle)
        failure?.let { throw it }
    }

    private fun requireHandle(): Long {
        val current = handle
        if (current == 0L) {
            throw DuckDBException("database is closed")
        }
        return current
    }

    companion object {
        /**
         * The bundled DuckDB library version string, e.g. `"v2.0.1"`.
         */
        fun version(): String = PlatformDuckDB.libraryVersion()

        /**
         * Opens a database at [path]. `":memory:"` (the default) creates a
         * private in-memory database.
         *
         * @param config DuckDB startup configuration options, e.g.
         *   `mapOf("access_mode" to "READ_ONLY")`.
         */
        fun open(path: String = ":memory:", config: Map<String, String> = emptyMap()): DuckDB {
            val configBytes = DuckDBCodec.encodeConfig(config)
            val handle = PlatformDuckDB.open(path.encodeToByteArray(), configBytes)
            return DuckDB(handle)
        }

        /** All startup configuration options supported by the bundled DuckDB. */
        fun configOptions(): List<DuckDBConfigOption> {
            val count = PlatformDuckDB.configCount()
            val options = ArrayList<DuckDBConfigOption>(count)
            for (index in 0 until count) {
                val flag = PlatformDuckDB.configFlag(index) ?: continue
                options += DuckDBConfigOption(flag.first, flag.second)
            }
            return options
        }
    }
}

/**
 * A DuckDB connection. All queries and statements run on it.
 *
 * Closing the connection also closes its prepared statements and appenders.
 */
class DuckDBConnection internal constructor(
    private val database: DuckDB,
    private var handle: Long,
) : AutoCloseable {
    private val preparedStatements = mutableListOf<DuckDBPreparedStatement>()
    private val appenders = mutableListOf<DuckDBAppender>()

    val isOpen: Boolean get() = handle != 0L

    /**
     * Executes [sql] and returns its materialized result. Statements such as
     * `CREATE`, `INSERT` or `UPDATE` return a result with [DuckDBResult.rowsChanged].
     */
    fun query(sql: String): DuckDBResult {
        val bytes = PlatformDuckDB.query(requireHandle(), sql.encodeToByteArray())
        return DuckDBCodec.decodeResult(bytes)
    }

    /** Executes [sql] and returns the number of rows changed. */
    fun execute(sql: String): Long = query(sql).rowsChanged

    /** Prepares [sql] for repeated execution with bound parameters. */
    fun prepare(sql: String): DuckDBPreparedStatement {
        val raw = PlatformDuckDB.prepare(requireHandle(), sql.encodeToByteArray())
        val statement = DuckDBPreparedStatement(this, raw)
        preparedStatements += statement
        return statement
    }

    /**
     * Creates an appender for fast bulk inserts into [table]. [schema] is
     * `null` (DuckDB's default schema) unless given.
     */
    fun appender(table: String, schema: String? = null): DuckDBAppender {
        val raw = PlatformDuckDB.appenderCreate(
            requireHandle(),
            schema?.encodeToByteArray() ?: ByteArray(0),
            table.encodeToByteArray(),
        )
        val appender = DuckDBAppender(this, raw)
        appenders += appender
        return appender
    }

    /** Interrupts the query currently running on this connection. */
    fun interrupt() {
        if (handle != 0L) {
            PlatformDuckDB.interrupt(handle)
        }
    }

    internal fun onPreparedClosed(statement: DuckDBPreparedStatement) {
        preparedStatements.remove(statement)
    }

    internal fun onAppenderClosed(appender: DuckDBAppender) {
        appenders.remove(appender)
    }

    override fun close() {
        if (handle == 0L) {
            return
        }
        val connectionHandle = handle
        handle = 0L
        var failure: Throwable? = null
        for (appender in appenders.toList()) {
            try {
                appender.close()
            } catch (t: Throwable) {
                if (failure == null) failure = t
            }
        }
        appenders.clear()
        for (statement in preparedStatements.toList()) {
            try {
                statement.close()
            } catch (t: Throwable) {
                if (failure == null) failure = t
            }
        }
        preparedStatements.clear()
        PlatformDuckDB.disconnect(connectionHandle)
        database.onConnectionClosed(this)
        failure?.let { throw it }
    }

    private fun requireHandle(): Long {
        val current = handle
        if (current == 0L) {
            throw DuckDBException("connection is closed")
        }
        return current
    }
}

/**
 * A prepared statement.
 *
 * Parameter indices are 1-based (`?` placeholders are numbered in SQL order).
 * Bind values with the typed `bind` overloads or [DuckDBValue] variants, then
 * call [execute]. Prepared statements can be executed repeatedly; call
 * [clearBindings] or simply rebind the parameters.
 */
class DuckDBPreparedStatement internal constructor(
    private val connection: DuckDBConnection,
    private var handle: Long,
) : AutoCloseable {
    val parameterCount: Int = PlatformDuckDB.preparedParameterCount(handle)

    val isOpen: Boolean get() = handle != 0L

    /** Binds [value] to the 1-based parameter [index]. */
    fun bind(index: Int, value: DuckDBValue) {
        require(index >= 1) { "parameter index is 1-based, was $index" }
        PlatformDuckDB.bindValue(requireHandle(), index, DuckDBCodec.encodeValue(value))
    }

    fun bind(index: Int, value: Boolean) = bind(index, DuckDBValue.Bool(value))

    fun bind(index: Int, value: Byte) = bind(index, DuckDBValue.Int8(value))

    fun bind(index: Int, value: Short) = bind(index, DuckDBValue.Int16(value))

    fun bind(index: Int, value: Int) = bind(index, DuckDBValue.Int32(value))

    fun bind(index: Int, value: Long) = bind(index, DuckDBValue.Int64(value))

    fun bind(index: Int, value: UByte) = bind(index, DuckDBValue.UInt8(value))

    fun bind(index: Int, value: UShort) = bind(index, DuckDBValue.UInt16(value))

    fun bind(index: Int, value: UInt) = bind(index, DuckDBValue.UInt32(value))

    fun bind(index: Int, value: ULong) = bind(index, DuckDBValue.UInt64(value))

    fun bind(index: Int, value: Float) = bind(index, DuckDBValue.Float32(value))

    fun bind(index: Int, value: Double) = bind(index, DuckDBValue.Float64(value))

    fun bind(index: Int, value: String) = bind(index, DuckDBValue.Text(value))

    fun bind(index: Int, value: ByteArray) = bind(index, DuckDBValue.Blob(value))

    fun bindNull(index: Int) = bind(index, DuckDBValue.Null)

    /** Clears all bound parameters. */
    fun clearBindings() {
        PlatformDuckDB.clearBindings(requireHandle())
    }

    /** Executes the statement and returns its materialized result. */
    fun execute(): DuckDBResult =
        DuckDBCodec.decodeResult(PlatformDuckDB.executePrepared(requireHandle()))

    /** Alias for [execute], for queries that return rows. */
    fun query(): DuckDBResult = execute()

    override fun close() {
        if (handle == 0L) {
            return
        }
        val preparedHandle = handle
        handle = 0L
        PlatformDuckDB.destroyPrepared(preparedHandle)
        connection.onPreparedClosed(this)
    }

    private fun requireHandle(): Long {
        val current = handle
        if (current == 0L) {
            throw DuckDBException("prepared statement is closed")
        }
        return current
    }
}

/**
 * A DuckDB appender for bulk inserts into one table.
 *
 * Append one value per column in table order (or [appendDefault]), then call
 * [endRow]. [close] flushes and releases the appender.
 */
class DuckDBAppender internal constructor(
    private val connection: DuckDBConnection,
    private var handle: Long,
) : AutoCloseable {
    val isOpen: Boolean get() = handle != 0L

    fun append(value: DuckDBValue) {
        PlatformDuckDB.appendValue(requireHandle(), DuckDBCodec.encodeValue(value))
    }

    fun append(value: Boolean) = append(DuckDBValue.Bool(value))

    fun append(value: Byte) = append(DuckDBValue.Int8(value))

    fun append(value: Short) = append(DuckDBValue.Int16(value))

    fun append(value: Int) = append(DuckDBValue.Int32(value))

    fun append(value: Long) = append(DuckDBValue.Int64(value))

    fun append(value: UByte) = append(DuckDBValue.UInt8(value))

    fun append(value: UShort) = append(DuckDBValue.UInt16(value))

    fun append(value: UInt) = append(DuckDBValue.UInt32(value))

    fun append(value: ULong) = append(DuckDBValue.UInt64(value))

    fun append(value: Float) = append(DuckDBValue.Float32(value))

    fun append(value: Double) = append(DuckDBValue.Float64(value))

    fun append(value: String) = append(DuckDBValue.Text(value))

    fun append(value: ByteArray) = append(DuckDBValue.Blob(value))

    fun appendNull() = append(DuckDBValue.Null)

    /** Appends the column's DEFAULT value. */
    fun appendDefault() {
        PlatformDuckDB.appendDefault(requireHandle())
    }

    /** Completes the current row. */
    fun endRow() {
        PlatformDuckDB.appenderEndRow(requireHandle())
    }

    /** Flushes buffered rows to the table. */
    fun flush() {
        PlatformDuckDB.appenderFlush(requireHandle())
    }

    override fun close() {
        if (handle == 0L) {
            return
        }
        val appenderHandle = handle
        handle = 0L
        try {
            PlatformDuckDB.appenderClose(appenderHandle)
        } finally {
            connection.onAppenderClosed(this)
        }
    }

    private fun requireHandle(): Long {
        val current = handle
        if (current == 0L) {
            throw DuckDBException("appender is closed")
        }
        return current
    }
}
