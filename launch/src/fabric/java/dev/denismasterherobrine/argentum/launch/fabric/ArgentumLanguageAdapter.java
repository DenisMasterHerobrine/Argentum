package dev.denismasterherobrine.argentum.launch.fabric;

import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.LanguageAdapterException;
import net.fabricmc.loader.api.ModContainer;

// Not for a language: Fabric Loader creates these after it has found the mods and before it starts Mixin, the first moment a mod can run code.
public final class ArgentumLanguageAdapter implements LanguageAdapter {
    public ArgentumLanguageAdapter() {
        KnotStart.run();
    }

    @Override
    public <T> T create(ModContainer mod, String value, Class<T> type) throws LanguageAdapterException {
        return LanguageAdapter.getDefault().create(mod, value, type);
    }
}
