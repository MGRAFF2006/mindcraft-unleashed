plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
}

// standalone bench runner, not shipped in the mod jars

apply(from = rootProject.file("gradle/pack-deps.gradle.kts"))
val pack: Configuration by configurations
val packNeoforge: Configuration by configurations
val neoforgeInstaller: Configuration = configurations.create("neoforgeInstaller") { isTransitive = false }

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:${property("kotlinx_serialization_version")}")
    implementation("com.charleskorn.kaml:kaml:0.104.0")
    implementation(project(":headlessmc"))
    neoforgeInstaller("net.neoforged:neoforge:${property("neoforge_version")}:installer")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass.set("org.mindcraftce.bench.MainKt")
    applicationName = "bench"
}

tasks.named<JavaExec>("run") {
    workingDir = rootDir
    standardInput = System.`in`
}

tasks.register<Sync>("pack") {
    group = "bench"
    description = "Collects Fabric API, fabric-language-kotlin, and Baritone for the selected -Pmc."
    from(pack)
    into(layout.buildDirectory.dir("pack/${project.property("minecraft_version")}"))
}

tasks.register<Sync>("packNeoforge") {
    group = "bench"
    description = "Collects Kotlin for Forge and NeoForge Baritone for the selected -Pmc."
    from(packNeoforge)
    into(layout.buildDirectory.dir("pack/${project.property("minecraft_version")}-neoforge"))
}

tasks.register<Sync>("neoforgeInstaller") {
    group = "bench"
    description = "Fetches the NeoForge server installer for the selected -Pmc."
    from(neoforgeInstaller)
    into(layout.buildDirectory.dir("pack/${project.property("minecraft_version")}-neoforge-installer"))
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "failed", "skipped") }
}
