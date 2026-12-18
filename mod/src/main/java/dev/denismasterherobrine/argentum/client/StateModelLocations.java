package dev.denismasterherobrine.argentum.client;

import dev.denismasterherobrine.argentum.common.ParallelWork;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.IdMapper;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

public final class StateModelLocations {
    private static volatile ModelResourceLocation[] current;
    private static final AtomicInteger HITS = new AtomicInteger();

    private StateModelLocations() {}

    public static int begin() {
        IdMapper<BlockState> ids = Block.BLOCK_STATE_REGISTRY;
        ModelResourceLocation[] table = new ModelResourceLocation[ids.size()];
        List<Block> blocks = new ArrayList<>(BuiltInRegistries.BLOCK.size());
        BuiltInRegistries.BLOCK.forEach(blocks::add);
        AtomicInteger filled = new AtomicInteger();
        ParallelWork.runCollectingFailures(blocks, block -> {
            ResourceLocation id = block.builtInRegistryHolder().key().location();
            int count = 0;
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                int slot = ids.getId(state);
                if (slot >= 0 && slot < table.length) {
                    table[slot] = BlockModelShaper.stateToModelLocation(id, state);
                    count++;
                }
            }
            filled.addAndGet(count);
        }, "Block state model location");
        HITS.set(0);
        current = table;
        return filled.get();
    }

    public static int end() {
        current = null;
        return HITS.get();
    }

    private static ModelResourceLocation find(BlockState state) {
        ModelResourceLocation[] table = current;
        if (table == null) {
            return null;
        }
        int slot = Block.BLOCK_STATE_REGISTRY.getId(state);
        return slot >= 0 && slot < table.length ? table[slot] : null;
    }

    public static ModelResourceLocation lookup(ResourceLocation id, BlockState state) {
        ModelResourceLocation location = find(state);
        if (location == null || !location.id().equals(id)) {
            return null;
        }
        HITS.incrementAndGet();
        return location;
    }

    public static ModelResourceLocation lookup(BlockState state) {
        ModelResourceLocation location = find(state);
        if (location != null) {
            HITS.incrementAndGet();
        }
        return location;
    }
}
