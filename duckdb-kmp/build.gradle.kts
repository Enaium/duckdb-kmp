@file:Suppress("DEPRECATION")
@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)

import java.io.File
import java.util.Base64
import org.gradle.api.tasks.testing.Test
import org.gradle.internal.os.OperatingSystem
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.maven.publish)
}

group = rootProject.group
version = rootProject.version

val jniDir = rootProject.projectDir.resolve("jni")
val duckdbDir = rootProject.projectDir.resolve("duckdb")
val hostOs = OperatingSystem.current()
val hostArch = System.getProperty("os.arch").lowercase()
val cmakeExecutable: String = rootProject.extra["cmakeExecutable"] as String
val duckdbVersion = "v2.0.1"
// Statically linked DuckDB extensions (the upstream default set) compiled
// alongside libduckdb_static.a.
val duckdbExtensionTargets = listOf(
    "core_functions_extension",
    "parquet_extension",
    "json_extension",
    "icu_extension",
)

fun extensionLibraryFiles(outputDir: File): List<File> =
    duckdbExtensionTargets.map { File(outputDir, "lib$it.a") }
// Cap make/ninja jobs: CMake's bare `--parallel` lets recursive Make spawn an
// unbounded number of compiler processes.
val buildJobs: Int = (providers.gradleProperty("duckdb.build.jobs").orNull?.toIntOrNull()
    ?: Runtime.getRuntime().availableProcessors().coerceAtMost(8)).coerceAtLeast(1)

// ==================== Android NDK resolution ====================
val androidApiLevel = 21
val resolvedAndroidNdk = (rootProject.extra["androidNdkDir"] as String?)?.let(::File)
val androidNdkToolchain = resolvedAndroidNdk?.resolve("build/cmake/android.toolchain.cmake")

// Kotlin/Native's bundled Android NDK toolchain is from 2019 (old libc++
// headers/runtime). DuckDB is compiled with the current NDK, so the Android
// Native klibs embed the current NDK's libc++ runtime (plus compiler-rt
// builtins for outline atomics) next to DuckDB; the std::__ndk1 ABI namespace
// plus libc++'s ABI tags keep the two runtimes compatible while resolving
// symbols added after 2019 (e.g. stringbuf).
val androidAbiTriples = mapOf(
    "arm64-v8a" to "aarch64-linux-android",
    "armeabi-v7a" to "arm-linux-androideabi",
    "x86_64" to "x86_64-linux-android",
    "x86" to "i686-linux-android",
)
val androidBuiltinsArches = mapOf(
    "arm64-v8a" to "aarch64",
    "armeabi-v7a" to "arm",
    "x86_64" to "x86_64",
    "x86" to "i686",
)

data class AndroidRuntime(
    val cxx: File,
    val cxxabi: File,
    val builtins: File,
    val ar: String,
)

fun androidPrebuiltDir(): File? {
    val ndk = resolvedAndroidNdk ?: return null
    return ndk.resolve("toolchains/llvm/prebuilt").listFiles()
        ?.firstOrNull {
            it.resolve("sysroot").isDirectory && it.resolve("bin/llvm-ar").isFile
        }
}

fun resolveAndroidRuntime(abi: String): AndroidRuntime? {
    val prebuilt = androidPrebuiltDir() ?: return null
    val triple = androidAbiTriples[abi] ?: return null
    val libDir = prebuilt.resolve("sysroot/usr/lib/$triple")
    val cxx = libDir.resolve("libc++_static.a")
    val cxxabi = libDir.resolve("libc++abi.a")
    if (!cxx.isFile || !cxxabi.isFile) return null
    val arch = androidBuiltinsArches[abi] ?: return null
    val builtinsDir = prebuilt.resolve("lib/clang")
    val builtins = builtinsDir.listFiles()
        ?.map { it.resolve("lib/linux/libclang_rt.builtins-$arch-android.a") }
        ?.firstOrNull { it.isFile }
        ?: return null
    return AndroidRuntime(cxx, cxxabi, builtins, prebuilt.resolve("bin/llvm-ar").absolutePath)
}

val androidTargetAbis = mapOf(
    "androidNativeArm64" to "arm64-v8a",
    "androidNativeArm32" to "armeabi-v7a",
    "androidNativeX64" to "x86_64",
    "androidNativeX86" to "x86",
)

// A machine may have an Android NDK that does not ship the libc++/builtins
// archives this build embeds (e.g. a different NDK version preinstalled on a
// CI runner). Treat those targets as unbuildable instead of failing Gradle
// configuration for unrelated tasks such as JVM tests or JNI builds.
fun canBuildTargetWithRuntime(targetName: String): Boolean {
    if (!canBuildNativeTarget(targetName)) return false
    val abi = androidTargetAbis[targetName] ?: return true
    return resolveAndroidRuntime(abi) != null
}

fun findExecutable(name: String): String? {
    val names = if (hostOs.isWindows && !name.endsWith(".exe", ignoreCase = true)) {
        listOf(name, "$name.exe")
    } else {
        listOf(name)
    }
    val direct = File(name)
    if (direct.isAbsolute && direct.isFile && direct.canExecute()) return direct.absolutePath
    val dirs = buildList {
        System.getenv("PATH")?.split(File.pathSeparator).orEmpty().forEach { add(it) }
        // The Gradle daemon may not inherit the shell PATH that includes
        // Homebrew's cross toolchains.
        add("/opt/homebrew/bin")
        add("/usr/local/bin")
        add("/usr/bin")
    }
    dirs.forEach { dir ->
        names.forEach { candidateName ->
            val candidate = File(dir, candidateName)
            if (candidate.isFile && candidate.canExecute()) return candidate.absolutePath
        }
    }
    return null
}

fun hasExecutable(name: String): Boolean = findExecutable(name) != null

fun compilerProvidedFile(compiler: String, name: String): File? {
    return try {
        val process = ProcessBuilder(compiler, "-print-file-name=$name")
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
        if (process.waitFor() != 0) return null
        val file = File(output)
        if (file.isAbsolute && file.isFile) file else null
    } catch (_: Throwable) {
        null
    }
}

fun runTool(arguments: List<String>, description: String) {
    val process = ProcessBuilder(arguments).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    val exitCode = process.waitFor()
    if (exitCode != 0) {
        throw GradleException("$description failed (exit $exitCode):\n$output")
    }
}

val pythonExecutable: String by lazy {
    findExecutable("python3") ?: findExecutable("python") ?: error(
        "Python 3 is required to merge the native DuckDB archives",
    )
}

data class LinuxToolchain(
    val cc: String,
    val cxx: String,
    val ar: String,
    val ranlib: String,
)

fun hostMatchesLinuxTarget(targetName: String): Boolean =
    (targetName == "linuxArm64" && hostArch in listOf("aarch64", "arm64")) ||
        (targetName == "linuxX64" && hostArch in listOf("x86_64", "amd64"))

fun linuxCrossPrefixes(targetName: String): List<String> =
    if (targetName == "linuxArm64") {
        listOf("aarch64-linux-gnu-", "aarch64-unknown-linux-gnu-")
    } else {
        listOf("x86_64-linux-gnu-", "x86_64-unknown-linux-gnu-")
    }

