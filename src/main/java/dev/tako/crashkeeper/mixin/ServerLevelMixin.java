package dev.tako.crashkeeper.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tako.crashkeeper.SwallowLogger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.raid.Raids;
import net.minecraft.world.level.BlockEventData;
import net.minecraft.world.level.CustomSpawner;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.dimension.end.EndDragonFight;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.LevelTicks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * ServerLevel.tick の各サブシステムを個別に隔離する汎用Mixin。
 *
 * <p>ワールドtick全体を1つのcatchで握ると、1か所の失敗でそのディメンションの残りの処理
 * （エンティティ・ブロックエンティティ・チャンクアンロード等）が全部飛んでしまう。
 * ここではチャンク処理・レイド・ドラゴン戦・ブロックイベント・スケジュール済みブロック/流体tick・
 * カスタムスポナー・エンティティ管理・エンティティループをそれぞれ分けて握り、
 * 壊れた単位だけをスキップして残りを続行させる。</p>
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {

    @WrapOperation(method = "tick",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerChunkCache;tick(Ljava/util/function/BooleanSupplier;Z)V"))
    private void crashkeeper$wrapChunkSourceTick(ServerChunkCache chunkSource, BooleanSupplier supplier, boolean tickChunks,
                                                 Operation<Void> original) {
        try {
            original.call(chunkSource, supplier, tickChunks);
        } catch (Throwable t) {
            if (t instanceof SwallowLogger.Disabled || !SwallowLogger.swallowLevelTicks()) {
                if (t instanceof SwallowLogger.Disabled) {
                    throw t;
                }
                throw new SwallowLogger.Disabled(t);
            }
            SwallowLogger.record(t, "チャンク処理 (" + dimensionOf((ServerLevel) (Object) this) + ")");
        }
    }

    @WrapOperation(method = "tick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/raid/Raids;tick()V"))
    private void crashkeeper$wrapRaidsTick(Raids raids, Operation<Void> original) {
        try {
            original.call(raids);
        } catch (Throwable t) {
            crashkeeper$swallowSubsystem(t, "レイド処理 (" + dimensionOf((ServerLevel) (Object) this) + ")");
        }
    }

    @WrapOperation(method = "tick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/dimension/end/EndDragonFight;tick()V"))
    private void crashkeeper$wrapDragonFightTick(EndDragonFight dragonFight, Operation<Void> original) {
        try {
            original.call(dragonFight);
        } catch (Throwable t) {
            crashkeeper$swallowSubsystem(t, "エンドドラゴン戦 (" + dimensionOf((ServerLevel) (Object) this) + ")");
        }
    }

    @WrapOperation(method = "tick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;runBlockEvents()V"))
    private void crashkeeper$wrapRunBlockEvents(ServerLevel level, Operation<Void> original) {
        try {
            original.call(level);
        } catch (Throwable t) {
            crashkeeper$swallowSubsystem(t, "ブロックイベント処理 (" + dimensionOf(level) + ")");
        }
    }

    /** ブロックイベント1件ずつ隔離。壊れた1件で残りのイベントを止めない。 */
    @WrapOperation(method = "runBlockEvents",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerLevel;doBlockEvent(Lnet/minecraft/world/level/BlockEventData;)Z"))
    private boolean crashkeeper$wrapBlockEvent(ServerLevel level, BlockEventData event, Operation<Boolean> original) {
        try {
            return original.call(level, event);
        } catch (Throwable t) {
            if (t instanceof SwallowLogger.Disabled || !SwallowLogger.swallowLevelTicks()) {
                if (t instanceof SwallowLogger.Disabled) {
                    throw t;
                }
                throw new SwallowLogger.Disabled(t);
            }
            SwallowLogger.record(t, "ブロックイベント (" + event.pos().toShortString() + ", " + event.block() + ")");
            return false;
        }
    }

    @WrapOperation(method = "tick",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/ticks/LevelTicks;tick(JILjava/util/function/BiConsumer;)V"))
    private void crashkeeper$wrapLevelTicks(LevelTicks<?> ticks, long gameTime, int maxTicks, BiConsumer<?, ?> consumer,
                                            Operation<Void> original) {
        try {
            original.call(ticks, gameTime, maxTicks, consumer);
        } catch (Throwable t) {
            crashkeeper$swallowSubsystem(t, "スケジュール済みtick (" + dimensionOf((ServerLevel) (Object) this) + ")");
        }
    }

    @WrapMethod(method = "tickBlock")
    private void crashkeeper$safeTickBlock(BlockPos pos, Block block, Operation<Void> original) {
        try {
            original.call(pos, block);
        } catch (Throwable t) {
            crashkeeper$swallowSubsystem(t, "スケジュール済みブロックtick (" + pos.toShortString() + ", "
                    + BuiltInRegistries.BLOCK.getKey(block) + ")");
        }
    }

    @WrapMethod(method = "tickFluid")
    private void crashkeeper$safeTickFluid(BlockPos pos, Fluid fluid, Operation<Void> original) {
        try {
            original.call(pos, fluid);
        } catch (Throwable t) {
            crashkeeper$swallowSubsystem(t, "スケジュール済み流体tick (" + pos.toShortString() + ", "
                    + BuiltInRegistries.FLUID.getKey(fluid) + ")");
        }
    }

    /** エンティティループ内の checkDespawn / stopRiding など、guardEntityTick の外側も個別に隔離。 */
    @WrapOperation(method = "tick",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/entity/EntityTickList;forEach(Ljava/util/function/Consumer;)V"))
    private void crashkeeper$wrapEntityLoop(EntityTickList entityTickList, Consumer<Entity> action, Operation<Void> original) {
        if (!SwallowLogger.swallowEntityTicks()) {
            original.call(entityTickList, action);
            return;
        }
        entityTickList.forEach(entity -> {
            try {
                action.accept(entity);
            } catch (SwallowLogger.Disabled d) {
                throw d;
            } catch (Throwable t) {
                SwallowLogger.record(t, "エンティティ処理 (" + describeEntity(entity) + ")");
            }
        });
    }

    @WrapOperation(method = "tickCustomSpawners",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/CustomSpawner;tick(Lnet/minecraft/server/level/ServerLevel;ZZ)I"))
    private int crashkeeper$wrapCustomSpawnerTick(CustomSpawner spawner, ServerLevel level, boolean spawnEnemies,
                                                  boolean spawnFriendlies, Operation<Integer> original) {
        try {
            return original.call(spawner, level, spawnEnemies, spawnFriendlies);
        } catch (Throwable t) {
            crashkeeper$swallowSubsystem(t, "カスタムスポナー (" + spawner.getClass().getSimpleName() + ")");
            return 0;
        }
    }

    @WrapOperation(method = "tick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/entity/PersistentEntitySectionManager;tick()V"))
    private void crashkeeper$wrapEntityManagerTick(PersistentEntitySectionManager<?> entityManager, Operation<Void> original) {
        try {
            original.call(entityManager);
        } catch (Throwable t) {
            crashkeeper$swallowSubsystem(t, "エンティティ管理tick (" + dimensionOf((ServerLevel) (Object) this) + ")");
        }
    }

    private void crashkeeper$swallowSubsystem(Throwable t, String context) {
        if (t instanceof SwallowLogger.Disabled) {
            throw (SwallowLogger.Disabled) t;
        }
        if (!SwallowLogger.swallowLevelTicks()) {
            throw new SwallowLogger.Disabled(t);
        }
        SwallowLogger.record(t, context);
    }

    private static String dimensionOf(ServerLevel level) {
        try {
            return level.dimension().location().toString();
        } catch (Throwable t) {
            return "unknown";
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
