package org.mindcraftce.mindcraftUnleashed.client.knowledge

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readBytes
import kotlin.streams.asSequence

data class MemberRef(val owner: String, val name: String, val desc: String) {
    override fun toString() = "$owner.$name$desc"
}

data class FieldInfo(val name: String, val desc: String, val access: Int)

data class MethodInfo(
    val name: String,
    val desc: String,
    val access: Int,
    val calls: List<MemberRef>,
    val reads: List<MemberRef>,
    val writes: List<MemberRef>,
    val strings: List<String>,
)

data class ClassInfo(
    val name: String,
    val superName: String?,
    val interfaces: List<String>,
    val access: Int,
    val signature: String?,
    val fields: List<FieldInfo>,
    val methods: List<MethodInfo>,
    val root: Path,
    val path: String,
)

class CodeIndex(val modId: String, val version: String, val classes: Map<String, ClassInfo>) {

    fun get(name: String): ClassInfo? = classes[name]

    fun bytes(name: String): ByteArray? = classes[name]?.let { runCatching { it.root.resolve(it.path).readBytes() }.getOrNull() }

    fun withNested(name: String): List<ClassInfo> = classes.values.filter { it.name == name || it.name.startsWith("$name$") }

    fun supers(name: String, outside: (String) -> String? = ::superOutside): List<String> {
        val out = mutableListOf<String>()
        var cur: String? = classes[name]?.superName ?: outside(name)
        while (cur != null && cur != "java.lang.Object" && out.size < 32) {
            out += cur
            cur = classes[cur]?.superName ?: outside(cur)
        }
        return out
    }

    private val superCache = ConcurrentHashMap<String, List<String>>()

    fun isA(name: String, ancestor: String): Boolean =
        name == ancestor || ancestor in superCache.getOrPut(name) { supers(name) }

