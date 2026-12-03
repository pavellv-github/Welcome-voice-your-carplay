plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ru.pavellysov.carplaywelcome"
    compileSdk = 33

    defaultConfig {
        applicationId = "ru.pavellysov.carplaywelcome"
        minSdk = 26
        targetSdk = 33
        versionCode = providers.gradleProperty("releaseVersionCode").orElse("1").get().toInt()
        versionName = providers.gradleProperty("releaseVersionName").orElse("0.1.0").get()
        buildConfigField("String", "UPDATE_URL", "\"${providers.gradleProperty("updateUrl").orElse("").get().replace("\\", "\\\\").replace("\"", "\\\"")}\"")
    }

    buildFeatures { buildConfig = true }

    val signingStore = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
    if (signingStore != null) {
        signingConfigs.create("releaseKey") {
            storeFile = file(signingStore)
            storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").get()
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("releaseKey")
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
    testImplementation(kotlin("test"))
}
