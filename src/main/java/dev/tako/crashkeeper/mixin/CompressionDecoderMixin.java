package dev.tako.crashkeeper.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tako.crashkeeper.PacketLimits;
import dev.tako.crashkeeper.SwallowLogger;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.CompressionDecoder;
import net.minecraft.network.VarInt;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * CompressionDecoder（受信側）の展開後サイズ上限をconfig値に緩和する。
 *
 * <p>vanillaは展開後サイズが8388608（8MB）を超える受信パケットを
 * {@code DecoderException: Badly compressed packet} で切断する。
 * 大量の同期データなど圧縮率の高い巨大パケットは、圧縮後が小さくても
 * 展開後が8MBを超えるため接続が切れる。</p>
 *
 * <p>サーバー側は {@code validateDecompressed=true} でこのチェックが有効
 * （クライアント側はfalseでチェック自体がない）。上限は下げられないよう
 * vanilla値とのmaxを取る。</p>
 */
@Mixin(CompressionDecoder.class)
public abstract class CompressionDecoderMixin {

    @ModifyConstant(method = "decode", constant = @Constant(intValue = 8388608))
    private int crashkeeper$relaxMaxUncompressed(int original) {
        return PacketLimits.uncompressedLimit(original);
    }

    /**
     * 実際にvanillaの8MBを超える展開後サイズのパケットが届いたときだけログを出す。
     * 上限が8MBのまま（緩和無効・configが下限）なら意味がないのでログも出さない。
     */
    @WrapOperation(method = "decode",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/network/VarInt;read(Lio/netty/buffer/ByteBuf;)I"))
    private int crashkeeper$logRelaxedUncompressed(ByteBuf buf, Operation<Integer> original) {
        int declared = original.call(buf);
        if (declared > PacketLimits.VANILLA_MAX_UNCOMPRESSED) {
            int limit = PacketLimits.uncompressedLimit(PacketLimits.VANILLA_MAX_UNCOMPRESSED);
            if (declared <= limit) {
                SwallowLogger.prevented("relax.packet.uncompressed.receive",
                        "プレイヤーの切断を回避しました: 展開後 " + declared + " バイトの受信パケットを上限緩和("
                                + limit + "バイト、vanillaは" + PacketLimits.VANILLA_MAX_UNCOMPRESSED + "バイト)で許可",
                        false);
            }
        }
        return declared;
    }
}
