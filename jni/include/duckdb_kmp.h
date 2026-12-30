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

#ifndef DUCKDB_KMP_H
#define DUCKDB_KMP_H

#include <stdint.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

/*
 * Curated C ABI shared by the JNI bridge, Kotlin/Native cinterop and the
 * standalone WebAssembly module. Keeping one facade means every platform
 * validates arguments, serializes results and reports errors identically.
 *
 * Binary buffers (config and values) are little-endian. The constants below
 * must stay in sync with cn.enaium.duckdb.DuckDBCodec.
 */

/* Result buffer header: magic, version, result type, column count, row count,
 * rows changed. */
#define DUCKDB_KMP_RESULT_MAGIC 0x314B5244u
#define DUCKDB_KMP_RESULT_VERSION 1u

/* Result kinds. */
enum {
  DUCKDB_KMP_RESULT_NOTHING = 0,
  DUCKDB_KMP_RESULT_CHANGED_ROWS = 1,
  DUCKDB_KMP_RESULT_QUERY = 2
};

/* Value cell tags used by result buffers and by the value payload passed to
 * duckdb_kmp_bind_value / duckdb_kmp_append_value. */
enum {
  DUCKDB_KMP_CELL_NULL = 0,
  DUCKDB_KMP_CELL_BOOL = 1,
  DUCKDB_KMP_CELL_TINYINT = 2,
  DUCKDB_KMP_CELL_SMALLINT = 3,
  DUCKDB_KMP_CELL_INTEGER = 4,
  DUCKDB_KMP_CELL_BIGINT = 5,
  DUCKDB_KMP_CELL_UTINYINT = 6,
  DUCKDB_KMP_CELL_USMALLINT = 7,
  DUCKDB_KMP_CELL_UINTEGER = 8,
  DUCKDB_KMP_CELL_UBIGINT = 9,
  DUCKDB_KMP_CELL_FLOAT = 10,
  DUCKDB_KMP_CELL_DOUBLE = 11,
  DUCKDB_KMP_CELL_HUGEINT = 12,
  DUCKDB_KMP_CELL_UHUGEINT = 13,
  DUCKDB_KMP_CELL_DECIMAL = 14,
  DUCKDB_KMP_CELL_VARCHAR = 15,
  DUCKDB_KMP_CELL_BLOB = 16,
  DUCKDB_KMP_CELL_DATE = 17,
  DUCKDB_KMP_CELL_TIME = 18,
  DUCKDB_KMP_CELL_TIMESTAMP = 19,
  DUCKDB_KMP_CELL_INTERVAL = 20,
  DUCKDB_KMP_CELL_TIMESTAMP_S = 21,
  DUCKDB_KMP_CELL_TIMESTAMP_MS = 22,
  DUCKDB_KMP_CELL_TIMESTAMP_NS = 23,
  DUCKDB_KMP_CELL_TIMESTAMP_TZ = 24,
  DUCKDB_KMP_CELL_TIME_TZ = 25,
  DUCKDB_KMP_CELL_TIME_NS = 26,
  DUCKDB_KMP_CELL_TIMESTAMP_TZ_NS = 27,
  DUCKDB_KMP_CELL_UUID = 28,
  DUCKDB_KMP_CELL_BIT = 29,
  DUCKDB_KMP_CELL_BIGNUM = 30,
  DUCKDB_KMP_CELL_ENUM = 31,
  DUCKDB_KMP_CELL_LIST = 32,
  DUCKDB_KMP_CELL_ARRAY = 33,
  DUCKDB_KMP_CELL_STRUCT = 34,
  DUCKDB_KMP_CELL_MAP = 35,
  DUCKDB_KMP_CELL_UNION = 36,
  DUCKDB_KMP_CELL_GEOMETRY = 37
};

/* Opaque handles. A NULL handle is invalid. */
typedef void *duckdb_kmp_database;
typedef void *duckdb_kmp_connection;
typedef void *duckdb_kmp_prepared;
typedef void *duckdb_kmp_appender;

/* Linked DuckDB library version, e.g. "v2.0.1". The returned pointer is static. */
const char *duckdb_kmp_library_version(void);

/*
 * Opens a database.
 *
 * path      UTF-8 path of length path_len; ":memory:" or NULL/0 for in-memory.
 * config    optional config wire buffer:
 *             u32 count, then count times
 *             (u32 name_len, UTF-8 name, u32 value_len, UTF-8 value)
 * Returns 0 on success, -1 on failure with `err` filled in.
 */
int32_t duckdb_kmp_open(const char *path, int32_t path_len,
                        const uint8_t *config, int32_t config_len,
                        duckdb_kmp_database *out_database,
                        char *err, int32_t err_len);

/* Closes the database. All connections must be closed beforehand. */
void duckdb_kmp_close(duckdb_kmp_database database);

