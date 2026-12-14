package org.mindcraftce.mindcraftUnleashed.client.platform

import java.util.Properties

// version, commit and branch generated at compile time
object BuildInfo {
    private val props: Properties by lazy {
        Properties().apply {
            BuildInfo::class.java.classLoader.getResourceAsStream("mindcraft-unleashed-build.properties")?.use(::load)
        }
    }
    val version: String get() = props.getProperty("version", "dev")
    val commit: String get() = props.getProperty("commit", "unknown")
    val branch: String get() = props.getProperty("branch", "")

    override fun toString(): String {
        val onBranch = if (branch.isNotEmpty() && branch != "HEAD") " on $branch" else ""
        return "$version ($commit$onBranch)"
    }
}
