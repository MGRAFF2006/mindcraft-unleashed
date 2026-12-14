package org.mindcraftce.mindcraftUnleashed.client.compat

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.HolderLookup
import net.minecraft.core.component.DataComponents
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.component.SwingAnimation
import net.minecraft.world.level.block.entity.SignBlockEntity
import net.minecraft.world.level.block.entity.SignText
import net.minecraft.world.level.block.entity.SignTextSlot
import net.minecraft.world.level.levelgen.WorldDimensions
import net.minecraft.world.level.levelgen.presets.WorldPresets

fun Minecraft.currentScreen(): Screen? = gui.screen()

fun Minecraft.showScreen(screen: Screen?) = gui.setScreen(screen)

fun Minecraft.isHudHidden(): Boolean = gui.hud.isHidden

fun Minecraft.mainTarget(): RenderTarget = gameRenderer.mainRenderTarget()

val KEYBOARD_INPUT: InputConstants.Type = InputConstants.Type.KEYBOARD

fun SignBlockEntity.sideTexts(): List<SignText> = listOf(getText(SignTextSlot.FRONT), getText(SignTextSlot.BACK))

fun LocalPlayer.swingMainHand(attack: Boolean = false) {
    val animation = if (attack) DataComponents.ATTACK_ANIMATION else DataComponents.INTERACT_ANIMATION
    swing(InteractionHand.MAIN_HAND, mainHandItem.getOrDefault(animation, SwingAnimation.DEFAULT), false)
}

fun flatWorldDimensions(registries: HolderLookup.Provider): WorldDimensions =
    WorldPresets.createTestWorldDimensions(registries)
