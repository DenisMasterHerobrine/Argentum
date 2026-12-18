package dev.denismasterherobrine.argentum.mixin;

import net.minecraft.server.packs.PackResources;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.server.packs.resources.FallbackResourceManager$PackEntry")
public interface PackEntryAccessor {
    @Accessor("resources")
    PackResources argentum$resources();
}
