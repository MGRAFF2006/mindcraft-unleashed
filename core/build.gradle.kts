plugins {
    `java-library`
    kotlin("jvm")
    kotlin("plugin.serialization")
}

// minecraft-free agent runtime, compiled directly by client loaders and shipped as a jar for external hosts
version = rootProject.property("mod_version") as String
base.archivesName.set("${rootProject.property("archives_base_name")}-core")

java { withSourcesJar() }

val serialization = "org.jetbrains.kotlinx:kotlinx-serialization-json:${property("kotlinx_serialization_version")}"
val coroutines = "org.jetbrains.kotlinx:kotlinx-coroutines-core:${property("kotlinx_coroutines_version")}"
val slf4j = "org.slf4j:slf4j-api:2.0.17"

dependencies {
    // provided at runtime by kotlin adapters and minecraft
    compileOnlyApi(serialization)
    compileOnlyApi(coroutines)
    compileOnlyApi(slf4j)

    testImplementation(serialization)
    testImplementation(coroutines)
    testImplementation(slf4j)
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.jar {
    from(rootProject.file("LICENSE.txt")) { rename { "LICENSE_${archiveBaseName.get()}" } }
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "failed", "skipped") }
}

// abi dump to catch breaking changes for external hosts
kotlin {
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
}
