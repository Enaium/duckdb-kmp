# AGENTS.md — project & build guide

Repository facts, target/API reference, build system, publishing and CI for
maintainers and coding agents. The user-facing quick start lives in
[README.md](README.md).

## Layout

```
duckdb/                    DuckDB submodule (pinned v2.0.1, unmodified)
jni/
  include/duckdb_kmp.h     curated C ABI + binary wire protocol constants
  duckdb_kmp.cpp           C++17 facade over DuckDB's C API (results, bind, appender, config)
  duckdb_jni.cpp           JNI bridge (cn.enaium.duckdb.Jni)
  duckdb_wasm_entry.cpp    placeholder TU for the standalone wasm executable
  CMakeLists.txt           builds libduckdb_kmp.a, libduckdb_jni, duckdb_wasm
  linux_compat.c           glibc shims for Kotlin/Native's Linux sysroot
  mingw_compat.c           winpthread time64 shim for Kotlin/Native's MinGW sysroot
  merge_archives.py        merges native archives into libduckdb_kmp_all.a
  cross/linux/jni_md.h     JNI platform header for Linux cross builds on macOS
  cross/win32/jni_md.h     JNI platform header for MinGW cross builds
  jvm/<classifier>/        per-OS/arch JNI Gradle modules
gradle/jni-jvm.gradle.kts  shared build script for the JNI modules
duckdb-kmp/                the library module
  src/commonMain           public API + value model + binary codec
  src/jvmMain              JNI declarations, NativeLoader, PlatformDuckDB actual
                           (shared with androidMain)
  src/nativeMain           cinterop actual (PlatformDuckDB.native.kt)
  src/nativeInterop        cinterop definition (duckdb_kmp.def)
  src/webMain              shared JS/Wasm actual + JS glue (embedded standalone wasm)
  src/jsMain               Kotlin/JS raw bridge
  src/wasmJsMain           Kotlin/Wasm @JsFun bridge
  src/commonTest           shared tests (run on JVM, native, JS and Wasm)
  wasm/                    npm JS glue (standalone wasm runtime init)
.github/workflows/         test.yml (local Maven + signing), publish.yml (Maven Central)
```

`duckdb` is pinned at commit `8d78114e90a53823803660bf821f6073ac87da8c`
(tag `v2.0.1`) and is never patched locally.

## Versioning

`<binding version>-fixed.<pinned DuckDB release>` → `1.0.0-fixed.2.0.1` in
`build.gradle.kts` (binding version `1.0.0`). Maven coordinates:
`cn.enaium.duckdb:duckdb-kmp`. Kotlin `2.4.21`, Gradle `9.9.4`, AGP `9.5.0`.

DuckDB is configured with `-DDUCKDB_EXPLICIT_VERSION=v2.0.1`. The submodule is
checked out with a shallow clone, so without the explicit version DuckDB's
CMake derives `v2.0.0-devN` from `git rev-list --count`.

## Supported targets

| Platform | Targets |
|---|---|
| JVM | `jvm` (Linux x64/arm64, macOS x64/arm64, Windows x64 via bundled JNI artifacts) |
| Android | `android` (JVM, AAR with `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` JNI libraries), `androidNativeArm64`, `androidNativeArm32`, `androidNativeX64`, `androidNativeX86` |
| Desktop native | `macosArm64`, `macosX64`, `linuxX64`, `linuxArm64`, `mingwX64` |
| Apple mobile/wearable | `iosArm64`, `iosX64`, `iosSimulatorArm64`, `tvosArm64`, `tvosSimulatorArm64`, `watchosArm64`, `watchosSimulatorArm64`, `watchosDeviceArm64` |
| Web | `js`, `wasmJs` |

DuckDB is compiled from the pinned submodule for every target. Native klibs
embed DuckDB and its statically linked extensions; the web targets embed a
standalone WebAssembly module; the JVM/Android targets use a JNI shared library
that links DuckDB statically.

## API and value model

`DuckDB.version()` returns the linked DuckDB version string (`"v2.0.1"`).
`DuckDB.open(path, config)` accepts DuckDB startup configuration options;
`DuckDB.configOptions()` lists them.

