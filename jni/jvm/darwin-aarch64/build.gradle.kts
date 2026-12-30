/*
 * Per-OS/arch JNI artifact: darwin-aarch64.
 * Ships the JNI shared library as a classpath resource at
 * /cn/enaium/duckdb/native/darwin-aarch64/, which NativeLoader extracts and System.load()s
 * at runtime on the JVM.
 *
 * The native build is configured by gradle/jni-jvm.gradle.kts.
 */
plugins {
    `java-library`
    alias(libs.plugins.maven.publish)
}

group = rootProject.group
version = rootProject.version

apply(from = rootProject.file("gradle/jni-jvm.gradle.kts"))

val hasSigningKey = rootProject.extra["hasSigningKey"] as Boolean

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    if (hasSigningKey) signAllPublications()
    coordinates(
        groupId = rootProject.group.toString(),
        artifactId = "duckdb-kmp-jni-jvm-darwin-aarch64",
        version = rootProject.version.toString(),
    )
    pom {
        name.set("duckdb-kmp-jni-jvm-darwin-aarch64")
        description.set(
            "Prebuilt JNI shared library for duckdb-kmp on darwin/aarch64. " +
                "Loaded automatically by NativeLoader; not intended to be depended on directly.",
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
