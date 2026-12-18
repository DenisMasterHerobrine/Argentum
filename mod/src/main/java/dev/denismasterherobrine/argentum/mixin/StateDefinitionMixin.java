package dev.denismasterherobrine.argentum.mixin;

import com.google.common.collect.ImmutableSortedMap;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.datafixers.util.Pair;
import dev.denismasterherobrine.argentum.common.StateCombinations;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.Property;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(StateDefinition.class)
public abstract class StateDefinitionMixin {
    @Shadow
    @Final
    private ImmutableSortedMap<String, Property<?>> propertiesByName;

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Ljava/util/stream/Stream;flatMap(Ljava/util/function/Function;)Ljava/util/stream/Stream;"))
    private Stream<?> argentum$combinedBelow(Stream<?> stream, Function<?, ?> values, Operation<Stream<?>> original) {
        return StateCombinations.VERIFY ? original.call(stream, values) : stream;
    }

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Ljava/util/stream/Stream;forEach(Ljava/util/function/Consumer;)V"))
    private void argentum$combine(Stream<?> stream, Consumer<List<Pair<Property<?>, Comparable<?>>>> state, Operation<Void> original) {
        if (StateCombinations.VERIFY) {
            original.call(StateCombinations.verified(stream, this.propertiesByName.values()), state);
        } else {
            StateCombinations.forEach(this.propertiesByName.values(), state);
        }
    }
}
