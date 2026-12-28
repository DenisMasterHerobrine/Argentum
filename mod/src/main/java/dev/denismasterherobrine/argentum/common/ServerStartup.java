package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import net.minecraft.server.MinecraftServer;

public final class ServerStartup {
    private ServerStartup() {}

    public static void started(MinecraftServer server) {
        if (server.isDedicatedServer()) {
            LaunchBridge.finish("server.started");
            if (LaunchBridge.EXIT_WHEN_LOADED) {
                LogUtils.getLogger().info("argentum.exitWhenLoaded set: stopping the server");
                server.halt(false);
            }
        }
    }
}
