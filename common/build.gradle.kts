plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("dev.architectury.loom-no-remap")
}

sourceSets.main { kotlin.srcDirs("../core/src/main/kotlin", "src/compat/${property("compat")}/kotlin") }

val graal = property("graal_version")
val serialization = "org.jetbrains.kotlinx:kotlinx-serialization-json:${property("kotlinx_serialization_version")}"
val coroutines = "org.jetbrains.kotlinx:kotlinx-coroutines-core:${property("kotlinx_coroutines_version")}"

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft_version")}")
    compileOnly("net.fabricmc:fabric-loader:${property("loader_version")}")
    compileOnly("cabaletta:baritone-api-fabric:${property("baritone_version")}")

    // provided at runtime by the scripting jar (graaljs) and kotlin adapters
    compileOnly("org.graalvm.polyglot:polyglot:$graal")
    compileOnly("org.ow2.asm:asm:${property("asm_version")}")
    compileOnly("org.vineflower:vineflower:${property("vineflower_version")}")
    compileOnly(serialization)
    compileOnly(coroutines)

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation(serialization)
    testImplementation(coroutines)
    testImplementation("org.ow2.asm:asm:${property("asm_version")}")
    testImplementation("org.vineflower:vineflower:${property("vineflower_version")}")
    testImplementation("org.graalvm.polyglot:polyglot:$graal")
    testRuntimeOnly("org.graalvm.js:js-language:$graal")
    testRuntimeOnly("org.graalvm.truffle:truffle-runtime:$graal")
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "failed", "skipped") }
}
