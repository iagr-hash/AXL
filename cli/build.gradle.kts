plugins {
    kotlin("jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

application {
    applicationName = "axl"
    mainClass.set("com.axl.cli.MainKt")
}

dependencies {
    implementation(project(":sdk"))
    implementation("org.json:json:20240303")
}
