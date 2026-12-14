plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("dev.architectury.loom-no-remap")
}

base.archivesName.set("${rootProject.property("archives_base_name")}-neoforge")

extra["deployProperty"] = "neoModsDir"
extra["deployEnv"] = "NEO_MODS_DIR"
extra["deployInstance"] = "Mindcraft Unleashed NeoForge"
apply(from = rootProject.file("gradle/loader.gradle.kts"))

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft_version")}")
    neoForge("net.neoforged:neoforge:${property("neoforge_version")}")
    implementation("thedarkcolour:kotlinforforge-neoforge:${property("kff_version")}")
    compileOnly("cabaletta:baritone-api-neoforge:${property("baritone_version")}")
}

tasks.processResources {
    val props = listOf("mc_min", "mc_max")
        .associateWith { project.property(it)!! } + ("version" to project.version)
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("META-INF/neoforge.mods.toml") { expand(props) }
}
