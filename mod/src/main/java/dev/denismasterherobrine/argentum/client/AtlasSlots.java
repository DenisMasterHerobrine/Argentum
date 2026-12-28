package dev.denismasterherobrine.argentum.client;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.mixin.client.StitcherHolderAccessor;
import dev.denismasterherobrine.argentum.mixin.client.StitcherRegionAccessor;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.client.renderer.texture.Stitcher;

// Finds the slot vanilla would find for the next sprite of an atlas, without asking the slots that are full once more for every sprite.
public final class AtlasSlots {
    private static final boolean VERIFY = LaunchBridge.feature("verify", false);
    private static final ThreadLocal<Boolean> COMPARING = new ThreadLocal<>();
    private static final int MANY_SPRITES = 10_000;

    private StitcherRegionAccessor[] path = new StitcherRegionAccessor[64];
    private int[] nextPart = new int[64];
    private int depth;
    private int nextSlot;
    private int width = -1;
    private int height = -1;
    private Object noRoomFor;

    // Null while verify mode has vanilla do it.
    public static AtlasSlots forNextAtlas() {
        return COMPARING.get() == null ? new AtlasSlots() : null;
    }

    // Vanilla asks one slot of the atlas after the other; the first question is answered for all of them.
    public boolean place(List<? extends Stitcher.Region<?>> atlas, Object sprite, Predicate<Stitcher.Region<?>> add) {
        if (this.noRoomFor == sprite) {
            return false;
        }
        int width = ((StitcherHolderAccessor) sprite).argentum$width();
        int height = ((StitcherHolderAccessor) sprite).argentum$height();
        // A slot that had no room for this size never gets any: sprites of the same size go on where the last one was placed.
        if (width != this.width || height != this.height) {
            this.width = width;
            this.height = height;
            this.depth = 0;
            this.nextSlot = 0;
        }
        while (true) {
            Stitcher.Region<?> slot;
            if (this.depth > 0) {
                List<Stitcher.Region<?>> parts = this.path[this.depth - 1].argentum$parts();
                int part = this.nextPart[this.depth - 1]++;
                if (part >= parts.size()) {
                    this.depth--;
                    continue;
                }
                slot = parts.get(part);
            } else if (this.nextSlot < atlas.size()) {
                slot = atlas.get(this.nextSlot++);
            } else {
                this.noRoomFor = sprite;
                return false;
            }
            StitcherRegionAccessor region = (StitcherRegionAccessor) slot;
            if (width > region.argentum$width() || height > region.argentum$height()) {
                continue;
            }
            boolean divided = region.argentum$parts() != null;
            if (divided && (width != region.argentum$width() || height != region.argentum$height())) {
                this.enter(region, 0);
            } else if (add.test(slot)) {
                if (!divided && region.argentum$parts() != null) {
                    this.enter(region, 1);
                }
                return true;
            }
        }
    }

    private void enter(StitcherRegionAccessor region, int part) {
        if (this.depth == this.path.length) {
            this.path = Arrays.copyOf(this.path, this.depth * 2);
            this.nextPart = Arrays.copyOf(this.nextPart, this.depth * 2);
        }
        this.path[this.depth] = region;
        this.nextPart[this.depth++] = part;
    }

    public static void stitched(int sprites, long nanos) {
        if (sprites > MANY_SPRITES && COMPARING.get() == null) {
            LaunchBridge.mark("textures.stitched (" + sprites + " sprites, " + nanos / 1_000_000L + " ms)");
        }
    }

    public static boolean verifying() {
        return VERIFY && COMPARING.get() == null;
    }

    // The same sprites once more, the way vanilla does it.
    public static void compare(Stitcher<?> stitched, Stitcher<?> vanilla) {
        COMPARING.set(true);
        try {
            vanilla.stitch();
        } finally {
            COMPARING.remove();
        }
        Map<Object, Long> places = places(stitched);
        Map<Object, Long> expected = places(vanilla);
        if (stitched.getWidth() != vanilla.getWidth() || stitched.getHeight() != vanilla.getHeight() || places.size() != expected.size()
                || !places.entrySet().stream().allMatch(place -> place.getValue().equals(expected.get(place.getKey())))) {
            LogUtils.getLogger().error("VERIFY MISMATCH: an atlas of {} sprites is laid out differently", places.size());
        } else if (places.size() > MANY_SPRITES) {
            LaunchBridge.mark("textures.stitched compared (" + places.size() + " sprites)");
        }
    }

    private static Map<Object, Long> places(Stitcher<?> stitcher) {
        Map<Object, Long> places = new IdentityHashMap<>();
        //? if >=1.21.11 {
        /*stitcher.gatherSprites((sprite, x, y, padding) -> places.put(sprite, (long) x << 32 | y));
        *///?} else {
        stitcher.gatherSprites((sprite, x, y) -> places.put(sprite, (long) x << 32 | y));
        //?}
        return places;
    }
}
