/*
 * Shared configuration for the per-OS/arch JNI artifacts
 * (:jni-jvm-linux-x86_64, :jni-jvm-darwin-aarch64, ...).
 *
 * Each module applies the java-library and maven-publish plugins, then applies
 * this script. It links the KMP facade and JNI bridge against the DuckDB
 * static + extension archives built for the matching :duckdb-kmp native
 * target (build/native/<target>/), so native and JNI artifacts share one
 * DuckDB compile per platform, and packages the shared library as a classpath
 * resource at /cn/enaium/duckdb/native/<classifier>/ for NativeLoader.
 *
 * JNI libraries can be built natively or cross-compiled:
 *   - macOS hosts build both darwin architectures and cross-compile Linux
 *     (GNU Linux cross toolchain) and Windows (MinGW) JNI libraries;
 *   - Linux hosts build Linux natively and cross-compile linux-aarch64
 *     (aarch64-linux-gnu-g++) and Windows (MinGW).
 */
import org.gradle.api.tasks.Copy
import org.gradle.internal.os.OperatingSystem

val classifier: String = projectDir.name
val parts = classifier.split("-")
require(parts.size == 2) { "unexpected JNI classifier directory name: $classifier" }
val jniOs = parts[0]
val jniArch = parts[1]

val libFile = when (jniOs) {
    "windows" -> "duckdb_jni.dll"
    "darwin" -> "libduckdb_jni.dylib"
    else -> "libduckdb_jni.so"
}
val resourceDir = "cn/enaium/duckdb/native/$classifier"

val hostOs = OperatingSystem.current()
val hostArch = System.getProperty("os.arch").lowercase()
val hostIsArm = hostArch == "aarch64" || hostArch == "arm64"
val hostIsX64 = hostArch == "amd64" || hostArch == "x86_64"