`DuckDBConnection.query()` and `DuckDBPreparedStatement.execute()` return a
materialized `DuckDBResult` with `columns`, `rows`, `rowsChanged` and
`returnType` (`NOTHING`, `CHANGED_ROWS`, `QUERY_RESULT`). Prepared statements
use 1-based parameter indices.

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
`UNION`, `ENUM`, `GEOMETRY`) are decoded from query results but cannot be bound
or appended yet. `VARIANT` results are not supported and raise
`DuckDBException`.

The bundled DuckDB statically links the default extensions
(`core_functions`, `parquet`, `json`, `icu`); dynamic extension loading and
`INSTALL` are disabled.

## How each platform is built

DuckDB is built as a static library plus its statically linked extensions:

- CMake targets: `duckdb_static`, `core_functions_extension`,
  `parquet_extension`, `json_extension`, `icu_extension`.
- Common flags: `-DCMAKE_BUILD_TYPE=Release -DBUILD_SHELL=OFF
  -DBUILD_UNITTESTS=OFF -DBUILD_BENCHMARKS=OFF -DENABLE_SANITIZER=OFF
  -DENABLE_EXTENSION_LOAD=OFF -DENABLE_JEMALLOC=OFF
  -DDUCKDB_CAPABILITIES=none -DDUCKDB_OPTIMIZATION_PROFILE=NONE
  -DDUCKDB_EXPLICIT_VERSION=v2.0.1 -DDUCKDB_EXPLICIT_PLATFORM=<platform>`.
  `NATIVE_ARCH`/default architecture profiles are disabled so x64 binaries run
  on baseline CPUs; jemalloc is disabled so the static archive cannot interpose
  the host JVM allocator.
- The generated `<duckdb-build>/src/duckdb_static_extension_loader.c` is
  compiled into `libduckdb_kmp.a` (via `DUCKDB_EXTENSION_LOADER`);
  `duckdb_kmp_open()` calls `duckdb_register_static_extensions()` once before
  opening the database. Extension archives must be linked before
  `libduckdb_static.a`.
- **Kotlin/Native** — per-target DuckDB/extensions + facade archives live in
  `duckdb-kmp/build/native/<target>/`. Before cinterop runs,
  `mergeNativeArchive_<target>` runs `jni/merge_archives.py` to merge the
  facade, four extension archives, `libduckdb_static.a` and any bundled C++
  runtime into `libduckdb_kmp_all.a`; the cinterop klib embeds only that
  archive. Kotlin/Native passes embedded archives to the linker in filesystem
  order, while ELF/COFF linkers resolve archives left-to-right; a single
  archive is iterated to a fixed point internally. Consumer binaries only need
  the system libraries declared in `duckdb_kmp.def`, which supplies
  `-lc++` on Apple targets, system libraries (`dl`, `pthread`, `rt`, `ws2_32`,
  `rstrtmgr`, `m`, Android `-lm -ldl`) and
  `-Wl,--allow-multiple-definition` on MinGW/Android so bundled runtime
  archives can coexist with the Kotlin/Native sysroot runtime. Linux linker
  options are raw `ld.lld` flags (Kotlin/Native invokes `ld.lld` directly for
  Linux targets).
  - **Linux**: stages the matching compiler's `libstdc++.a` and `libgcc.a`
    plus `libduckdb_linux_shims.a` (compiled from `jni/linux_compat.c`),
    because Kotlin/Native's Linux sysroot ships GCC 8's libstdc++ and glibc
    2.19/2.25; the shims provide `getentropy`, `arc4random`,
    `arc4random_buf`, `__libc_single_threaded`, `explicit_bzero`,
    `__explicit_bzero_chk`, the glibc 2.38+ C23 `__isoc23_*` `strto*`/`scanf`
    aliases, and `pthread_cond_clockwait` for the newer runtime. On macOS both
    Linux targets are cross-compiled with GNU
    Linux cross toolchains (`x86_64-linux-gnu-g++` / `aarch64-linux-gnu-g++`
    from Homebrew `messense/macos-cross-toolchains`); `linuxArm64` also
    cross-compiles on Linux x64 with `aarch64-linux-gnu-g++`. Linux linker
    options are raw `ld.lld` flags (Kotlin/Native invokes `ld.lld` directly
    for Linux targets), and a merged archive resolves all symbols without
    needing `--allow-multiple-definition`.
  - **Android Native**: Kotlin/Native's bundled NDK toolchain is from 2019,
    while DuckDB is built with NDK 27; the klib also merges NDK 27's
    `libc++_static.a`, `libc++abi.a` and
    `libclang_rt.builtins-<arch>-android.a`, and DuckDB arm64 is compiled with
    `-mno-outline-atomics`. `merge_archives.py` uses the NDK's `llvm-ar`.
  - **MinGW**: stages the cross compiler's `libstdc++.a`, `libgcc.a` /
    `libgcc_eh.a` (win32-threading GCC builds place `__gthr_win32_*` there),
    `librstrtmgr.a` (Kotlin/Native's sysroot lacks the Restart Manager import
    library) and `libmingwex.a`, plus the optional `libucrt.a` when the toolchain is
    UCRT-flavoured, and `libduckdb_mingw_shims.a` (from `jni/mingw_compat.c`,
    which forwards `pthread_cond_timedwait64` to the sysroot's
    `pthread_cond_timedwait`; x86_64 `time_t`/pthread layouts are identical).
    The Windows JNI DLL built by CMake links the cross toolchain's own MinGW
    runtime instead.
  - WatchOS deployment targets follow Kotlin/Native 2.4 minimums (8.0, 9.0 for
    `watchosDeviceArm64`).
