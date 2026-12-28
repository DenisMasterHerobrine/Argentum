package dev.denismasterherobrine.argentum.client;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
//? if 1.21.1 && neoforge
import dev.denismasterherobrine.argentum.common.SetupOrder;
import net.minecraft.client.Minecraft;
//? if neoforge {
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
//?}
import org.slf4j.Logger;

public final class ClientStartupHooks {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean loadedSeen;

    private ClientStartupHooks() {}

    //? if neoforge {
    public static void register(IEventBus modBus) {
        modBus.addListener(ClientStartupHooks::onClientSetup);
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> tick());
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        LaunchBridge.mark("mod.argentum.clientSetup");
    }

    //?}

    // After every tick of the client.
    public static void tick() {
        if (loadedSeen) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        //? if >=26.2 {
        /*var screenNow = mc.gui.screen();
        var overlayNow = mc.gui.overlay();
        *///?} else {
        var screenNow = mc.screen;
        var overlayNow = mc.getOverlay();
        //?}
        if (overlayNow != null || screenNow == null) {
            return;
        }
        loadedSeen = true;
        //? if 1.21.1 && neoforge
        SetupOrder.startupOver();
        String screen = screenNow.getClass().getSimpleName();
        LaunchBridge.finish("client.loaded (" + screen + ")");
        if (LaunchBridge.EXIT_WHEN_LOADED) {
            LOGGER.info("argentum.exitWhenLoaded set: stopping the client after {}", screen);
            mc.stop();
        }
    }
}
