package org.mindcraftce.mindcraftUnleashed.client.knowledge

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.scripting.hostfixture.Counter
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ModSourceTool
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes.*
import java.nio.file.Files
import java.nio.file.Path

class CodeIndexTest {
    @TempDir
    lateinit var dir: Path

    private val pkg = "com/example/fixturemod"
    private val menu = "$pkg/PressMenu"
    private val screen = "$pkg/client/PressScreen"
    private val be = "$pkg/PressBlockEntity"
    private val util = "$pkg/Energy"

    @AfterEach
    fun reset() {
        Library.overrideRoot = null
        ModCode.clear()
    }

    private fun write(name: String, sup: String, body: ClassWriter.() -> Unit): Path {
        val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
        cw.visit(V21, ACC_PUBLIC, name, null, sup, null)
        cw.body()
        cw.visitEnd()
        val file = dir.resolve("root/$name.class")
        Files.createDirectories(file.parent)
        Files.write(file, cw.toByteArray())
        return file
    }

    private fun ClassWriter.method(acc: Int, name: String, desc: String, code: MethodVisitor.() -> Unit) {
        val mv = visitMethod(acc, name, desc, null, null)
        mv.visitCode()
        mv.code()
        mv.visitMaxs(0, 0)
        mv.visitEnd()
    }

    private fun fixtures(): Path {
        write(menu, "net/minecraft/world/inventory/AbstractContainerMenu") {
            visitField(ACC_PRIVATE, "progress", "I", null, null).visitEnd()
            method(ACC_PUBLIC, "<init>", "()V") {
                visitVarInsn(ALOAD, 0)
                visitInsn(ACONST_NULL)
                visitInsn(ICONST_0)
                visitMethodInsn(
                    INVOKESPECIAL,
                    "net/minecraft/world/inventory/AbstractContainerMenu",
                    "<init>",
                    "(Lnet/minecraft/world/inventory/MenuType;I)V",
                    false,
                )
                visitVarInsn(ALOAD, 0)
                visitInsn(ACONST_NULL)
                visitMethodInsn(
                    INVOKEVIRTUAL,
                    menu,
                    "addDataSlots",
                    "(Lnet/minecraft/world/inventory/ContainerData;)V",
                    false,
                )
                visitInsn(RETURN)
            }
            method(ACC_PUBLIC, "getProgress", "()I") {
                visitVarInsn(ALOAD, 0)
                visitFieldInsn(GETFIELD, menu, "progress", "I")
                visitInsn(IRETURN)
            }
            method(ACC_PUBLIC, "setProgress", "(I)V") {
                visitVarInsn(ALOAD, 0)
                visitVarInsn(ILOAD, 1)
                visitFieldInsn(PUTFIELD, menu, "progress", "I")
                visitInsn(RETURN)
            }
        }
        write(screen, "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen") {
            method(
                ACC_PUBLIC,
                "<init>",
                "(L$menu;Lnet/minecraft/world/entity/player/Inventory;Lnet/minecraft/network/chat/Component;)V",
            ) {
                visitInsn(RETURN)
            }
        }
        write(be, "net/minecraft/world/level/block/entity/BlockEntity") {
            method(ACC_PUBLIC, "getStoredEnergy", "()J") {
                visitInsn(LCONST_0)
                visitInsn(LRETURN)
            }
        }
        write(util, "java/lang/Object") {
            method(ACC_PUBLIC or ACC_STATIC, "describe", "(J)Ljava/lang/String;") {
                visitLdcInsn("gui.fixturemod.energy_stored")
                visitMethodInsn(INVOKESTATIC, util, "format", "(J)Ljava/lang/String;", false)
                visitInsn(ARETURN)
            }
            method(ACC_PRIVATE or ACC_STATIC, "format", "(J)Ljava/lang/String;") {
                visitLdcInsn("x")
                visitInsn(ARETURN)
            }
        }
        return dir.resolve("root")
    }

    @Test
    fun readsClassesMembersAndReferences() {
        val index = CodeIndex.build("fixturemod", "1.0", listOf(fixtures()))
        assertEquals(4, index.classes.size)
        val m = index.get("com.example.fixturemod.PressMenu")!!
        assertEquals("net.minecraft.world.inventory.AbstractContainerMenu", m.superName)
        assertEquals(listOf("progress"), m.fields.map { it.name })
        val set = m.methods.first { it.name == "setProgress" }
        assertEquals(listOf("com.example.fixturemod.PressMenu.progress"), set.writes.map { "${it.owner}.${it.name}" })
        assertEquals(listOf("com.example.fixturemod.Energy.describe(long): String"), index.callers("com.example.fixturemod.Energy", "format"))
    }

