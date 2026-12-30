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

/*
 * Glue for the standalone DuckDB WebAssembly module (duckdb_wasm.wasm).
 *
 * Load and initialize it before running Kotlin/JS or Kotlin/Wasm code that
 * touches DuckDB, or call the installed globalThis.__duckdbWeb* bridge
 * functions directly:
 *
 *   import { initDuckDBKmp } from '@enaium/duckdb-kmp'
 *   await initDuckDBKmp()
 *
 * initDuckDBKmp() loads the wasm module (node:fs/promises on Node, fetch in
 * browsers/workers), instantiates it with the WASI/emscripten import stubs and
 * installs the __duckdbWeb* functions on globalThis. All pointers are wasm32
 * addresses.
 *
 * Options:
 *   - wasmUrl: URL/string to load the wasm from instead of the packaged file.
 *   - wasmBytes: Uint8Array/ArrayBuffer with the wasm bytes to instantiate.
 */

const WASM_URL = new URL("./duckdb_wasm.wasm", import.meta.url);

function toBytes(input) {
  if (input instanceof Uint8Array) return input;
  if (ArrayBuffer.isView(input)) {
    return new Uint8Array(input.buffer, input.byteOffset, input.byteLength);
  }
  if (input instanceof ArrayBuffer) return new Uint8Array(input);
  throw new TypeError("expected a byte array");
}

async function loadWasmBytes(options) {
  if (options && options.wasmBytes !== undefined) {
    return toBytes(options.wasmBytes);
  }
  const url = options && options.wasmUrl !== undefined
    ? (options.wasmUrl instanceof URL ? options.wasmUrl : new URL(options.wasmUrl, import.meta.url))
    : WASM_URL;
  if (typeof process !== "undefined" && process.versions && process.versions.node) {
    // Keep the specifier in a variable so browser bundlers do not try to
    // resolve the Node builtin for the browser branch.
    const fsSpecifier = "node:fs/promises";
    const { readFile } = await import(fsSpecifier);
    return new Uint8Array(await readFile(url));
  }
  const response = await fetch(url);
  if (!response.ok) {
    throw new Error("Failed to load DuckDB wasm: " + response.status);
  }
  return new Uint8Array(await response.arrayBuffer());
}