fun findExecutable(name: String): String? {
    val names = if (hostOs.isWindows && !name.endsWith(".exe", ignoreCase = true)) {
        listOf(name, "$name.exe")
    } else {
        listOf(name)
    }
    val dirs = buildList {
        System.getenv("PATH")?.split(File.pathSeparator).orEmpty().forEach { add(it) }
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

val mingwCrossPrefix: String? =
    if (jniOs == "windows" && !(hostOs.isWindows && hostIsX64) &&
        findExecutable("x86_64-w64-mingw32-gcc") != null &&
        findExecutable("x86_64-w64-mingw32-g++") != null
    ) {
        "x86_64-w64-mingw32-"
    } else {
        null
    }

val linuxNativeHost = jniOs == "linux" && hostOs.isLinux &&
    ((jniArch == "x86_64" && hostIsX64) || (jniArch == "aarch64" && hostIsArm))
val linuxCrossPrefix: String? =
    if (jniOs == "linux" && !linuxNativeHost) {
        val prefixes = if (jniArch == "aarch64") {
            listOf("aarch64-linux-gnu-", "aarch64-unknown-linux-gnu-")
        } else {
            listOf("x86_64-linux-gnu-", "x86_64-unknown-linux-gnu-")
        }
        prefixes.firstOrNull {
            findExecutable(it + "gcc") != null && findExecutable(it + "g++") != null
        }
    } else {
        null
    }

val canBuildHere = when (jniOs) {
    // Xcode can cross-compile either Apple architecture on any macOS host.
    "darwin" -> hostOs.isMacOsX
    "linux" -> linuxNativeHost || linuxCrossPrefix != null
    "windows" -> (hostOs.isWindows && hostIsX64) || mingwCrossPrefix != null
    else -> false
}

val cmakeExecutable: String = rootProject.extra["cmakeExecutable"] as String
val duckdbExtensionTargets = listOf(
    "core_functions_extension",
    "parquet_extension",
    "json_extension",
    "icu_extension",
)
fun extensionLibraryFiles(outputDir: File): List<File> =
    duckdbExtensionTargets.map { File(outputDir, "lib$it.a") }

// Cap make jobs: CMake's bare `--parallel` lets recursive Make spawn an
// unbounded number of compiler processes.
val buildJobs: Int = (providers.gradleProperty("duckdb.build.jobs").orNull?.toIntOrNull()
    ?: Runtime.getRuntime().availableProcessors().coerceAtMost(8)).coerceAtLeast(1)
val javaHome = System.getProperty("java.home") ?: System.getenv("JAVA_HOME") ?: ""
val jniInclude = if (javaHome.isNotEmpty()) "$javaHome/include" else ""

val nativeTargetName = when (classifier) {
    "darwin-aarch64" -> "macosArm64"
    "darwin-x86_64" -> "macosX64"
    "linux-x86_64" -> "linuxX64"
    "linux-aarch64" -> "linuxArm64"
    "windows-x86_64" -> "mingwX64"
    else -> error("unsupported classifier $classifier")
}
val nativeBuildRoot = rootProject.file("duckdb-kmp/build")
val sharedDuckdbDir = File(nativeBuildRoot, "native/$nativeTargetName")
val sharedLoader = File(nativeBuildRoot, "cmake-duckdb-$nativeTargetName/src/duckdb_static_extension_loader.c")
val sharedDuckdbTask = ":duckdb-kmp:buildDuckDBStatic_$nativeTargetName"

val nativeOutputDir = layout.buildDirectory.dir("jni-native/$classifier").get().asFile
val facadeBuildDir = layout.buildDirectory.dir("cmake-jni/$classifier").get().asFile

val platformFlags: List<String> = when (jniOs) {
    "darwin" -> listOf(
        "-DCMAKE_OSX_ARCHITECTURES=${if (jniArch == "aarch64") "arm64" else "x86_64"}",
        "-DCMAKE_SYSTEM_PROCESSOR=${if (jniArch == "aarch64") "arm64" else "x86_64"}",
        "-DCMAKE_OSX_DEPLOYMENT_TARGET=12.0",
    )
    "windows" -> if (hostOs.isWindows && hostIsX64) {
        listOf(
            "-G", if (System.getenv("MSYSTEM") != null) "MSYS Makefiles" else "MinGW Makefiles",
            "-DCMAKE_C_COMPILER=gcc",
            "-DCMAKE_CXX_COMPILER=g++",
        )
    } else {
        listOf(
            "-DCMAKE_SYSTEM_NAME=Windows",
            "-DCMAKE_SYSTEM_PROCESSOR=x86_64",
            "-DCMAKE_C_COMPILER=${mingwCrossPrefix}gcc",
            "-DCMAKE_CXX_COMPILER=${mingwCrossPrefix}g++",
        )
    }
    "linux" -> if (linuxCrossPrefix != null) {
        listOf(
            "-DCMAKE_SYSTEM_NAME=Linux",
            "-DCMAKE_SYSTEM_PROCESSOR=${if (jniArch == "aarch64") "aarch64" else "x86_64"}",
            "-DCMAKE_C_COMPILER=${linuxCrossPrefix}gcc",
            "-DCMAKE_CXX_COMPILER=${linuxCrossPrefix}g++",
        )
    } else {
        emptyList()
    }
    else -> emptyList()
}

// Cross builds use the checked-in JNI platform headers because the host JDK
// only ships its own platform's jni_md.h.
val jniPlatformInclude = when (jniOs) {
    "darwin" -> "$jniInclude/darwin"
    "windows" -> if (hostOs.isWindows) {
        "$jniInclude/win32"
    } else {
        rootProject.file("jni/cross/win32").absolutePath
    }
    else -> if (hostOs.isLinux) {
        "$jniInclude/linux"
    } else {
        rootProject.file("jni/cross/linux").absolutePath
    }
}

val jniArgs = listOf(
    cmakeExecutable,
    rootProject.file("jni").absolutePath,
    "-DCMAKE_BUILD_TYPE=Release",
    "-DBUILD_JNI=ON",
    "-DJNI_INCLUDE_DIR=$jniInclude",
    "-DJNI_INCLUDE_DIR_PLATFORM=$jniPlatformInclude",
    "-DDUCKDB_INCLUDE_DIR=${rootProject.file("duckdb/src/include").absolutePath}",
    "-DDUCKDB_STATIC_LIB=${File(sharedDuckdbDir, "libduckdb_static.a").absolutePath}",
    "-DDUCKDB_EXTENSION_LOADER=${sharedLoader.absolutePath}",
    "-DDUCKDB_EXTENSION_LIBS=${extensionLibraryFiles(sharedDuckdbDir).joinToString(";") { it.absolutePath }}",
    "-DCMAKE_LIBRARY_OUTPUT_DIRECTORY=${nativeOutputDir.absolutePath}",
    "-DCMAKE_RUNTIME_OUTPUT_DIRECTORY=${nativeOutputDir.absolutePath}",
) + platformFlags

val configureJniLibrary = tasks.register<Exec>("configureJniLibrary") {
    group = "build"
    description = "Configures libduckdb_jni for $classifier."
    onlyIf { canBuildHere }
    if (canBuildHere) dependsOn(sharedDuckdbTask)
    doFirst {
        nativeOutputDir.mkdirs()
        facadeBuildDir.mkdirs()
    }
    workingDir = facadeBuildDir
    commandLine(jniArgs)
    inputs.property("cmakeArguments", jniArgs)
    inputs.files(
        rootProject.file("jni/CMakeLists.txt"),
        rootProject.file("jni/duckdb_kmp.cpp"),
        rootProject.file("jni/duckdb_jni.cpp"),
        rootProject.file("jni/include/duckdb_kmp.h"),
        sharedLoader,
        File(sharedDuckdbDir, "libduckdb_static.a"),
    )
    outputs.file(File(facadeBuildDir, "Makefile"))
}

val buildJniLibrary = tasks.register<Exec>("buildJniLibrary") {
    group = "build"
    description = "Builds $libFile for $classifier."
    onlyIf { canBuildHere }
    dependsOn(configureJniLibrary)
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
        sharedLoader,
        File(sharedDuckdbDir, "libduckdb_static.a"),
    )
    inputs.files(extensionLibraryFiles(sharedDuckdbDir))
    inputs.file(File(facadeBuildDir, "CMakeCache.txt"))
    outputs.file(File(nativeOutputDir, libFile))
}

tasks.named<Copy>("processResources") {
    dependsOn(buildJniLibrary)
    from(buildJniLibrary.map { it.outputs.files }) {
        include(libFile)
        into(resourceDir)
    }
}

if (!canBuildHere) {
    // Never publish an empty JNI jar/artifact when the shared library could
    // not be built on this host.
    tasks.matching {
        it.name.startsWith("publish") && it.name.contains("Publication")
    }.configureEach {
        doFirst {
            throw GradleException(
                "Cannot publish the $classifier JNI artifact from this host " +
                    "(${hostOs.name}): the native library could not be built. " +
                    "Install the required cross toolchain or run this publication " +
                    "on a supported host.",
            )
        }
    }
}
