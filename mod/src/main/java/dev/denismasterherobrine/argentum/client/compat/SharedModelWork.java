package dev.denismasterherobrine.argentum.client.compat;

import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.world.level.block.Block;

public final class SharedModelWork {
    private static final Map<Block, ModelResourceLocation[]> MODERNFIX_LOCATIONS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> GENERATING = new ThreadLocal<>();
    private static volatile Set<ModelResourceLocation> puzzlesTopLevel;
    private static volatile int puzzlesReused;
    private static volatile int modernFixReused;

    private SharedModelWork() {}

    public static boolean enabled() {
        return LaunchBridge.feature("shared_mod_model_work", true);
    }

    public static ModelResourceLocation[] modernFixLocations(Block block) {
        ModelResourceLocation[] known = MODERNFIX_LOCATIONS.get(block);
        if (known != null && modernFixReused++ == 0) {
            LaunchBridge.mark("compat.modernfix.model_locations reused");
        }
        return known;
    }

    public static void rememberModernFixLocations(Block block, ModelResourceLocation[] locations) {
        MODERNFIX_LOCATIONS.put(block, locations);
    }

    public static void startAhead() {
        if (!enabled() || !dev.denismasterherobrine.argentum.common.OtherMods.modernFixDynamicResources()) {
            return;
        }
        aheadOfReload = true;
        Thread t = new Thread(() -> {
            try {
                Class<?> builder = modernFixLocationBuilder();
                precomputeModernFixLocations(builder, java.lang.invoke.MethodHandles.publicLookup().findVirtual(builder, "generateForBlock",
                        java.lang.invoke.MethodType.methodType(void.class, Set.class, Block.class, net.minecraft.resources.ResourceLocation.class)));
                collectRegistryLocations();
            } catch (Throwable e) {
                com.mojang.logging.LogUtils.getLogger().debug("ModernFix's model locations are generated when asked for", e);
            }
        }, "argentum-model-locations");
        t.setDaemon(true);
        t.start();
    }

    private static Class<?> modernFixLocationBuilder() throws ClassNotFoundException {
        String since529 = "org.embeddedt.modernfix.forge.dynresources.ModelLocationBuilder";
        String name = dev.denismasterherobrine.argentum.common.OtherMods.modernFixHas(since529) ? since529
                : "org.embeddedt.modernfix.neoforge.dynresources.ModelLocationBuilder";
        return Class.forName(name, true, SharedModelWork.class.getClassLoader());
    }

    private static volatile boolean modernFixPrecomputed;
    private static volatile boolean aheadOfReload;