// Linux native builds use the host compiler; cross builds (e.g. linuxX64 /
// linuxArm64 on macOS, or linuxArm64 on Linux x64) use a GNU Linux cross
// toolchain from PATH or Homebrew (`messense/macos-cross-toolchains`).
fun findLinuxToolchain(targetName: String): LinuxToolchain? {
    if (hostOs.isLinux && hostMatchesLinuxTarget(targetName)) {
        val cc = findExecutable("gcc") ?: return null
        val cxx = findExecutable("g++") ?: return null
        val ar = findExecutable("ar") ?: findExecutable("gcc-ar") ?: return null
        val ranlib = findExecutable("ranlib") ?: ar
        return LinuxToolchain(cc, cxx, ar, ranlib)
    }
    linuxCrossPrefixes(targetName).forEach { prefix ->
        val cc = findExecutable(prefix + "gcc") ?: return@forEach
        val cxx = findExecutable(prefix + "g++") ?: return@forEach
        val ar = findExecutable(prefix + "ar") ?: findExecutable(prefix + "gcc-ar") ?: return@forEach
        val ranlib = findExecutable(prefix + "ranlib") ?: ar
        return LinuxToolchain(cc, cxx, ar, ranlib)
    }
    return null
}

val linuxToolchains: Map<String, LinuxToolchain?> by lazy {
    listOf("linuxX64", "linuxArm64").associateWith { findLinuxToolchain(it) }
}

fun canBuildNativeTarget(targetName: String): Boolean {
    return when {
        hostOs.isMacOsX && targetName.startsWith("macos") -> true
        hostOs.isMacOsX && targetName.startsWith("ios") -> true
        hostOs.isMacOsX && targetName.startsWith("tvos") -> true
        hostOs.isMacOsX && targetName.startsWith("watchos") -> true
        targetName == "linuxX64" || targetName == "linuxArm64" ->
            linuxToolchains[targetName] != null
        (hostOs.isLinux || hostOs.isMacOsX) && targetName == "mingwX64" ->
            hasExecutable("x86_64-w64-mingw32-gcc")
        hostOs.isWindows && targetName == "mingwX64" -> true
        targetName.startsWith("androidNative") && androidNdkToolchain?.isFile == true -> true
        else -> false
    }
}

// Kotlin/Native's Linux sysroot ships GCC 8's libstdc++, which predates
// symbols emitted by DuckDB's modern C++ build (e.g. std::random_device's
// arc4random/getentropy, __libc_single_threaded). The matching toolchain's
// libstdc++.a, plus small glibc compatibility shims, are embedded into the
// linux klibs next to DuckDB.
data class LinuxRuntimeSpec(
    val cc: String,
    val ar: String,
    val libstdcxx: File,
    val libgcc: File?,
)

fun resolveLinuxRuntime(targetName: String): LinuxRuntimeSpec? {
    val toolchain = linuxToolchains[targetName] ?: return null
    val libstdcxx = compilerProvidedFile(toolchain.cxx, "libstdc++.a") ?: return null
    val libgcc = compilerProvidedFile(toolchain.cxx, "libgcc.a")
    return LinuxRuntimeSpec(toolchain.cc, toolchain.ar, libstdcxx, libgcc)
}

val linuxRuntimeSpecs: Map<String, LinuxRuntimeSpec> by lazy {
    listOf("linuxX64", "linuxArm64")
        .filter { canBuildNativeTarget(it) }
        .associateWith { targetName ->
            resolveLinuxRuntime(targetName) ?: error(
                "Could not locate the Linux C++ runtime for $targetName " +
                    "(install g++/libstdc++-dev, or a Linux cross toolchain such as " +
                    "aarch64-linux-gnu-g++ / x86_64-linux-gnu-g++)",
            )
        }
}

// Kotlin/Native's bundled MinGW sysroot ships GCC 9.2's libstdc++, while
// DuckDB is built with the current MinGW cross compiler, and its Windows
// sysroot lacks the Restart Manager import library DuckDB needs on Windows.
// Embed that compiler's libstdc++.a and librstrtmgr.a (renamed) next to
// DuckDB so the newer C++ symbols and Rm* APIs resolve; the final link is
// still satisfied by Kotlin/Native's own -static-libstdc++ for the runtime's
// symbols.
data class MingwRuntime(
    val cc: String,
    val ar: String,
    val libstdcxx: File,
    val libgcc: File,
    val libgccEh: File?,
    val rstrtmgr: File,
    val mingwex: File,
    val ucrt: File?,
)

fun resolveMingwRuntime(): MingwRuntime? {
    if (!canBuildNativeTarget("mingwX64")) return null
    val prefix = if (hostOs.isWindows) "" else "x86_64-w64-mingw32-"
    val cxx = findExecutable(prefix + "g++") ?: return null
    val cc = findExecutable(prefix + "gcc") ?: return null
    val ar = findExecutable(prefix + "ar") ?: findExecutable("ar") ?: return null
    val libstdcxx = compilerProvidedFile(cxx, "libstdc++.a") ?: return null
    // Thread-model-specific libgcc archives (win32-threading MinGW builds place
    // __gthr_win32_* in libgcc.a/libgcc_eh.a, posix builds in libwinpthread).
    val libgcc = compilerProvidedFile(cxx, "libgcc.a") ?: return null
    val libgccEh = compilerProvidedFile(cxx, "libgcc_eh.a")
    val rstrtmgr = compilerProvidedFile(cc, "librstrtmgr.a") ?: return null
    val mingwex = compilerProvidedFile(cc, "libmingwex.a") ?: return null
    // Present in UCRT-flavoured MinGW distributions; MSVCRT-only toolchains
    // do not need it and may not ship it.
    val ucrt = compilerProvidedFile(cc, "libucrt.a")
    return MingwRuntime(cc, ar, libstdcxx, libgcc, libgccEh, rstrtmgr, mingwex, ucrt)
}

val mingwRuntime: MingwRuntime? by lazy {
    if (!canBuildNativeTarget("mingwX64")) {
        null
    } else {
        resolveMingwRuntime() ?: error(
            "Could not locate libstdc++.a/librstrtmgr.a for the MinGW x86_64-w64-mingw32 toolchain",
        )
    }
}

