package dev.tako.crashkeeper.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tako.crashkeeper.PacketLimits;
import dev.tako.crashkeeper.SwallowLogger;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;

/**
 * 未登録カスタムペイロードのサイズ上限をconfig値に緩和する。
 *
 * <p>vanillaは相手側に登録されていないペイロードを {@link DiscardedPayload} として
 * 読み捨てるが、その際サイズ上限（サーバー受信32767＝32KB、クライアント受信1048576＝1MB）
 * を超えると {@code IllegalArgumentException: Payload may not be larger than N bytes} になり、
 * 接続が切れる。片側にしか入っていないMODが大きなデータを送ると発生する。</p>
 *
 * <p>{@code DiscardedPayload.codec} はフォールバックのデコード時に毎回呼ばれるため、
 * メソッド全体をラップして引数の上限値を差し替える。lambdaの内部定数をいじるより
 * 安全で、全呼び出し元（Serverbound/Clientbound・PLAY/CONFIG）を一括で扱える。
 * ペイロードは読み捨てられるので、大きくするだけで挙動はvanillaのままである。</p>
 */
@Mixin(DiscardedPayload.class)
public abstract class DiscardedPayloadMixin {

    @WrapMethod(method = "codec")
    private static <T extends FriendlyByteBuf> StreamCodec<T, DiscardedPayload> crashkeeper$relaxFallbackLimit(
            ResourceLocation id, int maxSize, Operation<StreamCodec<T, DiscardedPayload>> original) {
        int limit = PacketLimits.payloadLimit(maxSize);
        StreamCodec<T, DiscardedPayload> relaxed = original.call(id, limit);
        if (limit <= maxSize) {
            return relaxed;
        }
        // 上限を緩和した方向で実際にデコードされたとき、vanilla上限を超えていればログに残す。
        return StreamCodec.of(
                (buf, payload) -> relaxed.encode(buf, payload),
                buf -> {
                    int size = buf.readableBytes();
                    if (size > maxSize && size <= limit) {
                        SwallowLogger.prevented("relax.payload",
                                "プレイヤーの切断を回避しました: 未登録ペイロード " + id + " の " + size
                                        + " バイトを上限緩和(" + limit + "バイト、vanillaは" + maxSize + "バイト)で許可",
                                false);
                    }
                    return relaxed.decode(buf);
                });
    }
}
