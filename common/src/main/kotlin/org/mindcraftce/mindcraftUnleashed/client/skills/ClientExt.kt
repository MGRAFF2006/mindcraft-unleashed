package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.client.Options
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.sqrt

val ItemStack.itemId: Identifier get() = BuiltInRegistries.ITEM.getKey(item)

// hotbar 0-8, main 9-35, armor 36-39, offhand 40
fun Inventory.nonEmptyStacks(): List<IndexedValue<ItemStack>> =
    (0 until getContainerSize()).mapNotNull { i -> getItem(i).takeUnless { it.isEmpty }?.let { IndexedValue(i, it) } }

// PlayerScreenHandler slot mapping: hotbar 36-44, main 9-35, armor 8..5 (feet..head), offhand 45
fun playerHandlerSlot(invIndex: Int): Int = when (invIndex) {
    in 0..8 -> invIndex + 36
    in 36..39 -> 44 - invIndex
    40 -> 45
    else -> invIndex
}

fun AbstractContainerMenu.findSlot(itemId: Identifier, range: IntRange): Int? =
    range.firstOrNull { i -> slots.getOrNull(i)?.item?.takeUnless { it.isEmpty }?.itemId == itemId }

fun yawToward(dx: Double, dz: Double): Float = Math.toDegrees(atan2(-dx, dz)).toFloat()

// main thread
fun LocalPlayer.aimAt(target: Vec3) {
    val dx = target.x - eyePosition.x
    val dy = target.y - eyePosition.y
    val dz = target.z - eyePosition.z
    yRot = yawToward(dx, dz)
    xRot = Math.toDegrees(-atan2(dy, sqrt(dx * dx + dz * dz))).toFloat()
}

fun Options.releaseMovementKeys() {
    for (key in listOf(keyUp, keyDown, keyLeft, keyRight, keySprint, keyJump)) key.isDown = false
}