// ==================== Kotlin Multiplatform ====================
kotlin {
    compilerOptions {
        // The platform bridge is an expect/actual object.
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
        testRuns["test"].executionTask.configure {
            useJUnitPlatform()
        }
    }

    android {
        namespace = "cn.enaium.duckdb"
        compileSdk = 37
        minSdk = androidApiLevel

        compilations.configureEach {
            compileTaskProvider.configure {
                compilerOptions {
                    jvmTarget.set(JvmTarget.JVM_21)
                }
            }
        }
    }

    // Desktop and server Kotlin/Native targets.
    macosArm64()
    macosX64()
    linuxX64()
    linuxArm64()
    mingwX64()

    // Apple mobile/wearable targets.
    iosArm64()
    iosX64()
    iosSimulatorArm64()
    tvosArm64()
    tvosSimulatorArm64()
    watchosArm64()
    watchosSimulatorArm64()
    watchosDeviceArm64()

    // Kotlin/Native Android targets.
    androidNativeArm64()
    androidNativeArm32()
    androidNativeX64()
    androidNativeX86()

    // Web targets. DuckDB and the C facade are compiled to a standalone
    // WebAssembly module by buildWebWasm; the Kotlin side talks to it through
    // a synchronous JS bridge (no async init or resource lookup).
    js {
        nodejs()
    }
    wasmJs {
        nodejs()
    }

    // Keep the cinterop name identical across every native target so the
    // shared nativeMain implementation can call it.
    targets.withType<KotlinNativeTarget>().configureEach {
        val targetName = name
        val canBuild = canBuildTargetWithRuntime(targetName)
        compilations.getByName("main") {
            cinterops.create("duckdb_kmp") {
                defFile(project.file("src/nativeInterop/cinterop/duckdb_kmp.def"))
                includeDirs(
                    project.file("src/nativeInterop/cinterop"),
                    jniDir.resolve("include"),
                )
                if (canBuild) {
                    val outputDir = layout.buildDirectory.dir("native/$targetName").get().asFile
                    // A single merged archive avoids archive-order failures on
                    // ELF/COFF linkers (Kotlin/Native orders embedded archives
                    // by filesystem order, not declaration order).
                    extraOpts(
                        "-libraryPath", outputDir.absolutePath,
                        "-staticLibrary", "libduckdb_kmp_all.a",
                    )
                }
            }
        }
        if (!canBuild) {
            // The bindings-only klib can still be compiled for API checks on
            // any host, but must never be published: it lacks the embedded
            // DuckDB static archive and consumers would fail to link.
            val publicationMarker =
                targetName.replaceFirstChar { c -> c.uppercase() } + "Publication"
            tasks.matching {
                it.name.startsWith("publish") && it.name.contains(publicationMarker)
            }.configureEach {
                doFirst {
                    throw GradleException(
                        "Cannot publish $targetName from this host (${hostOs.name}): " +
                            "the klib would not contain the embedded DuckDB archive. " +
                            "Install the required cross toolchain or run this publication " +
                            "on a supported host (see README.md / AGENTS.md).",
                    )
                }
            }
        }
    }

    sourceSets {
        getByName("commonMain") {
            dependencies {
                implementation(kotlin("stdlib-common"))
            }
        }

        getByName("commonTest") {
            dependencies {
                implementation(libs.kotlin.test)
            }
        }

        getByName("jvmMain") {
            dependencies {
                // Bundle every JNI artifact so consumers get the right native
                // binary out of the box; NativeLoader picks one at runtime.
                runtimeOnly(project(":jni-jvm-linux-x86_64"))
                runtimeOnly(project(":jni-jvm-linux-aarch64"))
                runtimeOnly(project(":jni-jvm-darwin-x86_64"))
                runtimeOnly(project(":jni-jvm-darwin-aarch64"))
                runtimeOnly(project(":jni-jvm-windows-x86_64"))
            }
        }

        getByName("jvmTest") {
            dependencies {
                implementation(libs.junit.jupiter)
                runtimeOnly(libs.junit.platform.launcher)
            }
        }

        getByName("androidMain") {
            // Share the JNI declarations and loader with the JVM target. The
            // AAR supplies libduckdb_jni.so through jniLibs, so on Android the
            // loader falls back to System.loadLibrary.
            kotlin.srcDir("src/jvmMain/kotlin")
        }

        getByName("wasmJsMain") {
            dependencies {
                // WebIDL typed arrays (Int8Array) used by the wasm JS bridge.
                implementation("org.jetbrains.kotlinx:kotlinx-browser:0.5.0")
            }
        }

        // Shared intermediate source sets. The default hierarchy template is
        // disabled so every edge below is explicit and deterministic.
        val commonMain = getByName("commonMain")
        val commonTest = getByName("commonTest")
        val nativeMain = maybeCreate("nativeMain").apply { dependsOn(commonMain) }
        val nativeTest = maybeCreate("nativeTest").apply { dependsOn(commonTest) }
        val webMain = maybeCreate("webMain").apply { dependsOn(commonMain) }
        val webTest = maybeCreate("webTest").apply { dependsOn(commonTest) }

        getByName("jsMain").dependsOn(webMain)
        getByName("wasmJsMain").dependsOn(webMain)
        getByName("jsTest").dependsOn(webTest)
        getByName("wasmJsTest").dependsOn(webTest)
    }
}

// Every Kotlin/Native target shares nativeMain/nativeTest.
kotlin.targets.withType<KotlinNativeTarget>().configureEach {
    compilations.getByName("main").defaultSourceSet.dependsOn(
        kotlin.sourceSets.getByName("nativeMain"),
    )
    compilations.getByName("test").defaultSourceSet.dependsOn(
        kotlin.sourceSets.getByName("nativeTest"),
    )
}

// ==================== Native static DuckDB + facade libraries ====================
// Each Kotlin/Native target gets its own libduckdb_static.a and libduckdb_kmp.a
// in build/native/<target>; the cinterop klib embeds both archives.
fun duckdbCmakeArgs(platform: String, outputDir: File): List<String> = listOf(
    cmakeExecutable,
    duckdbDir.absolutePath,
    "-DCMAKE_BUILD_TYPE=Release",
    "-DBUILD_SHELL=OFF",
    "-DBUILD_UNITTESTS=OFF",
    "-DBUILD_BENCHMARKS=OFF",
    "-DENABLE_SANITIZER=OFF",
    "-DENABLE_EXTENSION_LOAD=OFF",
    "-DENABLE_JEMALLOC=OFF",
    "-DDUCKDB_OPTIMIZATION_PROFILE=NONE",
    "-DDUCKDB_CAPABILITIES=none",
    "-DDUCKDB_EXPLICIT_VERSION=$duckdbVersion",
    "-DDUCKDB_EXPLICIT_PLATFORM=$platform",
    "-DCMAKE_ARCHIVE_OUTPUT_DIRECTORY=${outputDir.absolutePath}",
)

