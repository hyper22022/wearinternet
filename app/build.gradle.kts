import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
}

/**
 * Lädt eine von Mozilla signierte Erweiterung (.xpi) beim Bauen herunter und legt sie als Asset in die App.
 * Die Signatur prüft Gecko später bei der Installation selbst – hier wird nur auf eine gültige,
 * signierte XPI-Struktur geprüft, damit kaputte Downloads gar nicht erst eingebaut werden.
 */
abstract class FetchBundledExtensionTask : DefaultTask() {
    @get:Input abstract val sourceUrl: Property<String>
    @get:Input abstract val assetName: Property<String>
    @get:Internal abstract val cacheFile: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun fetch() {
        val cache = cacheFile.get().asFile
        if (!cache.isFile || cache.length() == 0L) {
            cache.parentFile.mkdirs()
            val tmp = File(cache.parentFile, cache.name + ".part-" + System.nanoTime())
            val connection = URI(sourceUrl.get()).toURL().openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            connection.setRequestProperty("User-Agent", "WearInternet-Build")
            try {
                check(connection.responseCode == 200) {
                    "Download von ${sourceUrl.get()} fehlgeschlagen: HTTP ${connection.responseCode}"
                }
                check(connection.url.protocol == "https") { "Download wurde auf eine unsichere Adresse umgeleitet" }
                connection.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            } finally {
                connection.disconnect()
            }
            check(tmp.length() in 1..(30L * 1024 * 1024)) { "Unerwartete Dateigröße: ${tmp.length()} Bytes" }
            Files.move(tmp.toPath(), cache.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        ZipFile(cache).use { zip ->
            check(zip.getEntry("manifest.json") != null) { "${cache.name}: manifest.json fehlt" }
            val signed = zip.getEntry("META-INF/cose.sig") != null || zip.getEntry("META-INF/mozilla.rsa") != null
            check(signed) { "${cache.name}: keine Mozilla-Signatur gefunden" }
        }
        val target = outputDir.get().asFile.resolve("extensions/" + assetName.get())
        target.parentFile.mkdirs()
        cache.copyTo(target, overwrite = true)
    }
}

fun gradleProp(name: String): String? =
    providers.gradleProperty(name).orNull?.trim()?.takeIf { it.isNotEmpty() }

// Signatur-Daten: zuerst Umgebungsvariablen (GitHub Actions), sonst keystore.properties (lokal, nicht im Git).
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

fun signingValue(key: String, env: String): String? =
    providers.environmentVariable(env).orNull?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }

val releaseStoreFile = signingValue("storeFile", "WI_KEYSTORE_FILE")

val updateRepo = gradleProp("wearinternet.updateRepo")
    ?.takeIf { Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(it) }
    ?: ""

val geckoVersion = libs.versions.geckoview.get()

android {
    namespace = "de.wearinternet.browser"
    // GeckoView 162 verlangt mindestens Android-API 37.2 zum Kompilieren.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "de.wearinternet.browser"
        minSdk = 30
        targetSdk = 36
        versionCode = gradleProp("versionCode")?.toIntOrNull() ?: 1
        versionName = gradleProp("versionName") ?: "0.1.0-dev"

        buildConfigField("String", "GECKOVIEW_VERSION", "\"$geckoVersion\"")
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = signingValue("storePassword", "WI_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "WI_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "WI_KEY_PASSWORD")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            // Debug- und Release-Version können parallel installiert sein (verschiedene Signaturen).
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        // github: Verteilung per ADB / GitHub Releases, mit eingebautem Updater.
        create("github") {
            dimension = "distribution"
            buildConfigField("boolean", "UPDATER_ENABLED", "true")
        }
        // play: für den Play Store (interner Test), Updates kommen über Play – kein eigener Updater.
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "UPDATER_ENABLED", "false")
        }
    }

    // Eine APK pro Prozessor-Architektur: spart auf der Uhr ca. die Hälfte an Speicher.
    // Beim AAB (bundle…) teilt der Play Store selbst nach Architektur auf. ABI-Splits stören
    // dort ("Multiple shrunk-resources files"), deshalb sind sie für Bundle-Builds aus.
    val buildsBundle = gradle.startParameter.taskNames.any {
        it.substringAfterLast(':').startsWith("bundle")
    }
    splits {
        abi {
            isEnable = !buildsBundle
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

androidComponents {
    onVariants { variant ->
        if (gradleProp("wearinternet.bundleUblock") != "false") {
            val taskName = "fetch" + variant.name.replaceFirstChar { it.uppercase() } + "BundledExtensions"
            val fetch = tasks.register<FetchBundledExtensionTask>(taskName) {
                sourceUrl.set("https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi")
                assetName.set("ublock_origin.xpi")
                cacheFile.set(layout.buildDirectory.file("xpi-cache/ublock_origin.xpi"))
            }
            variant.sources.assets?.addGeneratedSourceDirectory(fetch, FetchBundledExtensionTask::outputDir)
        }
    }
}

dependencies {
    implementation(libs.geckoview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.recyclerview)
    // Installiert das Baseline-Profil auch bei Installation per ADB/GitHub (vorkompilierter Code = flüssiger).
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
}
