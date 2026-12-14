package org.mindcraftce.mindcraftUnleashed.client.scripting

import org.graalvm.polyglot.Context
import org.graalvm.polyglot.HostAccess
import org.graalvm.polyglot.io.IOAccess

object ScriptSandbox {

    fun createContext(): Context = Context.newBuilder("js")
        .allowIO(IOAccess.NONE)
        .allowHostAccess(HostAccess.newBuilder(HostAccess.SCOPED)
            .allowPublicAccess(false)
            .allowAccessAnnotatedBy(ScriptAccessible::class.java)
            .build())
        .allowCreateThread(false)
        .allowNativeAccess(false)
        .option("js.strict", "true")
        .build()

    // static guard on top of the graaljs sandbox, word boundaries so evaluate doesn't match
    private val rejected = listOf(
        Regex("""\beval\s*\(""") to "eval() is not allowed",
        Regex("""\bFunction\s*\(""") to "the Function constructor is not allowed",
        Regex("""\bimport\s*\(""") to "dynamic import() is not allowed",
        Regex("""\brequire\s*\(""") to "require() is not allowed",
        Regex("""(^|\n)\s*import\s""") to "import statements are not allowed",
    )

    fun rejectionReason(code: String): String? =
        rejected.firstOrNull { it.first.containsMatchIn(code) }?.second
}

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER)
@Retention(AnnotationRetention.RUNTIME)
annotation class ScriptAccessible
