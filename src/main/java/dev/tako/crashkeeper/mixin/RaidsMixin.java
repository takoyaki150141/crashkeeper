package dev.tako.crashkeeper.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tako.crashkeeper.SwallowLogger;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.entity.raid.Raids;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Raids.tick のレイド1件ごとの tick を隔離する汎用Mixin。
 * 壊れたレイド1件で他のレイドやワールドtickを止めない。
 */
@Mixin(Raids.class)
public abstract class RaidsMixin {

    @WrapOperation(method = "tick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/raid/Raid;tick()V"))
    private void crashkeeper$wrapRaidTick(Raid raid, Operation<Void> original) {
        try {
            original.call(raid);
        } catch (Throwable t) {
            if (t instanceof SwallowLogger.Disabled) {
                throw (SwallowLogger.Disabled) t;
            }
            if (!SwallowLogger.swallowLevelTicks()) {
                throw new SwallowLogger.Disabled(t);
            }
            int id;
            try {
                id = raid.getId();
            } catch (Throwable ignored) {
                id = -1;
            }
            SwallowLogger.record(t, "レイドtick (raid id=" + id + ")");
        }
    }
}