fun registerNativeBuildTasks(
    targetName: String,
    platform: String,
    generatorFlags: List<String> = emptyList(),
    cmakeFlags: List<String> = emptyList(),
    androidAbi: String? = null,
) {
    val outputDir = layout.buildDirectory.dir("native/$targetName").get().asFile
    val duckdbBuildDir = layout.buildDirectory.dir("cmake-duckdb-$targetName").get().asFile
    val facadeBuildDir = layout.buildDirectory.dir("cmake-duckdb-kmp-$targetName").get().asFile
    val canBuild = canBuildTargetWithRuntime(targetName)
    val extensionLoader = File(duckdbBuildDir, "src/duckdb_static_extension_loader.c")
    val duckdbArgs = duckdbCmakeArgs(platform, outputDir) + generatorFlags + cmakeFlags
    val facadeArgs = listOf(
        cmakeExecutable,
        jniDir.absolutePath,
        "-DCMAKE_BUILD_TYPE=Release",
        "-DDUCKDB_INCLUDE_DIR=${duckdbDir.resolve("src/include").absolutePath}",
        "-DDUCKDB_EXTENSION_LOADER=${extensionLoader.absolutePath}",
        "-DCMAKE_ARCHIVE_OUTPUT_DIRECTORY=${outputDir.absolutePath}",
    ) + generatorFlags + cmakeFlags

    val duckdbConfigure = tasks.register<Exec>("configureDuckDB_$targetName") {
        group = "build"
        description = "Configures the DuckDB static library for $targetName."
        onlyIf { canBuild }
        doFirst {
            duckdbBuildDir.mkdirs()
            outputDir.mkdirs()
        }
        workingDir = duckdbBuildDir
        commandLine(duckdbArgs)
        inputs.property("cmakeArguments", duckdbArgs)
        inputs.file(rootProject.file("duckdb/CMakeLists.txt"))
        outputs.files(File(duckdbBuildDir, "Makefile"), extensionLoader)
    }

    val duckdbBuild = tasks.register<Exec>("buildDuckDBStatic_$targetName") {
        group = "build"
        description = "Builds libduckdb_static.a for $targetName."
        onlyIf { canBuild }
        dependsOn(duckdbConfigure)
        workingDir = duckdbBuildDir
        commandLine(
            listOf(
                cmakeExecutable, "--build", ".", "--target", "duckdb_static",
            ) + duckdbExtensionTargets + listOf(
                "--config", "Release", "--parallel", buildJobs.toString(),
            ),
        )
        inputs.dir(duckdbDir)
        inputs.file(File(duckdbBuildDir, "CMakeCache.txt"))
        outputs.files(
            listOf(File(outputDir, "libduckdb_static.a")) + extensionLibraryFiles(outputDir),
        )
    }

    val facadeConfigure = tasks.register<Exec>("configureDuckDBKmp_$targetName") {
        group = "build"
        description = "Configures the KMP C facade for $targetName."
        onlyIf { canBuild }
        dependsOn(duckdbConfigure)
        doFirst {
            facadeBuildDir.mkdirs()
            outputDir.mkdirs()
        }
        workingDir = facadeBuildDir
        commandLine(facadeArgs)
        inputs.property("cmakeArguments", facadeArgs)
        inputs.files(
            rootProject.file("jni/CMakeLists.txt"),
            rootProject.file("jni/duckdb_kmp.cpp"),
            rootProject.file("jni/include/duckdb_kmp.h"),
            extensionLoader,
        )
        outputs.file(File(facadeBuildDir, "Makefile"))
    }

    val facadeBuild = tasks.register<Exec>("buildDuckDBKmp_$targetName") {
        group = "build"
        description = "Builds libduckdb_kmp.a for $targetName."
        onlyIf { canBuild }
        dependsOn(facadeConfigure)
        workingDir = facadeBuildDir
        commandLine(cmakeExecutable, "--build", ".", "--target", "duckdb_kmp", "--config", "Release")
        inputs.files(
            rootProject.file("jni/CMakeLists.txt"),
            rootProject.file("jni/duckdb_kmp.cpp"),
            rootProject.file("jni/include/duckdb_kmp.h"),
        )
        inputs.file(File(facadeBuildDir, "CMakeCache.txt"))
        outputs.file(File(outputDir, "libduckdb_kmp.a"))
    }

    val mingwCxx = if (canBuild && targetName == "mingwX64") mingwRuntime else null
    val mingwCxxTask = mingwCxx?.let { runtime ->
        tasks.register<DefaultTask>("prepareMingwCxx_$targetName") {
            group = "build"
            description = "Stages the MinGW runtime and compatibility libraries for $targetName."
            val stagedCxx = File(outputDir, "libduckdb_mingw_cxx.a")
            val stagedGcc = File(outputDir, "libduckdb_mingw_gcc.a")
            val stagedGccEh = runtime.libgccEh?.let { File(outputDir, "libduckdb_mingw_gcc_eh.a") }
            val stagedRstrtmgr = File(outputDir, "libduckdb_mingw_rstrtmgr.a")
            val stagedMingwex = File(outputDir, "libduckdb_mingw_mingwex.a")
            val stagedUcrt = runtime.ucrt?.let { File(outputDir, "libduckdb_mingw_ucrt.a") }
            val stagedShims = File(outputDir, "libduckdb_mingw_shims.a")
            val compatSource = rootProject.file("jni/mingw_compat.c")
            inputs.files(
                listOfNotNull(
                    runtime.libstdcxx, runtime.libgcc, runtime.libgccEh,
                    runtime.rstrtmgr, runtime.mingwex, runtime.ucrt,
                ) + compatSource,
            )
            outputs.files(
                listOfNotNull(
                    stagedCxx, stagedGcc, stagedGccEh, stagedRstrtmgr,
                    stagedMingwex, stagedUcrt, stagedShims,
                ),
            )
            doLast {
                outputDir.mkdirs()
                runtime.libstdcxx.copyTo(stagedCxx, overwrite = true)
                runtime.libgcc.copyTo(stagedGcc, overwrite = true)
                runtime.libgccEh?.copyTo(stagedGccEh!!, overwrite = true)
                runtime.rstrtmgr.copyTo(stagedRstrtmgr, overwrite = true)
                runtime.mingwex.copyTo(stagedMingwex, overwrite = true)
                runtime.ucrt?.copyTo(stagedUcrt!!, overwrite = true)
                val objectFile = File(outputDir, "mingw_compat.o")
                runTool(
                    listOf(
                        runtime.cc, "-O2", "-c", compatSource.absolutePath,
                        "-o", objectFile.absolutePath,
                    ),
                    "compiling mingw_compat.c for $targetName",
                )
                runTool(
                    listOf(
                        runtime.ar, "rcs", stagedShims.absolutePath, objectFile.absolutePath,
                    ),
                    "archiving MinGW compatibility shims for $targetName",
                )
            }
        }
    }

    val androidRuntime = if (canBuild && androidAbi != null) {
        resolveAndroidRuntime(androidAbi)
    } else {
        null
    }
    val androidCxxTask = androidRuntime?.let { runtime ->
        tasks.register<DefaultTask>("prepareAndroidCxx_$targetName") {
            group = "build"
            description = "Stages the NDK libc++ runtime for $targetName."
            val stagedCxx = File(outputDir, "libduckdb_android_cxx.a")
            val stagedCxxabi = File(outputDir, "libduckdb_android_cxxabi.a")
            val stagedBuiltins = File(outputDir, "libduckdb_android_builtins.a")
            inputs.files(runtime.cxx, runtime.cxxabi, runtime.builtins)
            outputs.files(stagedCxx, stagedCxxabi, stagedBuiltins)
            doLast {
                outputDir.mkdirs()
                runtime.cxx.copyTo(stagedCxx, overwrite = true)
                runtime.cxxabi.copyTo(stagedCxxabi, overwrite = true)
                runtime.builtins.copyTo(stagedBuiltins, overwrite = true)
            }
        }
    }

    val linuxRuntime = if (canBuild) linuxRuntimeSpecs[targetName] else null
    val linuxRuntimeTask = linuxRuntime?.let { runtime ->
        tasks.register<DefaultTask>("prepareLinuxRuntime_$targetName") {
            group = "build"
            description = "Stages the Linux libstdc++ runtime and glibc shims for $targetName."
            val stagedFiles = buildList {
                add(File(outputDir, "libstdc++.a"))
                runtime.libgcc?.let { add(File(outputDir, "libgcc.a")) }
                add(File(outputDir, "libduckdb_linux_shims.a"))
            }
            val compatSource = rootProject.file("jni/linux_compat.c")
            inputs.files(listOfNotNull(runtime.libstdcxx, runtime.libgcc) + compatSource)
            outputs.files(stagedFiles)
            doLast {
                outputDir.mkdirs()
                runtime.libstdcxx.copyTo(File(outputDir, "libstdc++.a"), overwrite = true)
                runtime.libgcc?.copyTo(File(outputDir, "libgcc.a"), overwrite = true)
                val objectFile = File(outputDir, "linux_compat.o")
                runTool(
                    listOf(
                        runtime.cc, "-O2", "-fPIC", "-fno-builtin", "-c",
                        compatSource.absolutePath, "-o", objectFile.absolutePath,
                    ),
                    "compiling linux_compat.c for $targetName",
                )
                runTool(
                    listOf(
                        runtime.ar, "rcs",
                        File(outputDir, "libduckdb_linux_shims.a").absolutePath,
                        objectFile.absolutePath,
                    ),
                    "archiving Linux compatibility shims for $targetName",
                )
            }
        }
    }

    val mergedArchive = File(outputDir, "libduckdb_kmp_all.a")
    val archiveInputs = buildList {
        add(File(outputDir, "libduckdb_kmp.a"))
        addAll(extensionLibraryFiles(outputDir))
        add(File(outputDir, "libduckdb_static.a"))
        linuxRuntime?.let { runtime ->
            add(File(outputDir, "libstdc++.a"))
            if (runtime.libgcc != null) add(File(outputDir, "libgcc.a"))
            add(File(outputDir, "libduckdb_linux_shims.a"))
        }
        if (androidRuntime != null) {
            add(File(outputDir, "libduckdb_android_cxx.a"))
            add(File(outputDir, "libduckdb_android_cxxabi.a"))
            add(File(outputDir, "libduckdb_android_builtins.a"))
        }
        if (mingwCxx != null) {
            add(File(outputDir, "libduckdb_mingw_cxx.a"))
            add(File(outputDir, "libduckdb_mingw_gcc.a"))
            if (mingwCxx.libgccEh != null) add(File(outputDir, "libduckdb_mingw_gcc_eh.a"))
            add(File(outputDir, "libduckdb_mingw_rstrtmgr.a"))
            add(File(outputDir, "libduckdb_mingw_mingwex.a"))
            if (mingwCxx.ucrt != null) add(File(outputDir, "libduckdb_mingw_ucrt.a"))
            add(File(outputDir, "libduckdb_mingw_shims.a"))
        }
    }
    val archiveTool = if (!canBuild) {
        ""
    } else {
        when {
            androidRuntime != null -> androidRuntime.ar
            targetName == "mingwX64" -> mingwCxx?.ar
                ?: error("Could not locate the MinGW ar tool")
            linuxRuntime != null -> linuxRuntime.ar
            else -> findExecutable("ar") ?: error("Could not locate the ar tool")
        }
    }
    val mergeArchive = tasks.register<Exec>("mergeNativeArchive_$targetName") {
        group = "build"
        description = "Merges DuckDB and runtime archives for $targetName."
        onlyIf { canBuild }
        dependsOn(duckdbBuild, facadeBuild)
        if (linuxRuntimeTask != null) dependsOn(linuxRuntimeTask)
        if (androidCxxTask != null) dependsOn(androidCxxTask)
        if (mingwCxxTask != null) dependsOn(mingwCxxTask)
        inputs.files(archiveInputs)
        inputs.file(rootProject.file("jni/merge_archives.py"))
        outputs.file(mergedArchive)
        commandLine(
            listOf(
                pythonExecutable,
                rootProject.file("jni/merge_archives.py").absolutePath,
                "--ar",
                archiveTool,
                mergedArchive.absolutePath,
            ) + archiveInputs.map { it.absolutePath },
        )
    }

    if (canBuild) {
        tasks.matching {
            it.name.startsWith("cinteropDuckdb_kmp") &&
                it.name.endsWith(targetName.replaceFirstChar { c -> c.uppercase() })
        }.configureEach {
            dependsOn(mergeArchive)
            inputs.file(mergedArchive)
        }
    }
}