    fun search(query: String, limit: Int = 40): List<String> {
        val words = query.lowercase().split(Regex("[\\s.#:/]+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val hits = mutableListOf<Pair<Int, String>>()
        for (c in classes.values) {
            val simple = c.name.substringAfterLast('.')
            val cls = c.name.lowercase()
            if (words.all { it in cls }) hits += (if (words.all { it in simple.lowercase() }) 0 else 1) to "class ${c.name}"
            for (f in c.fields) if (words.all { it in "$cls.${f.name.lowercase()}" } && words.any { it in f.name.lowercase() })
                hits += 2 to "field ${c.name}.${f.name}: ${typeName(f.desc)}"
            for (m in c.methods) {
                if (m.name == "<clinit>") continue
                val key = "$cls.${m.name.lowercase()}"
                when {
                    words.all { it in key } && words.any { it in m.name.lowercase() } -> hits += 2 to "method ${c.name}.${methodSig(m)}"
                    m.strings.any { s -> words.all { it in s.lowercase() } } ->
                        hits += 3 to "method ${c.name}.${methodSig(m)} uses \"${m.strings.first { s -> words.all { it in s.lowercase() } }.take(80)}\""
                }
            }
        }
        return hits.sortedWith(compareBy({ it.first }, { it.second.length })).map { it.second }.distinct().take(limit)
    }

    fun callers(owner: String, member: String): List<String> = classes.values.flatMap { c ->
        c.methods.filter { m -> (m.calls + m.reads + m.writes).any { it.owner == owner && it.name == member } }
            .map { "${c.name}.${methodSig(it)}" }
    }

    fun signatures(): Map<String, List<String>> = classes.values.associate { c ->
        c.name to (c.fields.map { "${it.name}:${it.desc}" } + c.methods.map { it.name + it.desc }).sorted()
    }

    companion object {
        private const val MAX_STRINGS = 24

        fun build(modId: String, version: String, roots: List<Path>): CodeIndex {
            val pool = HashMap<String, String>()
            fun intern(s: String) = pool.getOrPut(s) { s }
            val classes = LinkedHashMap<String, ClassInfo>()
            for (root in roots) {
                val files = runCatching {
                    Files.walk(root).use { s -> s.asSequence().filter { it.toString().endsWith(".class") && Files.isRegularFile(it) }.toList() }
                }.getOrDefault(emptyList())
                for (file in files) {
                    val rel = root.relativize(file).invariantSeparatorsPathString
                    if (rel.startsWith("META-INF/") || rel.endsWith("module-info.class") || rel.endsWith("package-info.class")) continue
                    val info = runCatching { read(file.readBytes(), root, rel, ::intern) }.getOrNull() ?: continue
                    classes.putIfAbsent(info.name, info)
                }
            }
            return CodeIndex(modId, version, classes)
        }

        fun read(bytes: ByteArray, root: Path, path: String, intern: (String) -> String = { it }): ClassInfo {
            val reader = ClassReader(bytes)
            val fields = mutableListOf<FieldInfo>()
            val methods = mutableListOf<MethodInfo>()
            var name = ""
            var superName: String? = null
            var interfaces = emptyList<String>()
            var access = 0
            var signature: String? = null
            reader.accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visit(version: Int, acc: Int, n: String, sig: String?, sup: String?, ifs: Array<out String>?) {
                    name = dotted(n)
                    superName = sup?.let(::dotted)
                    access = acc
                    signature = sig
                    interfaces = ifs?.map(::dotted).orEmpty()
                }

                override fun visitField(acc: Int, n: String, desc: String, sig: String?, value: Any?): FieldVisitor? {
                    if (acc and Opcodes.ACC_SYNTHETIC == 0) fields += FieldInfo(intern(n), intern(desc), acc)
                    return null
                }

                override fun visitMethod(acc: Int, n: String, desc: String, sig: String?, ex: Array<out String>?): MethodVisitor? {
                    if (acc and Opcodes.ACC_SYNTHETIC != 0 && acc and Opcodes.ACC_BRIDGE != 0) return null
                    val calls = LinkedHashSet<MemberRef>()
                    val reads = LinkedHashSet<MemberRef>()
                    val writes = LinkedHashSet<MemberRef>()
                    val strings = LinkedHashSet<String>()
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitMethodInsn(op: Int, owner: String, mn: String, md: String, itf: Boolean) {
                            calls += MemberRef(intern(dotted(owner)), intern(mn), intern(md))
                        }

                        // record lambda and method ref targets from invokedynamic bootstrap args
                        override fun visitInvokeDynamicInsn(n: String, d: String, bsm: Handle, vararg bsmArgs: Any?) {
                            for (a in bsmArgs) if (a is Handle) calls += MemberRef(intern(dotted(a.owner)), intern(a.name), intern(a.desc))
                        }

                        override fun visitFieldInsn(op: Int, owner: String, fn: String, fd: String) {
                            val ref = MemberRef(intern(dotted(owner)), intern(fn), intern(fd))
                            if (op == Opcodes.PUTFIELD || op == Opcodes.PUTSTATIC) writes += ref else reads += ref
                        }

                        override fun visitLdcInsn(value: Any?) {
                            if (value is String && value.length in 2..200 && strings.size < MAX_STRINGS) strings += intern(value)
                        }

                        override fun visitEnd() {
                            methods += MethodInfo(intern(n), intern(desc), acc, calls.toList(), reads.toList(), writes.toList(), strings.toList())
                        }
                    }
                }
            }, ClassReader.SKIP_FRAMES or ClassReader.SKIP_DEBUG)
            return ClassInfo(name, superName, interfaces, access, signature, fields, methods, root, path)
        }

        fun dotted(internal: String) = internal.replace('/', '.')

        private fun superOutside(name: String): String? = runCatching {
            Class.forName(name, false, CodeIndex::class.java.classLoader).superclass?.name
        }.getOrNull()

        fun methodSig(m: MethodInfo): String = memberSig(m.name, m.desc)

        fun memberSig(name: String, desc: String, access: Int = 0): String {
            val args = Type.getArgumentTypes(desc).joinToString(", ") { typeName(it.descriptor) }
            val ret = typeName(Type.getReturnType(desc).descriptor)
            val mods = listOfNotNull("static".takeIf { Modifier.isStatic(access) }, "private".takeIf { Modifier.isPrivate(access) })
            return (if (mods.isEmpty()) "" else mods.joinToString(" ", postfix = " ")) +
                if (name == "<init>") "<init>($args)" else "$name($args): $ret"
        }

        fun typeName(desc: String): String {
            val t = Type.getType(desc)
            return when (t.sort) {
                Type.ARRAY -> typeName(t.elementType.descriptor) + "[]".repeat(t.dimensions)
                Type.OBJECT -> t.className.removePrefix("java.lang.").removePrefix("java.util.")
                else -> t.className
            }
        }
    }
}
