package org.mindcraftce.mindcraftUnleashed.client.compat

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.HolderLookup
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.block.entity.SignBlockEntity
import net.minecraft.world.level.block.entity.SignText
import net.minecraft.world.level.levelgen.WorldDimensions
import net.minecraft.world.level.levelgen.presets.WorldPresets

fun Minecraft.currentScreen(): Screen? = screen

fun Minecraft.showScreen(screen: Screen?) = setScreen(screen)

fun Minecraft.isHudHidden(): Boolean = options.hideGui

fun Minecraft.mainTarget(): RenderTarget = mainRenderTarget

val KEYBOARD_INPUT: InputConstants.Type = InputConstants.Type.KEYSYM

// front then back
fun SignBlockEntity.sideTexts(): List<SignText> = listOf(getText(true), getText(false))

@Suppress("UNUSED_PARAMETER")
fun LocalPlayer.swingMainHand(attack: Boolean = false) = swing(InteractionHand.MAIN_HAND)

fun flatWorldDimensions(registries: HolderLookup.Provider): WorldDimensions =
    WorldPresets.createFlatWorldDimensions(registries)
