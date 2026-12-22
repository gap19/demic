plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

application {
    mainClass.set("io.github.gap19.demic.cli.MainKt")
}

dependencies {
    implementation(project(":core-reflow"))
    implementation(libs.pdfbox.jvm)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