fun linuxCrossCmakeFlags(targetName: String, toolchain: LinuxToolchain): List<String> = listOf(
    "-DCMAKE_SYSTEM_NAME=Linux",
    "-DCMAKE_SYSTEM_PROCESSOR=${if (targetName == "linuxArm64") "aarch64" else "x86_64"}",
    "-DCMAKE_C_COMPILER=${toolchain.cc}",
    "-DCMAKE_CXX_COMPILER=${toolchain.cxx}",
    "-DCMAKE_AR=${toolchain.ar}",
    "-DCMAKE_RANLIB=${toolchain.ranlib}",
    "-DCMAKE_C_COMPILER_AR=${toolchain.ar}",
    "-DCMAKE_CXX_COMPILER_AR=${toolchain.ar}",
    "-DCMAKE_C_COMPILER_RANLIB=${toolchain.ranlib}",
    "-DCMAKE_CXX_COMPILER_RANLIB=${toolchain.ranlib}",
)

if (hostOs.isMacOsX) {
    registerNativeBuildTasks(
        "macosArm64", "osx_arm64",
        cmakeFlags = listOf(
            "-DCMAKE_OSX_ARCHITECTURES=arm64",
            "-DCMAKE_SYSTEM_PROCESSOR=arm64",
            "-DCMAKE_OSX_DEPLOYMENT_TARGET=12.0",
        ),
    )
    registerNativeBuildTasks(
        "macosX64", "osx_amd64",
        cmakeFlags = listOf(
            "-DCMAKE_OSX_ARCHITECTURES=x86_64",
            "-DCMAKE_SYSTEM_PROCESSOR=x86_64",
            "-DCMAKE_OSX_DEPLOYMENT_TARGET=12.0",
        ),
    )
    registerNativeBuildTasks(
        "iosArm64", "ios_arm64",
        cmakeFlags = listOf(
            "-DCMAKE_SYSTEM_NAME=iOS",
            "-DCMAKE_SYSTEM_PROCESSOR=arm64",
            "-DCMAKE_OSX_ARCHITECTURES=arm64",
            "-DCMAKE_OSX_SYSROOT=iphoneos",
            "-DCMAKE_OSX_DEPLOYMENT_TARGET=15.0",
        ),
    )
    registerNativeBuildTasks(
        "iosX64", "ios_simulator_amd64",
        cmakeFlags = listOf(
            "-DCMAKE_SYSTEM_NAME=iOS",
            "-DCMAKE_SYSTEM_PROCESSOR=x86_64",
            "-DCMAKE_OSX_ARCHITECTURES=x86_64",
            "-DCMAKE_OSX_SYSROOT=iphonesimulator",
            "-DCMAKE_OSX_DEPLOYMENT_TARGET=15.0",
        ),
    )
    registerNativeBuildTasks(
        "iosSimulatorArm64", "ios_simulator_arm64",
        cmakeFlags = listOf(
            "-DCMAKE_SYSTEM_NAME=iOS",
            "-DCMAKE_SYSTEM_PROCESSOR=arm64",
            "-DCMAKE_OSX_ARCHITECTURES=arm64",
            "-DCMAKE_OSX_SYSROOT=iphonesimulator",
            "-DCMAKE_OSX_DEPLOYMENT_TARGET=15.0",
        ),
    )
    registerNativeBuildTasks(
        "tvosArm64", "tvos_arm64",
        cmakeFlags = listOf(
            "-DCMAKE_SYSTEM_NAME=tvOS",
            "-DCMAKE_SYSTEM_PROCESSOR=arm64",
            "-DCMAKE_OSX_ARCHITECTURES=arm64",
            "-DCMAKE_OSX_SYSROOT=appletvos",
            "-DCMAKE_OSX_DEPLOYMENT_TARGET=15.0",
        ),
    )
    registerNativeBuildTasks(
        "tvosSimulatorArm64", "tvos_simulator_arm64",
        cmakeFlags = listOf(
            "-DCMAKE_SYSTEM_NAME=tvOS",
            "-DCMAKE_SYSTEM_PROCESSOR=arm64",
            "-DCMAKE_OSX_ARCHITECTURES=arm64",
            "-DCMAKE_OSX_SYSROOT=appletvsimulator",
            "-DCMAKE_OSX_DEPLOYMENT_TARGET=15.0",
        ),
    )
    registerNativeBuildTasks(
        "watchosArm64", "watchos_arm64",
        cmakeFlags = listOf(
            "-DCMAKE_SYSTEM_NAME=watchOS",
            "-DCMAKE_SYSTEM_PROCESSOR=arm64",
            "-DCMAKE_OSX_ARCHITECTURES=arm64",
            "-DCMAKE_OSX_SYSROOT=watchos",
            "-DCMAKE_OSX_DEPLOYMENT_TARGET=8.0",
        ),
    )
    registerNativeBuildTasks(
        "watchosSimulatorArm64", "watchos_simulator_arm64",
        cmakeFlags = listOf(
            "-DCMAKE_SYSTEM_NAME=watchOS",
            "-DCMAKE_SYSTEM_PROCESSOR=arm64",
            "-DCMAKE_OSX_ARCHITECTURES=arm64",
            "-DCMAKE_OSX_SYSROOT=watchsimulator",
            "-DCMAKE_OSX_DEPLOYMENT_TARGET=8.0",
        ),
    )
    registerNativeBuildTasks(
        "watchosDeviceArm64", "watchos_arm64",
        cmakeFlags = listOf(
            "-DCMAKE_SYSTEM_NAME=watchOS",
            "-DCMAKE_SYSTEM_PROCESSOR=arm64",
            "-DCMAKE_OSX_ARCHITECTURES=arm64",
            "-DCMAKE_OSX_SYSROOT=watchos",
            "-DCMAKE_OSX_DEPLOYMENT_TARGET=9.0",
        ),
    )
    // Linux klibs are cross-compiled on macOS with a GNU Linux cross
    // toolchain (Homebrew messense/macos-cross-toolchains provides
    // x86_64-linux-gnu-g++ and aarch64-linux-gnu-g++).
    listOf("linuxX64" to "linux_amd64", "linuxArm64" to "linux_arm64").forEach { (targetName, platform) ->
        linuxToolchains[targetName]?.let { toolchain ->
            registerNativeBuildTasks(
                targetName, platform,
                cmakeFlags = linuxCrossCmakeFlags(targetName, toolchain),
            )
        }
    }
    // Homebrew's mingw-w64 gives macOS the same cross toolchain as Linux;
    // Kotlin/Native ships the matching MinGW sysroot for mingwX64.
    registerNativeBuildTasks(
        "mingwX64", "windows_amd64",
        cmakeFlags = listOf(
            "-DCMAKE_SYSTEM_NAME=Windows",
            "-DCMAKE_SYSTEM_PROCESSOR=x86_64",
            "-DCMAKE_C_COMPILER=x86_64-w64-mingw32-gcc",
            "-DCMAKE_CXX_COMPILER=x86_64-w64-mingw32-g++",
        ),
    )
} else if (hostOs.isLinux) {
    registerNativeBuildTasks("linuxX64", "linux_amd64")
    if (hostArch in listOf("aarch64", "arm64")) {
        registerNativeBuildTasks("linuxArm64", "linux_arm64")
    } else {
        linuxToolchains["linuxArm64"]?.let { toolchain ->
            registerNativeBuildTasks(
                "linuxArm64", "linux_arm64",
                cmakeFlags = linuxCrossCmakeFlags("linuxArm64", toolchain),
            )
        }
    }
    registerNativeBuildTasks(
        "mingwX64", "windows_amd64",
        cmakeFlags = listOf(
            "-DCMAKE_SYSTEM_NAME=Windows",
            "-DCMAKE_SYSTEM_PROCESSOR=x86_64",
            "-DCMAKE_C_COMPILER=x86_64-w64-mingw32-gcc",
            "-DCMAKE_CXX_COMPILER=x86_64-w64-mingw32-g++",
        ),
    )
} else if (hostOs.isWindows) {
    registerNativeBuildTasks(
        "mingwX64", "windows_amd64",
        generatorFlags = listOf(
            "-G", if (System.getenv("MSYSTEM") != null) "MSYS Makefiles" else "MinGW Makefiles",
        ),
        cmakeFlags = listOf(
            "-DCMAKE_C_COMPILER=gcc",
            "-DCMAKE_CXX_COMPILER=g++",
        ),
    )
}

