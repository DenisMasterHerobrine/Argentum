package dev.denismasterherobrine.argentum.mixin.client;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.client.AtlasSlots;
import java.util.List;
import net.minecraft.client.renderer.texture.Stitcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Mixin(Stitcher.class)
public abstract class StitcherMixin<T extends Stitcher.Entry> {
    @Shadow
    @Final
    private int mipLevel;
    @Shadow
    @Final
    private List<Object> texturesToBeStitched;
    @Shadow
    @Final
    private List<Stitcher.Region<T>> storage;
    @Shadow
    @Final
    private int maxWidth;
    @Shadow
    @Final
    private int maxHeight;
    //? if >=1.21.11 {
    /*@Shadow
    @Final
    private int padding;
    *///?}

    @Unique
    private AtlasSlots argentum$slots;

    @WrapMethod(method = "stitch")
    private void argentum$stitch(Operation<Void> original) {
        argentum$slots = AtlasSlots.forNextAtlas();
        long start = System.nanoTime();
        original.call();
        argentum$slots = null;
        AtlasSlots.stitched(texturesToBeStitched.size(), System.nanoTime() - start);
        if (AtlasSlots.verifying()) {
            //? if >=1.21.11 {
            /*Stitcher<T> vanilla = new Stitcher<>(maxWidth, maxHeight, mipLevel, 1 + Integer.numberOfTrailingZeros(padding >> mipLevel));
            *///?} else {
            Stitcher<T> vanilla = new Stitcher<>(maxWidth, maxHeight, mipLevel);
            //?}
            ((StitcherMixin<?>) (Object) vanilla).texturesToBeStitched.addAll(texturesToBeStitched);
            AtlasSlots.compare((Stitcher<?>) (Object) this, vanilla);
        }
    }

    @WrapOperation(method = "addToStorage", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/texture/Stitcher$Region;add(Lnet/minecraft/client/renderer/texture/Stitcher$Holder;)Z"))
    private boolean argentum$goOnAfterTheLastSprite(Stitcher.Region<T> slot, @Coerce Object sprite, Operation<Boolean> original) {
        AtlasSlots slots = argentum$slots;
        return slots == null ? original.call(slot, sprite) : slots.place(storage, sprite, region -> original.call(region, sprite));
    }
}
