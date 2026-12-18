package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class CrossShapeTemplates {
    private static final Map<List<Float>, VoxelShape[]> TEMPLATES = new ConcurrentHashMap<>();
    private static final ThreadLocal<VoxelShape[]> EXPECTED = new ThreadLocal<>();
    private static final AtomicInteger REUSED = new AtomicInteger();
    private static final AtomicInteger MISMATCHES = new AtomicInteger();

    private CrossShapeTemplates() {}

    public static VoxelShape[] get(float a, float b, float c, float d, float e) {
        VoxelShape[] template = TEMPLATES.get(List.of(a, b, c, d, e));
        if (template == null) {
            return null;
        }
        if (LaunchBridge.feature("verify", false)) {
            EXPECTED.set(template);
            return null;
        }
        if (REUSED.incrementAndGet() == 1) {
            LaunchBridge.mark("compat.cross_shapes reused (first fence or pane with the same dimensions)");
        }
        return template.clone();
    }

    public static void remember(float a, float b, float c, float d, float e, VoxelShape[] built) {
        VoxelShape[] expected = EXPECTED.get();
        if (expected != null) {
            EXPECTED.remove();
            boolean same = built != null && built.length == expected.length;
            for (int i = 0; same && i < built.length; i++) {
                same = built[i].toAabbs().equals(expected[i].toAabbs());
            }
            if (!same && MISMATCHES.incrementAndGet() <= 5) {
                LogUtils.getLogger().error("VERIFY MISMATCH: fence shapes from the template differ from vanilla's for {}", List.of(a, b, c, d, e));
            }
        }
        if (built != null && built.length == 16 && !Arrays.asList(built).contains(null)) {
            TEMPLATES.putIfAbsent(List.of(a, b, c, d, e), built.clone());
        }
    }
}