- **JNI (JVM + Android JVM)** — each `jni-jvm-*` module links the DuckDB static
  and extension archives built for the matching `:duckdb-kmp` native target
  (via `:duckdb-kmp:buildDuckDBStatic_<target>`) with `duckdb_kmp.cpp` +
  `duckdb_jni.cpp` into `libduckdb_jni` (`duckdb_jni.dll` on MinGW), so each
  platform's DuckDB is compiled once and shared by the klib and JNI artifact.
  It is packaged as a classpath resource at
  `/cn/enaium/duckdb/native/<classifier>/`; `NativeLoader` extracts and loads
  it. Cross builds use `jni/cross/{linux,win32}/jni_md.h` because the host JDK
  only ships its own platform header: macOS cross-compiles Linux JNI with the
  GNU Linux cross toolchain and Windows JNI with MinGW; Linux x64 cross-compiles
  `linux-aarch64` with `aarch64-linux-gnu-g++`. Linux JNI links libstdc++
  statically (NEEDED is only libc/libm/libpthread/libdl); Windows JNI links
  `-static -static-libgcc -static-libstdc++`. Publication tasks fail fast if
  the host/toolchain cannot build the artifact.
- **Android AAR** — `:duckdb-kmp:buildAndroidJniLibs` builds the JNI `.so` for
  `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` with the NDK toolchain
  (`ANDROID_STL=c++_static`, API 21) against the matching `androidNative*`
  DuckDB archives; AGP picks them up via
  `androidComponents.onVariants { variant.sources.jniLibs }`.
- **JS / Wasm** — DuckDB and the facade are compiled with Emscripten
  (`-fwasm-exceptions`, `DISABLE_THREADS=ON`, `DISABLE_RTTI=ON`, `-Os`,
  `DUCKDB_EXPLICIT_PLATFORM=wasm_eh`) into a standalone `duckdb_wasm.wasm`
  (`-sSTANDALONE_WASM=1`, 64 MB initial memory, 2 MB stack, exported C
  functions). `generateWebWasmData` base64-encodes it into generated
  `DuckDBWasmData.kt` (4096-char chunks) in `webMain`; the JS glue instantiates
  it synchronously and exposes `globalThis.__duckdbWeb*`. `jsMain` calls those
  through `external` functions, `wasmJsMain` through `@JsFun` + `Int8Array`.
   No fetch, async init or external files are required. The standalone module
   has no browser/host file-system backend, so use `":memory:"` (or DuckDB's
   in-memory tables) on the web; file paths are not accessible.
   `assembleWebNpm` stages the standalone wasm module and
   `wasm/duckdb_kmp_glue.js` in `build/npm` as the `@enaium/duckdb-kmp` npm
   package; `initDuckDBKmp()` loads the packaged wasm (Node `fs` or browser
   `fetch`) and installs the same `globalThis.__duckdbWeb*` bridge.

