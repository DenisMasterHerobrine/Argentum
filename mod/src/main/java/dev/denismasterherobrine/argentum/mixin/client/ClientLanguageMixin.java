package dev.denismasterherobrine.argentum.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.denismasterherobrine.argentum.client.LanguageFiles;
import java.io.InputStream;
import java.util.List;
import java.util.function.BiConsumer;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientLanguage.class)
public abstract class ClientLanguageMixin {
    // NeoForge's language files can also hold components.
    private static final String APPEND = /*? if neoforge {*/ "appendFrom(Ljava/lang/String;Ljava/util/List;Ljava/util/Map;Ljava/util/Map;)V" /*?} else {*/ /*"appendFrom" *//*?}*/;

    @Inject(method = "loadFrom", at = @At("HEAD"), require = 0)
    private static void argentum$begin(ResourceManager manager, List<String> languages, boolean rightToLeft, CallbackInfoReturnable<ClientLanguage> cir) {
        LanguageFiles.begin(manager, languages);
    }

    @Inject(method = "loadFrom", at = @At("RETURN"), require = 0)
    private static void argentum$end(ResourceManager manager, List<String> languages, boolean rightToLeft, CallbackInfoReturnable<ClientLanguage> cir) {
        LanguageFiles.end();
    }

    @WrapOperation(method = "loadFrom", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/resources/ResourceManager;getResourceStack(Lnet/minecraft/resources/ResourceLocation;)Ljava/util/List;"), require = 0)
    private static List<Resource> argentum$foundBefore(ResourceManager manager, ResourceLocation location, Operation<List<Resource>> original) {
        List<Resource> stack = LanguageFiles.stack(location);
        return stack != null ? stack : original.call(manager, location);
    }

    @WrapOperation(method = APPEND, at = @At(value = "INVOKE", target = "Lnet/minecraft/server/packs/resources/Resource;open()Ljava/io/InputStream;"), require = 0)
    private static InputStream argentum$openedElsewhere(Resource resource, Operation<InputStream> original) {
        return LanguageFiles.ahead(resource) ? InputStream.nullInputStream() : original.call(resource);
    }

    @WrapOperation(method = APPEND, at = @At(value = "INVOKE",
            target = /*? if neoforge {*/ "Lnet/minecraft/locale/Language;loadFromJson(Ljava/io/InputStream;Ljava/util/function/BiConsumer;Ljava/util/function/BiConsumer;)V" /*?} else {*/ /*"Lnet/minecraft/locale/Language;loadFromJson(Ljava/io/InputStream;Ljava/util/function/BiConsumer;)V" *//*?}*/), require = 0)
    //? if neoforge {
    private static void argentum$parsedElsewhere(InputStream in, BiConsumer<String, String> strings, BiConsumer<String, Component> components,
                                                 Operation<Void> original, @Local Resource resource) {
        if (!LanguageFiles.replay(resource, strings, components)) {
            original.call(in, strings, components);
        }
    }
    //?} else {
    /*private static void argentum$parsedElsewhere(InputStream in, BiConsumer<String, String> strings, Operation<Void> original, @Local Resource resource) {
        if (!LanguageFiles.replay(resource, strings, (key, component) -> {})) {
            original.call(in, strings);
        }
    }
    *///?}
}