androidNdkToolchain?.takeIf { it.isFile }?.let { toolchain ->
    androidTargetAbis.forEach { (targetName, abi) ->
        val outlineAtomicsFlag = if (abi == "arm64-v8a") " -mno-outline-atomics" else ""
        registerNativeBuildTasks(
            targetName, "android_$abi",
            cmakeFlags = listOf(
                "-DCMAKE_TOOLCHAIN_FILE=${toolchain.absolutePath}",
                "-DANDROID_ABI=$abi",
                "-DANDROID_PLATFORM=android-$androidApiLevel",
                "-DANDROID_STL=c++_static",
                // The NDK toolchain appends -g unconditionally; override it
                // after that flag so release klibs/JNI libraries carry no DWARF.
                "-DCMAKE_C_FLAGS_RELEASE=-O3 -DNDEBUG -g0$outlineAtomicsFlag",
                "-DCMAKE_CXX_FLAGS_RELEASE=-O3 -DNDEBUG -g0$outlineAtomicsFlag",
            ),
            androidAbi = abi,
        )
    }
}

// ==================== WebAssembly ====================
val wasmOutDir = layout.buildDirectory.dir("wasm-out").get().asFile
val wasmDuckdbBuildDir = layout.buildDirectory.dir("cmake-duckdb-wasm").get().asFile
val wasmFacadeBuildDir = layout.buildDirectory.dir("cmake-wasm").get().asFile
val wasmOutput = layout.buildDirectory.file("wasm-out/duckdb_wasm.wasm")
val generatedWebDir = layout.buildDirectory.dir("generated/duckdbWeb/kotlin")

fun resolveEmsdk(): File? {
    System.getenv("EMSDK")?.takeIf { it.isNotBlank() }?.let {
        val dir = File(it)
        if (dir.isDirectory) return dir
    }
    val home = System.getProperty("user.home")
    return listOf("$home/emsdk", "$home/.emsdk").map(::File).firstOrNull { it.isDirectory }
}

fun resolveEmscripten(command: String): String {
    System.getenv("PATH")?.split(File.pathSeparator).orEmpty().forEach { dir ->
        val file = File(dir, command)
        if (file.isFile && file.canExecute()) return file.absolutePath
    }
    val sdk = resolveEmsdk()
    val candidate = sdk?.resolve("upstream/emscripten/$command")
    if (candidate != null && candidate.isFile) return candidate.absolutePath
    return command
}

fun Exec.configureEmscripten() {
    val sdk = resolveEmsdk()
    sdk?.let {
        environment("EMSDK", it.absolutePath)
        it.resolve(".emscripten").takeIf { f -> f.isFile }?.let { f ->
            environment("EM_CONFIG", f.absolutePath)
        }
        val pythonBin = it.resolve("python").listFiles()
            ?.filter { d -> d.isDirectory }
            ?.mapNotNull { d -> d.resolve("bin") }
            ?.firstOrNull { d -> d.isDirectory }
        val pythonExe = pythonBin?.resolve("python3")?.takeIf { d -> d.isFile }
        pythonExe?.let { exe -> environment("EMSDK_PYTHON", exe.absolutePath) }
        val nodeBin = it.resolve("node").listFiles()
            ?.filter { d -> d.isDirectory }
            ?.flatMap { d -> d.listFiles()?.toList().orEmpty() }
            ?.firstOrNull { d -> d.isDirectory && d.name == "bin" }
        val path = buildString {
            pythonBin?.let { bin -> append(bin.absolutePath).append(File.pathSeparator) }
            append(it.resolve("upstream/emscripten").absolutePath)
            nodeBin?.let { bin -> append(File.pathSeparator).append(bin.absolutePath) }
            System.getenv("PATH")?.let { env -> append(File.pathSeparator).append(env) }
        }
        environment("PATH", path)
    }
}

val wasmDuckdbArgs = listOf(
    resolveEmscripten("emcmake"), "cmake",
    duckdbDir.absolutePath,
    "-G", "Ninja",
    "-DCMAKE_BUILD_TYPE=Release",
    "-DBUILD_SHELL=OFF",
    "-DBUILD_UNITTESTS=OFF",
    "-DBUILD_BENCHMARKS=OFF",
    "-DENABLE_SANITIZER=OFF",
    "-DENABLE_EXTENSION_LOAD=OFF",
    "-DENABLE_JEMALLOC=OFF",
    "-DDISABLE_THREADS=ON",
    "-DDISABLE_RTTI=ON",
    "-DDUCKDB_OPTIMIZATION_PROFILE=NONE",
    "-DDUCKDB_CAPABILITIES=none",
    "-DDUCKDB_EXPLICIT_VERSION=$duckdbVersion",
    "-DDUCKDB_EXPLICIT_PLATFORM=wasm_eh",
    "-DCMAKE_CXX_FLAGS=-fwasm-exceptions -DWEBDB_FAST_EXCEPTIONS=1",
    "-DCMAKE_CXX_FLAGS_RELEASE=-Os -DNDEBUG",
    "-DCMAKE_C_FLAGS_RELEASE=-Os -DNDEBUG",
    "-DCMAKE_ARCHIVE_OUTPUT_DIRECTORY=${wasmOutDir.absolutePath}",
)

