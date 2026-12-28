package dev.denismasterherobrine.argentum.mixin.client.compat;

import dev.denismasterherobrine.argentum.client.compat.SharedModelWork;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Set;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = {
        "org.embeddedt.modernfix.neoforge.dynresources.ModelLocationBuilder",
        "org.embeddedt.modernfix.forge.dynresources.ModelLocationBuilder" // since 5.29
}, remap = false)
public abstract class ModernFixLocationBuilderMixin {
    @Unique
    private static volatile MethodHandle argentum$generate;

    @Inject(method = "generateForBlock(Ljava/util/Set;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/resources/ResourceLocation;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void argentum$generateOncePerReload(Set<ModelResourceLocation> out, Block block, ResourceLocation id, CallbackInfo ci) {
        if (SharedModelWork.generating()) {
            return;
        }
        ModelResourceLocation[] known = SharedModelWork.modernFixLocations(block);
        if (known == null) {
            try {
                SharedModelWork.precomputeModernFixLocations(this.getClass(), argentum$generate());
            } catch (Throwable t) {
                // generated one block at a time below, as before
            }
            known = SharedModelWork.modernFixLocations(block);
        }
        if (known == null) {
            ObjectLinkedOpenHashSet<ModelResourceLocation> generated = new ObjectLinkedOpenHashSet<>();
            SharedModelWork.generating(true);
            try {
                MethodHandle generate = argentum$generate();
                generate.invoke((Object) this, (Set<ModelResourceLocation>) generated, block, id);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            } finally {
                SharedModelWork.generating(false);
            }
            known = generated.toArray(new ModelResourceLocation[0]);
            SharedModelWork.rememberModernFixLocations(block, known);
        }
        for (ModelResourceLocation location : known) {
            out.add(location);
        }
        ci.cancel();
    }

    @Unique
    private MethodHandle argentum$generate() throws ReflectiveOperationException {
        MethodHandle generate = argentum$generate;
        if (generate == null) {
            generate = MethodHandles.publicLookup().findVirtual(this.getClass(), "generateForBlock",
                    MethodType.methodType(void.class, Set.class, Block.class, ResourceLocation.class));
            argentum$generate = generate;
        }
        return generate;
    }
}
