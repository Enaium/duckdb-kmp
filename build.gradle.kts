import java.io.File
import java.util.Properties
import org.gradle.internal.os.OperatingSystem

plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.maven.publish) apply false
}

// ==================== CMake resolution ====================
// An IDE starts the Gradle daemon with the PATH it inherited from the desktop
// session, which on macOS and Linux does not include Homebrew, MacPorts or
// /usr/local/bin: a bare `cmake` lookup then fails before any compilation
// happens. Every module that drives CMake reads the absolute path resolved
// here instead.

/** Android SDK root from the environment or `local.properties`, or `null`. */
fun androidSdkDir(): File? {
    listOf("ANDROID_HOME", "ANDROID_SDK_ROOT").forEach { key ->
        System.getenv(key)?.takeIf { it.isNotBlank() }?.let {
            val dir = File(it)
            if (dir.isDirectory) return dir
        }
    }
    val localProperties = file("local.properties")
    if (localProperties.isFile) {
        val properties = Properties().apply { localProperties.inputStream().use { load(it) } }
        properties.getProperty("sdk.dir")?.takeIf { it.isNotBlank() }?.let {
            val dir = File(it)
            if (dir.isDirectory) return dir
        }
    }
    // Standard Android Studio locations for the current host.
    val home = System.getProperty("user.home")
    return listOf(
        "$home/Library/Android/sdk",
        "$home/Android/Sdk",
        "$home/Android/sdk",
    ).map(::File).firstOrNull { it.isDirectory }
}

fun resolveCmakeExecutable(): String {
    val executable = if (OperatingSystem.current().isWindows) "cmake.exe" else "cmake"

    val candidates = buildList {
        System.getenv("PATH")?.split(File.pathSeparator).orEmpty().forEach { add(File(it, executable)) }
        listOf("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin", "/opt/local/bin").forEach {
            add(File(it, executable))
        }
        // Last resort: the copy the Android SDK ships, for SDK-only machines.
        androidSdkDir()?.resolve("cmake")
            ?.listFiles()
            ?.filter { it.isDirectory }
            ?.maxByOrNull { it.name }
            ?.let { add(it.resolve("bin/$executable")) }
    }

    return candidates.firstOrNull { it.isFile && it.canExecute() }?.absolutePath ?: executable
}

val cmakeExecutable: String = resolveCmakeExecutable()

/** Android NDK root: `/ndk/<pinned version>` when present, the newest one otherwise. */
fun androidNdkDir(): File? {
    val sdk = androidSdkDir() ?: return null
    val ndkParent = sdk.resolve("ndk")
    if (!ndkParent.isDirectory) return null
    val pinned = ndkParent.resolve("27.0.12077973")
    if (pinned.isDirectory) return pinned
    return ndkParent.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
}

val hasSigningKey = providers.gradleProperty("signing.keyId").orNull?.isNotBlank() == true &&
    (
        providers.gradleProperty("signing.secretKeyRingFile").orNull?.isNotBlank() == true ||
            providers.gradleProperty("signing.key").orNull?.isNotBlank() == true
        )

allprojects {
    group = "cn.enaium.duckdb"
    // <this library's version>-fixed.<pinned DuckDB release>.
    version = "1.0.0-fixed.2.0.1"

    extra["hasSigningKey"] = hasSigningKey
    extra["cmakeExecutable"] = cmakeExecutable
    extra["androidNdkDir"] = androidNdkDir()?.absolutePath
}

// ==================== Local Maven publishing ====================
// Publishes the KMP module (metadata, JVM, Android AAR, js/wasmJs and every
// native target buildable on this host, including cross-compiled Linux/MinGW
// klibs) plus all five per-OS/arch JNI artifacts to ~/.m2/repository.
tasks.register("publishAllToMavenLocal") {
    group = "publishing"
    description = "Publishes all host-buildable KMP and JNI artifacts to Maven Local."
    dependsOn(
        ":duckdb-kmp:publishToMavenLocal",
        ":jni-jvm-darwin-x86_64:publishToMavenLocal",
        ":jni-jvm-darwin-aarch64:publishToMavenLocal",
        ":jni-jvm-linux-x86_64:publishToMavenLocal",
        ":jni-jvm-linux-aarch64:publishToMavenLocal",
        ":jni-jvm-windows-x86_64:publishToMavenLocal",
    )
}
