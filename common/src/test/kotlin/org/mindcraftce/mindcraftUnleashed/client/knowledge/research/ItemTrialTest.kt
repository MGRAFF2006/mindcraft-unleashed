package org.mindcraftce.mindcraftUnleashed.client.knowledge.research

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.knowledge.QuickResearch

class ItemTrialTest {
    private val still = ItemTrial.Snapshot(mapOf("m:wand" to 1), Vec3(0.0, 64.0, 0.0), 20f, 20, emptySet(), null, emptyMap(),
        mapOf("0,0,0" to "minecraft:stone"), false)

    @Test
    fun unchangedSnapshotReportsNothingVisible() {
        assertEquals("nothing visible happens", ItemTrial.describe("m:wand", still, still, emptyList()))
    }

    @Test
    fun reportsAllSnapshotChangesInFixedOrder() {
        val after = still.copy(
            inventory = mapOf("m:charged_wand" to 1), pos = Vec3(0.0, 64.0, 8.0), effects = setOf("minecraft:speed"),
            screen = "menu m:wand_menu", entities = mapOf("minecraft:lightning_bolt" to 1),
            blocks = mapOf("0,0,0" to "minecraft:stone", "0,1,0" to "m:glow[lit=true]"), cooldown = true)
        assertEquals("opens menu m:wand_menu; turns into m:charged_wand x1; goes on cooldown; moves the player 8 blocks; " +
            "gives the effect minecraft:speed; spawns minecraft:lightning_bolt x1; changes 1 block(s): air -> m:glow[lit=true] at 0,1,0; " +
            "says \"Not linked to a network\"",
            ItemTrial.describe("m:wand", still, after, listOf("Not linked to a network", "Not linked to a network")))
    }

    @Test
    fun reportsConsumedItemsFoodGain() {
        assertEquals("is used up (1); feeds (+4)", ItemTrial.describe("m:wand", still, still.copy(inventory = emptyMap(), food = 24), emptyList()))
        assertEquals("gives m:dust x2", ItemTrial.describe("m:wand", still, still.copy(inventory = mapOf("m:wand" to 1, "m:dust" to 2)), emptyList()))
    }

    open class Base {
        open fun use() {}
    }

    class Wand : Base() {
        override fun use() {}
        fun useOn() {}
    }

    @Test
    fun infersItemActionsFromDeclaredMethods() {
        assertEquals(listOf("right-click in the air", "right-click on a block"), QuickResearch.actions(Wand::class.java))
    }
}
