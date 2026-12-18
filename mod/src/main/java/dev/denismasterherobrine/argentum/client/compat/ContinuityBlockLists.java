package dev.denismasterherobrine.argentum.client.compat;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

public final class ContinuityBlockLists {
    private static final class Scope {
        final Map<String, Block> blocks;
        final Map<String, Predicate<BlockState>> lists = new HashMap<>();
        final long start = System.nanoTime();
        int shared;
        int names;
        int left;

        Scope(Map<String, Block> blocks) {
            this.blocks = blocks;
        }
    }

    private static final ThreadLocal<Scope> SCOPE = new ThreadLocal<>();

    private ContinuityBlockLists() {}

    public static void begin() {
        if (Boolean.getBoolean("argentum.test.noLists")) {
            return;
        }
        Map<String, Block> blocks = new HashMap<>(BuiltInRegistries.BLOCK.size() * 2);
        for (ResourceLocation id : BuiltInRegistries.BLOCK.keySet()) {
            Block block = BuiltInRegistries.BLOCK.get(id);
            blocks.put(id.toString(), block);
            if (id.getNamespace().equals(ResourceLocation.DEFAULT_NAMESPACE)) {
                blocks.put(id.getPath(), block);
            }
        }
        SCOPE.set(new Scope(blocks));
    }

    public static void end() {
        Scope s = SCOPE.get();
        SCOPE.remove();
        if (s != null) {
            LaunchBridge.mark(String.format(java.util.Locale.ROOT, "compat.continuity.block_lists (%d lists of %d blocks, %d used again, %d left to Continuity; all rules %d ms)",
                    s.lists.size(), s.names, s.shared, s.left, (System.nanoTime() - s.start) / 1_000_000L));
        }
    }

    public static Predicate<BlockState> parse(String list) {
        Scope s = list == null ? null : SCOPE.get();
        if (s == null) {
            return null;
        }
        Predicate<BlockState> known = s.lists.get(list);
        if (known != null) {
            s.shared++;
            return known;
        }
        ReferenceOpenHashSet<Block> set = new ReferenceOpenHashSet<>();
        int names = 0;
        for (int i = 0, n = list.length(); i < n; ) {
            int end = list.indexOf(' ', i);
            if (end < 0) {
                end = n;
            }
            if (end > i) {
                Block block = s.blocks.get(list.substring(i, end));
                if (block == null) {
                    s.left++;
                    return null;
                }
                set.add(block);
                names++;
            }
            i = end + 1;
        }
        if (set.isEmpty()) {
            return null;
        }
        Predicate<BlockState> predicate;
        if (set.size() == 1) {
            Block only = set.iterator().next();
            predicate = state -> state.getBlock() == only;
        } else {
            set.trim();
            predicate = state -> set.contains(state.getBlock());
        }
        s.lists.put(list, predicate);
        s.names += names;
        return predicate;
    }

    public static void verify(String list, Predicate<BlockState> mine, Predicate<BlockState> theirs) {
        for (Block block : BuiltInRegistries.BLOCK) {
            if (mine.test(block.defaultBlockState()) != theirs.test(block.defaultBlockState())) {
                LogUtils.getLogger().error("VERIFY MISMATCH: Continuity's block list {}... differs for {}", list.substring(0, Math.min(60, list.length())), block);
                return;
            }
        }
    }
}
