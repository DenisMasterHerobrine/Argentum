package dev.denismasterherobrine.argentum.fabric;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import net.fabricmc.api.ModInitializer;

public final class ArgentumFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        LaunchBridge.mark("mod.argentum.initialize");
        LogUtils.getLogger().info("Argentum initialized (launch component {})", LaunchBridge.present() ? "present" : "absent");
    }
}
