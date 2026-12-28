package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.ParallelBootstrap;
import java.util.List;
import net.neoforged.fml.ISystemReportExtender;
import net.neoforged.neoforge.logging.CrashReportExtender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = CrashReportExtender.class, remap = false)
public abstract class CrashReportExtenderMixin {
    @WrapOperation(method = "extendSystemReport", at = @At(value = "INVOKE",
            target = "Lnet/neoforged/fml/CrashReportCallables;allCrashCallables()Ljava/util/List;"), require = 0)
    private static List<ISystemReportExtender> argentum$knownAtPreload(Operation<List<ISystemReportExtender>> original) {
        List<ISystemReportExtender> known = ParallelBootstrap.preloadCallbacks();
        return known != null ? known : original.call();
    }
}
