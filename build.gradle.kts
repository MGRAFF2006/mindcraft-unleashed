import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.util.Properties

// :core has no mc, :common is shared client code compiled by :fabric and :neoforge
plugins {
    kotlin("jvm") version "2.4.21" apply false
    kotlin("plugin.serialization") version "2.4.21" apply false
    id("dev.architectury.loom-no-remap") version "1.17.487" apply false
}

val mc = providers.gradleProperty("mc").get()
val targetVersions = Properties().apply { file("gradle/versions/$mc.properties").reader().use(::load) }

subprojects {
    group = rootProject.property("maven_group") as String
    targetVersions.forEach { (k, v) -> extra[k as String] = v }
    version = "${rootProject.property("mod_version")}+mc${targetVersions["compat"]}"

    repositories {
        mavenCentral()
        maven("https://maven.architectury.dev/") { name = "Architectury" }
        maven("https://maven.neoforged.net/releases/") { name = "NeoForged" }
        maven("https://thedarkcolour.github.io/KotlinForForge/") { name = "KotlinForForge" }
        // baritone only publishes api jars as github release assets
        ivy("https://github.com/cabaletta/baritone/releases/download/") {
            name = "BaritoneReleases"
            patternLayout { artifact("v[revision]/[artifact]-[revision].[ext]") }
            metadataSources { artifact() }
            content { includeGroup("cabaletta") }
        }
    }

    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension> { toolchain.languageVersion = JavaLanguageVersion.of(25) }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(25)
    }

    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_25)
    }
}

// Both loaders ship the same offline dashboard. Run npm ci once before building.
tasks.register<Exec>("bundleDashboard") {
    inputs.files(fileTree("dashboard"), "package.json", "package-lock.json")
    outputs.dir(layout.projectDirectory.dir("common/build/dashboard"))
    commandLine("node", "dashboard/build.mjs")
}