val configureWasmDuckDB = tasks.register<Exec>("configureWasmDuckDB") {
    group = "build"
    description = "Configures the Emscripten build of DuckDB."
    workingDir = wasmDuckdbBuildDir
    configureEmscripten()
    commandLine(wasmDuckdbArgs)
    doFirst {
        wasmDuckdbBuildDir.mkdirs()
        wasmOutDir.mkdirs()
    }
    inputs.property("cmakeArguments", wasmDuckdbArgs)
    inputs.file(rootProject.file("duckdb/CMakeLists.txt"))
    outputs.file(File(wasmDuckdbBuildDir, "build.ninja"))
}

val buildWasmDuckDB = tasks.register<Exec>("buildWasmDuckDB") {
    group = "build"
    description = "Compiles DuckDB to a static WebAssembly library."
    dependsOn(configureWasmDuckDB)
    workingDir = wasmDuckdbBuildDir
    configureEmscripten()
    commandLine(
        listOf(
            cmakeExecutable, "--build", ".", "--target", "duckdb_static",
        ) + duckdbExtensionTargets + listOf(
            "--config", "Release", "--parallel", buildJobs.toString(),
        ),
    )
    inputs.dir(duckdbDir)
    inputs.file(File(wasmDuckdbBuildDir, "build.ninja"))
    outputs.files(
        listOf(File(wasmOutDir, "libduckdb_static.a")) + extensionLibraryFiles(wasmOutDir),
    )
}

val wasmExtensionLoader = File(wasmDuckdbBuildDir, "src/duckdb_static_extension_loader.c")
val wasmFacadeArgs = listOf(
    resolveEmscripten("emcmake"), "cmake",
    jniDir.absolutePath,
    "-G", "Ninja",
    "-DCMAKE_BUILD_TYPE=Release",
    "-DBUILD_WASM=ON",
    "-DDUCKDB_STATIC_LIB=${File(wasmOutDir, "libduckdb_static.a").absolutePath}",
    "-DDUCKDB_EXTENSION_LOADER=${wasmExtensionLoader.absolutePath}",
    "-DDUCKDB_EXTENSION_LIBS=${extensionLibraryFiles(wasmOutDir).joinToString(";") { it.absolutePath }}",
    "-DCMAKE_CXX_FLAGS=-fwasm-exceptions",
    "-DCMAKE_RUNTIME_OUTPUT_DIRECTORY=${wasmOutDir.absolutePath}",
)

val configureWebWasm = tasks.register<Exec>("configureWebWasm") {
    group = "build"
    description = "Configures the Emscripten build of the KMP facade."
    dependsOn(buildWasmDuckDB)
    workingDir = wasmFacadeBuildDir
    configureEmscripten()
    commandLine(wasmFacadeArgs)
    doFirst {
        wasmFacadeBuildDir.mkdirs()
        wasmOutDir.mkdirs()
    }
    inputs.property("cmakeArguments", wasmFacadeArgs)
    inputs.files(
        rootProject.file("jni/CMakeLists.txt"),
        rootProject.file("jni/duckdb_kmp.cpp"),
        rootProject.file("jni/include/duckdb_kmp.h"),
        rootProject.file("jni/duckdb_wasm_entry.cpp"),
        wasmExtensionLoader,
    )
    outputs.file(File(wasmFacadeBuildDir, "build.ninja"))
}

val buildWebWasm = tasks.register<Exec>("buildWebWasm") {
    group = "build"
    description = "Links DuckDB and the KMP facade into a standalone WebAssembly module."
    dependsOn(configureWebWasm)
    workingDir = wasmFacadeBuildDir
    configureEmscripten()
    commandLine(
        cmakeExecutable, "--build", ".", "--target", "duckdb_wasm",
        "--config", "Release", "--parallel", buildJobs.toString(),
    )
    inputs.files(
        rootProject.file("jni/CMakeLists.txt"),
        rootProject.file("jni/duckdb_kmp.cpp"),
        rootProject.file("jni/include/duckdb_kmp.h"),
        rootProject.file("jni/duckdb_wasm_entry.cpp"),
        File(wasmOutDir, "libduckdb_static.a"),
    )
    inputs.files(extensionLibraryFiles(wasmOutDir))
    inputs.file(File(wasmFacadeBuildDir, "build.ninja"))
    outputs.file(wasmOutput)
}

val generateWebWasmData = tasks.register<DefaultTask>("generateWebWasmData") {
    group = "build"
    description = "Embeds the compiled WebAssembly module into a Kotlin source file."
    dependsOn(buildWebWasm)
    val wasmBytes = wasmOutput
    val outputDir = generatedWebDir
    inputs.file(wasmBytes)
    outputs.dir(outputDir)
    doLast {
        val bytes = wasmBytes.get().asFile.readBytes()
        val base64 = Base64.getEncoder().encodeToString(bytes)
        val chunkSize = 4096
        val chunks = base64.chunked(chunkSize)
        val file = outputDir.get().asFile.resolve("cn/enaium/duckdb/DuckDBWasmData.kt")
        file.parentFile.mkdirs()
        file.writeText(
            buildString {
                appendLine("// Generated by :duckdb-kmp:generateWebWasmData. Do not edit.")
                appendLine("package cn.enaium.duckdb")
                appendLine()
                appendLine("internal const val DUCKDB_WASM_BASE64_SIZE = ${base64.length}")
                appendLine("internal val DUCKDB_WASM_BASE64: String by lazy {")
                appendLine("    buildString(DUCKDB_WASM_BASE64_SIZE) {")
                chunks.forEachIndexed { index, _ ->
                    appendLine("        append(WASM_CHUNK_$index)")
                }
                appendLine("    }")
                appendLine("}")
                chunks.forEachIndexed { index, chunk ->
                    appendLine("private const val WASM_CHUNK_$index = \"$chunk\"")
                }
            },
        )
    }
}

kotlin.sourceSets.getByName("webMain").kotlin.srcDir(generatedWebDir)

tasks.matching {
    // Every task that reads webMain (compilation, source jars, publication
    // sources) must see the generated wasm data file.
    it.name.startsWith("compileKotlinJs") ||
        it.name.startsWith("compileKotlinWasmJs") ||
        it.name.startsWith("compileTestKotlinJs") ||
        it.name.startsWith("compileTestKotlinWasmJs") ||
        it.name == "jsSourcesJar" ||
        it.name == "wasmJsSourcesJar" ||
        it.name.contains("WebMain") ||
        it.name == "kotlinMultiplatformSourcesJar" ||
        it.name == "sourcesJar" ||
        it.name == "metadataSourcesJar"
}.configureEach {
    dependsOn(generateWebWasmData)
}

// ==================== Web: npm package ====================
// The standalone wasm module and JS glue ship as the @enaium/duckdb-kmp
// npm package for web apps and Node consumers.

val npmPackageVersion: String by lazy { rootProject.version.toString() }
val wasmNpmDir = layout.buildDirectory.dir("npm").get().asFile
val wasmGlue = project.file("wasm/duckdb_kmp_glue.js")

