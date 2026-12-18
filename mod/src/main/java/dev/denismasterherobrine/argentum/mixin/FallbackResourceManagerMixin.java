package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.NamespaceIndex;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.FallbackResourceManager;
import net.minecraft.server.packs.resources.IoSupplier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(FallbackResourceManager.class)
public abstract class FallbackResourceManagerMixin {
    @Unique
    private static final int ASKED_OFTEN = 256;

    @Shadow
    @Final
    public List<?> fallbacks;
    @Shadow
    @Final
    private PackType type;
    @Shadow
    @Final
    private String namespace;
    @Unique
    private volatile NamespaceIndex argentum$index;
    @Unique
    private volatile int argentum$indexed;
    @Unique
    private int argentum$asked;

    @WrapOperation(method = "getResource", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/PackResources;getResource(Lnet/minecraft/server/packs/PackType;Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/server/packs/resources/IoSupplier;"))
    private IoSupplier<InputStream> argentum$certainlyAbsent(PackResources pack, PackType type, ResourceLocation location, Operation<IoSupplier<InputStream>> original) {
        NamespaceIndex index = argentum$index();
        // The index only covers this manager's namespace.
        if (index != null && index.absent(pack, location.getPath()) && location.getNamespace().equals(this.namespace)) {
            if (LaunchBridge.feature("verify", false) && original.call(pack, type, location) != null) {
                com.mojang.logging.LogUtils.getLogger().error("VERIFY MISMATCH: {} is in {} although its index has no such file", location, pack.packId());
                return original.call(pack, type, location);
            }
            return null;
        }
        return original.call(pack, type, location);
    }

    @Unique
    private NamespaceIndex argentum$index() {
        int packs = this.fallbacks.size();
        if (this.argentum$indexed == packs) {
            return this.argentum$index;
        }
        if (packs < 8 || ++this.argentum$asked < ASKED_OFTEN * packs) {
            return null;
        }
        List<PackResources> all = new ArrayList<>(packs);
        for (Object entry : this.fallbacks) {
            all.add(((PackEntryAccessor) entry).argentum$resources());
        }
        NamespaceIndex made = NamespaceIndex.of(all, this.type, this.namespace);
        this.argentum$index = made;
        this.argentum$indexed = packs;
        return made;
    }
}
