package dev.tako.crashkeeper.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tako.crashkeeper.SwallowLogger;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.BooleanSupplier;

/**
 * チャンク関連処理の汎用隔離Mixin。
 *
 * <p>距離管理・チャンクtick・モブスポーン・チャンク更新配信をそれぞれ握り、
 * 壊れたチャンク1つや失敗した処理だけをスキップして他のチャンクと後続処理を守る。</p>
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {

    /** 距離管理の更新（チケット処理・プロモート・生成タスク）を個別に握る。Sable #384 の入口でもある。 */
    @WrapMethod(method = "runDistanceManagerUpdates")
    private boolean crashkeeper$safeRunDistanceManagerUpdates(Operation<Boolean> original) {
        try {
            return original.call();
        } catch (Throwable t) {
            crashkeeper$swallowChunk(t, "チャンク距離管理 (" + crashkeeper$dimension() + ")");
            return false;
        }
    }

    /** チャンクのtickChunks全体（状態作成等）を握り、失敗してもチャンクマップのtick/アンロードは続ける。 */
    @WrapMethod(method = "tickChunks")
    private void crashkeeper$safeTickChunks(Operation<Void> original) {
        try {
            original.call();
        } catch (Throwable t) {
            crashkeeper$swallowChunk(t, "チャンクtick処理 (" + crashkeeper$dimension() + ")");
        }
    }

    @WrapOperation(method = "tick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ChunkMap;tick()V"))
    private void crashkeeper$wrapChunkMapTick(ChunkMap chunkMap, Operation<Void> original) {
        try {
            original.call(chunkMap);
        } catch (Throwable t) {
            crashkeeper$swallowChunk(t, "チャンクマップtick (" + crashkeeper$dimension() + ")");
        }
    }

    @WrapOperation(method = "tick",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ChunkMap;tick(Ljava/util/function/BooleanSupplier;)V"))
    private void crashkeeper$wrapChunkMapUnload(ChunkMap chunkMap, BooleanSupplier supplier, Operation<Void> original) {
        try {
            original.call(chunkMap, supplier);
        } catch (Throwable t) {
            crashkeeper$swallowChunk(t, "チャンクアンロード (" + crashkeeper$dimension() + ")");
        }
    }

    /** チャンク1つ分のモブスポーンを隔離。 */
    @WrapOperation(method = "tickChunks",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/NaturalSpawner;spawnForChunk(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/NaturalSpawner$SpawnState;ZZZ)V"))
    private static void crashkeeper$wrapSpawnForChunk(ServerLevel level, LevelChunk chunk,
                                                      NaturalSpawner.SpawnState spawnState, boolean spawnFriendlies,
                                                      boolean spawnEnemies, boolean spawnPersistent,
                                                      Operation<Void> original) {
        try {
            original.call(level, chunk, spawnState, spawnFriendlies, spawnEnemies, spawnPersistent);
        } catch (Throwable t) {
            crashkeeper$swallow(t, "モブスポーン処理 (" + dimensionOf(level) + ", chunk "
                    + chunk.getPos().x + ", " + chunk.getPos().z + ")");
        }
    }

    /** チャンク1つ分のランダムtick・氷雪処理などを隔離。 */
    @WrapOperation(method = "tickChunks",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerLevel;tickChunk(Lnet/minecraft/world/level/chunk/LevelChunk;I)V"))
    private void crashkeeper$wrapTickChunk(ServerLevel level, LevelChunk chunk, int randomTickSpeed,
                                           Operation<Void> original) {
        try {
            original.call(level, chunk, randomTickSpeed);
        } catch (Throwable t) {
            crashkeeper$swallowChunk(t, "チャンクtick (" + dimensionOf(level) + ", chunk "
                    + chunk.getPos().x + ", " + chunk.getPos().z + ")");
        }
    }

    private void crashkeeper$swallowChunk(Throwable t, String context) {
        crashkeeper$swallow(t, context);
    }

    private static void crashkeeper$swallow(Throwable t, String context) {
        if (t instanceof SwallowLogger.Disabled) {
            throw (SwallowLogger.Disabled) t;
        }
        if (!SwallowLogger.swallowLevelTicks()) {
            throw new SwallowLogger.Disabled(t);
        }
        SwallowLogger.record(t, context);
    }

    private String crashkeeper$dimension() {
        try {
            return dimensionOf(((ServerChunkCache) (Object) this).level);
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static String dimensionOf(ServerLevel level) {
        try {
            return level.dimension().location().toString();
        } catch (Throwable t) {
            return "unknown";
        }
    }
}