export async function initDuckDBKmp(options = {}) {
  const bytes = await loadWasmBytes(options);
  const decoder = new TextDecoder("utf-8");
  let wasmExports = null;
  const view = () => new DataView(wasmExports.memory.buffer);
  const notImplemented = () => -38;
  const imports = {
    env: {
      emscripten_notify_memory_growth() {},
      _msync_js() { return 0; },
      __syscall_statfs64: notImplemented,
      __syscall_getcwd: notImplemented,
      __syscall_ftruncate64: notImplemented,
      __syscall_getdents64: notImplemented,
      __syscall_unlinkat: notImplemented,
      __syscall_rmdir: notImplemented,
      __syscall_fdatasync: notImplemented,
      __syscall_renameat: notImplemented,
      __syscall_readlinkat: notImplemented
    },
    wasi_snapshot_preview1: {
      proc_exit(code) { throw new Error("DuckDB wasm exited with code " + code); },
      fd_write(fd, iovs, iovsLen, nwritten) {
        try {
          const dv = view();
          let total = 0;
          for (let i = 0; i < iovsLen; i++) {
            const len = dv.getUint32(iovs + i * 8 + 4, true);
            total += len;
          }
          dv.setUint32(nwritten, total, true);
        } catch (_) {}
        return 0;
      },
      fd_close() { return 0; },
      fd_seek() { return 0; },
      fd_read() { return 0; },
      fd_pread(fd, iovs, iovsLen, offset, nread) {
        try { view().setUint32(nread, 0, true); } catch (_) {}
        return 0;
      },
      fd_pwrite(fd, iovs, iovsLen, offset, nwritten) {
        try { view().setUint32(nwritten, 0, true); } catch (_) {}
        return 0;
      },
      fd_fdstat_get() { return 0; },
      environ_get() { return 0; },
      environ_sizes_get(countPtr, sizePtr) {
        const dv = view();
        dv.setUint32(countPtr, 0, true);
        dv.setUint32(sizePtr, 0, true);
        return 0;
      },
      clock_time_get(clockId, precision, timePtr) {
        const now = BigInt(Date.now()) * BigInt(1000000);
        view().setBigUint64(timePtr, now, true);
        return 0;
      },
      random_get(ptr, len) {
        const target = new Uint8Array(wasmExports.memory.buffer, ptr, len);
        const cryptoObj = globalThis.crypto;
        if (cryptoObj && typeof cryptoObj.getRandomValues === "function") {
          for (let offset = 0; offset < len; offset += 65536) {
            cryptoObj.getRandomValues(target.subarray(offset, Math.min(len, offset + 65536)));
          }
        } else {
          for (let i = 0; i < len; i++) target[i] = Math.floor(Math.random() * 256);
        }
        return 0;
      }
    }
  };
  const { instance } = await WebAssembly.instantiate(bytes, imports);
  const exports = instance.exports;
  wasmExports = exports;
  if (typeof exports._initialize === "function") exports._initialize();

  const heap = () => new Uint8Array(exports.memory.buffer);
  const readCString = (ptr) => {
    if (!ptr) return "";
    const memory = heap();
    let end = ptr;
    while (end < memory.length && memory[end] !== 0) end++;
    return decoder.decode(memory.subarray(ptr, end));
  };
  const scratch = exports.duckdb_kmp_alloc(32);
  const scratchErr = exports.duckdb_kmp_alloc(4096);
  if (!scratch || !scratchErr) {
    throw new Error("DuckDB wasm scratch allocation failed");
  }
  const scratchOut = scratch;
  const scratchSize = scratch + 8;
  const scratchNamePtr = scratch + 16;
  const scratchDescPtr = scratch + 20;
  let lastError = "";
  const clearError = () => { lastError = ""; };
  const takeError = () => {
    const message = readCString(scratchErr);
    lastError = message || "DuckDB error";
    return lastError;
  };
  const toU8 = (input) => {
    if (input instanceof Uint8Array) return input;
    if (ArrayBuffer.isView(input)) {
      return new Uint8Array(input.buffer, input.byteOffset, input.byteLength);
    }
    if (input instanceof ArrayBuffer) return new Uint8Array(input);
    throw new TypeError("expected a byte array");
  };
  const copyIn = (input) => {
    const data = toU8(input);
    if (data.length === 0) return { ptr: 0, length: 0 };
    const ptr = exports.duckdb_kmp_alloc(data.length);
    if (!ptr) throw new Error("DuckDB wasm out of memory");
    heap().set(data, ptr);
    return { ptr, length: data.length };
  };
  const readI64 = (ptr) => Number(view().getBigInt64(ptr, true));
  const readU32 = (ptr) => view().getUint32(ptr, true);
  const readResult = (ptr, size) => {
    if (!ptr) {
      takeError();
      return new Int8Array(0);
    }
    try {
      const copy = new Uint8Array(size);
      copy.set(new Uint8Array(exports.memory.buffer, ptr, size));
      return new Int8Array(copy.buffer);
    } finally {
      exports.duckdb_kmp_free(ptr);
    }
  };
  const boolResult = (rc) => {
    if (rc !== 0) {
      takeError();
      return false;
    }
    return true;
  };
  const withString = (input, fn) => {
    const copy = copyIn(input);
    try {
      return fn(copy.ptr, copy.length);
    } finally {
      if (copy.ptr) exports.duckdb_kmp_free(copy.ptr);
    }
  };

  globalThis.__duckdbWebLibraryVersion = () => readCString(exports.duckdb_kmp_library_version());
  globalThis.__duckdbWebLastError = () => lastError;
  globalThis.__duckdbWebOpen = (path, config) => {
    clearError();
    return withString(path, (pathPtr, pathLen) =>
      withString(config, (configPtr, configLen) => {
        const rc = exports.duckdb_kmp_open(
          pathPtr, pathLen, configPtr, configLen, scratchOut, scratchErr, 4096
        );
        return rc === 0 ? readU32(scratchOut) : (takeError(), 0);
      })
    );
  };
  globalThis.__duckdbWebClose = (database) => {
    exports.duckdb_kmp_close(database);
  };
  globalThis.__duckdbWebConnect = (database) => {
    clearError();
    const rc = exports.duckdb_kmp_connect(database, scratchOut, scratchErr, 4096);
    return rc === 0 ? readU32(scratchOut) : (takeError(), 0);
  };
  globalThis.__duckdbWebDisconnect = (connection) => {
    exports.duckdb_kmp_disconnect(connection);
  };
  globalThis.__duckdbWebInterrupt = (connection) => {
    exports.duckdb_kmp_interrupt(connection);
  };
  globalThis.__duckdbWebQuery = (connection, sql) => {
    clearError();
    return withString(sql, (sqlPtr, sqlLen) => {
      const ptr = exports.duckdb_kmp_query(
        connection, sqlPtr, sqlLen, scratchSize, scratchErr, 4096
      );
      return readResult(ptr, readI64(scratchSize));
    });
  };
  globalThis.__duckdbWebPrepare = (connection, sql) => {
    clearError();
    return withString(sql, (sqlPtr, sqlLen) => {
      const rc = exports.duckdb_kmp_prepare(
        connection, sqlPtr, sqlLen, scratchOut, scratchErr, 4096
      );
      return rc === 0 ? readU32(scratchOut) : (takeError(), 0);
    });
  };
  globalThis.__duckdbWebPreparedParameterCount = (prepared) =>
    exports.duckdb_kmp_prepared_parameter_count(prepared);
  globalThis.__duckdbWebClearBindings = (prepared) => {
    clearError();
    return boolResult(exports.duckdb_kmp_clear_bindings(prepared, scratchErr, 4096));
  };
  globalThis.__duckdbWebBindValue = (prepared, index, value) => {
    clearError();
    return withString(value, (valuePtr, valueLen) =>
      boolResult(exports.duckdb_kmp_bind_value(
        prepared, index, valuePtr, valueLen, scratchErr, 4096
      ))
    );
  };
  globalThis.__duckdbWebExecutePrepared = (prepared) => {
    clearError();
    const ptr = exports.duckdb_kmp_execute_prepared(
      prepared, scratchSize, scratchErr, 4096
    );
    return readResult(ptr, readI64(scratchSize));
  };
  globalThis.__duckdbWebDestroyPrepared = (prepared) => {
    exports.duckdb_kmp_prepared_destroy(prepared);
  };
  globalThis.__duckdbWebAppenderCreate = (connection, schema, table) => {
    clearError();
    return withString(schema, (schemaPtr, schemaLen) =>
      withString(table, (tablePtr, tableLen) => {
        const rc = exports.duckdb_kmp_appender_create(
          connection, schemaPtr, schemaLen, tablePtr, tableLen,
          scratchOut, scratchErr, 4096
        );
        return rc === 0 ? readU32(scratchOut) : (takeError(), 0);
      })
    );
  };
  globalThis.__duckdbWebAppendValue = (appender, value) => {
    clearError();
    return withString(value, (valuePtr, valueLen) =>
      boolResult(exports.duckdb_kmp_append_value(
        appender, valuePtr, valueLen, scratchErr, 4096
      ))
    );
  };
  globalThis.__duckdbWebAppendDefault = (appender) => {
    clearError();
    return boolResult(exports.duckdb_kmp_append_default(appender, scratchErr, 4096));
  };
  globalThis.__duckdbWebAppenderEndRow = (appender) => {
    clearError();
    return boolResult(exports.duckdb_kmp_appender_end_row(appender, scratchErr, 4096));
  };
  globalThis.__duckdbWebAppenderFlush = (appender) => {
    clearError();
    return boolResult(exports.duckdb_kmp_appender_flush(appender, scratchErr, 4096));
  };
  globalThis.__duckdbWebAppenderClose = (appender) => {
    clearError();
    return boolResult(exports.duckdb_kmp_appender_close(appender, scratchErr, 4096));
  };
  globalThis.__duckdbWebConfigCount = () => exports.duckdb_kmp_config_count();
  globalThis.__duckdbWebConfigFlag = (index) => {
    clearError();
    const rc = exports.duckdb_kmp_config_flag(index, scratchNamePtr, scratchDescPtr);
    if (rc !== 0) {
      takeError();
      return "";
    }
    const name = readCString(readU32(scratchNamePtr));
    const description = readCString(readU32(scratchDescPtr));
    return name + "\u0000" + description;
  };

  return exports;
}
