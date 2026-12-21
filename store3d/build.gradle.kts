plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

// The Video Store's renderer: OpenGL ES 3.0 and nothing else. It knows no
// Compose, no :core and no engine; it draws a StoreScene from a camera pose.
android {
    namespace = "app.finlet.store3d"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        // The pixel and vertex loops call these on every element.
        freeCompilerArgs += listOf("-Xno-param-assertions", "-Xno-call-assertions")
    }
}

kotlin {
    jvmToolchain(17)
    explicitApi()
}

dependencies {
    testImplementation(libs.junit)
}
