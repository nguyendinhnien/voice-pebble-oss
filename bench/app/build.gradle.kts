import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// -Pvariant=ID picks one entry of bench/variants.json. bench/stage.py has checked and collected its files before.
val id = providers.gradleProperty("variant").getOrElse("fake")
val config = JsonSlurper().parse(file("../variants.json")) as Map<*, *>
val variant = (config["variants"] as List<*>).map { it as Map<*, *> }.single { it["id"] == id }
val real = variant["engine"] != "fake"
val stage = file("stage/$id")

android {
    namespace = "vn.voicepebble.bench"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "${config["base"]}.$id"
        minSdk = 29 // The time of a frame needs it.
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0-bench02"
        manifestPlaceholders["label"] = variant["label"] as String
        ndk { abiFilters += "arm64-v8a" }
    }
    // Optimized like a release, signed with the temporary debug key of the runner.
    buildTypes {
        create("bench") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }
    sourceSets["main"].apply {
        kotlin.srcDir(if (real) "src/real/kotlin" else "src/fake/kotlin")
        // Only the Java API of mt. Its Gradle module would add assets by engine, here they come by variant.
        if (real) java.srcDir("../../mt/src/main/java")
        assets.srcDir(stage.resolve("assets"))
        jniLibs.srcDir(stage.resolve("jniLibs"))
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Models stay as they are, so that their size in the APK is their size and openFd works.
    androidResources { noCompress += listOf("z", "bin", "spm", "pcm") }
    packaging { jniLibs.keepDebugSymbols += "**/*.so" }
    lint { checkReleaseBuilds = false }
    dependenciesInfo { includeInApk = false }
}

kotlin { jvmToolchain(17) }

dependencies { implementation(project(":core")) }

val staged by tasks.registering {
    val list = stage.resolve("contents.tsv")
    val name = id
    doLast { check(list.isFile) { "Run python3 -I bench/stage.py $name COMMIT first." } }
}
tasks.named("preBuild").configure { dependsOn(staged) }
