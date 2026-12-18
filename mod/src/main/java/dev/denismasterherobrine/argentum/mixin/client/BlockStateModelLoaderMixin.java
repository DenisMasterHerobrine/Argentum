package dev.denismasterherobrine.argentum.mixin.client;

import dev.denismasterherobrine.argentum.ArgentumConfig;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.client.ConcurrentObject2IntMap;
import dev.denismasterherobrine.argentum.client.ParallelBaking;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;
import net.minecraft.client.renderer.block.model.BlockModelDefinition;
import net.minecraft.client.resources.model.BlockStateModelLoader;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.core.DefaultedRegistry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockStateModelLoader.class)
public abstract class BlockStateModelLoaderMixin {
    @Shadow @Final @Mutable private Object2IntMap<BlockState> modelGroups;
    @Shadow @Final @Mutable private BiConsumer<ModelResourceLocation, UnbakedModel> discoveredModelOutput;

    @Shadow
    private void loadBlockStateDefinitions(ResourceLocation location, StateDefinition<Block, BlockState> definition) {
        throw new AssertionError();
    }

    @Unique
    private static final ThreadLocal<BlockModelDefinition.Context> ARGENTUM_CONTEXTS = ThreadLocal.withInitial(BlockModelDefinition.Context::new);

    @Unique
    private final AtomicInteger argentum$nextModelGroup = new AtomicInteger(1);

    @Inject(method = "<init>", at = @At("RETURN"))
    private void argentum$concurrentGroups(CallbackInfo ci) {
        this.modelGroups = new ConcurrentObject2IntMap<>(this.modelGroups);
    }

    @Unique
    private static final ThreadLocal<List<Object[]>> ARGENTUM_DISCOVERED = new ThreadLocal<>();

    @Redirect(method = "loadAllBlockStates", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/DefaultedRegistry;iterator()Ljava/util/Iterator;"))
    private Iterator<Block> argentum$loadBlocksInParallel(DefaultedRegistry<Block> registry) {
        if (!ArgentumConfig.parallelModelLoading()) {
            return registry.iterator();
        }
        List<Block> blocks = new ArrayList<>();
        registry.forEach(blocks::add);
        List<List<Object[]>> discovered = new ArrayList<>(blocks.size());
        for (int i = 0; i < blocks.size(); i++) {
            discovered.add(new ArrayList<>());
        }
        LaunchBridge.mark("models.blockstates.start (parallel, " + blocks.size() + " blocks)");
        BiConsumer<ModelResourceLocation, UnbakedModel> output = this.discoveredModelOutput;
        this.discoveredModelOutput = (location, model) -> {
            List<Object[]> sink = ARGENTUM_DISCOVERED.get();
            if (sink != null) {
                sink.add(new Object[] {location, model});
            } else {
                output.accept(location, model);
            }
        };
        try {
            ParallelBaking.run(IntStream.range(0, blocks.size()).boxed().toList(), i -> {
                Block block = blocks.get(i);
                ARGENTUM_DISCOVERED.set(discovered.get(i));
                try {
                    this.loadBlockStateDefinitions(block.builtInRegistryHolder().key().location(), block.getStateDefinition());
                } finally {
                    ARGENTUM_DISCOVERED.remove();
                }
            });
        } finally {
            this.discoveredModelOutput = output;
        }
        LaunchBridge.mark("models.blockstates.parsed");
        int registered = 0;
        for (List<Object[]> models : discovered) {
            for (Object[] model : models) {
                output.accept((ModelResourceLocation) model[0], (UnbakedModel) model[1]);
                registered++;
            }
        }
        LaunchBridge.mark("models.blockstates.end (" + registered + " state models registered)");
        return Collections.emptyIterator();
    }

    @Redirect(method = "loadBlockStateDefinitions", at = @At(value = "FIELD", target = "Lnet/minecraft/client/resources/model/BlockStateModelLoader;context:Lnet/minecraft/client/renderer/block/model/BlockModelDefinition$Context;", opcode = Opcodes.GETFIELD))
    private BlockModelDefinition.Context argentum$threadLocalContext(BlockStateModelLoader self) {
        return ARGENTUM_CONTEXTS.get();
    }

    @Redirect(method = "registerModelGroup", at = @At(value = "FIELD", target = "Lnet/minecraft/client/resources/model/BlockStateModelLoader;nextModelGroup:I", opcode = Opcodes.GETFIELD))
    private int argentum$atomicGroupId(BlockStateModelLoader self) {
        return this.argentum$nextModelGroup.getAndIncrement();
    }

    @Redirect(method = "registerModelGroup", at = @At(value = "FIELD", target = "Lnet/minecraft/client/resources/model/BlockStateModelLoader;nextModelGroup:I", opcode = Opcodes.PUTFIELD))
    private void argentum$skipGroupIdStore(BlockStateModelLoader self, int value) {
    }

    @Inject(method = "loadAllBlockStates", at = @At("RETURN"))
    private void argentum$unwrapGroups(CallbackInfo ci) {
        if (this.modelGroups instanceof ConcurrentObject2IntMap<BlockState> concurrent) {
            this.modelGroups = concurrent.toOpenHashMap();
        }
    }
}
