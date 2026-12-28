package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.ZipPackIndex;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(FilePackResources.class)
public abstract class FilePackResourcesMixin {
    @Unique
    private volatile ZipPackIndex argentum$index;

    //? if >=1.20.2 {
    @Shadow
    private String addPrefix(String path) {
        throw new AssertionError();
    }
    //?} else {
    /*// Packs had no overlays yet.
    @Unique
    private String addPrefix(String path) {
        return path;
    }
    *///?}

    @WrapOperation(method = "listResources", at = @At(value = "INVOKE", target = "Ljava/util/zip/ZipFile;entries()Ljava/util/Enumeration;"))
    private Enumeration<? extends ZipEntry> argentum$entriesOfNamespace(ZipFile zip, Operation<Enumeration<? extends ZipEntry>> original,
                                                                       PackType type, String namespace, String path, PackResources.ResourceOutput output) {
        return argentum$indexFor(zip).entriesUnder(this.addPrefix(type.getDirectory() + "/" + namespace + "/"));
    }

    @WrapOperation(method = "getResource(Ljava/lang/String;)Lnet/minecraft/server/packs/resources/IoSupplier;",
            at = @At(value = "INVOKE", target = "Ljava/util/zip/ZipFile;getEntry(Ljava/lang/String;)Ljava/util/zip/ZipEntry;"), require = 0)
    private ZipEntry argentum$absentFromIndex(ZipFile zip, String name, Operation<ZipEntry> original) {
        ZipPackIndex index = this.argentum$index;
        if (index != null && index.isFor(zip) && !Boolean.getBoolean("argentum.test.noZip") && index.absent(name)) {
            if (dev.denismasterherobrine.argentum.LaunchBridge.feature("verify", false) && original.call(zip, name) != null) {
                com.mojang.logging.LogUtils.getLogger().error("VERIFY MISMATCH: {} is in {} although its index has no such entry", name, zip.getName());
            }
            return null;
        }
        return original.call(zip, name);
    }

    @Unique
    private ZipPackIndex argentum$indexFor(ZipFile zip) {
        ZipPackIndex index = this.argentum$index;
        if (index == null || !index.isFor(zip)) {
            synchronized (this) {
                index = this.argentum$index;
                if (index == null || !index.isFor(zip)) {
                    ZipPackIndex built = ZipPackIndex.build(zip);
                    this.argentum$index = index = built;
                    built.listed.then(() -> argentum$forget(built));
                }
            }
        }
        return index;
    }

    @Unique
    private synchronized void argentum$forget(ZipPackIndex index) {
        if (this.argentum$index == index) {
            this.argentum$index = null;
        }
    }
}
