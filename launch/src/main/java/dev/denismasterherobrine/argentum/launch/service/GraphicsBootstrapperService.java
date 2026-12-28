package dev.denismasterherobrine.argentum.launch.service;

import dev.denismasterherobrine.argentum.launch.EarlyStart;
import dev.denismasterherobrine.argentum.launch.loader.GameVersions;
import net.neoforged.neoforgespi.earlywindow.GraphicsBootstrapper;

// FML asks for these before it does anything else with the mods.
public final class GraphicsBootstrapperService implements GraphicsBootstrapper {
    @Override
    public String name() {
        return "argentum";
    }

    @Override
    public void bootstrap(String[] arguments) {
        // FML 10 and later take the version out of the arguments.
        EarlyStart.begin(GameVersions.fromArguments(arguments));
    }
}
