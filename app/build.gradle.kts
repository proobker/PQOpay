import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.pqopay.app"
    compileSdk = 36

    val localProps = Properties().apply {
        rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
    }

    // Play upload key, kept out of git: set uploadStoreFile/uploadStorePassword/uploadKeyAlias in local.properties.
    val uploadStore = localProps.getProperty("uploadStoreFile")
    signingConfigs {
        if (uploadStore != null) create("upload") {
            storeFile = file(uploadStore)
            storePassword = localProps.getProperty("uploadStorePassword")
            keyAlias = localProps.getProperty("uploadKeyAlias")
            keyPassword = localProps.getProperty("uploadStorePassword")
        }
    }

    defaultConfig {
        applicationId = "com.pqopay.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"

        val serverUrl = (project.findProperty("serverUrl") as String?) ?: "http://10.0.2.2:8080"
        buildConfigField("String", "SERVER_URL", "\"$serverUrl\"")

        // Field hub WPA2 key, kept out of git: set relayHubPassword in local.properties.
        val hubPassword = localProps.getProperty("relayHubPassword") ?: (project.findProperty("relayHubPassword") as String?) ?: ""
        buildConfigField("String", "RELAY_HUB_PASSWORD", "\"$hubPassword\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            signingConfig = signingConfigs.findByName("upload")
            if (project.findProperty("serverUrl") == null) {
                buildConfigField("String", "SERVER_URL", "\"https://pqopay.rabidahal.com.np\"")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":sdk"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.tooling.preview)
    implementation(libs.zxing.android)
    debugImplementation(libs.compose.tooling)
}
