package dev.denismasterherobrine.argentum.forge;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ServerStartup;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod("argentum")
public final class ArgentumForge {
    public ArgentumForge() {
        LaunchBridge.mark("mod.argentum.construct");
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent event) -> ServerStartup.started(event.getServer()));
        if (FMLEnvironment.dist == Dist.CLIENT) {
            ForgeClient.register();
        }
        LogUtils.getLogger().info("Argentum constructed (launch component {})", LaunchBridge.present() ? "present" : "absent");
    }
}
