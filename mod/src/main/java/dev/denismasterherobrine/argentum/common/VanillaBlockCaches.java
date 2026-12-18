package dev.denismasterherobrine.argentum.common;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

public final class VanillaBlockCaches {
    private static final int WARM_UP = 32;

    private record Call(BlockState state, Operation<Void> original) {}

    private static volatile Thread recorder;
    private static List<Block> blocks;
    private static Map<Block, List<Call>> calls;

    private VanillaBlockCaches() {}

    public static void begin() {
        if (!LaunchBridge.feature("parallel_vanilla_block_caches", true)) {
            return;
        }
        blocks = new ArrayList<>();
        calls = new IdentityHashMap<>();
        recorder = Thread.currentThread();
    }

    public static boolean record(BlockState state, Operation<Void> original) {
        if (recorder != Thread.currentThread()) {
            return false;
        }
        Block block = state.getBlock();
        List<Call> list = calls.get(block);
        if (list == null) {
            list = new ArrayList<>();
            calls.put(block, list);
            blocks.add(block);
        }
        list.add(new Call(state, original));
        return true;
    }

    public static void finish() {
        if (recorder != Thread.currentThread()) {
            return;
        }
        recorder = null;
        List<Block> recorded = blocks;
        Map<Block, List<Call>> byBlock = calls;
        blocks = null;
        calls = null;
        if (recorded.isEmpty()) {
            return;
        }
        Consumer<Block> init = block -> {
            for (Call call : byBlock.get(block)) {
                call.original().call(call.state());
            }
        };
        // The light block's caches initialise Items: must stay on this thread.
        try {
            MethodHandles.lookup().ensureInitialized(Items.class);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        if (!BlockStateCaches.initInParallel(recorded, init, WARM_UP, "blockstates.vanilla")) {
            recorded.forEach(init);
        }
    }
}
