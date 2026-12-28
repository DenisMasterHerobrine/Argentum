package dev.denismasterherobrine.argentum.mixin;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
//? if 1.21.4 || (fabric && 1.21.1)
/*import dev.denismasterherobrine.argentum.common.FabricModelLoading;*/
import dev.denismasterherobrine.argentum.common.OtherMods;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public final class ArgentumMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static Boolean ferriteCoreKnown;

    @Override
    public void onLoad(String mixinPackage) {}

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        boolean disabled = Boolean.getBoolean("argentum.disable");
        String name = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return switch (name) {
            case "FerriteCoreDeduplicatorMixin" -> !disabled && ferriteCoreKnown() && ferriteCoreLockFreeDedup();
            case "FerriteCoreBlockStateCacheMixin" -> ferriteCoreKnown() && !lazyBlockStateCaches()
                    && (LaunchBridge.feature("parallel_blockstate_cache", true) || LaunchBridge.feature("parallel_vanilla_block_caches", true));
            case "BlockCallbacksMixin" -> LaunchBridge.feature("parallel_blockstate_cache", true) && !lazyBlockStateCaches();
            case "BlocksMixin", "BootstrapMixin" -> LaunchBridge.feature("parallel_vanilla_block_caches", true) && !lazyBlockStateCaches();
            case "RebuildCacheMixin" -> LaunchBridge.feature("parallel_blockstate_cache", true) && !lazyBlockStateCaches();
            case "BlockBakeMixin" -> LaunchBridge.feature("parallel_blockstate_cache", true) && !lazyBlockStateCaches();
            case "BlockShapeAnswersMixin", "SupportTypeMixin", "ShapesMixin" -> LaunchBridge.feature("shared_shape_answers", true);
            case "FilePackResourcesMixin" -> LaunchBridge.feature("indexed_zip_packs", true);
            case "FallbackResourceManagerMixin", "PackEntryAccessor", "PathPackResourcesMixin" -> LaunchBridge.present() && LaunchBridge.feature("indexed_mod_packs", true);
            case "WallBlockShapesMixin", "CrossCollisionShapesMixin", "WallBlockStateShapesMixin", "CrossCollisionStateShapesMixin" -> LaunchBridge.feature("shared_block_shapes", true);
            case "ClientLanguageMixin" -> LaunchBridge.feature("parallel_language_files", true);
            case "SpriteLoaderMixin" -> LaunchBridge.feature("parallel_mip_levels", true);
            case "StitcherMixin", "StitcherRegionAccessor", "StitcherHolderAccessor" -> LaunchBridge.feature("fast_atlas_stitching", true);
            case "BootstrapThreadMixin" -> LaunchBridge.feature("boost_startup_threads", true);
            case "StateDefinitionMixin" -> LaunchBridge.feature("fast_state_definitions", true);
            case "AnnihilatorRuleSetMixin" -> LaunchBridge.feature("mod_runtime_fixes", true) && "1.0.3".equals(OtherMods.version("dominionannihilator"));
            case "BitSetDiscreteVoxelShapeMixin" -> LaunchBridge.feature("fast_shape_joins", true);
            case "FileToIdConverterMixin", "MultiPackResourceManagerMixin" -> LaunchBridge.feature("parallel_resource_listing", true);
            case "CommonModLoaderMixin", "ClientModLoaderMixin" -> !disabled;
            case "ModelBakeryAdditionalModelsMixin" -> !disabled && dynamicResources();
            case "FramedBlocksStateCacheMixin", "FramedBlocksWrappingMixin" -> LaunchBridge.feature("mod_runtime_fixes", true)
                    && String.valueOf(OtherMods.version("framedblocks")).startsWith("10.6.");
            case "ContinuityRulesMixin", "ContinuityBlockListsMixin", "ContinuityEmissivesMixin", "ContinuityAbsentMixin" ->
                    LaunchBridge.feature("mod_runtime_fixes", true) && String.valueOf(OtherMods.version("continuity")).startsWith("3.0.");
            case "JourneyMapFilesMixin" -> LaunchBridge.feature("skip_noop_mod_work", true)
                    && String.valueOf(OtherMods.version("journeymap")).contains("6.0.");
            case "SiliciumSharedSoundsMixin", "SoundManagerMixin" -> LaunchBridge.feature("mod_runtime_fixes", true)
                    && String.valueOf(OtherMods.version("silicium")).startsWith("1.3.") && OtherMods.loaded("extrasounds");
            case "ExtraSoundsCacheMixin" -> LaunchBridge.feature("mod_runtime_fixes", true)
                    && String.valueOf(OtherMods.version("extrasounds")).startsWith("1.5.");
            case "ModernFixBakeHelperMixin" -> LaunchBridge.feature("shared_mod_model_work", true) && dynamicResources()
                    && OtherMods.modernFixModelLocationsKnown() && OtherMods.modernFixHas(targetClassName);
            case "ModelBakeryMixin", "ModelBakerImplMixin", "BlockStateModelLoaderMixin", "ModelManagerMixin" -> !dynamicResources();
            case "ModelLocationsWindowMixin" -> dynamicResources();
            case "JarContentsPackResourcesMixin" -> LaunchBridge.feature("indexed_mod_packs", true);
            case "ModelBakingMixin", "ModelBakingTexturesMixin" -> !disabled && !dynamicResources();
            case "BlockModelShaperMixin" -> true;
            case "FabricModelLoadingDispatcherMixin" -> !disabled && !dynamicResources() /*? if 1.21.4 || (fabric && 1.21.1) {*/ /*&& FabricModelLoading.safe() *//*?}*/;
            case "MoreCullingListenersMixin" -> reloadHooks() && "1.0.10".equals(OtherMods.version("moreculling"))
                    && !lazyBlockStateCaches() && !dynamicResources();
            case "SophisticatedBackpacksShapesMixin" -> reloadHooks() && OtherMods.loaded("sophisticatedbackpacks") && !dynamicResources();
            case "ResourcefulLibHighlightsMixin" -> reloadHooks() && String.valueOf(OtherMods.version("resourcefullib")).startsWith("3.0.");
            case "FontManagerSharingMixin" -> loadingScreenFixes() && OtherMods.loaded("drippyloadingscreen");
            case "FancyMenuPreLoaderMixin" -> loadingScreenFixes() && String.valueOf(OtherMods.version("fancymenu")).startsWith("3.");
            case "DragonLibModelPassMixin" -> LaunchBridge.feature("skip_noop_mod_work", true)
                    && String.valueOf(OtherMods.version("dragonlib")).startsWith("1.21.1-beta-3.0.");
            case "TaczGunPackCopyMixin" -> LaunchBridge.feature("skip_noop_mod_work", true)
                    && String.valueOf(OtherMods.version("tacz")).startsWith("1.1.");
            case "TaczCubesGsonMixin", "TaczParallelParseMixin" -> LaunchBridge.feature("mod_runtime_fixes", true)
                    && String.valueOf(OtherMods.version("tacz")).startsWith("1.1.");
            case "RegistrateThreadSafetyMixin" -> LaunchBridge.feature("thread_safe_registrate", true);
            case "CreateRegistrateThreadSafetyMixin" -> LaunchBridge.feature("thread_safe_registrate", true)
                    && String.valueOf(OtherMods.version("create")).startsWith("6.0.");
            case "BallistixCacheWarmUpMixin" -> LaunchBridge.feature("skip_noop_mod_work", true)
                    && String.valueOf(OtherMods.version("ballistix")).startsWith("1.1.");
            case "ClientMainMixin", "ServerMainMixin" -> LaunchBridge.feature("parallel_bootstrap_work", true);
            case "BlockStateIdMapPresizeMixin", "IdMapperAccessor", "ModelReloadEndMixin" -> !disabled;
            case "ReloadableResourceManagerMixin", "ProfiledReloadInstanceMixin", "ProfiledReloadInstanceStateAccessor" -> !disabled;
            case "MoreCullingLazyShapesMixin" -> LaunchBridge.feature("deferred_mod_work", true) && dynamicResources()
                    && ("1.0.9".equals(OtherMods.version("moreculling")) || "1.0.10".equals(OtherMods.version("moreculling")));
            case "ModernFixLocationBuilderMixin" -> LaunchBridge.feature("shared_mod_model_work", true) && dynamicResources()
                    && OtherMods.modernFixHas(targetClassName);
            case "PuzzlesLibTopLevelLocationsMixin" -> LaunchBridge.feature("shared_mod_model_work", true)
                    && String.valueOf(OtherMods.version("puzzleslib")).startsWith("21.1.");
            default -> true;
        };
    }

    private static boolean lazyBlockStateCaches() {
        boolean lazy = OtherMods.modernFixLazyBlockStateCaches();
        if (lazy) {
            logOnce("ModernFix computes block state caches on demand: Argentum leaves them (and MoreCulling's reload work) to it");
        }
        return lazy;
    }

    private static boolean dynamicResources() {
        boolean dynamic = OtherMods.modernFixDynamicResources();
        if (dynamic) {
            logOnce("ModernFix's dynamic resources are enabled: Argentum leaves model loading and baking to it");
        }
        return dynamic;
    }

    private static final Set<String> LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void logOnce(String message) {
        if (LOGGED.add(message)) {
            LOGGER.info(message);
        }
    }

    private static boolean loadingScreenFixes() {
        return LaunchBridge.feature("loading_screen_mod_fixes", true);
    }

    private static boolean reloadHooks() {
        return LaunchBridge.feature("parallel_mod_reload_hooks", true);
    }

    private static boolean ferriteCoreLockFreeDedup() {
        if (!Boolean.parseBoolean(System.getProperty("argentum.ferritecore_lockfree_dedup", "true"))) {
            LOGGER.info("FerriteCore lock-free quad deduplication disabled by system property");
            return false;
        }
        return true;
    }

    private static synchronized boolean ferriteCoreKnown() {
        if (ferriteCoreKnown == null) {
            ferriteCoreKnown = false;
            try {
                if (OtherMods.loaded("ferritecore")) {
                    if (OtherMods.majorVersion("ferritecore") == OtherMods.FERRITECORE) {
                        LOGGER.info("FerriteCore {} detected: applying Argentum's FerriteCore compatibility", OtherMods.version("ferritecore"));
                        ferriteCoreKnown = true;
                    } else {
                        LOGGER.warn("FerriteCore {} is not a tested version ({}.x); Argentum leaves it alone", OtherMods.version("ferritecore"), OtherMods.FERRITECORE);
                    }
                }
            } catch (Throwable t) {
                LOGGER.warn("Could not determine the FerriteCore version; Argentum leaves it alone", t);
            }
        }
        return ferriteCoreKnown;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
