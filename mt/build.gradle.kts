plugins {
    id("com.android.library")
}

// Mỗi APK chứa đúng một engine: -Pmt.engine=marian (mặc định) hoặc -Pmt.engine=ct2.
val engine = providers.gradleProperty("mt.engine").getOrElse("marian")
require(engine in setOf("marian", "ct2")) { "mt.engine must be marian or ct2" }

android {
    namespace = "vn.voicepebble.mt"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    sourceSets["main"].apply {
        assets.srcDirs("prepared/$engine/assets", "notices/$engine")
        jniLibs.srcDir("prepared/$engine/jniLibs")
    }
}

val verifyMt by tasks.registering {
    val required = listOf(
        "prepared/$engine/assets/mt/vi-en/files.sha256", "prepared/$engine/assets/mt/en-vi/files.sha256",
        "prepared/$engine/jniLibs/arm64-v8a/libvpmt.so", "notices/$engine/MT-NOTICE.txt"
    ).associateWith { file(it) }
    doLast {
        for ((name, path) in required) check(path.isFile) { "Missing mt/$name. Run mt/build-$engine.sh first." }
    }
}
tasks.named("preBuild").configure { dependsOn(verifyMt) }
