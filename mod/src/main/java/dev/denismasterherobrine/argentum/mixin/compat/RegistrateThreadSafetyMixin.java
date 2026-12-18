package dev.denismasterherobrine.argentum.mixin.compat;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.denismasterherobrine.argentum.common.RegistrateSafety;
import net.minecraft.resources.ResourceKey;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.tterrag.registrate.AbstractRegistrate", remap = false)
public abstract class RegistrateThreadSafetyMixin {
    @Unique
    private final ThreadLocal<String> argentum$name = new ThreadLocal<>();
    @Unique
    private final ThreadLocal<ResourceKey<?>> argentum$tab = new ThreadLocal<>();

    @Inject(method = "<init>", at = @At("RETURN"), remap = false, require = 0)
    private void argentum$synchronize(CallbackInfo ci) {
        RegistrateSafety.synchronize(this);
    }

    @Inject(method = "object(Ljava/lang/String;)Lcom/tterrag/registrate/AbstractRegistrate;", at = @At("HEAD"), remap = false, require = 0)
    private void argentum$object(String name, CallbackInfoReturnable<?> cir) {
        argentum$name.set(name);
    }

    @Inject(method = "currentName()Ljava/lang/String;", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void argentum$currentName(CallbackInfoReturnable<String> cir) {
        String name = argentum$name.get();
        if (name != null) {
            cir.setReturnValue(name);
        }
    }

    @Inject(method = "defaultCreativeTab(Lnet/minecraft/resources/ResourceKey;)Lcom/tterrag/registrate/AbstractRegistrate;", at = @At("HEAD"),
            remap = false, require = 0)
    private void argentum$defaultTab(ResourceKey<?> tab, CallbackInfoReturnable<?> cir) {
        argentum$tab.set(tab);
    }

    @ModifyExpressionValue(method = "*", at = @At(value = "FIELD", target = "Lcom/tterrag/registrate/AbstractRegistrate;defaultCreativeModeTab:Lnet/minecraft/resources/ResourceKey;",
            opcode = Opcodes.GETFIELD), remap = false, require = 0)
    private ResourceKey<?> argentum$threadsTab(ResourceKey<?> field) {
        ResourceKey<?> own = argentum$tab.get();
        return own != null ? own : field;
    }
}
