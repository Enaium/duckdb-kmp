# duckdb-kmp

Kotlin Multiplatform bindings for [DuckDB](https://duckdb.org/), pinned to
DuckDB **v2.0.1** (commit `8d78114e90a53823803660bf821f6073ac87da8c`).

- Binding version: `1.0.0` → Maven version `1.0.0-fixed.2.0.1`
- Group / artifact: `cn.enaium.duckdb:duckdb-kmp`
- Kotlin `2.4.21`, Gradle `9.9.4`

## Supported targets

| Platform | Targets |
|---|---|
| JVM | `jvm` (Linux x64/arm64, macOS x64/arm64, Windows x64 via bundled JNI artifacts) |
| Android | `android` (JVM, AAR with `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` JNI libraries), `androidNativeArm64`, `androidNativeArm32`, `androidNativeX64`, `androidNativeX86` |
| Desktop native | `macosArm64`, `macosX64`, `linuxX64`, `linuxArm64`, `mingwX64` |
| Apple mobile/wearable | `iosArm64`, `iosX64`, `iosSimulatorArm64`, `tvosArm64`, `tvosSimulatorArm64`, `watchosArm64`, `watchosSimulatorArm64`, `watchosDeviceArm64` |
| Web | `js`, `wasmJs` |

DuckDB itself is compiled from the pinned submodule for every target. Native
klibs embed DuckDB and its statically linked extensions; the web targets embed a
standalone WebAssembly module; the JVM/Android targets use a JNI shared library
that links DuckDB statically.

## Installation

```kotlin
dependencies {
    implementation("cn.enaium.duckdb:duckdb-kmp:1.0.0-fixed.2.0.1")
}
```

Gradle's Kotlin Multiplatform resolution picks the matching platform artifact.
The JVM variant brings all five `duckdb-kmp-jni-jvm-*` runtime artifacts so the
right native library is extracted automatically for the current OS/architecture.

## Usage

```kotlin
import cn.enaium.duckdb.DuckDB
import cn.enaium.duckdb.DuckDBValue

fun main() {
    val database = DuckDB.open() // ":memory:"; pass a path for a file database
    try {
        val connection = database.connect()
        try {
            connection.execute("CREATE TABLE people (id INTEGER, name VARCHAR, score DOUBLE)")
            connection.execute(
                "INSERT INTO people VALUES (1, 'Alice', 9.5), (2, 'Bob', NULL)",
            )

            val result = connection.query("SELECT id, name, score FROM people ORDER BY id")
            for (row in result.rows) {
                println(row) // [Int32(value=1), Text(value=Alice), Float64(value=9.5)]
            }
            println(result.value(1, "name")) // Text(value=Bob)

            // Prepared statements use 1-based parameter indices.
            connection.prepare("SELECT name FROM people WHERE id = ?").use { statement ->
                statement.bind(1, 2)
                println(statement.execute().rows[0][0]) // Text(value=Bob)
            }

            // Fast bulk inserts.
            connection.appender("people").use { appender ->
                appender.append(3)
                appender.append("Carol")
                appender.append(7.25)
                appender.endRow()
                appender.flush()
            }
        } finally {
            connection.close()
        }
    } finally {
        database.close()
    }
}
```

`DuckDB.version()` returns the linked DuckDB version string (`"v2.0.1"`).
`DuckDB.open(path, config)` accepts DuckDB startup configuration options;
`DuckDB.configOptions()` lists them.

### Results and values

`DuckDBConnection.query()` (and `DuckDBPreparedStatement.execute()`) returns a
materialized `DuckDBResult` with `columns`, `rows`, `rowsChanged` and
`returnType` (`NOTHING`, `CHANGED_ROWS`, `QUERY_RESULT`).

Every cell is a `DuckDBValue`:

| SQL type | `DuckDBValue` |
|---|---|
| `NULL` | `Null` |
| `BOOLEAN` | `Bool` |
| `TINYINT` … `BIGINT` | `Int8`, `Int16`, `Int32`, `Int64` |
| `UTINYINT` … `UBIGINT` | `UInt8`, `UInt16`, `UInt32`, `UInt64` |
| `HUGEINT`, `UHUGEINT` | `HugeInt`, `UHugeInt` (two's-complement halves; `toString()` is decimal) |
| `FLOAT`, `DOUBLE` | `Float32`, `Float64` |
| `DECIMAL` | `Decimal` (width, scale, unscaled halves; `toString()` is the formatted decimal) |
| `VARCHAR` | `Text` |
| `BLOB` | `Blob` |
| `DATE`, `TIME`, `TIMESTAMP`, `TIMESTAMPTZ`, `TIME_NS`, `TIMESTAMP_S/MS/NS`, `TIME_TZ` | `Date` (days since epoch), `Time`/`Timestamp` (microseconds), and the corresponding typed variants |
| `INTERVAL` | `Interval` (months, days, microseconds) |
| `UUID` | `Uuid` (canonical string) |
| `BIT` | `Bit` (`'0'`/`'1'` string) |
| `BIGNUM` | `BigNum` (decimal string) |
| `ENUM` | `Enum` (label) |
| `LIST`, `ARRAY`, `STRUCT`, `MAP`, `UNION` | `ListValue`, `ArrayValue`, `StructValue`, `MapValue`, `UnionValue` |
| `GEOMETRY` | `Geometry` (WKB bytes) |

Scalar values can be bound to prepared statements and appended through the
appender (`Null` through `bindNull()`/`appendNull()`, plus `appendDefault()` on
the appender). Nested/complex values (`LIST`, `STRUCT`, `MAP`, `ARRAY`,
`UNION`, `ENUM`, `GEOMETRY`) are decoded from query results but cannot be
bound or appended yet. `VARIANT` results are not supported and raise
`DuckDBException`.

The bundled DuckDB statically links the default extensions
(`core_functions`, `parquet`, `json`, `icu`); dynamic extension loading and
`INSTALL` are disabled.

### Platform notes

- **JVM / Android JVM** — `NativeLoader` extracts the matching
  `libduckdb_jni` (`duckdb_jni.dll` on Windows) from the per-OS/arch JNI
  artifact and loads it. On Android the shared libraries are packaged inside
  the AAR (`jni/<abi>/libduckdb_jni.so`) and loaded by name.
- **Kotlin/Native** — each target's cinterop klib embeds a single merged
  archive (`libduckdb_kmp_all.a`) containing the C facade, DuckDB's static
  library, its extension archives and — where Kotlin/Native's sysroot runtime
  is older than the DuckDB build — the matching C++ runtime
  (`libstdc++`/`libc++`). Consumer binaries only need the system libraries
  declared in `duckdb_kmp.def`.
- **JS / Wasm** — the standalone `duckdb_wasm.wasm` module is embedded in the
  published `js`/`wasmJs` klib as base64 and instantiated synchronously; no
  fetch, async init or external files are required. The Wasm module uses
  native WebAssembly exception handling (`-fwasm-exceptions`), so use a runtime
  with WebAssembly EH support (Node.js 24+, current browsers). The standalone
  module has no browser/host file-system backend, so use `":memory:"` (or
  DuckDB's in-memory tables) on the web; file paths are not accessible.

## Building from source

Requirements: JDK 21, CMake, a C/C++17 toolchain, Git. Per-target extras:

| Target | Host | Additional requirement |
|---|---|---|
| macOS / iOS / tvOS / watchOS | macOS | Xcode command line tools |
| `linuxX64`, `linuxArm64` | Linux x64/arm64, or macOS | Native Linux compiler, or a GNU Linux cross toolchain: `aarch64-linux-gnu-g++` on Linux x64 for `linuxArm64`; on macOS `brew tap messense/macos-cross-toolchains && brew install x86_64-unknown-linux-gnu aarch64-unknown-linux-gnu` for both Linux targets |
| `mingwX64` | Linux or macOS | `x86_64-w64-mingw32-gcc` / `g++` |
| `androidNative*`, Android AAR | any | Android NDK 27 (`ANDROID_HOME`, `local.properties` `sdk.dir`, or `~/Library/Android/sdk` / `~/Android/Sdk`) |
| `js` / `wasmJs` | any | Emscripten SDK (`EMSDK` or `~/emsdk`) |
| JVM JNI | matching OS | CMake, JDK 21; macOS builds both Darwin architectures and cross-compiles Linux (GNU Linux cross toolchain) and Windows (MinGW); Linux x64 cross-compiles `linux-aarch64` with `gcc-aarch64-linux-gnu`/`g++-aarch64-linux-gnu`; Windows uses MinGW |

Everything that the current host can build can be cross-compiled into a single
publication run:

```bash
# Publish every host-buildable KMP + JNI artifact to ~/.m2/repository
./gradlew publishAllToMavenLocal
```

On macOS with the Linux cross toolchains, MinGW, the Android NDK and
Emscripten installed, that covers metadata/JVM, all Apple targets, Linux and
MinGW klibs, the Android AAR and all four Android Native klibs, js/wasmJs,
and all five JNI artifacts (including cross-compiled Linux and Windows JNI).
Targets whose toolchain is unavailable fail their publication task clearly
instead of publishing a klib without DuckDB.

```bash
# JVM tests (builds DuckDB + JNI for the current host)
./gradlew :duckdb-kmp:jvmTest

# Host native tests
./gradlew :duckdb-kmp:macosArm64Test   # macOS
./gradlew :duckdb-kmp:linuxX64Test     # Linux

# Web tests (Node.js)
./gradlew :duckdb-kmp:jsNodeTest :duckdb-kmp:wasmJsNodeTest

# All Apple targets + wasmJs compilation
./gradlew :duckdb-kmp:compileKotlinMacosX64 :duckdb-kmp:compileKotlinIosArm64

# Android AAR JNI libraries (four ABIs)
./gradlew :duckdb-kmp:buildAndroidJniLibs

# Cross-compiled Linux test binaries can be linked on macOS but must run on
# Linux: ./gradlew :duckdb-kmp:linkDebugTestLinuxX64 :duckdb-kmp:linkDebugTestLinuxArm64

# Local Maven publication (root aggregate publishes KMP + all five JNI artifacts)
./gradlew publishAllToMavenLocal
```

DuckDB builds are C++ unity builds and take a few minutes per target; jobs are
capped at 8 (override with `-Pduckdb.build.jobs=N`). CI and publishing details
are documented in [AGENTS.md](AGENTS.md).

## License

MIT. DuckDB is licensed under the MIT License.
