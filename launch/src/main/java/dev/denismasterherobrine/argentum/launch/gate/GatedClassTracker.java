package dev.denismasterherobrine.argentum.launch.gate;

import cpw.mods.modlauncher.api.ITransformerActivity;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService.Phase;
import java.util.EnumSet;
import org.objectweb.asm.Type;
import org.spongepowered.asm.service.modlauncher.ModLauncherClassTracker;

public final class GatedClassTracker extends ModLauncherClassTracker {
    private final MixinTargetIndex index;
    private final boolean verify;

    GatedClassTracker(MixinTargetIndex index, boolean verify) {
        this.index = index;
        this.verify = verify;
    }

    @Override
    public EnumSet<Phase> handlesClass(Type classType, boolean isEmpty, String reason) {
        EnumSet<Phase> vote = super.handlesClass(classType, isEmpty, reason);
        if (isEmpty || verify || "mixin".equals(reason)) {
            return vote;
        }
        boolean skip;
        try {
            skip = index.isKnownUntargeted(classType.getClassName());
        } catch (Throwable t) {
            return vote;
        }
        if (skip) {
            if (ITransformerActivity.CLASSLOADING_REASON.equals(reason)) {
                super.processClass(Phase.AFTER, null, classType, reason);
            }
            return null;
        }
        return vote;
    }
}
