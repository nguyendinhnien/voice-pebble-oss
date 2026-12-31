import com.android.build.api.artifact.SingleArtifact
import javax.inject.Inject
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// What live translation needs beside the files of v0.1, collected and checked by live/stage.py.
val stage = file("stage")

android {
    namespace = "vn.voicepebble.notebook"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "vn.voicepebble.notebook.live01" // Beside every other build, with data of its own.
        minSdk = 26
        ndk { abiFilters += "arm64-v8a" } // The only one the engine of the translation is built for.
        targetSdk = 35
        versionCode = 1
        versionName = "0.2.0-live01"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // As fast as a release, signed with the temporary debug key of the runner. Compose is much slower in a debug build.
    buildTypes {
        create("trial") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
            matchingFallbacks += "release"
        }
    }
    sourceSets["main"].apply {
        java.srcDir("../mt/src/main/java") // Only the Java API of mt. Models and library come from the stage.
        assets.srcDir(stage.resolve("assets"))
        jniLibs.srcDir(stage.resolve("jniLibs"))
    }
    buildFeatures { compose = true }
    androidResources { noCompress += listOf("gz", "z", "bin", "spm", "pcm") }
    packaging { jniLibs.keepDebugSymbols += "**/*.so" }
    lint { checkReleaseBuilds = false }
    dependenciesInfo { includeInApk = false }
    testOptions { unitTests.all { it.systemProperty("repo", rootDir.path) } }
}

dependencies {
    implementation(project(":tinyasr"))
    implementation(project(":core"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("androidx.compose.ui:ui:1.7.8")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    testImplementation("junit:junit:4.13.2")
    // Android has both built in. The tests of live translation run the storage and the events of the recognizer on the host.
    testImplementation("com.vaadin.external.google:android-json:0.0.20131108.vaadin1")
    testImplementation("org.xerial:sqlite-jdbc:3.44.1.0")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}

// AGP expands *.gz during asset merge. Restore original archives after that merge,
// before CompressAssetsTask consumes SingleArtifact.ASSETS. No edits to TinyASR.
abstract class PreserveModelArchives @Inject constructor(
    private val files: FileSystemOperations,
) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val merged: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val prepared: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun preserve() {
        val archives = listOf("vi.tzf.gz", "silero_vad.onnx.gz")
        val expanded = archives.map { it.removeSuffix(".gz") }
        val omitted = (archives + expanded).map { "tinyasr/$it" }
        val source = merged.get().asFile
        val archivesDir = prepared.get().asFile
        val destination = output.get().asFile
        files.sync {
            from(source) { exclude(omitted) }
            from(archivesDir) {
                include(archives)
                into("tinyasr")
            }
            into(destination)
        }
        for (name in archives) {
            val original = prepared.file(name).get().asFile
            val packaged = output.file("tinyasr/$name").get().asFile
            check(original.isFile && packaged.isFile && original.length() == packaged.length()) {
                "Missing or truncated compressed model: $name"
            }
        }
    }
}

// Tests need none of the staged files. Only an APK does.
val staged by tasks.registering {
    val list = stage.resolve("contents.tsv")
    doLast { check(list.isFile) { "Run python3 -I live/stage.py COMMIT first." } }
}
tasks.matching { it.name.startsWith("package") && it.name.endsWith("Trial") }.configureEach { dependsOn(staged) }

androidComponents.onVariants { variant ->
    val task = tasks.register<PreserveModelArchives>("preserve${variant.name.replaceFirstChar { it.uppercase() }}ModelArchives") {
        prepared.set(rootProject.layout.projectDirectory.dir("tinyasr/prepared/assets/tinyasr"))
    }
    variant.artifacts.use(task)
        .wiredWithDirectories(PreserveModelArchives::merged, PreserveModelArchives::output)
        .toTransform(SingleArtifact.ASSETS)
}
