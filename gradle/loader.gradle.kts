// shared build script for :fabric and :neoforge
// expects deployProperty, deployEnv and deployInstance in project extras

import java.nio.file.Files
import java.nio.file.StandardCopyOption

val graalVersion = rootProject.property("graal_version") as String

the<SourceSetContainer>().named("main") {
    (extensions.getByName("kotlin") as SourceDirectorySet)
        .srcDirs("../core/src/main/kotlin", "../common/src/main/kotlin", "../common/src/compat/${property("compat")}/kotlin")
    resources.srcDir("../common/src/main/resources")
    java.srcDir("../common/src/main/java")
}

// graaljs ships separately in the :scripting jar
dependencies {
    "compileOnly"("org.graalvm.polyglot:polyglot:$graalVersion")
    "compileOnly"("org.ow2.asm:asm:${rootProject.property("asm_version")}")
    "compileOnly"("org.vineflower:vineflower:${rootProject.property("vineflower_version")}")
}

tasks.named<Jar>("jar") {
    from(rootProject.file("LICENSE.txt")) { rename { "LICENSE_${archiveBaseName.get()}" } }
}

fun git(vararg args: String): String = providers.exec {
    commandLine("git", *args)
    workingDir = rootDir
    isIgnoreExitValue = true
}.standardOutput.asText.get().trim()
val buildInfoDir = layout.buildDirectory.dir("generated/buildinfo")
val buildInfo = tasks.register("buildInfo") {
    val commit = git("rev-parse", "--short=10", "HEAD").ifEmpty { "unknown" }
    val dirty = git("status", "--porcelain", "--", ".", ":!gradle.properties", ":!BUILDS.md").isNotEmpty()
    val info = mapOf(
        "version" to project.version.toString(),
        "commit" to commit + if (dirty) "+dirty" else "",
        "branch" to git("rev-parse", "--abbrev-ref", "HEAD"),
    )
    inputs.properties(info)
    outputs.dir(buildInfoDir)
    doLast {
        val f = buildInfoDir.get().file("mindcraft-unleashed-build.properties").asFile
        f.parentFile.mkdirs()
        f.writeText(info.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" })
    }
}
the<SourceSetContainer>().named("main") { resources.srcDir(buildInfo) }

// deploy via temp file + atomic move so a running game doesn't read a half-written jar
// override with -P<deployProperty>=<modsDir> or <deployEnv>
val deployOverride: String? = (findProperty(extra["deployProperty"] as String) as String?)
    ?: System.getenv(extra["deployEnv"] as String)
val instanceDir = file("${System.getProperty("user.home")}/.local/share/PrismLauncher/instances/${extra["deployInstance"]}")
val deployDir: String = deployOverride ?: "$instanceDir/minecraft/mods"

fun mcKey(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }.let { p -> List(3) { p.getOrElse(it) { 0 } } }
val versionOrder = Comparator<List<Int>> { a, b -> a.zip(b).map { (x, y) -> x.compareTo(y) }.firstOrNull { it != 0 } ?: 0 }
val instanceMc: String? = instanceDir.resolve("mmc-pack.json").takeIf { it.isFile }?.readText()
    ?.let { Regex(""""uid"\s*:\s*"net\.minecraft"[^}]*?"version"\s*:\s*"([^"]+)"""").find(it)?.groupValues?.get(1) }
val instanceMismatch: String? = instanceMc?.takeIf { deployOverride == null }?.let { v ->
    val k = mcKey(v)
    val min = property("mc_min") as String
    val max = property("mc_max") as String
    if (versionOrder.compare(k, mcKey(min)) < 0 || versionOrder.compare(k, mcKey(max)) > 0)
        "instance '${extra["deployInstance"]}' runs Minecraft $v, this jar targets $min..$max; skipping deploy " +
            "(pass -P${extra["deployProperty"]}=<mods dir> to deploy anyway)." else null
}

evaluationDependsOn(":scripting")
val scriptingJar = project(":scripting").tasks.named<Jar>("jar")
// voice adapters are fabric-only and no-op without their voice mod
val voiceAdapterJars = if (project.name == "fabric") listOf(":voice-svc", ":voice-plasmo").map { p ->
    evaluationDependsOn(p)
    project(p).tasks.named<Jar>("jar")
} else emptyList()

val deploy = tasks.register("copyToMods") {
    group = "deploy"
    description = "Deploy the mod jar, the scripting jar and (Fabric) the voice adapters into the PrismLauncher instance's mods folder."
    val jar = tasks.named<Jar>("jar")
    dependsOn(jar, scriptingJar, voiceAdapterJars)
    doLast {
        val srcs = (listOf(jar, scriptingJar) + voiceAdapterJars).map { it.get().archiveFile.get().asFile }
        if (instanceMismatch != null) {
            logger.warn("$name: $instanceMismatch")
            return@doLast
        }
        val modsDir = file(deployDir)
        if (!modsDir.parentFile.exists()) {
            logger.warn("$name: instance game dir not found at '${modsDir.parentFile}', skipping deploy.")
            return@doLast
        }
        modsDir.mkdirs()
        val names = srcs.map { it.name }.toSet()
        modsDir.listFiles { f -> f.name.startsWith("mindcraft-unleashed") && f.name.endsWith(".jar") && f.name !in names }
            ?.forEach {
                it.delete()
                logger.lifecycle("$name: removed stale ${it.name}")
            }
        for (src in srcs) {
            val tmp = modsDir.resolve("${src.name}.tmp")
            src.copyTo(tmp, overwrite = true)
            Files.move(tmp.toPath(), modsDir.resolve(src.name).toPath(), StandardCopyOption.ATOMIC_MOVE)
            logger.lifecycle("$name: deployed ${src.name} (${src.length() / 1_048_576} MB) -> $modsDir")
        }
    }
}

tasks.named("jar") { finalizedBy(deploy) }

tasks.named<ProcessResources>("processResources") {
    from(rootProject.tasks.named("bundleDashboard")) {
        into("assets/mindcraft-unleashed/dashboard")
    }
}
