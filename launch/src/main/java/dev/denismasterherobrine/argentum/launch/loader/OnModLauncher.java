package dev.denismasterherobrine.argentum.launch.loader;

import cpw.mods.modlauncher.api.IEnvironment;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;

// A loader on ModLauncher: what differs between NeoForge's and Forge's when ModLauncher calls Argentum's service.
public interface OnModLauncher {
    // For the cache key: a class of the loader, and the versions of the loader and the game.
    Class<?> loaderClass();

    String versions();

    // What the access transformers say about a class; 0 if that is not known.
    long accessTransformers(String internalName);

    // ModLauncher has just created the service.
    void serviceLoading();

    // The same, after the patches of the libraries; not when Argentum is switched off.
    void serviceLoaded();

    void initialized(LaunchConfig config, IEnvironment environment);

    // The mods are known, the game's module layer is not built yet.
    void scanned();
}
