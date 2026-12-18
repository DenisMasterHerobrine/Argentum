package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.client.compat.JourneyMapFiles;
import java.io.File;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "journeymap.client.io.FileHandler", remap = false)
public abstract class JourneyMapFilesMixin {
    @WrapMethod(method = "copyFromZip(Ljava/lang/String;Ljava/lang/String;Ljava/io/File;Z)Z", remap = false, require = 0)
    private static boolean argentum$leaveWhatIsThere(String zipFilePath, String entryPrefix, File destination, boolean overwrite, Operation<Boolean> original) {
        return overwrite && JourneyMapFiles.upToDate(zipFilePath, entryPrefix, destination)
                || original.call(zipFilePath, entryPrefix, destination, overwrite);
    }
}
