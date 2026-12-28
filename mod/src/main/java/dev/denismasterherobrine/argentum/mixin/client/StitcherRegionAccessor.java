package dev.denismasterherobrine.argentum.mixin.client;

import java.util.List;
import net.minecraft.client.renderer.texture.Stitcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Stitcher.Region.class)
public interface StitcherRegionAccessor {
    @Accessor("width")
    int argentum$width();

    @Accessor("height")
    int argentum$height();

    // Null until the slot is divided.
    @Accessor("subSlots")
    List<Stitcher.Region<?>> argentum$parts();
}
