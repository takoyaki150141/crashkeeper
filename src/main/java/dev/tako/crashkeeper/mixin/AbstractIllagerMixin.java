package dev.tako.crashkeeper.mixin;

import dev.tako.crashkeeper.SwallowLogger;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.AbstractIllager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * AbstractIllager#isAlliedTo は {@code super.isAlliedTo(other)} の後に
 * {@code other.getType()} をdereferenceするため、Entity側のnullガードだけでは握りきれない
 * （superがnullをfalseで返してきた後、null.getType() でNPEになる）。
 *
 * <p>ピリジャー系（ヴィンディケーター・エヴォーカー等）が MinecraftForge #7853 の
 * 対象モブだった場合にここで落ちるため、こちらにもnullガードを入れる。</p>
 */
@Mixin(AbstractIllager.class)
public abstract class AbstractIllagerMixin {

    @Inject(method = "isAlliedTo(Lnet/minecraft/world/entity/Entity;)Z",
            at = @At("HEAD"), cancellable = true)
    private void crashkeeper$nullSafeAlliedTo(Entity other, CallbackInfoReturnable<Boolean> cir) {
        if (other == null && SwallowLogger.fixVanillaNpe()) {
            cir.setReturnValue(false);
        }
    }
}
