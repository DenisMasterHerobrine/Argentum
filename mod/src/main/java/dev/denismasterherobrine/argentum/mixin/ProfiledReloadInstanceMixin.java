package dev.denismasterherobrine.argentum.mixin;

import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.packs.resources.ProfiledReloadInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ProfiledReloadInstance.class)
public abstract class ProfiledReloadInstanceMixin {
    @Unique
    private static final int ARGENTUM$SHOWN = 10;

    @Inject(method = "finish", at = @At("HEAD"))
    private void argentum$reportListeners(List<ProfiledReloadInstance.State> states, CallbackInfoReturnable<List<ProfiledReloadInstance.State>> cir) {
        if (!LaunchBridge.startupInProgress()) {
            return;
        }
        List<ProfiledReloadInstance.State> sorted = new ArrayList<>(states);
        sorted.sort(Comparator.comparingLong(ProfiledReloadInstanceMixin::argentum$total).reversed());
        long blocking = 0;
        for (ProfiledReloadInstance.State state : states) {
            blocking += argentum$accessor(state).argentum$reloadNanos().get();
        }
        LaunchBridge.mark(String.format("reload.finished (%d listeners, %d ms applying on the main thread in total; slowest:)",
                states.size(), TimeUnit.NANOSECONDS.toMillis(blocking)));
        for (int i = 0; i < Math.min(ARGENTUM$SHOWN, sorted.size()); i++) {
            ProfiledReloadInstanceStateAccessor s = argentum$accessor(sorted.get(i));
            LaunchBridge.mark(String.format("    %-40s prepare %6d ms, apply %6d ms", s.argentum$name(),
                    TimeUnit.NANOSECONDS.toMillis(s.argentum$preparationNanos().get()), TimeUnit.NANOSECONDS.toMillis(s.argentum$reloadNanos().get())));
        }
    }

    @Unique
    private static long argentum$total(ProfiledReloadInstance.State state) {
        ProfiledReloadInstanceStateAccessor s = argentum$accessor(state);
        return s.argentum$preparationNanos().get() + s.argentum$reloadNanos().get();
    }

    // Through Object: the class is a final record since 1.21.4.
    @Unique
    private static ProfiledReloadInstanceStateAccessor argentum$accessor(ProfiledReloadInstance.State state) {
        return (ProfiledReloadInstanceStateAccessor) (Object) state;
    }
}
