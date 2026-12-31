plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin { jvmToolchain(17) }

// This module is in two builds: the one of the measuring app in bench/ and the one of the app in the root.
val repo: File = projectDir.parentFile.parentFile

// The oldest and the newest SQLite this app would meet: 3.18 on API 26, 3.44 on API 35.
val sqliteOld by configurations.creating
val sqliteNew by configurations.creating

dependencies {
    // Android has org.json built in. On the host the same classes come from this jar (Apache-2.0).
    compileOnly("com.vaadin.external.google:android-json:0.0.20131108.vaadin1")
    testImplementation("com.vaadin.external.google:android-json:0.0.20131108.vaadin1")
    testImplementation("junit:junit:4.13.2")
    sqliteOld("org.xerial:sqlite-jdbc:3.18.0")
    sqliteNew("org.xerial:sqlite-jdbc:3.44.1.0")
}

/** Mounted, and not as noexec: sqlite-jdbc unpacks its library there and loads it. -Pmounts=FILE tries this with another table. */
fun loads(folder: File) = File(providers.gradleProperty("mounts").getOrElse("/proc/mounts")).takeIf { it.canRead() }?.readLines().orEmpty()
    .map { it.split(' ') }.lastOrNull { it.getOrNull(1) == folder.path }?.let { "noexec" !in it[3].split(',') } ?: false

fun Test.common(sqlite: Configuration) {
    classpath += sqlite
    maxHeapSize = "256m"
    maxParallelForks = 2
    // In memory if there is one that may hold a library to load: SQLite waits for the disk at every step, and killing a
    // process is no power cut on either.
    val scratch = File(File("/dev/shm").takeIf { it.canWrite() && loads(it) } ?: temporaryDir, "vp-v02-bench-$name")
    doFirst { scratch.deleteRecursively(); scratch.mkdirs(); logger.lifecycle("Scratch folder $scratch") }
    doLast { scratch.deleteRecursively() }
    systemProperty("java.io.tmpdir", scratch.path)
    // The repository root, so that tests can read v0.1 sources. They never write there.
    systemProperty("repo", repo.path)
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

tasks.test { common(sqliteNew) }

val testOldSqlite by tasks.registering(Test::class) {
    description = "The storage tests again, on SQLite 3.18."
    val main = sourceSets.test.get()
    testClassesDirs = main.output.classesDirs
    classpath = main.runtimeClasspath
    common(sqliteOld)
    maxParallelForks = 1 // sqlite-jdbc 3.18 looks for the lock of another process in the wrong folder and deletes its library.
    filter { includeTestsMatching("*SchemaTest"); includeTestsMatching("*SqlVaultTest"); includeTestsMatching("*ReturnTest") }
}

tasks.check { dependsOn(testOldSqlite) }

/**
 * The code that loads the recognizer in the app, on this computer, with the files of the APK and the real engine. It is not
 * part of check, because it needs bench/build-asr-host.sh and -PasrAssets=FOLDER, the staged assets. Without them it fails.
 */
val hearing by sourceSets.creating {
    kotlin.srcDir("src/asrTest/kotlin")
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[hearing.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
tasks.register<Test>("asrTest") {
    testClassesDirs = hearing.output.classesDirs
    classpath = hearing.runtimeClasspath
    maxHeapSize = "128m"
    maxParallelForks = 2 // One class each, with a model of 40 MB outside the heap.
    val library = repo.resolve("bench/.work/host")
    val assets = providers.gradleProperty("asrAssets")
    doFirst { check(library.resolve("libvpbench.so").isFile && assets.isPresent) { "Run bash bench/build-asr-host.sh and give -PasrAssets=FOLDER" } }
    systemProperty("java.library.path", library.path)
    systemProperty("asr.assets", assets.getOrElse(""))
    outputs.upToDateWhen { false }
    testLogging { events("passed", "skipped", "failed"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
