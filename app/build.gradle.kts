// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import java.net.URI
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption

val publicOAuthKeys = setOf(
    "OAUTH_BROKER_URL", "OAUTH_FEISHU_CLIENT_ID", "OAUTH_DINGTALK_CLIENT_ID", "OAUTH_GOOGLE_CLIENT_ID"
)
val signingKeys = setOf("SUNARO_KEYSTORE_FILE", "SUNARO_KEYSTORE_PASSWORD", "SUNARO_KEY_ALIAS", "SUNARO_KEY_PASSWORD")
val localProps: Properties = object : Properties() {
    override fun put(key: Any, value: Any): Any? =
        if (key is String && (key in publicOAuthKeys || key in signingKeys)) super.put(key, value) else null
}.apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

// Only these public values are packaged. Keep credentials on the broker.
val publicOAuthDefaults = publicOAuthKeys.associateWith { name ->
    val value = localProps.getProperty(name, "").trim()
    require(value.isEmpty() || if (name == "OAUTH_BROKER_URL") {
        runCatching {
            val url = URI(value)
            value.length <= 2048 && url.normalize() == url &&
                url.scheme == "https" && !url.host.isNullOrBlank() && url.rawUserInfo == null &&
                url.rawQuery == null && url.rawFragment == null && (url.port == -1 || url.port in 1..65535) &&
                url.rawPath.split('/').none { it == "." || it == ".." } &&
                url.rawPath.matches(Regex("(?:/[A-Za-z0-9._/-]*)?"))
        }.getOrDefault(false)
    } else {
        value.matches(Regex("[A-Za-z0-9._-]{6,512}")) &&
            !Regex("(?i)^(GOCSPX-|ya29[.]|xox|sk-|ghp_|github_pat_)").containsMatchIn(value)
    }) { "Invalid public OAuth setting: $name" }
    value
}

fun resolveSigningProp(key: String): String? =
    localProps.getProperty(key)?.takeIf { it.isNotBlank() }
        ?: System.getenv(key)?.takeIf { it.isNotBlank() }

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Keep the public model out of Git. A warm cache also works with --offline.
val speechAssets = layout.buildDirectory.dir("generated/assets/offlineSpeech")
val modelCache = rootProject.layout.projectDirectory.file(".gradle/sunaro-speech/vosk-model-small-cn-0.22.zip")
val offlineBuild = gradle.startParameter.isOffline
val prepareOfflineSpeech by tasks.registering {
    val checksum = "3af8b0e7e0f835ae9d414ce5df580237a3cfb08d586c9fbbb0f7ff29ad5b14ba"
    inputs.property("modelSha256", checksum)
    outputs.dir(speechAssets)
    doLast {
        val archive = modelCache.asFile
        fun matches(file: File): Boolean {
            if (!file.isFile) return false
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { stream ->
                val bytes = ByteArray(65536)
                while (true) {
                    val n = stream.read(bytes)
                    if (n < 0) break
                    digest.update(bytes, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) } == checksum
        }
        if (!matches(archive)) {
            check(!offlineBuild) { "Run :app:prepareOfflineSpeech online once to cache the verified Mandarin model." }
            archive.parentFile.mkdirs()
            val tmp = File.createTempFile("mandarin", ".part", archive.parentFile)
            try {
                val connection = URI("https://alphacephei.com/vosk/models/" + archive.name).toURL().openConnection()
                connection.connectTimeout = 15000
                connection.readTimeout = 60000
                connection.getInputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                check(matches(tmp)) { "Mandarin model failed SHA-256 verification" }
                Files.move(tmp.toPath(), archive.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                tmp.delete()
            }
        }
        archive.copyTo(speechAssets.get().file("mandarin.zip").asFile, overwrite = true)
    }
}

tasks.named("preBuild").configure { dependsOn(prepareOfflineSpeech) }

android {
    sourceSets.getByName("main").assets.srcDir(speechAssets)
    require(!providers.gradleProperty("sunaroArtworkRes").isPresent) {
        "Artwork is bundled in main resources. Remove the legacy external override."
    }
    androidResources.noCompress += "zip"
    namespace = "io.sunaro.app"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.sunaro.app"
        if (providers.gradleProperty("sunaroPreview").orNull == "true") {
            when {
                providers.gradleProperty("sunaroVisionLab").orNull == "true" ->
                    testInstrumentationRunner = "io.sunaro.app.LiveVisionLab"
                providers.gradleProperty("sunaroPlaybackProbe").orNull == "true" ->
                    testInstrumentationRunner = "io.sunaro.app.PlaybackProbe"
            }
        }
        if (providers.gradleProperty("sunaroPreview").orNull == "true" &&
            providers.gradleProperty("sunaroArmPreview").orNull == "true") {
            ndk.abiFilters.add("arm64-v8a")
        }
        minSdk = 26
        targetSdk = 36
        manifestPlaceholders["appLabel"] = "@string/app_label_dev"
        buildConfigField("boolean", "PREVIEW", "false")
        publicOAuthDefaults.forEach { (name, value) -> buildConfigField("String", name, "\"$value\"") }
        versionCode = 270101
        versionName = "27.1-alpha.1"
    }

    signingConfigs {
        val storePath = resolveSigningProp("SUNARO_KEYSTORE_FILE")
        if (storePath != null && file(storePath).exists()) {
            create("release") {
                storeFile = file(storePath)
                storePassword = resolveSigningProp("SUNARO_KEYSTORE_PASSWORD")
                keyAlias = resolveSigningProp("SUNARO_KEY_ALIAS")
                keyPassword = resolveSigningProp("SUNARO_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (providers.gradleProperty("sunaroPreview").orNull == "true") {
                buildConfigField("boolean", "PREVIEW", "true")
                applicationIdSuffix = ".preview"
                manifestPlaceholders["appLabel"] = "@string/app_label_dev_preview"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        // Bilingual English baseline is rolled out incrementally across waves.
        disable += "MissingTranslation"
    }
}

androidComponents {
    if (providers.gradleProperty("sunaroPreview").orNull == "true") {
        onVariants(selector().withBuildType("debug")) { variant ->
            variant.outputs.forEach { output ->
                output.versionName.set("${android.defaultConfig.versionName}-test")
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(variantOf(libs.vosk) { artifactType("aar") }) { isTransitive = false }
    implementation(variantOf(libs.jna) { artifactType("aar") })
    implementation(libs.androidx.exif)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.graphics.shapes)

    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

apply(from = rootProject.file("gradle/release-features.gradle.kts"))
