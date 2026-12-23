import java.util.Properties
import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseSigningFile = rootProject.file("../BassPlayer-release-signing.properties")
val releaseSigningProperties = Properties().apply {
    if (releaseSigningFile.exists()) releaseSigningFile.inputStream().use(::load)
}

android {
    namespace = "com.bassplayer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bassplayer"
        minSdk = 26
        targetSdk = 35
        versionCode = 17
        versionName = "2.0.1"
    }

    signingConfigs {
        create("release") {
            val keyPath = releaseSigningProperties.getProperty("storeFile")
            if (!keyPath.isNullOrBlank()) {
                val configuredFile = File(keyPath)
                storeFile = if (configuredFile.isAbsolute) configuredFile
                else File(releaseSigningFile.parentFile, keyPath)
            }
            storePassword = releaseSigningProperties.getProperty("storePassword", "")
            keyAlias = releaseSigningProperties.getProperty("keyAlias", "BassPlayerRelease")
            keyPassword = releaseSigningProperties.getProperty("keyPassword", "")
        }
    }

    buildTypes {
        release {
            if (releaseSigningFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.media3:media3-exoplayer:1.4.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.mockito:mockito-core:5.11.0")
}


// Temporary CI diagnostic: surface lint errors as workflow annotations.
tasks.register("printLintReport") {
    doLast {
        val report = project.layout.buildDirectory.file("reports/lint-results-debug.txt").get().asFile
        if (report.exists()) {
            val errors = report.readLines().filter { it.contains("Error:") }
            val text = errors.joinToString("\n")
            text.chunked(7000).forEachIndexed { index, chunk ->
                val escaped = chunk.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
                println("::notice title=LintErrors${index + 1}::$escaped")
            }
            println("::notice title=LintErrorCount::${errors.size}")
        }
    }
}
tasks.named("lintDebug") {
    finalizedBy("printLintReport")
}
