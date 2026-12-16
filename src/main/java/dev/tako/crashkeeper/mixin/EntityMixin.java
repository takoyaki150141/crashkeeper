package dev.tako.crashkeeper.mixin;

import dev.tako.crashkeeper.SwallowLogger;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Entity#isAlliedTo(Entity) は引数を即座にdereferenceする（{@code other.getTeam()}）ため、
 * nullを渡すとNPEでクラッシュする。
 *
 * <p>MinecraftForge #7853: 他MODがモブの復讐ターゲット（lastHurtByMob）やターゲットを
 * nullにすると、HurtByTargetGoal#alertOthers 内の {@code mob.isAlliedTo(null)} で発生。
 * 同型のnull渡しはvanilla内にも複数ある（ZombifiedPiglinの {@code isAlliedTo(getTarget())} など）。</p>
 *
 * <p>呼び出し元ごとに塞ぐのではなく、このメソッド自体にnullガードを入れ、
 * 「nullは同盟関係なし（false）」として扱う。これで呼び出し元がどこに増えても同型NPEは発生しない。</p>
 */
@Mixin(Entity.class)
public abstract class EntityMixin {

    @Inject(method = "isAlliedTo(Lnet/minecraft/world/entity/Entity;)Z",
            at = @At("HEAD"), cancellable = true)
    private void crashkeeper$nullSafeAlliedTo(Entity other, CallbackInfoReturnable<Boolean> cir) {
        if (other == null && SwallowLogger.fixVanillaNpe()) {
            Entity self = (Entity) (Object) this;
            String desc;
            try {
                desc = BuiltInRegistries.ENTITY_TYPE.getKey(self.getType()).toString();
            } catch (Throwable t) {
                desc = self.getClass().getName();
            }
            SwallowLogger.prevented("fix.isAlliedTo.null",
                    "クラッシュを回避しました: Entity#isAlliedTo(null) の NPE を null→false 扱いで防止 (" + desc + ")",
                    true);
            cir.setReturnValue(false);
        }
    }
}
