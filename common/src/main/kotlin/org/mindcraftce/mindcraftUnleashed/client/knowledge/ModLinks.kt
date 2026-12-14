package org.mindcraftce.mindcraftUnleashed.client.knowledge

import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

object ModLinks {
    const val MENU = "net.minecraft.world.inventory.AbstractContainerMenu"
    const val SCREEN = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen"
    const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"

    data class Holder(
        val name: String,
        val screens: List<String>,
        val syncsData: Boolean,
        val getters: List<String>,
        val fields: List<String>,
    )

    fun menus(index: CodeIndex): List<Holder> {
        val menus = index.classes.keys.filter { it != MENU && index.isA(it, MENU) }
        val screens = index.classes.values.filter { index.isA(it.name, SCREEN) }
        return menus.sorted().map { m ->
            val desc = "L" + m.replace('.', '/') + ";"
            val forMenu = screens.filter { s -> s.methods.any { it.name == "<init>" && Type.getArgumentTypes(it.desc).firstOrNull()?.descriptor == desc } }
            val chain = listOf(m) + index.supers(m) { null }.filter { index.get(it) != null }
            val syncs = chain.mapNotNull(index::get).any { c -> c.methods.any { mm -> mm.calls.any { it.name == "addDataSlot" || it.name == "addDataSlots" } } }
            Holder(m, forMenu.map { it.name }, syncs, getters(index, chain), fields(index, m))
        }
    }

    fun blockEntities(index: CodeIndex): List<Holder> =
        index.classes.keys.filter { it != BLOCK_ENTITY && index.isA(it, BLOCK_ENTITY) }
            .sorted().map { b ->
                val chain = listOf(b) + index.supers(b) { null }.filter { index.get(it) != null }
                Holder(b, emptyList(), false, getters(index, chain), fields(index, b))
            }

    private fun getters(index: CodeIndex, chain: List<String>): List<String> = chain.mapNotNull(index::get).flatMap { c ->
        c.methods.filter { m ->
            m.access and Opcodes.ACC_PUBLIC != 0 && m.access and Opcodes.ACC_STATIC == 0 && m.name != "<init>" &&
                Type.getArgumentTypes(m.desc).isEmpty() && Type.getReturnType(m.desc) != Type.VOID_TYPE
        }.map { CodeIndex.methodSig(it) }
    }.distinct()

    private fun fields(index: CodeIndex, name: String): List<String> =
        index.get(name)?.fields?.filter { it.access and Opcodes.ACC_STATIC == 0 }?.map { "${it.name}: ${CodeIndex.typeName(it.desc)}" }.orEmpty()

    fun registryClasses(namespace: String): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        fun <T : Any> scan(kind: String, registry: Registry<T>) {
            for (id in registry.keySet()) {
                if (id.namespace != namespace) continue
                val v = registry.getOptional(id).orElse(null) ?: continue
                out.getOrPut(v.javaClass.name) { mutableListOf() } += "$kind $id"
            }
        }
        runCatching { scan("block", BuiltInRegistries.BLOCK) }
        runCatching { scan("item", BuiltInRegistries.ITEM) }
        return out
    }

    fun menuTypes(namespace: String): List<String> = BuiltInRegistries.MENU.keySet().filter { it.namespace == namespace }.map { it.toString() }.sorted()
}
