package dev.denismasterherobrine.argentum.mixin.client.compat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.argentum.LaunchBridge;
import dev.denismasterherobrine.argentum.client.compat.ContinuityBlockLists;
import java.util.Properties;
import java.util.function.Predicate;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "me.pepperbell.continuity.client.properties.PropertiesParsingHelper", remap = false)
public abstract class ContinuityBlockListsMixin {
    @WrapMethod(method = "parseBlockStates", remap = false, require = 0)
    private static Predicate<BlockState> argentum$plainBlocks(Properties properties, String key, ResourceLocation file, String packId,
                                                             Operation<Predicate<BlockState>> original) {
        String list = properties.getProperty(key);
        Predicate<BlockState> plain = ContinuityBlockLists.parse(list);
        if (plain == null) {
            return original.call(properties, key, file, packId);
        }
        if (LaunchBridge.feature("verify", false)) {
            ContinuityBlockLists.verify(list, plain, original.call(properties, key, file, packId));
        }
        return plain;
    }
}
