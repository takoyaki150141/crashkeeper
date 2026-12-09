package dev.tako.crashkeeper.mixin;

import dev.tako.crashkeeper.PacketLimits;
import net.minecraft.network.CompressionEncoder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * CompressionEncoder（送信側）のサイズ上限をconfig値に緩和する。
 *
 * <p>vanillaは8388608（8MB）を超える送信パケットを
 * {@code Packet too big (is N, should be less than 8388608)} で例外にし、
 * 該当プレイヤーの接続が切れる。圧縮率の高いデータ（レジストリ同期・大規模チャンク等）は
 * 展開後が8MBを超えても圧縮後は受信側のフレーム上限（約2MB）に収まるため、
 * 上限を緩和してもクライアント側で問題にならない。</p>
 *
 * <p>CompressionDecoder（受信側）と同じconfig値を共有する。</p>
 */
@Mixin(CompressionEncoder.class)
public abstract class CompressionEncoderMixin {

    @ModifyConstant(method = "encode", constant = @Constant(intValue = 8388608))
    private int crashkeeper$relaxMaxUncompressed(int original) {
        return PacketLimits.uncompressedLimit(original);
    }
}
