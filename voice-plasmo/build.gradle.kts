plugins {
    java
    id("dev.architectury.loom-no-remap")
}

base.archivesName.set("${rootProject.property("archives_base_name")}-voice-plasmo")

repositories {
    maven("https://api.modrinth.com/maven") {
        name = "Modrinth"
        content { includeGroup("maven.modrinth") }
    }
}

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft_version")}")
    implementation("net.fabricmc:fabric-loader:${property("loader_version")}")
    compileOnly(project(":common"))
    compileOnly("org.jetbrains.kotlin:kotlin-stdlib:2.4.21")
    compileOnly("maven.modrinth:plasmo-voice:${property("plasmovoice_version")}")
}

tasks.processResources {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filesMatching("fabric.mod.json") { expand(props) }
}

tasks.named<Jar>("jar") {
    from(rootProject.file("LICENSE.txt")) { rename { "LICENSE_${archiveBaseName.get()}" } }
}
