package org.mindcraftce.mindcraftUnleashed.client.scripting

import org.mindcraftce.mindcraftUnleashed.client.knowledge.ClassInfo
import org.mindcraftce.mindcraftUnleashed.client.knowledge.CodeIndex
import org.mindcraftce.mindcraftUnleashed.client.knowledge.MemberCheck
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModCode
import org.objectweb.asm.Type
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import org.mindcraftce.mindcraftUnleashed.core.packs.PackApproval

class BotLayerGuard(private val modId: String, private val approval: PackApproval?) : HostGuard {

    override fun check(member: Executable) {
        val owner = member.declaringClass.name
        val name = if (member is Constructor<*>) "<init>" else member.name
        val desc = when (member) {
            is Method -> Type.getMethodDescriptor(member)
            is Constructor<*> -> Type.getConstructorDescriptor(member)
        }
        val allow = approval?.allow.orEmpty()
        val deny = approval?.deny.orEmpty()
        val verdict = if (allow.isEmpty() && deny.isEmpty()) {
            verdicts.getOrPut("$owner.$name$desc") { MemberCheck.check(owner, name, desc, ::lookup) }
        } else {
            MemberCheck.check(owner, name, desc, ::lookup, allow, deny)
        }
        if (!verdict.allowed) {
            throw SecurityException(
                "pack $modId${ModPack.AUTO_SUFFIX} may not call $owner.$name: ${verdict.reason} (member check; the user can allow \"$owner#$name\" in pack-trust.json)"
            )
        }
    }

    override fun <T> run(block: () -> T): T = PacketWatch.readOnly("$modId${ModPack.AUTO_SUFFIX}", block)

    private fun lookup(name: String): ClassInfo? {
        ModCode.index(modId)?.get(name)?.let { return it }
        val cached = outside.getOrPut(name) {
            val bytes = BotLayerGuard::class.java.classLoader
                .getResourceAsStream(name.replace('.', '/') + ".class")
                ?.use { it.readBytes() }
            bytes?.let { runCatching { CodeIndex.read(it, Path.of(""), "") }.getOrNull() } ?: MISSING
        }
        return cached.takeIf { it !== MISSING }
    }

    companion object {
        private val verdicts = ConcurrentHashMap<String, MemberCheck.Verdict>()
        private val outside = ConcurrentHashMap<String, ClassInfo>()
        private val MISSING = ClassInfo("", null, emptyList(), 0, null, emptyList(), emptyList(), Path.of(""), "")

        fun clearCaches() {
            verdicts.clear()
            outside.clear()
        }
    }
}
