package dev.denismasterherobrine.argentum.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.client.renderer.texture.Stitcher$Holder")
public interface StitcherHolderAccessor {
    @Accessor("width")
    int argentum$width();

    @Accessor("height")
    int argentum$height();
}