/* Creates a connection. Returns 0 on success, -1 on failure. */
int32_t duckdb_kmp_connect(duckdb_kmp_database database,
                           duckdb_kmp_connection *out_connection,
                           char *err, int32_t err_len);

/* Closes a connection. */
void duckdb_kmp_disconnect(duckdb_kmp_connection connection);

/* Interrupts the query currently running on the connection. */
void duckdb_kmp_interrupt(duckdb_kmp_connection connection);

/*
 * Runs `sql` and returns a malloc'ed result buffer (free with
 * duckdb_kmp_free) whose size is written to *out_size. Returns NULL on
 * failure with `err` filled in.
 */
uint8_t *duckdb_kmp_query(duckdb_kmp_connection connection,
                          const char *sql, int32_t sql_len,
                          int64_t *out_size,
                          char *err, int32_t err_len);

/*
 * Prepares `sql`. Returns 0 on success, -1 on failure with `err` filled in.
 * Parameter indices passed to duckdb_kmp_bind_value are 1-based, matching
 * DuckDB's C API.
 */
int32_t duckdb_kmp_prepare(duckdb_kmp_connection connection,
                           const char *sql, int32_t sql_len,
                           duckdb_kmp_prepared *out_prepared,
                           char *err, int32_t err_len);

/* Number of parameters of a prepared statement. */
int32_t duckdb_kmp_prepared_parameter_count(duckdb_kmp_prepared prepared);

/* Clears all bound parameters. Returns 0 on success, -1 on failure. */
int32_t duckdb_kmp_clear_bindings(duckdb_kmp_prepared prepared,
                                  char *err, int32_t err_len);

/*
 * Binds one encoded value (tag + payload, see DUCKDB_KMP_CELL_*) to the
 * 1-based parameter `index`. Returns 0 on success, -1 on failure.
 */
int32_t duckdb_kmp_bind_value(duckdb_kmp_prepared prepared, int32_t index,
                              const uint8_t *value, int32_t value_len,
                              char *err, int32_t err_len);

/*
 * Executes the prepared statement and returns a malloc'ed result buffer, or
 * NULL on failure with `err` filled in.
 */
uint8_t *duckdb_kmp_execute_prepared(duckdb_kmp_prepared prepared,
                                     int64_t *out_size,
                                     char *err, int32_t err_len);

/* Destroys the prepared statement. */
void duckdb_kmp_prepared_destroy(duckdb_kmp_prepared prepared);

/*
 * Creates an appender for `table` in `schema` (schema may be NULL/0 for the
 * default schema). Returns 0 on success, -1 on failure.
 */
int32_t duckdb_kmp_appender_create(duckdb_kmp_connection connection,
                                   const char *schema, int32_t schema_len,
                                   const char *table, int32_t table_len,
                                   duckdb_kmp_appender *out_appender,
                                   char *err, int32_t err_len);

/* Appends one encoded value to the current row. Returns 0 on success. */
int32_t duckdb_kmp_append_value(duckdb_kmp_appender appender,
                                const uint8_t *value, int32_t value_len,
                                char *err, int32_t err_len);

/* Appends the column's default value. Returns 0 on success. */
int32_t duckdb_kmp_append_default(duckdb_kmp_appender appender,
                                  char *err, int32_t err_len);

/* Finishes the current row. Returns 0 on success. */
int32_t duckdb_kmp_appender_end_row(duckdb_kmp_appender appender,
                                    char *err, int32_t err_len);

/* Flushes buffered rows. Returns 0 on success. */
int32_t duckdb_kmp_appender_flush(duckdb_kmp_appender appender,
                                  char *err, int32_t err_len);

/*
 * Closes and destroys the appender. Always frees the handle, even when
 * closing fails. Returns 0 on success, -1 on failure with `err` filled in.
 */
int32_t duckdb_kmp_appender_close(duckdb_kmp_appender appender,
                                  char *err, int32_t err_len);

/* Configuration option discovery. Names/descriptions are static strings. */
int32_t duckdb_kmp_config_count(void);

int32_t duckdb_kmp_config_flag(int32_t index,
                               const char **out_name,
                               const char **out_description);

/* Allocates a buffer that can be filled across the WebAssembly boundary.
 * Free it with duckdb_kmp_free. Returns NULL if size <= 0 or on failure. */
void *duckdb_kmp_alloc(int32_t size);

/* Frees buffers returned by this library. */
void duckdb_kmp_free(void *ptr);

/* Copies `size` bytes from `src` to `dst`. Used by Kotlin/Native because
 * platform.posix.memcpy has a platform-dependent size_t width. */
void duckdb_kmp_copy_bytes(void *dst, const void *src, int32_t size);

#ifdef __cplusplus
}
#endif

#endif /* DUCKDB_KMP_H */
