package dev.denismasterherobrine.argentum.mixin;

import dev.denismasterherobrine.argentum.common.WallShapeTemplates;
import java.util.Map;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(WallBlock.class)
public abstract class WallBlockShapesMixin {
    @Inject(method = "makeShapes", at = @At("HEAD"), cancellable = true)
    private void argentum$shapesFromTemplate(float postWidth, float wallWidth, float postHeight, float postBottom, float lowHeight, float tallHeight,
                                             CallbackInfoReturnable<Map<BlockState, VoxelShape>> cir) {
        VoxelShape[] template = WallShapeTemplates.get(postWidth, wallWidth, postHeight, postBottom, lowHeight, tallHeight);
        if (template != null) {
            Map<BlockState, VoxelShape> map = WallShapeTemplates.build(((WallBlock) (Object) this).defaultBlockState(), template);
            if (map != null) {
                if (WallShapeTemplates.verifying()) {
                    WallShapeTemplates.expect(map);
                } else {
                    cir.setReturnValue(map);
                }
            }
        }
    }

    @Inject(method = "makeShapes", at = @At("RETURN"))
    private void argentum$rememberShapes(float postWidth, float wallWidth, float postHeight, float postBottom, float lowHeight, float tallHeight,
                                         CallbackInfoReturnable<Map<BlockState, VoxelShape>> cir) {
        WallShapeTemplates.checkExpected(cir.getReturnValue());
        WallShapeTemplates.remember(postWidth, wallWidth, postHeight, postBottom, lowHeight, tallHeight, cir.getReturnValue());
    }
}
