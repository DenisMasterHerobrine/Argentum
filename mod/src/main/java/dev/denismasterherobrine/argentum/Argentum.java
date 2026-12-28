package dev.denismasterherobrine.argentum;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.client.ClientStartupHooks;
import dev.denismasterherobrine.argentum.common.ServerStartup;
//? if 1.21.1 {
import dev.denismasterherobrine.argentum.common.AnnihilatorCompat;
import dev.denismasterherobrine.argentum.common.ExtraSoundsCache;
import dev.denismasterherobrine.argentum.common.TaczGunPackCopy;
import net.minecraft.SharedConstants;
//?}
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
//? if <=1.21.4
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import org.slf4j.Logger;

@Mod(Argentum.MODID)
public class Argentum {
    public static final String MODID = "argentum";
    private static final Logger LOGGER = LogUtils.getLogger();

    public Argentum(IEventBus modBus, ModContainer container) {
        LaunchBridge.mark("mod.argentum.construct");
        //? if 1.21.1 {
        ExtraSoundsCache.start(SharedConstants.getCurrentVersion().getName());
        TaczGunPackCopy.start();
        AnnihilatorCompat.startLoadingCasts();
        //?}
        boolean client = /*? if >1.21.4 {*/ /*FMLEnvironment.getDist() *//*?} else {*/ FMLEnvironment.dist /*?}*/ == Dist.CLIENT;
        //? if <=1.21.4 {
        if (client) {
            container.registerConfig(ModConfig.Type.CLIENT, ArgentumConfig.CLIENT_SPEC);
        }
        //?}
        modBus.addListener(this::onCommonSetup);
        modBus.addListener(this::onLoadComplete);
        NeoForge.EVENT_BUS.addListener(this::onServerStarted);
        if (client) {
            ClientStartupHooks.register(modBus);
        }
        LOGGER.info("Argentum constructed (launch component {})", LaunchBridge.present() ? "present" : "absent");
    }

    private void onCommonSetup(FMLCommonSetupEvent event) {
        LaunchBridge.mark("mod.argentum.commonSetup");
    }

    private void onLoadComplete(FMLLoadCompleteEvent event) {
        LaunchBridge.mark("mod.argentum.loadComplete");
        //? if 1.21.1
        AnnihilatorCompat.saveCasts();
        if ("setup".equals(System.getProperty("argentum.exitWhenLoaded"))) {
            LaunchBridge.finish("setup.done");
            Thread exit = new Thread(() -> Runtime.getRuntime().halt(0), "argentum-exit");
            exit.start();
        }
    }

    private void onServerStarted(ServerStartedEvent event) {
        ServerStartup.started(event.getServer());
    }
}
