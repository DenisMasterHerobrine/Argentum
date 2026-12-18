package dev.denismasterherobrine.argentum.mixin;

import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.packs.resources.ProfiledReloadInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ProfiledReloadInstance.State.class)
public interface ProfiledReloadInstanceStateAccessor {
    @Accessor("name")
    String argentum$name();

    @Accessor("preparationNanos")
    AtomicLong argentum$preparationNanos();

    @Accessor("reloadNanos")
    AtomicLong argentum$reloadNanos();
}
