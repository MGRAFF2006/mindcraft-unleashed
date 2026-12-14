import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.security.MessageDigest
import java.util.Properties

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

// builds the mindcraft cli jar and dist zips (build/dist/*.zip)
// targets java 17 so the cli runs on older jdks and downloads java 25 for mc

apply(from = rootProject.file("gradle/pack-deps.gradle.kts"))
val pack: Configuration by configurations
val packNeoforge: Configuration by configurations

evaluationDependsOn(":fabric")
evaluationDependsOn(":neoforge")
evaluationDependsOn(":scripting")
evaluationDependsOn(":voice-svc")
evaluationDependsOn(":voice-plasmo")

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:${property("kotlinx_serialization_version")}")
    implementation(project(":headlessmc"))

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach { options.release.set(17) }

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "failed", "skipped") }
    systemProperty("repo.root", rootDir.absolutePath)
}

val mc = property("minecraft_version") as String
val compat = property("compat") as String
val modVersion = rootProject.property("mod_version") as String
val distName = "mindcraft-unleashed-$modVersion-mc$compat"

val cliJar by tasks.registering(Jar::class) {
    group = "package"
    description = "The mindcraft CLI as one runnable jar."
    archiveFileName.set("mindcraft-cli.jar")
    destinationDirectory.set(layout.buildDirectory.dir("cli"))
    manifest { attributes("Main-Class" to "org.mindcraftce.packagecli.MainKt", "Implementation-Version" to modVersion) }
    from(sourceSets.main.map { it.output })
    dependsOn(configurations.runtimeClasspath)
    from(provider { configurations.runtimeClasspath.get().filter { it.name.endsWith(".jar") }.map { zipTree(it) } }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/*/module-info.class", "module-info.class", "META-INF/MANIFEST.MF")
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

fun Configuration.sources(dir: String): List<String> = resolvedConfiguration.resolvedArtifacts.map { a ->
    val id = a.moduleVersion.id
    "$dir/${a.file.name}=maven:${id.group}:${id.name}:${id.version}"
}

val assemblePack by tasks.registering(Sync::class) {
    group = "package"
    description = "Assembles pack/ (mods, neoforge-mods, defaults, manifest.json) for the selected -Pmc."
    val out = layout.buildDirectory.dir("pack/$mc")
    into(out)
    into("mods") {
        from(project(":fabric").tasks.named("jar"))
        from(project(":scripting").tasks.named("jar"))
        from(project(":voice-svc").tasks.named("jar"))
        from(project(":voice-plasmo").tasks.named("jar"))
        from(pack)
    }
    into("neoforge-mods") {
        from(project(":neoforge").tasks.named("jar"))
        from(project(":scripting").tasks.named("jar"))
        from(packNeoforge)
    }
    into("defaults") { from("src/package/defaults") }
    val cli = files(cliJar)
    inputs.files(cli)
    doLast {
        val sources = pack.sources("mods") + packNeoforge.sources("neoforge-mods")
        val args = mutableListOf("write-manifest", out.get().asFile.absolutePath, "--mod-version", modVersion, "--minecraft", mc, "--compat", compat,
            "--fabric-loader", rootProject.property("loader_version") as String, "--neoforge", project.property("neoforge_version") as String)
        sources.forEach { args += listOf("--source-of", it) }
        providers.javaexec {
            classpath(cli)
            mainClass.set("org.mindcraftce.packagecli.MainKt")
            args(args)
        }.result.get().assertNormalExitValue()
    }
}

val hmcPins = Properties().apply { rootProject.file("gradle/headlessmc.properties").reader().use(::load) }
val hmcVersion = hmcPins.getProperty("version")
val hmcCache = File(gradle.gradleUserHomeDir, "caches/mindcraft-unleashed/headlessmc/$hmcVersion")
val platforms = hmcPins.stringPropertyNames().filter { it != "version" }.sorted()

fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
    f.inputStream().use { input ->
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    md.digest().joinToString("") { "%02x".format(it) }
}

val launchers = platforms.associateWith { platform ->
    val (asset, sha) = hmcPins.getProperty(platform).split(':', limit = 2)
    val target = File(hmcCache, asset)
    tasks.register("headlessmc-$platform") {
        group = "package"
        description = "Downloads HeadlessMc $hmcVersion for $platform (sha256-checked)."
        outputs.file(target)
        outputs.upToDateWhen { target.isFile && sha256(target) == sha }
        doLast {
            if (target.isFile && sha256(target) == sha) return@doLast
            target.parentFile.mkdirs()
            val tmp = File(target.path + ".part")
            uri("https://github.com/headlesshq/headlessmc/releases/download/$hmcVersion/$asset").toURL().openStream().use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            val actual = sha256(tmp)
            if (actual != sha) {
                tmp.delete()
                throw GradleException("HeadlessMc $asset: sha256 $actual, expected $sha")
            }
            tmp.renameTo(target)
        }
    }
}

fun hostPlatform(): String {
    val os = System.getProperty("os.name").lowercase().let { if ("win" in it) "windows" else if ("mac" in it) "macos" else "linux" }
    val arch = System.getProperty("os.arch").lowercase().let { if (it in setOf("aarch64", "arm64")) "arm64" else "x64" }
    return "$os-$arch"
}

val distTasks = platforms.associateWith { platform ->
    val windows = platform.startsWith("windows")
    tasks.register<Zip>("dist-$platform") {
        group = "package"
        description = "The package zip for $platform."
        val root = "$distName-$platform"
        archiveFileName.set("$root.zip")
        destinationDirectory.set(rootProject.layout.buildDirectory.dir("dist"))
        into("$root/pack") { from(assemblePack) }
        into("$root/lib") { from(cliJar) }
        into("$root/bin") {
            from(launchers.getValue(platform)) { rename { if (windows) "headlessmc.exe" else "headlessmc" } }
            filePermissions { unix("rwxr-xr-x") }
        }
        into(root) {
            from("src/package") {
                include("mindcraft", "mindcraft.cmd")
                filePermissions { unix("rwxr-xr-x") }
            }
            from(rootProject.file("PACKAGE.md"), rootProject.file("LICENSE.txt"))
        }
    }
}

tasks.register("dist") {
    group = "package"
    description = "The package zip for -Pos=<platform> (default: this machine; one of ${platforms.joinToString()})."
    val os = (findProperty("os") as String?) ?: hostPlatform()
    dependsOn(distTasks[os] ?: throw GradleException("-Pos=$os: no pinned HeadlessMc launcher (pinned: ${platforms.joinToString()})"))
}

tasks.register("distAll") {
    group = "package"
    description = "The package zips for every platform HeadlessMc ships a launcher for."
    dependsOn(distTasks.values)
}
