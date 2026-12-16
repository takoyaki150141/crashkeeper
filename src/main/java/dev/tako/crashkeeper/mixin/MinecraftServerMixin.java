package dev.tako.crashkeeper.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tako.crashkeeper.SwallowLogger;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.ServerConnectionListener;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.BooleanSupplier;

/**
 * サーバーtickの例外を握り潰すMixin。
 *
 * <ul>
 *   <li>ワールドtick / ネットワーク処理 / プレイヤー処理: tickChildren内の個別呼び出しを握る</li>
 *   <li>サーバーtick全体: runServerループ内のtickServer呼び出しを握る（最後の防衛線。
 *       ServerTickEvent・オートセーブ・上記で捕まらなかったものが対象）</li>
 * </ul>
 */
@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {

    /**
     * 最後の防衛線: runServerのメインループ内にある tickServer 呼び出し全体を握る。
     * 個別握りで握りを無効化された例外（{@link SwallowLogger.Disabled}）は握り直さない。
     */
    @WrapOperation(method = "runServer",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/MinecraftServer;tickServer(Ljava/util/function/BooleanSupplier;)V"))
    private void crashkeeper$wrapTickServer(MinecraftServer server, BooleanSupplier supplier, Operation<Void> original) {
        SwallowLogger.beginTick();
        try {
            original.call(server, supplier);
        } catch (Throwable t) {
            if (t instanceof SwallowLogger.Disabled d) {
                Throwable cause = d.getCause();
                if (cause instanceof Error e) {
                    throw e;
                }
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                throw d;
            }
            if (!SwallowLogger.isEnabled()) {
                throw t;
            }
            SwallowLogger.record(t, "サーバーtick全体");
        }
    }

    /** ワールドtick個別。該当ディメンションの1tickを飛ばし、他ディメンションと後続処理を守る。 */
    @WrapOperation(method = "tickChildren",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerLevel;tick(Ljava/util/function/BooleanSupplier;)V"))
    private void crashkeeper$wrapLevelTick(ServerLevel level, BooleanSupplier supplier, Operation<Void> original) {
        try {
            original.call(level, supplier);
        } catch (Throwable t) {
            if (t instanceof SwallowLogger.Disabled) {
                throw t;
            }
            if (!SwallowLogger.swallowLevelTicks()) {
                throw new SwallowLogger.Disabled(t);
            }
            SwallowLogger.record(t, "ワールドtick (" + level.dimension().location() + ")");
        }
    }

    /** ネットワーク処理（パケット処理・チャンク送信）個別。 */
    @WrapOperation(method = "tickChildren",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/network/ServerConnectionListener;tick()V"))
    private void crashkeeper$wrapConnectionTick(ServerConnectionListener connection, Operation<Void> original) {
        try {
            original.call(connection);
        } catch (Throwable t) {
            if (t instanceof SwallowLogger.Disabled) {
                throw t;
            }
            if (!SwallowLogger.swallowConnectionTicks()) {
                throw new SwallowLogger.Disabled(t);
            }
            SwallowLogger.record(t, "ネットワーク処理");
        }
    }

    /** プレイヤー処理（PlayerList.tick）個別。 */
    @WrapOperation(method = "tickChildren",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/players/PlayerList;tick()V"))
    private void crashkeeper$wrapPlayerListTick(PlayerList playerList, Operation<Void> original) {
        try {
            original.call(playerList);
        } catch (Throwable t) {
            if (t instanceof SwallowLogger.Disabled) {
                throw t;
            }
            if (!SwallowLogger.isEnabled()) {
                throw new SwallowLogger.Disabled(t);
            }
            SwallowLogger.record(t, "プレイヤー処理");
        }
    }
}
