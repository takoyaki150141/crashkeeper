package dev.tako.crashkeeper;

import dev.tako.crashkeeper.config.CrashKeeperConfig;

import java.util.function.Supplier;

/**
 * パケットサイズ上限のconfig安全読み取り。
 *
 * <p>この値はNettyのパイプライン（ネットワークスレッド）から参照されるため、
 * config未ロード時や例外時にもクラッシュさせてはならない。
 * SwallowLoggerと同じ防御パターンで、未ロード時はvanilla値にフォールバックする。</p>
 *
 * <p>vanillaの上限値（1.21.1）:</p>
 * <ul>
 *   <li>パケット展開後サイズ: {@value #VANILLA_MAX_UNCOMPRESSED}（{@code CompressionEncoder/Decoder}）</li>
 *   <li>未登録ペイロード（サーバー受信）: {@value #VANILLA_SERVERBOUND_PAYLOAD}（{@code ServerboundCustomPayloadPacket}）</li>
 *   <li>未登録ペイロード（クライアント受信）: {@value #VANILLA_CLIENTBOUND_PAYLOAD}（{@code ClientboundCustomPayloadPacket}）</li>
 * </ul>
 */
public final class PacketLimits {
    public static final int VANILLA_MAX_UNCOMPRESSED = 8388608;
    public static final int VANILLA_SERVERBOUND_PAYLOAD = 32767;
    public static final int VANILLA_CLIENTBOUND_PAYLOAD = 1048576;

    private PacketLimits() {
    }

    /**
     * パケット展開後サイズの上限を返す。
     * 機能有効時は「config値とvanilla値の大きい方」（configで下げてもvanilla値を下回らない）。
     */
    public static int uncompressedLimit(int vanilla) {
        if (!relaxEnabled()) {
            return vanilla;
        }
        return Math.max(vanilla, intOf(() -> CrashKeeperConfig.MAX_UNCOMPRESSED_PACKET_SIZE.get(), 33554432));
    }

    /**
     * 未登録カスタムペイロードの上限を返す。
     * 呼び出し側が渡すvanilla値（受信32767・送信1048576）とconfig値の大きい方を使うので、
     * 1つのconfigで両方向を緩和できる。
     */
    public static int payloadLimit(int vanilla) {
        if (!relaxEnabled()) {
            return vanilla;
        }
        return Math.max(vanilla, intOf(() -> CrashKeeperConfig.MAX_CUSTOM_PAYLOAD_SIZE.get(), 1048576));
    }

    private static boolean relaxEnabled() {
        try {
            return CrashKeeperConfig.PACKET_SIZE_RELAX.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static int intOf(Supplier<Integer> value, int def) {
        try {
            return value.get();
        } catch (RuntimeException e) {
            return def;
        }
    }
}
