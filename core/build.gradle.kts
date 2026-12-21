plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.animalsniffer)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.okhttp)

    // :core compiles against the full JDK but runs on Android 8 (minSdk 26,
    // desugaring off), and Android lint never looks at it. LocalDate.ofInstant
    // (API 34) crashed every playback on Android 9 that way.
    signature(libs.gummy.bears.api26) { artifact { name = "gummy-bears-api-26"; type = "signature" } }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

animalsniffer {
    sourceSets = listOf(project.sourceSets.main.get())
}

// The API check runs with the tests, so `:core:test` alone catches a break.
tasks.test { dependsOn("animalsnifferMain") }