tasks.register("assembleWebNpm") {
    group = "build"
    description = "Stages the @enaium/duckdb-kmp npm package in build/npm."
    dependsOn(buildWebWasm)
    inputs.file(wasmGlue)
    inputs.property("npmPackageVersion", npmPackageVersion)
    inputs.file(wasmOutput)
    outputs.dir(wasmNpmDir)
    doLast {
        wasmNpmDir.deleteRecursively()
        wasmNpmDir.mkdirs()
        wasmGlue.copyTo(wasmNpmDir.resolve("duckdb_kmp_glue.js"), overwrite = true)
        wasmOutput.get().asFile.copyTo(wasmNpmDir.resolve("duckdb_wasm.wasm"), overwrite = true)
        wasmNpmDir.resolve("package.json").writeText(
            """
            {
              "name": "@enaium/duckdb-kmp",
              "version": "$npmPackageVersion",
              "description": "Standalone WebAssembly DuckDB 2.0.1 module and JS glue for the duckdb-kmp js and wasmJs targets",
              "license": "MIT",
              "type": "module",
              "exports": {
                ".": "./duckdb_kmp_glue.js",
                "./duckdb_wasm.wasm": "./duckdb_wasm.wasm",
                "./package.json": "./package.json"
              },
              "files": ["duckdb_kmp_glue.js", "duckdb_wasm.wasm"],
              "homepage": "https://github.com/Enaium/duckdb-kmp",
              "repository": {
                "type": "git",
                "url": "git+https://github.com/Enaium/duckdb-kmp.git"
              }
            }
            """.trimIndent() + "\n",
        )
    }
}

tasks.register<Exec>("publishWebNpm") {
    group = "publishing"
    description = "Publishes @enaium/duckdb-kmp to npm (token: npm.publish.key)."
    dependsOn("assembleWebNpm")
    workingDir = wasmNpmDir
    val npmKey = providers.gradleProperty("npm.publish.key")
    doFirst {
        val key = npmKey.orNull?.takeIf { it.isNotBlank() }
            ?: throw GradleException(
                "npm.publish.key is not set: add it to ~/.gradle/gradle.properties " +
                    "or pass -Pnpm.publish.key=<token>",
            )
        environment("NODE_AUTH_TOKEN", key)
        wasmNpmDir.resolve(".npmrc").writeText(
            "//registry.npmjs.org/:_authToken=\${NODE_AUTH_TOKEN}\n",
        )
    }
    commandLine("npm", "publish", "--access", "public", "--tag", "latest")
}

// ==================== Android JNI shared libraries ====================
val androidJniAbis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
val androidJniLibsDir = layout.buildDirectory.dir("jniLibs").get().asFile
val buildAndroidJniLibs = tasks.register<DefaultTask>("buildAndroidJniLibs") {
    group = "build"
    description = "Builds libduckdb_jni.so for all Android ABIs."
}

val androidNativeTargets = mapOf(
    "arm64-v8a" to "androidNativeArm64",
    "armeabi-v7a" to "androidNativeArm32",
    "x86_64" to "androidNativeX64",
    "x86" to "androidNativeX86",
)

androidJniAbis.forEach { abi ->
    val outputDir = File(androidJniLibsDir, abi)
    val nativeTargetName = androidNativeTargets.getValue(abi)
    // Reuse the DuckDB static + extension archives built for the matching
    // Android native KMP target instead of compiling DuckDB a second time.
    val nativeOutDir = layout.buildDirectory.dir("native/$nativeTargetName").get().asFile
    val nativeBuildDir = layout.buildDirectory.dir("cmake-duckdb-$nativeTargetName").get().asFile
    val facadeBuildDir = layout.buildDirectory.dir("cmake-jni-android-$abi").get().asFile
    val toolchain = androidNdkToolchain?.absolutePath ?: ""
    val commonFlags = listOf(
        "-DCMAKE_TOOLCHAIN_FILE=$toolchain",
        "-DANDROID_ABI=$abi",
        "-DANDROID_PLATFORM=android-$androidApiLevel",
        "-DANDROID_STL=c++_static",
        // The NDK toolchain appends -g unconditionally; override it after
        // that flag so release artifacts carry no DWARF.
        "-DCMAKE_C_FLAGS_RELEASE=-O3 -DNDEBUG -g0",
        "-DCMAKE_CXX_FLAGS_RELEASE=-O3 -DNDEBUG -g0",
    )
    val androidExtensionLoader = File(nativeBuildDir, "src/duckdb_static_extension_loader.c")
    val androidJniArgs = listOf(
        cmakeExecutable,
        jniDir.absolutePath,
        "-DCMAKE_BUILD_TYPE=Release",
        "-DBUILD_JNI=ON",
        "-DDUCKDB_STATIC_LIB=${File(nativeOutDir, "libduckdb_static.a").absolutePath}",
        "-DDUCKDB_EXTENSION_LOADER=${androidExtensionLoader.absolutePath}",
        "-DDUCKDB_EXTENSION_LIBS=${extensionLibraryFiles(nativeOutDir).joinToString(";") { it.absolutePath }}",
        "-DCMAKE_LIBRARY_OUTPUT_DIRECTORY=${outputDir.absolutePath}",
    ) + commonFlags

    val configureJni = tasks.register<Exec>("configureAndroidJni_$abi") {
        onlyIf { androidNdkToolchain?.isFile == true }
        if (androidNdkToolchain?.isFile == true) {
            dependsOn("buildDuckDBStatic_$nativeTargetName")
        }
        doFirst {
            facadeBuildDir.mkdirs()
            outputDir.mkdirs()
        }
        workingDir = facadeBuildDir
        commandLine(androidJniArgs)
        inputs.property("cmakeArguments", androidJniArgs)
        inputs.files(
            rootProject.file("jni/CMakeLists.txt"),
            rootProject.file("jni/duckdb_kmp.cpp"),
            rootProject.file("jni/duckdb_jni.cpp"),
            rootProject.file("jni/include/duckdb_kmp.h"),
            androidExtensionLoader,
        )
        outputs.file(File(facadeBuildDir, "Makefile"))
    }

    val buildJni = tasks.register<Exec>("buildAndroidJni_$abi") {
        onlyIf { androidNdkToolchain?.isFile == true }
        dependsOn(configureJni)
        workingDir = facadeBuildDir
        commandLine(
            cmakeExecutable, "--build", ".", "--target", "duckdb_jni",
            "--config", "Release", "--parallel", buildJobs.toString(),
        )
        inputs.files(
            rootProject.file("jni/CMakeLists.txt"),
            rootProject.file("jni/duckdb_kmp.cpp"),
            rootProject.file("jni/duckdb_jni.cpp"),
            rootProject.file("jni/include/duckdb_kmp.h"),
            File(nativeOutDir, "libduckdb_static.a"),
        )
        inputs.files(extensionLibraryFiles(nativeOutDir))
        inputs.file(File(facadeBuildDir, "CMakeCache.txt"))
        outputs.file(File(outputDir, "libduckdb_jni.so"))
    }

    buildAndroidJniLibs.configure { dependsOn(buildJni) }
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addStaticSourceDirectory(androidJniLibsDir.absolutePath)
    }
}

tasks.matching { it.name.startsWith("merge") && it.name.contains("JniLibFolders") }
    .configureEach { dependsOn(buildAndroidJniLibs) }

// ==================== Publishing ====================
val hasSigningKey = rootProject.extra["hasSigningKey"] as Boolean

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    if (hasSigningKey) signAllPublications()

    coordinates(
        groupId = group.toString(),
        artifactId = "duckdb-kmp",
        version = null,
    )

    pom {
        name.set("duckdb-kmp")
        description.set(
            "Kotlin Multiplatform bindings for DuckDB: query, prepared statements and appenders " +
                "on JVM, Android, Kotlin/Native and the web.",
        )
        url.set("https://github.com/Enaium/duckdb-kmp")
        inceptionYear.set("2026")

        licenses {
            license {
                name.set("MIT")
                url.set("https://opensource.org/license/mit")
                distribution.set("repo")
            }
        }

        developers {
            developer {
                id.set("Enaium")
            }
        }

        scm {
            url.set("https://github.com/Enaium/duckdb-kmp")
            connection.set("scm:git:git@github.com:Enaium/duckdb-kmp.git")
            developerConnection.set("scm:git:git@github.com:Enaium/duckdb-kmp.git")
        }

        issueManagement {
            system.set("GitHub")
            url.set("https://github.com/Enaium/duckdb-kmp/issues")
        }
    }
}
