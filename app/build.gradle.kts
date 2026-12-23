import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.ksp)
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val releaseSigningFile = File(
    System.getProperty("user.home"),
    ".android/multitts-next-signing.properties"
)
val releaseSigning = providers.fileContents(layout.file(providers.provider { releaseSigningFile }))
    .asBytes.orNull?.let { contents ->
        Properties().apply { contents.inputStream().use { load(it) } }
    }

android {
    namespace = "com.multitts.next"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.multitts.next"
        minSdk = 24
        targetSdk = 35
        versionCode = 10
        versionName = "1.0.0-offline.3"
    }

    signingConfigs {
        releaseSigning?.let { properties ->
            create("release") {
                fun requiredProperty(name: String): String =
                    requireNotNull(properties.getProperty(name)?.takeIf { it.isNotBlank() }) {
                        "Missing $name in ${releaseSigningFile.name}"
                    }

                storeFile = releaseSigningFile.parentFile.resolve(requiredProperty("storeFile"))
                storePassword = requiredProperty("storePassword")
                keyAlias = requiredProperty("keyAlias")
                keyPassword = requiredProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    kotlinOptions {
        jvmTarget = "21"
    }
    buildFeatures {
        compose = true
    }
}

ksp {
    arg("room.schemaLocation", file("schemas").path)
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.media3.common)
    implementation("org.yaml:snakeyaml:2.5")
    implementation("com.github.florianingerl.util:regex:1.1.11")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
