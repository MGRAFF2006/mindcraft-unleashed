plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("dev.architectury.loom-no-remap")
}

base.archivesName.set("${rootProject.property("archives_base_name")}-fabric")

extra["deployProperty"] = "modsDir"
extra["deployEnv"] = "MODS_DIR"
extra["deployInstance"] = "26.3"
apply(from = rootProject.file("gradle/loader.gradle.kts"))

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft_version")}")
    implementation("net.fabricmc:fabric-loader:${property("loader_version")}")
    implementation("net.fabricmc:fabric-language-kotlin:${property("kotlin_loader_version")}")
    implementation("net.fabricmc.fabric-api:fabric-api:${property("fabric_version")}")
    compileOnly("cabaletta:baritone-api-fabric:${property("baritone_version")}")
}

tasks.processResources {
    val props = listOf("mc_min", "mc_max", "loader_version", "kotlin_loader_version")
        .associateWith { project.property(it)!! } + ("version" to project.version)
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("fabric.mod.json") { expand(props) }
}
