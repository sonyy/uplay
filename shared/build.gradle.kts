plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    api("com.squareup.okhttp3:okhttp:4.12.0")
    api("org.json:json:20240303")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    testImplementation("junit:junit:4.13.2")
}