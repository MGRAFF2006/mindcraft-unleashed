package org.mindcraftce.mindcraftUnleashed.core.llm

data class LlmTuning(
    val promptCacheKey: String? = null,
    val loop: String? = null,
) {
    companion object {
        val NONE = LlmTuning()

        fun cacheKey(profile: String, loop: String): String =
            "mindcraft:${profile.replace(Regex("[^A-Za-z0-9_.-]"), "_")}:$loop".take(64)
    }
}
