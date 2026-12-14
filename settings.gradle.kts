pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/") { name = "Fabric" }
        maven("https://maven.architectury.dev/") { name = "Architectury" }
        maven("https://maven.neoforged.net/releases/") { name = "NeoForged" }
        gradlePluginPortal()
    }
}

rootProject.name = "mindcraft-unleashed"

include("core", "common", "fabric", "neoforge", "scripting", "voice-svc", "voice-plasmo", "bench", "headlessmc", "package-cli")
