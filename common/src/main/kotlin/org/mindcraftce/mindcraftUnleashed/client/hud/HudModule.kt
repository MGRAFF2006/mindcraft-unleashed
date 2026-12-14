package org.mindcraftce.mindcraftUnleashed.client.hud

enum class Dock { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, TOP_CENTER }

// build() returns null to hide it this frame
interface HudModule {
    val dock: Dock
    fun build(p: Painter, s: HudState): Panel?
}
