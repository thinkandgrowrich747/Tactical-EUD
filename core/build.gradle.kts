plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Pure Kotlin/JVM: no Android APIs here, so this module can be reused by an ATAK plugin
// or a desktop tool, and its tests run anywhere.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(kotlin("test"))
}
