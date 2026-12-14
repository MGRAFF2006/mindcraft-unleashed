plugins {
    java
}

// standalone graaljs jar for all loaders and mc versions
// loads as a fabric mod through fabric.mod.json and as a neoforge game library through FMLModType

val graalVersion = rootProject.property("graal_version") as String
base.archivesName.set("${rootProject.property("archives_base_name")}-scripting")
version = "${rootProject.property("mod_version")}+graal$graalVersion"

repositories { mavenCentral() }

// resolve graaljs jars directly, org.graalvm.polyglot:js is a pom-only aggregator
val graalBundle: Configuration = configurations.create("graalBundle")
dependencies {
    for (artifact in listOf("org.graalvm.polyglot:polyglot", "org.graalvm.js:js-language", "org.graalvm.truffle:truffle-runtime")) {
        graalBundle("$artifact:$graalVersion")
    }
    // bundled for ClassDecompiler, also registers META-INF/services plugins
    graalBundle("org.vineflower:vineflower:${rootProject.property("vineflower_version")}") { isTransitive = false }
}

val mergeGraalServices by tasks.registering {
    val graalJars = graalBundle.filter { it.extension == "jar" }
    val outDir = layout.buildDirectory.dir("graalServices")
    inputs.files(graalJars)
    outputs.dir(outDir)
    doLast {
        val merged = linkedMapOf<String, LinkedHashSet<String>>()
        graalJars.forEach { jar ->
            zipTree(jar).matching { include("META-INF/services/**") }.visit {
                if (!isDirectory) merged.getOrPut(relativePath.pathString) { LinkedHashSet() } +=
                    file.readLines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
            }
        }
        val root = outDir.get().asFile
        root.deleteRecursively()
        merged.forEach { (path, entries) ->
            root.resolve(path).apply {
                parentFile.mkdirs()
                writeText(entries.joinToString("\n", postfix = "\n"))
            }
        }
    }
}

tasks.processResources {
    val props = mapOf("version" to project.version, "graal" to graalVersion)
    inputs.properties(props)
    filesMatching("fabric.mod.json") { expand(props) }
}

// mod loaders ignore multi-release entries so flatten META-INF/versions classes up to java 25 into the root
// assumes no class shows up in more than one release dir in graalvm 25
val graalVersionedClass = Regex("^META-INF/versions/(\\d+)/")

tasks.named<Jar>("jar") {
    from(rootProject.file("LICENSE.txt")) { rename { "LICENSE_${archiveBaseName.get()}" } }
    manifest.attributes(
        "FMLModType" to "GAMELIBRARY",
        "Automatic-Module-Name" to "org.mindcraftce.mindcraftunleashed.scripting",
        "Implementation-Version" to graalVersion,
    )
    dependsOn(mergeGraalServices)
    val graalJars = provider { graalBundle.filter { it.extension == "jar" }.map { zipTree(it) } }
    from(graalJars) {
        include("META-INF/versions/**")
        exclude("**/module-info.class")
        includeEmptyDirs = false
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        eachFile {
            val release = graalVersionedClass.find(path)?.groupValues?.get(1)?.toInt()
            if (release == null || release > 25) exclude() else path = path.replace(graalVersionedClass, "")
        }
    }
    from(graalJars) {
        exclude("META-INF/services/**", "META-INF/versions/**", "META-INF/MANIFEST.MF", "META-INF/INDEX.LIST")
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "**/module-info.class")
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }
    from(mergeGraalServices)
}
