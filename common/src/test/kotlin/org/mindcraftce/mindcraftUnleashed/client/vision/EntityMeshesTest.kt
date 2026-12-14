package org.mindcraftce.mindcraftUnleashed.client.vision

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.core.Direction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EntityMeshesTest {

    private fun cube() = ModelPart.Cube(0, 0, 0f, 0f, 0f, 16f, 16f, 16f, 0f, 0f, 0f, false, 64f, 64f, Direction.entries.toSet())

    private fun part(vararg children: Pair<String, ModelPart>) = ModelPart(listOf(cube()), mapOf(*children))

    @Test
    fun hiddenPartsSkipSubtrees() {
        val arm = part().apply { x = 16f }
        val hidden = part("inner" to part()).apply { visible = false }
        val skipped = part("inner" to part()).apply { skipDraw = true }
        val root = part("arm" to arm, "hidden" to hidden, "skipped" to skipped)

        val mesh = MeshBuilder()
        appendVisibleCubes(root, PoseStack(), 0, mesh, HashMap())
        val built = mesh.build(15, 0)
        assertEquals(18, built.quadCount)

        val xs = (0 until built.quadCount * 4).map { built.pos[it * 3] }
        assertTrue(xs.all { it in -0.001f..2.001f } && xs.any { it > 1.999f }, "x range: ${xs.minOrNull()}..${xs.maxOrNull()}")
        for (q in 0 until built.quadCount) {
            val n = Math.sqrt((0..2).sumOf { (built.normal[q * 3 + it] * built.normal[q * 3 + it]).toDouble() })
            assertEquals(1.0, n, 1e-4)
        }
    }

    @Test
    fun poseStackTranslates() {
        val mesh = MeshBuilder()
        val pose = PoseStack().apply {
            translate(10f, 0f, 0f)
            scale(2f, 2f, 2f)
        }
        appendVisibleCubes(part(), pose, 0, mesh, HashMap())
        val xs = mesh.build(15, 0).pos.filterIndexed { i, _ -> i % 3 == 0 }
        assertEquals(10f, xs.minOrNull()!!, 1e-4f)
        assertEquals(12f, xs.maxOrNull()!!, 1e-4f)
    }
}
