plugins {
    id("com.android.library")
}

android {
    namespace = "vn.voicepebble.tinyasr"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    sourceSets["main"].apply {
        assets.srcDir("prepared/assets")
        jniLibs.srcDir("prepared/jniLibs")
    }
}

val verifyTinyAsr by tasks.registering {
    doLast {
        for (entry in listOf(
            "assets/tinyasr/vi.tzf.gz", "assets/tinyasr/silero_vad.onnx.gz",
            "jniLibs/arm64-v8a/libvp_asr.so", "jniLibs/x86_64/libvp_asr.so"
        )) {
            check(file("prepared/$entry").isFile) {
                "Missing $entry. Run bash tinyasr/prepare.sh first."
            }
        }
    }
}
tasks.named("preBuild").configure { dependsOn(verifyTinyAsr) }
