package org.mindcraftce.mindcraftUnleashed.voice.plasmo;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

public class PlasmoEntry implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        if (FabricLoader.getInstance().isModLoaded("plasmovoice")) {
            PlasmoAddon.load();
        }
    }
}
