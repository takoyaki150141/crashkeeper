package dev.tako.crashkeeper.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tako.crashkeeper.SwallowLogger;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * StorageDrawers #1297（Sable互換問題）のピンポイント修正。
 *
 * <p>StorageDrawersの {@code WorldUtils.rayTraceEyes} はレイの長さを
 * 「プレイヤーの目から、ターゲットブロック中心までの距離 + 1」で決める。
 * Sable（動的サブレベル）上のドロワーでは blockPos がサブレベルのローカル座標なのに
 * eyePos は親ワールド座標のため、距離が数百ブロックに膨らみ、
 * 異常に長いレイキャストでサーバーがフリーズする（Lithium併用時はwatchdogにkillされる）。</p>
 *
 * <p>Sableの level.clip はサブレベル対応済みなので、レイを現実的な長さにclampするだけで
 * サブレベル上のドロワーにも正しくヒットする（laxadeRの分析による）。
 * プレイヤーが操作できるブロックはreach（約5ブロック）以内のため、
 * 正常ケース（距離10未満）は完全にno-opで、異常ケースだけ防ぐ。
 * SableCompanion等の外部依存は不要。</p>
 *
 * <p>このMixinは {@code crashkeeper.storagedrawers.mixins.json} で宣言され、
 * StorageDrawers導入環境でのみ適用される。本体とChameleonで同名のutilが2つあるため、
 * 両方のクラスをtargetsに指定する。</p>
 */
@Mixin(targets = {
        "com.jaquadro.minecraft.storagedrawers.util.WorldUtils",
        "com.texelsaurus.minecraft.chameleon.util.WorldUtils"
})
public abstract class WorldUtilsMixin {

    /** レイの距離計算を安全上限にclampする（プレイヤーreachを大きく超える距離は座標系不一致）。 */
    @WrapOperation(method = "rayTraceEyes",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/phys/Vec3;distanceTo(Lnet/minecraft/world/phys/Vec3;)D"))
    private static double crashkeeper$saneRayDistance(Vec3 instance, Vec3 other, Operation<Double> original) {
        double dist = original.call(instance, other);
        if (!SwallowLogger.fixStorageDrawersRay()) {
            return dist;
        }
        if (dist > 10.0) {
            SwallowLogger.prevented("fix.storagedrawers.ray",
                    String.format("フリーズを回避しました: StorageDrawersのレイキャスト距離を %.1f から 10.0 に制限", dist),
                    false);
            return 10.0;
        }
        return dist;
    }
}
