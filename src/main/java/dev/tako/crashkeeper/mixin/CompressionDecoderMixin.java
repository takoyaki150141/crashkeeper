package dev.tako.crashkeeper.mixin;

import dev.tako.crashkeeper.PacketLimits;
import net.minecraft.network.CompressionDecoder;
import org.spongepowered.asm.mixin.Mixin;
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
}
