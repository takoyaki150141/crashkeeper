package dev.tako.crashkeeper.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tako.crashkeeper.SwallowLogger;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.Consumer;

/**
 * レベル内の個別tick（エンティティ・ブロックエンティティ）の例外を握り潰すMixin。
 *
 * <p>粒度を細かくする目的: 1つの壊れたエンティティのNPEで、ワールドtick全体
 * （他エンティティ・チャンク処理・ブロックエンティティ全部）を飛ばさない。</p>
 *
 * <p>クライアント側（isClientSide=true）では握らない。描画系の例外を握ると
 * 画面が壊れたまま気づけなくなるため。</p>
 */
@Mixin(Level.class)
public abstract class LevelMixin {

    @Shadow
    @Final
    public boolean isClientSide;

    /** エンティティtick個別握り（guardEntityTick内のConsumer.acceptをwrap）。 */
    @WrapOperation(method = "guardEntityTick",
            at = @At(value = "INVOKE",
                    target = "Ljava/util/function/Consumer;accept(Ljava/lang/Object;)V"))
    private void crashkeeper$wrapEntityTick(Consumer<Entity> consumer, Object entityObj, Operation<Void> original) {
        try {
            original.call(consumer, entityObj);
        } catch (Throwable t) {
            if (isClientSide || !SwallowLogger.swallowEntityTicks()) {
                throw new SwallowLogger.Disabled(t);
            }
            SwallowLogger.record(t, "エンティティtick (" + describeEntity((Entity) entityObj) + ")");
        }
    }

    /** ブロックエンティティtick個別握り。 */
    @WrapOperation(method = "tickBlockEntities",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/entity/TickingBlockEntity;tick()V"))
    private void crashkeeper$wrapBlockEntityTick(TickingBlockEntity ticker, Operation<Void> original) {
        try {
            original.call(ticker);
        } catch (Throwable t) {
            if (isClientSide || !SwallowLogger.swallowBlockEntityTicks()) {
                throw new SwallowLogger.Disabled(t);
            }
            SwallowLogger.record(t, "ブロックエンティティtick ("
                    + ticker.getType() + " at " + ticker.getPos().toShortString() + ")");
        }
    }

    private static String describeEntity(Entity entity) {
        try {
            return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType())
                    + " at " + entity.blockPosition().toShortString();
        } catch (Throwable t) {
            return entity.getClass().getSimpleName();
        }
    }
}
