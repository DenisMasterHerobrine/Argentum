package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.nio.file.FileVisitOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.server.packs.PathPackResources;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(PathPackResources.class)
public abstract class PathPackResourcesMixin implements dev.denismasterherobrine.argentum.common.NamespaceIndex.Indexed {
    @org.spongepowered.asm.mixin.Shadow
    @org.spongepowered.asm.mixin.Final
    private Path root;

    @Override
    public dev.denismasterherobrine.argentum.common.NamespaceIndex.Names argentum$names(String folder) {
        String[] names = ((Object) this).getClass() == PathPackResources.class ? LaunchBridge.packIndex(this.root) : null;
        if (names == null) {
            return null;
        }
        int from = java.util.Arrays.binarySearch(names, folder);
        from = from < 0 ? -from - 1 : from;
        int to = from;
        while (to < names.length && names[to].startsWith(folder)) {
            to++;
        }
        return new dev.denismasterherobrine.argentum.common.NamespaceIndex.Names(java.util.Arrays.asList(names).subList(from, to), folder.length());
    }

    @org.spongepowered.asm.mixin.injection.Inject(method = "getResource(Lnet/minecraft/server/packs/PackType;Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/server/packs/resources/IoSupplier;",
            at = @At("HEAD"), cancellable = true)
    private void argentum$absentFromIndex(net.minecraft.server.packs.PackType type, net.minecraft.resources.ResourceLocation location,
                                          org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.server.packs.resources.IoSupplier<java.io.InputStream>> cir) {
        if (LaunchBridge.packFileAbsent(this.root, type.getDirectory() + "/" + location.getNamespace() + "/" + location.getPath())) {
            if (LaunchBridge.feature("verify", false)) {
                Path dir = this.root.resolve(type.getDirectory()).resolve(location.getNamespace());
                if (PathPackResources.getResource(location, dir) != null) {
                    LaunchBridge.verifyPackFind(dir.resolve(location.getPath()), List.of(), List.of(dir.resolve(location.getPath())));
                    return;
                }
            }
            cir.setReturnValue(null);
        }
    }

    @org.spongepowered.asm.mixin.injection.Inject(method = "listResources(Lnet/minecraft/server/packs/PackType;Ljava/lang/String;Ljava/lang/String;Lnet/minecraft/server/packs/PackResources$ResourceOutput;)V",
            at = @At("HEAD"), cancellable = true)
    private void argentum$listFromIndex(net.minecraft.server.packs.PackType type, String namespace, String path,
                                        net.minecraft.server.packs.PackResources.ResourceOutput output,
                                        org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (dev.denismasterherobrine.argentum.common.PackListing.list(this.root, type, namespace, path, output)) {
            ci.cancel();
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private volatile java.util.Map<net.minecraft.server.packs.PackType, java.util.List<String>> argentum$namespaces;

    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "getNamespaces")
    private java.util.Set<String> argentum$namespacesOnce(net.minecraft.server.packs.PackType type, Operation<java.util.Set<String>> original) {
        java.util.Map<net.minecraft.server.packs.PackType, java.util.List<String>> known = this.argentum$namespaces;
        java.util.List<String> once = known == null ? null : known.get(type);
        if (once == null) {
            java.util.Set<String> namespaces = original.call(type);
            if (namespaces == null || LaunchBridge.packIndex(this.root) == null) {
                return namespaces;
            }
            java.util.Map<net.minecraft.server.packs.PackType, java.util.List<String>> more = new java.util.EnumMap<>(net.minecraft.server.packs.PackType.class);
            if (known != null) {
                more.putAll(known);
            }
            more.put(type, java.util.List.copyOf(namespaces));
            this.argentum$namespaces = more;
            return namespaces;
        }
        return new java.util.LinkedHashSet<>(once);
    }

    @WrapOperation(method = "listPath", at = @At(value = "INVOKE",
            target = "Ljava/nio/file/Files;find(Ljava/nio/file/Path;ILjava/util/function/BiPredicate;[Ljava/nio/file/FileVisitOption;)Ljava/util/stream/Stream;"))
    private static Stream<Path> argentum$indexedFind(Path start, int maxDepth, BiPredicate<Path, BasicFileAttributes> matcher, FileVisitOption[] options,
                                                     Operation<Stream<Path>> original) {
        if (maxDepth == Integer.MAX_VALUE && options.length == 0) {
            Stream<Path> indexed = LaunchBridge.indexedPackFind(start);
            if (indexed != null) {
                if (LaunchBridge.feature("verify", false)) {
                    List<Path> mine = indexed.collect(Collectors.toList());
                    List<Path> walked;
                    try (Stream<Path> theirs = original.call(start, maxDepth, matcher, options)) {
                        walked = theirs.collect(Collectors.toList());
                    } catch (Exception e) {
                        walked = List.of();
                    }
                    LaunchBridge.verifyPackFind(start, mine, walked);
                    return mine.stream();
                }
                return indexed;
            }
        }
        return original.call(start, maxDepth, matcher, options);
    }

    @WrapOperation(method = "returnFileIfExists", at = @At(value = "INVOKE",
            target = "Ljava/nio/file/Files;exists(Ljava/nio/file/Path;[Ljava/nio/file/LinkOption;)Z"))
    private static boolean argentum$indexedExists(Path path, java.nio.file.LinkOption[] options, Operation<Boolean> original) {
        if (options.length == 0 && LaunchBridge.packPathAbsent(path)) {
            if (LaunchBridge.feature("verify", false) && original.call(path, options)) {
                LaunchBridge.verifyPackFind(path, List.of(), List.of(path));
                return true;
            }
            return false;
        }
        return original.call(path, options);
    }
}
