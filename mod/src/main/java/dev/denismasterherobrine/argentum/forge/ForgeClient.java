package dev.denismasterherobrine.argentum.forge;

import dev.denismasterherobrine.argentum.client.ClientStartupHooks;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;

final class ForgeClient {
    private ForgeClient() {}

    static void register() {
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) {
                ClientStartupHooks.tick();
            }
        });
    }
}
