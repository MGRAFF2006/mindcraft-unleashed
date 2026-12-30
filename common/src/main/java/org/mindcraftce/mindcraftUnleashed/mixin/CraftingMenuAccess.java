package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// The client copy has no location. Check the integrated server's open table before any clicks.
@Mixin(CraftingMenu.class)
public interface CraftingMenuAccess {
    @Accessor("access")
    ContainerLevelAccess mindcraftUnleashed$tableAccess();
}
