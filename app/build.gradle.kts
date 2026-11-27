import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The version comes from git, so releasing is just tagging. Built on tag vX.Y.Z it is X.Y.Z;
// N commits later it is X.Y.Z-N-g<commit>, and uncommitted changes add -dirty. Before the first
// tag it is 0.0.0-N-g<commit>. The version code is the number of commits, so it only ever grows.
// -PversionName=... and -PversionCode=... override both (for building without git history).
fun git(vararg args: String): String? = runCatching {
    val run = providers.exec {
        commandLine("git", *args)
        workingDir = rootDir
        isIgnoreExitValue = true
    }
    if (run.result.get().exitValue == 0) run.standardOutput.asText.get().trim().ifEmpty { null } else null
}.getOrNull()

if (git("rev-parse", "--is-shallow-repository") == "true") {
    logger.warn("Shallow clone: the version worked out from git history will be wrong. Fetch the full history and tags.")
}

val commitCount: Int = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 1

val appVersionName: String = (findProperty("versionName") as String?)
    ?: git("describe", "--tags", "--match", "v[0-9]*", "--dirty", "--always")?.let { described ->
        if (described.startsWith("v")) described.removePrefix("v") else "0.0.0-$commitCount-g$described"
    }
    ?: "0.0.0"

val appVersionCode: Int = (findProperty("versionCode") as String?)?.toInt() ?: commitCount

// The release key: from keystore.properties next to this project (kept out of git), or from
// environment variables (how the release workflow passes it). Without either, release builds
// are signed with the debug key, which is only good for installing on your own devices.
val keystoreFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply { if (keystoreFile.exists()) keystoreFile.inputStream().use { load(it) } }
fun signing(key: String, env: String): String? =
    keystoreProps.getProperty(key) ?: providers.environmentVariable(env).orNull?.ifEmpty { null }
val releaseStoreFile: String? = signing("storeFile", "RELEASE_STORE_FILE")

android {
    namespace = "dev.findinpage"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.findinpage"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = signing("storePassword", "RELEASE_STORE_PASSWORD")
                keyAlias = signing("keyAlias", "RELEASE_KEY_ALIAS")
                keyPassword = signing("keyPassword", "RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // Regular expressions that always finish in time proportional to the text. The platform's
    // own engine can take practically forever on some patterns and cannot be interrupted.
    implementation("com.google.re2j:re2j:1.7")
    testImplementation("junit:junit:4.13.2")
}