    public static void precomputeModernFixLocations(Class<?> builderClass, java.lang.invoke.MethodHandle generate) {
        if (modernFixPrecomputed) {
            return;
        }
        synchronized (SharedModelWork.class) {
            if (modernFixPrecomputed) {
                return;
            }
            long start = System.nanoTime();
            java.util.List<Map.Entry<net.minecraft.resources.ResourceKey<Block>, Block>> blocks =
                    new java.util.ArrayList<>(net.minecraft.core.registries.BuiltInRegistries.BLOCK.entrySet());
            ThreadLocal<Object> builders = ThreadLocal.withInitial(() -> {
                try {
                    return builderClass.getDeclaredConstructor().newInstance();
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            });
            java.util.List<Map.Entry<net.minecraft.resources.ResourceKey<Block>, Block>> failed =
                    dev.denismasterherobrine.argentum.common.ParallelWork.runCollectingFailures(blocks, entry -> {
                        it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<ModelResourceLocation> out = new it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<>();
                        generating(true);
                        try {
                            generate.invoke(builders.get(), (Set<ModelResourceLocation>) out, entry.getValue(), entry.getKey().location());
                        } catch (RuntimeException | Error e) {
                            throw e;
                        } catch (Throwable t) {
                            throw new IllegalStateException(t);
                        } finally {
                            generating(false);
                        }
                        MODERNFIX_LOCATIONS.put(entry.getValue(), out.toArray(new ModelResourceLocation[0]));
                    }, "ModernFix model locations");
            for (Map.Entry<net.minecraft.resources.ResourceKey<Block>, Block> entry : failed) {
                MODERNFIX_LOCATIONS.remove(entry.getValue());
            }
            modernFixPrecomputed = true;
            LaunchBridge.mark(String.format(java.util.Locale.ROOT, "compat.modernfix.model_locations generated on all cores (%d blocks, %d left to ModernFix, %d ms)",
                    blocks.size(), failed.size(), (System.nanoTime() - start) / 1_000_000L));
        }
    }

    public static boolean generating() {
        return GENERATING.get() != null;
    }

    public static void generating(boolean on) {
        if (on) {
            GENERATING.set(Boolean.TRUE);
        } else {
            GENERATING.remove();
        }
    }

    public static Set<ModelResourceLocation> puzzlesTopLevel() {
        Set<ModelResourceLocation> set = puzzlesTopLevel;
        if (set != null && puzzlesReused++ == 0) {
            LaunchBridge.mark("compat.puzzleslib.top_level_locations reused");
        }
        return set;
    }

    public static void rememberPuzzlesTopLevel(Set<ModelResourceLocation> set) {
        puzzlesTopLevel = set;
    }

    private record RegistryLocations(it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<ModelResourceLocation> locations, Set<String> namespaces) {}

    private static volatile RegistryLocations registryLocations;

    private static void collectRegistryLocations() {
        if (!dev.denismasterherobrine.argentum.common.OtherMods.modernFixModelLocationsKnown()) {
            return;
        }
        long start = System.nanoTime();
        int states = 0;
        for (ModelResourceLocation[] locations : MODERNFIX_LOCATIONS.values()) {
            states += locations.length;
        }
        it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<ModelResourceLocation> all =
                new it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<>(states + net.minecraft.core.registries.BuiltInRegistries.ITEM.size());
        Set<String> namespaces = new java.util.HashSet<>();
        for (Map.Entry<net.minecraft.resources.ResourceKey<Block>, Block> entry : net.minecraft.core.registries.BuiltInRegistries.BLOCK.entrySet()) {
            ModelResourceLocation[] known = MODERNFIX_LOCATIONS.get(entry.getValue());
            if (known == null) {
                return;
            }
            for (ModelResourceLocation location : known) {
                all.add(location);
            }
            namespaces.add(entry.getKey().location().getNamespace());
        }
        for (net.minecraft.resources.ResourceLocation item : net.minecraft.core.registries.BuiltInRegistries.ITEM.keySet()) {
            all.add(new ModelResourceLocation(item, "inventory"));
            namespaces.add(item.getNamespace());
        }
        registryLocations = new RegistryLocations(all, Set.copyOf(namespaces));
        LaunchBridge.mark(String.format(java.util.Locale.ROOT, "compat.modernfix.registry_locations collected ahead (%d locations, %d ms)",
                all.size(), (System.nanoTime() - start) / 1_000_000L));
    }
    private static final ThreadLocal<Boolean> STARTED_FROM_KNOWN = new ThreadLocal<>();

    public static it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<ModelResourceLocation> registryLocations(Set<String> namespaces) {
        RegistryLocations known = registryLocations;
        STARTED_FROM_KNOWN.remove();
        if (known == null) {
            return null;
        }
        if (LaunchBridge.feature("verify", false)) {
            verifyLocations();
        }
        namespaces.addAll(known.namespaces());
        STARTED_FROM_KNOWN.set(Boolean.TRUE);
        LaunchBridge.mark("compat.modernfix.registry_locations copied (" + known.locations().size() + " locations)");
        return known.locations().clone();
    }

    private static boolean verified;

    private static synchronized void verifyLocations() {
        if (verified) {
            return;
        }
        verified = true;
        try {
            Class<?> builderClass = modernFixLocationBuilder();
            java.lang.invoke.MethodHandle generate = java.lang.invoke.MethodHandles.publicLookup().findVirtual(builderClass, "generateForBlock",
                    java.lang.invoke.MethodType.methodType(void.class, Set.class, Block.class, net.minecraft.resources.ResourceLocation.class));
            Object builder = builderClass.getDeclaredConstructor().newInstance();
            int wrong = 0;
            for (Map.Entry<net.minecraft.resources.ResourceKey<Block>, Block> entry : net.minecraft.core.registries.BuiltInRegistries.BLOCK.entrySet()) {
                it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<ModelResourceLocation> out = new it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<>();
                generating(true);
                try {
                    generate.invoke(builder, (Set<ModelResourceLocation>) out, entry.getValue(), entry.getKey().location());
                } finally {
                    generating(false);
                }
                if (!java.util.Arrays.equals(out.toArray(), MODERNFIX_LOCATIONS.get(entry.getValue()))) {
                    wrong++;
                }
            }
            if (wrong > 0) {
                com.mojang.logging.LogUtils.getLogger().error("VERIFY MISMATCH: the model locations of {} blocks are not those ModernFix generates", wrong);
            } else {
                com.mojang.logging.LogUtils.getLogger().info("VERIFY: the model locations of {} blocks are those ModernFix generates", MODERNFIX_LOCATIONS.size());
            }
        } catch (Throwable t) {
            com.mojang.logging.LogUtils.getLogger().error("VERIFY MISMATCH: ModernFix's model locations could not be compared", t);
        }
    }

    public static boolean startedFromKnownLocations() {
        boolean known = STARTED_FROM_KNOWN.get() != null;
        STARTED_FROM_KNOWN.remove();
        return known;
    }

    public static void rememberRegistryLocations(Set<ModelResourceLocation> locations, Set<String> namespaces) {
        if (enabled() && locations instanceof it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<ModelResourceLocation> set) {
            registryLocations = new RegistryLocations(set.clone(), Set.copyOf(namespaces));
        }
    }

    private record ItemModelFiles(net.minecraft.server.packs.resources.ResourceManager manager,
                                  Map<net.minecraft.resources.ResourceLocation, net.minecraft.server.packs.resources.Resource> files) {}

    private static volatile ItemModelFiles itemModelFiles;

    public static Map<net.minecraft.resources.ResourceLocation, net.minecraft.server.packs.resources.Resource> itemModelFiles(
            net.minecraft.resources.FileToIdConverter lister, net.minecraft.server.packs.resources.ResourceManager manager) {
        ItemModelFiles known = itemModelFiles;
        if (known != null && known.manager() == manager) {
            return known.files();
        }
        Map<net.minecraft.resources.ResourceLocation, net.minecraft.server.packs.resources.Resource> files = lister.listMatchingResources(manager);
        if (enabled()) {
            itemModelFiles = new ItemModelFiles(manager, files);
        }
        return files;
    }

    private static Boolean allStatesWanted;

    public static synchronized boolean locationsOfAllStatesWanted() {
        if (allStatesWanted == null) {
            boolean continuity = dev.denismasterherobrine.argentum.common.OtherMods.loaded("continuity");
            boolean replaced = SharedModelWork.class.getClassLoader()
                    .getResource("dev/denismasterherobrine/silicium/mixin/compat/continuity/ModelWrappingHandlerMixin.class") != null;
            allStatesWanted = continuity && !replaced;
        }
        return allStatesWanted;
    }

    public static void reloadStarts() {
        if (aheadOfReload && !Boolean.getBoolean("argentum.test.noAhead")) {
            aheadOfReload = false;
        } else {
            reloadApplied();
        }
    }

    public static void reloadApplied() {
        aheadOfReload = false;
        registryLocations = null;
        itemModelFiles = null;
        MODERNFIX_LOCATIONS.clear();
        modernFixPrecomputed = false;
        puzzlesTopLevel = null;
    }
}