## Wire protocol

`jni/include/duckdb_kmp.h` and `DuckDBCodec.kt` must stay in sync. All integers
are little-endian.

- Result buffer: 28-byte header (`magic 0x314B5244`, version 1, result kind,
  column count, row count, u64 rows changed), column descriptors
  (`u32 name_len + UTF-8 name`, `u32 duckdb_type`), then row-major cells.
- Cell tags `DUCKDB_KMP_CELL_*` (`0` NULL, `1..37`) carry the type and payload;
  nested values (LIST/ARRAY/STRUCT/MAP/UNION) are encoded recursively.
  `BIT` and `BIGNUM` payloads are the native DuckDB layouts (decoded/encoded in
  Kotlin), `UUID` is two u64 canonical halves.
- The same cell encoding is accepted by `duckdb_kmp_bind_value` and
  `duckdb_kmp_append_value`; only scalar tags are supported there
  (`ENUM`/`GEOMETRY`/nested tags return an error).
- Prepared parameter indices are 1-based (DuckDB's bind_value expects 1-based).
- Config buffer: `u32 count`, then `count` × (`u32 name_len, name`, `u32 value_len, value`).

## Toolchains

Requirements: JDK 21, CMake, Git and a C/C++17 toolchain. The Android SDK/NDK
is resolved from `ANDROID_HOME`/`ANDROID_SDK_ROOT`, `local.properties`
(`sdk.dir`), or `~/Library/Android/sdk`, `~/Android/Sdk`, `~/Android/sdk`.

| Target | Built on | Requirement |
|---|---|---|
| macOS / iOS / tvOS / watchOS | macOS | Xcode command line tools |
| `linuxX64` | Linux x64, or macOS with `x86_64-linux-gnu-g++` | host C/C++ compiler or cross compiler |
| `linuxArm64` | Linux arm64, Linux x64 with `aarch64-linux-gnu-g++`, or macOS with `aarch64-linux-gnu-g++` | host C/C++ compiler or cross compiler |
| `mingwX64` klib | Linux/macOS with `x86_64-w64-mingw32-gcc/g++` (Homebrew `mingw-w64`), or Windows with MinGW | cross compiler |
| `androidNative*` / Android JNI | any host + Android NDK 27 | `$ANDROID_HOME/ndk/27.0.12077973` or `local.properties` (`sdk.dir`) |
| `js` / `wasmJs` | any host + Emscripten SDK | `EMSDK` or `~/emsdk` |
| JVM JNI | macOS (both Darwin archs, cross-compiles Linux via GNU Linux cross toolchain + Windows via MinGW), Linux (x64 native, aarch64 with `aarch64-linux-gnu-g++`, Windows cross via MinGW), Windows x64 | CMake, JDK 21, C++17 toolchain; Windows uses MinGW (not MSVC) |

On macOS, `brew tap messense/macos-cross-toolchains && brew install
x86_64-unknown-linux-gnu aarch64-unknown-linux-gnu` supplies
`x86_64-linux-gnu-g++` / `aarch64-linux-gnu-g++` for cross-compiling the Linux
klibs and Linux JNI libraries. `findExecutable` also searches
`/opt/homebrew/bin` and `/usr/local/bin` so a Gradle daemon without the shell
PATH still finds these toolchains.

`canBuildNativeTarget()` in `duckdb-kmp/build.gradle.kts` gates per-host native
builds; the bindings-only klib can still be compiled for API checks, but
publication of a target without its embedded DuckDB archive or JNI library
fails fast with a clear Gradle exception. JNI modules reuse the corresponding
`:duckdb-kmp:buildDuckDBStatic_<target>` archives instead of compiling DuckDB
again.

DuckDB builds are C++ unity builds. Jobs are capped by `buildJobs` (default
`min(availableProcessors, 8)`, override with `-Pduckdb.build.jobs=N`). Never use
CMake's bare `--parallel` with Makefiles: recursive Make spawns unbounded
compiler processes.

**macOS unity-build caveat:** DuckDB's unity sources include paths relative to
the CMake build directory. Keep build directories inside the real project tree
(not `/tmp`, which is a symlink on macOS).

## Build & test

```bash
./gradlew :duckdb-kmp:jvmTest                 # JVM (builds the host JNI artifact)
./gradlew :duckdb-kmp:macosArm64Test          # macOS host
./gradlew :duckdb-kmp:linuxX64Test            # Linux host
./gradlew :duckdb-kmp:jsNodeTest :duckdb-kmp:wasmJsNodeTest
./gradlew :duckdb-kmp:assembleWebNpm          # stages @enaium/duckdb-kmp in build/npm
./gradlew :duckdb-kmp:linkDebugTestLinuxArm64 :duckdb-kmp:linkDebugTestMingwX64
./gradlew :duckdb-kmp:linkDebugTestLinuxX64   # cross-linked on macOS; run on Linux
./gradlew :duckdb-kmp:compileKotlinMacosX64 :duckdb-kmp:compileKotlinIosArm64 :duckdb-kmp:compileKotlinWatchosArm64
./gradlew :duckdb-kmp:buildAndroidJniLibs
./gradlew :jni-jvm-darwin-aarch64:buildJniLibrary
./gradlew :jni-jvm-linux-x86_64:buildJniLibrary :jni-jvm-windows-x86_64:buildJniLibrary
```

Tests in `commonTest` run unchanged on JVM, native, JS and Wasm. They exercise
scalar/date/time/UUID/BIT/BIGNUM/ENUM/nested/union result decoding, chunked
results (>2048 rows), prepared binds, appenders, config options, errors and
closed-handle behavior.

## Publishing

Maven artifacts: `duckdb-kmp` metadata, `duckdb-kmp-jvm`, all native klibs
(`macos*`, `ios*`, `tvos*`, `watchos*`, `linux*`, `mingw*`, `androidNative*`),
 Android AAR (`duckdb-kmp-android`), `duckdb-kmp-js`, `duckdb-kmp-wasm-js`, and
 five `duckdb-kmp-jni-jvm-*` artifacts. The npm package `@enaium/duckdb-kmp`
 contains the standalone `duckdb_wasm.wasm` module and `duckdb_kmp_glue.js`.

Signing runs when `signing.keyId` is non-blank and either
`signing.secretKeyRingFile` or `signing.key` is present (`hasSigningKey` in
the root build). Standard Gradle properties:
`signing.keyId`, `signing.secretKeyRingFile`, `signing.password`; Maven Central
credentials via `mavenCentralUsername` / `mavenCentralPassword` or
`ORG_GRADLE_PROJECT_*` env vars.

```bash
# Publishes :duckdb-kmp (metadata, JVM, Android, js/wasmJs and every native
# target buildable on this host) plus all five :jni-jvm-* modules.
./gradlew publishAllToMavenLocal

# Individual publications:
./gradlew :duckdb-kmp:publishToMavenLocal
./gradlew :jni-jvm-darwin-aarch64:publishToMavenLocal
```

On macOS with the Linux/MinGW cross toolchains, the Android NDK and Emscripten
installed, one local publication run covers metadata/JVM, all Apple targets,
Linux/MinGW klibs, the Android AAR and all four Android Native klibs,
js/wasmJs, and all five JNI artifacts (including cross-compiled Linux and
Windows JNI). Targets whose toolchain is unavailable fail their publication
task clearly instead of publishing an incomplete artifact.

The npm package is published separately from Maven:

```bash
./gradlew :duckdb-kmp:assembleWebNpm
./gradlew :duckdb-kmp:publishWebNpm -Pnpm.publish.key=<token>
```

`publishWebNpm` reads `npm.publish.key` from `~/.gradle/gradle.properties` when
`-P` is omitted, exposes it to npm as `NODE_AUTH_TOKEN`, writes a temporary
`.npmrc` in `build/npm` (never included in the package), and runs
`npm publish --access public --tag latest`. The npm version is the Gradle
project version.

## CI

Both workflows are manually triggered (`workflow_dispatch`). Because the
submodule uses a `git@github.com:` URL, jobs check out the repo normally and
then configure `url.https://github.com/.insteadOf` before
`git submodule update --init --recursive --depth 1`.

- `.github/workflows/test.yml` — runs tests per host, publishes signed
  artifacts to the local Maven repository and verifies artifacts plus `.asc`
  signatures. If the signing secrets are absent it generates an ephemeral GPG
  key on the runner, so the workflow is self-contained.
  - `test-macos`: JVM + `macosArm64` + JS/Wasm tests, compiles all Apple
    targets, publishes metadata/JVM/Apple/web + darwin JNI artifacts, and
    cross-compiles/publishes Linux/MinGW klibs and Linux/Windows JNI artifacts.
  - `test-linux`: JVM + `linuxX64` tests, cross-links `linuxArm64`/`mingwX64`
    tests, compiles four `androidNative*` targets and the four Android JNI
    `.so` libraries, publishes Linux/MinGW/AndroidNative/Android/linux JNI
    artifacts and verifies AAR contents + static archives.
  - `test-windows`: JVM tests, publishes and verifies the Windows JNI artifact.
- `.github/workflows/publish.yml` — publishes the same split across
  `macos-latest`, `ubuntu-latest` and `windows-latest` to Maven Central.
- Secrets: `publish.yml` requires `MAVEN_CENTRAL_USERNAME`,
  `MAVEN_CENTRAL_PASSWORD`, `SIGNING_KEY` (base64 keyring), `SIGNING_KEY_ID`,
  `SIGNING_PASSWORD`; `test.yml` optionally uses the signing secrets and falls
  back to an ephemeral key.

## Invariants & gotchas

- The `duckdb` submodule is built unmodified; no local patches.
- Android Native targets are only marked buildable when the NDK toolchain
  `build/cmake/android.toolchain.cmake` and that ABI's `libc++_static.a`,
  `libc++abi.a` and compiler-rt builtins exist. A host with a different or
  incomplete NDK therefore skips Android Native tasks instead of failing Gradle
  configuration for JVM/JNI tasks; publishing those targets still fails with a
  clear guard message.
- `ENABLE_EXTENSION_LOAD=OFF` + `DUCKDB_CAPABILITIES=none`: `INSTALL`/`LOAD` of
  external extensions is unavailable, but `core_functions`, `parquet`, `json`,
  `icu` are statically linked and registered on first `open`. Changing this set
  requires updating `duckdbExtensionTargets` in both build scripts and the
  DuckDB build target list.
- DuckDB nested vectors: STRUCT/ARRAY/UNION vectors have no main data buffer
  (`duckdb_vector_get_data` returns NULL); LIST/MAP store list entries in the
  main buffer and elements in child vectors. `write_value` only requires data
  for types that need it.
- Result values are fully self-describing; column metadata carries name + type
  only. `VARIANT` results raise `DuckDBException` (unsupported type).
- Binding/appending supports scalars only; nested values, ENUM and GEOMETRY
  raise `IllegalArgumentException` in Kotlin (the C facade also rejects them).
- `DuckDBValue.HugeInt`/`Decimal` hold raw two's-complement halves;
  `toString()`/`unscaled` convert without 128-bit arithmetic in common code.
- JNI: every `external fun` in `Jni.kt` must have a matching
  `Java_cn_enaium_duckdb_Jni_<name>` export with identical arity/types;
  `NativeLoader` loads resource `/cn/enaium/duckdb/native/<classifier>/` and
  falls back to `System.loadLibrary("duckdb_jni")` on Android.
- JNI shared libraries embed DuckDB statically; extension archives must appear
  before `libduckdb_static.a` in link lines. MinGW links with
  `-static -static-libgcc -static-libstdc++` so the JVM needs neither MinGW
  nor winpthread runtime DLLs.
- Web: the wasm module requires WebAssembly exception-handling support (Node
  24+, current browsers); its WASI imports are stubbed in the JS glue
  (`clock_time_get`/`random_get` implemented, filesystem calls return 0).
  `generateWebWasmData` must be an input dependency of every task reading
  `webMain`.
- Gradle configure tasks declare their CMake arguments as `inputs.property`
  so changing flags (e.g. capabilities/extensions) reconfigures the build.
- Native build tasks also declare the configure output (`CMakeCache.txt` or
  `build.ninja`) as an input; without it Gradle marks the build task
  UP-TO-DATE after a flag change and stale DuckDB objects survive.
