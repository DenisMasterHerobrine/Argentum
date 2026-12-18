package dev.denismasterherobrine.argentum.client;

import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.common.ParallelWork;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;

public final class MipLevels {
    private static final int MIN_SPRITES = 256;

    private MipLevels() {}

    public static boolean onAllCores(Collection<TextureAtlasSprite> sprites, Consumer<TextureAtlasSprite> makeLevels) {
        if (sprites.size() < MIN_SPRITES || !LaunchBridge.feature("parallel_mip_levels", true)) {
            return false;
        }
        long start = System.nanoTime();
        Map<SpriteContents, List<TextureAtlasSprite>> byContents = new IdentityHashMap<>(sprites.size() * 2);
        for (TextureAtlasSprite sprite : sprites) {
            List<TextureAtlasSprite> one = byContents.get(sprite.contents());
            if (one == null) {
                byContents.put(sprite.contents(), List.of(sprite));
            } else {
                List<TextureAtlasSprite> more = new ArrayList<>(one);
                more.add(sprite);
                byContents.put(sprite.contents(), more);
            }
        }
        List<List<TextureAtlasSprite>> groups = new ArrayList<>(byContents.values());
        ParallelWork.pool().submit(() -> groups.parallelStream().forEach(g -> g.forEach(makeLevels))).join();
        if (sprites.size() > 10_000) {
            LaunchBridge.mark("textures.mip_levels on all cores (" + sprites.size() + " sprites, " + (System.nanoTime() - start) / 1_000_000L + " ms)");
        }
        return true;
    }
}
