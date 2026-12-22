package org.mindcraftce.mindcraftUnleashed.client.scripting

import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.Item
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import org.graalvm.polyglot.Value
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.platform.OperatorScreen
import java.lang.reflect.AccessibleObject
import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier

interface HostGuard {
    fun check(member: Executable)

    fun <T> run(block: () -> T): T = block()
}

// lets pack scripts reach approved mod classes, menus, screens and block entities
class HostBinding(private val prefixes: List<String>, private val packId: String, private val guard: HostGuard? = null) {
    private fun allowed(c: Class<*>): Boolean = prefixes.any { c.name.startsWith(it) }

    // getInstance() is @NullMarked in 26.x but it's null outside a running game
    private fun client(): Minecraft? = runCatching { Minecraft.getInstance() }.getOrNull()

    @ScriptAccessible
    fun screen(): Any? = client()?.currentScreen()?.takeUnless { it is OperatorScreen }?.let { Handle(it, this) }

    @ScriptAccessible
    fun menu(): Any? {
        val player = client()?.player ?: return null
        return player.containerMenu.takeIf { it !== player.inventoryMenu }?.let { Handle(it, this) }
    }

    // CHECK so the lookup never creates a block entity
    @ScriptAccessible
    fun blockEntity(x: Int, y: Int, z: Int): Any? {
        val level = client()?.level ?: return null
        val pos = BlockPos(x, y, z)
        if (!level.hasChunkAt(pos)) return null
        return level.getChunkAt(pos).getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK)?.let { Handle(it, this) }
    }

    @ScriptAccessible fun construct(className: String): Any? = constructWith(className, arrayOf())
    @ScriptAccessible fun construct(className: String, a: Value): Any? = constructWith(className, arrayOf(a))
    @ScriptAccessible fun construct(className: String, a: Value, b: Value): Any? = constructWith(className, arrayOf(a, b))
    @ScriptAccessible fun construct(className: String, a: Value, b: Value, c: Value): Any? = constructWith(className, arrayOf(a, b, c))

    // no varargs, graaljs scoped host access gets them wrong
    private fun constructWith(className: String, args: Array<Value>): Any? {
        if (prefixes.none { className.startsWith(it) }) denied("construct $className")
        val c = runCatching { Class.forName(className, true, Minecraft::class.java.classLoader) }
            .getOrElse { throw IllegalArgumentException("no class $className") }
        val ctor = pick(c.constructors.toList(), args)
            ?: throw IllegalArgumentException("no public constructor of $className takes (${args.joinToString { describe(it) }})")
        guard?.check(ctor)
        return wrap(guarded { ctor.newInstance(*convert(ctor, args)) })
    }

    class Handle internal constructor(internal val target: Any, private val bridge: HostBinding) {
        @ScriptAccessible
        fun get(name: String): Any? {
            val f = bridge.field(target.javaClass, name) ?: bridge.denied("field $name of ${target.javaClass.name}")
            return bridge.wrap(f.get(target))
        }

        @ScriptAccessible fun call(name: String): Any? = callWith(name, arrayOf())
        @ScriptAccessible fun call(name: String, a: Value): Any? = callWith(name, arrayOf(a))
        @ScriptAccessible fun call(name: String, a: Value, b: Value): Any? = callWith(name, arrayOf(a, b))
        @ScriptAccessible fun call(name: String, a: Value, b: Value, c: Value): Any? = callWith(name, arrayOf(a, b, c))
        @ScriptAccessible fun call(name: String, a: Value, b: Value, c: Value, d: Value): Any? = callWith(name, arrayOf(a, b, c, d))

        private fun callWith(name: String, args: Array<Value>): Any? {
            val candidates = bridge.methods(target.javaClass, name)
            if (candidates.isEmpty()) bridge.denied("method $name of ${target.javaClass.name}")
            val m = bridge.pick(candidates, args)
                ?: throw IllegalArgumentException("no $name(${args.joinToString { bridge.describe(it) }}) on ${target.javaClass.name}")
            bridge.guard?.check(m)
            return try {
                bridge.wrap(bridge.guarded { m.invoke(target, *bridge.convert(m, args)) })
            } catch (e: InvocationTargetException) {
                throw IllegalStateException("$name failed: ${e.targetException}")
            }
        }

        @ScriptAccessible
        fun items(): Any {
            val list = when (val t = target) {
                is Iterable<*> -> t.toList()
                is Map<*, *> -> t.values.toList()
                is Array<*> -> t.toList()
                else -> if (t.javaClass.isArray) {
                    (0 until ReflectArray.getLength(t)).map { ReflectArray.get(t, it) }
                } else {
                    throw IllegalArgumentException("${t.javaClass.name} is not a collection")
                }
            }
            return ScriptApi.guest(list.map { bridge.wrap(it) })
        }

        @ScriptAccessible
        fun str(): String = target.toString()

        @ScriptAccessible
        fun type(): String = target.javaClass.name

        @ScriptAccessible
        fun isA(className: String): Boolean =
            generateSequence<Class<*>>(target.javaClass) { it.superclass }.any { c -> c.name == className || c.interfaces.any { it.name == className } }
    }

    internal fun <T> guarded(block: () -> T): T = guard?.run(block) ?: block()

    internal fun denied(what: String): Nothing =
        throw SecurityException("pack $packId may not use $what (javaAccess: ${prefixes.ifEmpty { listOf("none") }.joinToString()})")

    internal fun wrap(v: Any?): Any? = when (v) {
        null, is String, is Boolean, is Int, is Long, is Double, is Float, is Short, is Byte -> v
        is Char -> v.toString()
        is Enum<*> -> v.name
        is Component -> v.string
        is Identifier -> v.toString()
        is Item -> BuiltInRegistries.ITEM.getKey(v).toString()
        is Block -> BuiltInRegistries.BLOCK.getKey(v).toString()
        else -> Handle(v, this)
    }

    internal fun field(c: Class<*>, name: String): Field? =
        generateSequence(c) { it.superclass }.filter { allowed(it) }
            .mapNotNull { k -> k.declaredFields.firstOrNull { it.name == name && !Modifier.isStatic(it.modifiers) } }
            .firstOrNull()?.also { open(it) }

    internal fun methods(c: Class<*>, name: String): List<Method> {
        val seen = HashSet<String>()
        val out = mutableListOf<Method>()
        val queue = ArrayDeque(listOf(c))
        val visited = HashSet<Class<*>>()
        while (queue.isNotEmpty()) {
            val k = queue.removeFirst()
            if (!visited.add(k)) continue
            if (allowed(k)) {
                for (m in k.declaredMethods) {
                    if (m.name != name || Modifier.isStatic(m.modifiers) || m.isSynthetic) continue
                    if (seen.add(m.parameterTypes.joinToString { it.name })) out += m.also { open(it) }
                }
            }
            k.superclass?.let { queue += it }
            queue += k.interfaces
        }
        return out
    }

    private fun open(m: AccessibleObject) {
        runCatching { m.isAccessible = true }
    }

    internal fun <E : Executable> pick(candidates: List<E>, args: Array<out Value>): E? =
        candidates.firstOrNull { e -> e.parameterCount == args.size && e.parameterTypes.indices.all { fits(e.parameterTypes[it], args[it]) } }

    private fun fits(t: Class<*>, v: Value): Boolean = when {
        v.isNull -> !t.isPrimitive
        v.isHostObject -> (v.asHostObject<Any>() as? Handle)?.let { box(t).isInstance(it.target) } == true
        v.isBoolean -> t == Boolean::class.javaPrimitiveType || t == Boolean::class.javaObjectType
        v.isString && t.isEnum -> t.enumConstants.any { (it as Enum<*>).name.equals(v.asString(), ignoreCase = true) }
        v.isString -> t == String::class.java || t == CharSequence::class.java || t == Any::class.java ||
            ((t == Char::class.javaPrimitiveType || t == Char::class.javaObjectType) && v.asString().length == 1)
        v.isNumber -> when (box(t)) {
            Int::class.javaObjectType -> v.fitsInInt()
            Long::class.javaObjectType -> v.fitsInLong()
            Short::class.javaObjectType -> v.fitsInShort()
            Byte::class.javaObjectType -> v.fitsInByte()
            Double::class.javaObjectType, Float::class.javaObjectType -> true
            else -> false
        }
        else -> false
    }

    internal fun convert(e: Executable, args: Array<out Value>): Array<Any?> = Array(args.size) { i ->
        val v = args[i]
        val t = box(e.parameterTypes[i])
        when {
            v.isNull -> null
            v.isHostObject -> (v.asHostObject<Any>() as Handle).target
            v.isBoolean -> v.asBoolean()
            v.isString && t.isEnum -> t.enumConstants.first { (it as Enum<*>).name.equals(v.asString(), ignoreCase = true) }
            v.isString -> if (t == Char::class.javaObjectType) v.asString()[0] else v.asString()
            t == Int::class.javaObjectType -> v.asInt()
            t == Long::class.javaObjectType -> v.asLong()
            t == Short::class.javaObjectType -> v.asShort()
            t == Byte::class.javaObjectType -> v.asByte()
            t == Float::class.javaObjectType -> v.asFloat()
            else -> v.asDouble()
        }
    }

    internal fun describe(v: Value): String = when {
        v.isNull -> "null"
        v.isHostObject -> (v.asHostObject<Any>() as? Handle)?.target?.javaClass?.simpleName ?: "?"
        v.isString -> "string"
        v.isNumber -> "number"
        v.isBoolean -> "boolean"
        else -> "object"
    }

    private fun box(t: Class<*>): Class<*> = if (!t.isPrimitive) t else when (t) {
        Int::class.javaPrimitiveType -> Int::class.javaObjectType
        Long::class.javaPrimitiveType -> Long::class.javaObjectType
        Boolean::class.javaPrimitiveType -> Boolean::class.javaObjectType
        Double::class.javaPrimitiveType -> Double::class.javaObjectType
        Float::class.javaPrimitiveType -> Float::class.javaObjectType
        Short::class.javaPrimitiveType -> Short::class.javaObjectType
        Byte::class.javaPrimitiveType -> Byte::class.javaObjectType
        Char::class.javaPrimitiveType -> Char::class.javaObjectType
        else -> t
    }
}