    @Test
    fun searchFindsNamesAndUsedStrings() {
        val index = CodeIndex.build("fixturemod", "1.0", listOf(fixtures()))
        assertEquals("class com.example.fixturemod.PressMenu", index.search("pressmenu").first())
        assertTrue(index.search("getprogress").any { it.startsWith("method com.example.fixturemod.PressMenu.getProgress") })
        val byString = index.search("energy_stored")
        assertTrue(byString.single().contains("Energy.describe(long): String uses \"gui.fixturemod.energy_stored\""), byString.toString())
    }

    @Test
    fun linksMenusToScreensAndFindsBlockEntities() {
        val index = CodeIndex.build("fixturemod", "1.0", listOf(fixtures()))
        val menus = ModLinks.menus(index)
        assertEquals(1, menus.size)
        assertEquals(listOf("com.example.fixturemod.client.PressScreen"), menus[0].screens)
        assertTrue(menus[0].syncsData)
        assertEquals(listOf("getProgress(): int"), menus[0].getters)
        val bes = ModLinks.blockEntities(index)
        assertEquals(listOf("com.example.fixturemod.PressBlockEntity"), bes.map { it.name })
        assertEquals(listOf("getStoredEnergy(): long"), bes[0].getters)
    }

    @Test
    fun storesSignaturesAndDiffsVersions() {
        Library.overrideRoot = dir.resolve("library")
        val root = fixtures()
        val original = ModCode.source
        ModCode.source = { if (it == "fixturemod") "1.0" to listOf(root) else null }
        try {
            assertNotNull(ModCode.index("fixturemod"))
            ModCode.clear()
            Files.delete(root.resolve("$util.class"))
            write(menu, "net/minecraft/world/inventory/AbstractContainerMenu") {
                method(ACC_PUBLIC, "getProgress", "()J") {
                    visitInsn(LCONST_0)
                    visitInsn(LRETURN)
                }
            }
            ModCode.source = { if (it == "fixturemod") "1.1" to listOf(root) else null }
            val text = ModSourceTool.run(mapOf("action" to "diff", "mod" to "fixturemod"))
            assertTrue(text.startsWith("fixturemod 1.0 -> 1.1: 0 class(es) added, 1 removed, 1 changed"), text)
            assertTrue(text.contains("- com.example.fixturemod.Energy"), text)
            assertTrue(text.contains("- getProgress()I") && text.contains("+ getProgress()J"), text)
            assertEquals(listOf("1.0"), ModCode.storedVersions("fixturemod", "1.1"))
        } finally {
            ModCode.source = original
        }
    }

    @Test
    fun decompilesOneClassAndOneMethod() {
        Library.overrideRoot = dir.resolve("library")
        val rel = Counter::class.java.name.replace('.', '/') + ".class"
        val target = dir.resolve("jar/$rel")
        Files.createDirectories(target.parent)
        Counter::class.java.classLoader.getResourceAsStream(rel)!!.use { Files.copy(it, target) }
        val index = CodeIndex.build("fixturemod", "1.0", listOf(dir.resolve("jar")))
        assertTrue(ClassDecompiler.available)
        val source = ClassDecompiler.source(index, Counter::class.java.name)!!.getOrThrow()
        assertTrue(source.contains("class Counter"), source)
        val sum = ClassDecompiler.method(source, "sum")!!
        // vineflower's kotlin plugin decompiles kotlin classes back to kotlin
        assertTrue(
            (sum.contains("sum(a: Int, b: Long, c: Double)") || sum.contains("sum(int a, long b, double c)")) &&
                sum.trimEnd().endsWith("}"),
            sum,
        )
        assertFalse(sum.contains("names("), sum)
        assertTrue(Files.isRegularFile(Library.cache("fixturemod", "1.0").resolve("src/$rel".removeSuffix(".class") + ".java")))
        assertEquals(null, ClassDecompiler.source(index, "com.example.Missing"))
    }
}
