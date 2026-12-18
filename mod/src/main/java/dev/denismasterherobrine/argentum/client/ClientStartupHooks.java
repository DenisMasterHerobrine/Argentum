package dev.denismasterherobrine.argentum.client;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.Argentum;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.SetupOrder;
import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

public final class ClientStartupHooks {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean loadedSeen;

    private ClientStartupHooks() {}

    public static void register(IEventBus modBus) {
        modBus.addListener(ClientStartupHooks::onClientSetup);
        NeoForge.EVENT_BUS.addListener(ClientStartupHooks::onClientTick);
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        LaunchBridge.mark("mod.argentum.clientSetup");
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        if (loadedSeen) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.getOverlay() != null || mc.screen == null) {
            return;
        }
        loadedSeen = true;
        SetupOrder.startupOver();
        String screen = mc.screen.getClass().getSimpleName();
        LaunchBridge.finish("client.loaded (" + screen + ")");
        if (Argentum.EXIT_WHEN_LOADED) {
            LOGGER.info("argentum.exitWhenLoaded set: stopping the client after {}", screen);
            mc.stop();
        }
    }
}
