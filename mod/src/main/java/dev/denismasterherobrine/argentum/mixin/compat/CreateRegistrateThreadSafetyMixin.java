package dev.denismasterherobrine.argentum.mixin.compat;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.function.Function;
import net.neoforged.neoforge.registries.DeferredHolder;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.simibubi.create.foundation.data.CreateRegistrate", remap = false)
public abstract class CreateRegistrateThreadSafetyMixin {
    @Unique
    private final ThreadLocal<DeferredHolder<?, ?>> argentum$tab = new ThreadLocal<>();
    @Unique
    private final ThreadLocal<Function<?, ?>> argentum$tooltips = new ThreadLocal<>();

    @Inject(method = "setCreativeTab", at = @At("HEAD"), remap = false, require = 0)
    private void argentum$setTab(DeferredHolder<?, ?> tab, CallbackInfoReturnable<?> cir) {
        argentum$tab.set(tab);
    }

    @Inject(method = "setTooltipModifierFactory", at = @At("HEAD"), remap = false, require = 0)
    private void argentum$setTooltips(Function<?, ?> factory, CallbackInfoReturnable<?> cir) {
        argentum$tooltips.set(factory);
    }

    @ModifyExpressionValue(method = "*", at = @At(value = "FIELD", target = "Lcom/simibubi/create/foundation/data/CreateRegistrate;currentTab:Lnet/neoforged/neoforge/registries/DeferredHolder;",
            opcode = Opcodes.GETFIELD), remap = false, require = 0)
    private DeferredHolder<?, ?> argentum$threadsTab(DeferredHolder<?, ?> field) {
        DeferredHolder<?, ?> own = argentum$tab.get();
        return own != null ? own : field;
    }

    @ModifyExpressionValue(method = "*", at = @At(value = "FIELD", target = "Lcom/simibubi/create/foundation/data/CreateRegistrate;currentTooltipModifierFactory:Ljava/util/function/Function;",
            opcode = Opcodes.GETFIELD), remap = false, require = 0)
    private Function<?, ?> argentum$threadsTooltips(Function<?, ?> field) {
        Function<?, ?> own = argentum$tooltips.get();
        return own != null ? own : field;
    }
}
