package dev.tako.crashkeeper.config;

import net.neoforged.neoforge.common.ModConfigSpec;

/** サーバー設定（SERVER config）。 */
public final class CrashKeeperConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.BooleanValue ENABLED =
            BUILDER.comment("マスタースイッチ（falseなら例外を握らず通常どおりクラッシュする）")
                    .define("enabled", true);

    public static final ModConfigSpec.BooleanValue SWALLOW_ENTITY_TICKS =
            BUILDER.comment("エンティティtickの例外を握って続行（該当エンティティのtickだけを飛ばす）")
                    .define("swallowEntityTicks", true);

    public static final ModConfigSpec.BooleanValue SWALLOW_BLOCK_ENTITY_TICKS =
            BUILDER.comment("ブロックエンティティtickの例外を握って続行（該当ブロックエンティティだけを飛ばす）")
                    .define("swallowBlockEntityTicks", true);

    public static final ModConfigSpec.BooleanValue SWALLOW_LEVEL_TICKS =
            BUILDER.comment("ワールドtickの例外を握って続行（該当ディメンションの1tickを飛ばす）")
                    .define("swallowLevelTicks", true);

    public static final ModConfigSpec.BooleanValue SWALLOW_CONNECTION_TICKS =
            BUILDER.comment("ネットワーク処理の例外を握って続行（パケット処理・チャンク送信など）")
                    .define("swallowConnectionTicks", true);

    public static final ModConfigSpec.IntValue MAX_SWALLOWS_PER_TICK =
            BUILDER.comment("同一tickでの握り上限。超えると安全のため投げ直して通常どおりクラッシュする")
                    .defineInRange("maxSwallowsPerTick", 3, 1, 100);

    public static final ModConfigSpec.IntValue LOG_THROTTLE_SECONDS =
            BUILDER.comment("同一原因のログを抑制する秒数（抑制中はDEBUGレベルで記録）")
                    .defineInRange("logThrottleSeconds", 60, 0, 3600);

    public static final ModConfigSpec.BooleanValue FIX_VANILLA_NPE =
            BUILDER.comment("vanilla由来の既知NPEをピンポイントで修正する（MinecraftForge #7853: 復讐ターゲットnull化時のisAlliedTo NPE）")
                    .define("fixVanillaNpe", true);

    public static final ModConfigSpec.BooleanValue FIX_STORAGE_DRAWERS_RAY =
            BUILDER.comment("StorageDrawersのレイキャスト距離を上限にclampする（#1297: Sableのサブレベル上のドロワーでレイが異常に長くなりフリーズする問題。StorageDrawers導入時のみ有効）")
                    .define("fixStorageDrawersRay", true);

    public static final ModConfigSpec.BooleanValue FIX_ENTITY_SECTION_CME =
            BUILDER.comment("PersistentEntitySectionManager.updateChunkStatus のエンティティ走査をスナップショット化し、走査中のリスト変更による ConcurrentModificationException を防ぐ。chunksToUnload も変更に強い Set に差し替え、TLM #1146 の走査中変更クラッシュも防ぐ（Sable #384 等）")
                    .define("fixEntitySectionCme", true);

    public static final ModConfigSpec.BooleanValue FIX_LITHIUM_DIST_CLEANER =
            BUILDER.comment("Lithiumのクラス解析中にNeoForgeのdist cleanerが投げるRuntimeExceptionをNoClassDefFoundErrorに変換し、クライアント専用クラスを参照するMODのエンティティ追加でクラッシュする問題を防ぐ（TACZ Turrets 4.4.x/4.5.0等。Lithium導入時のみ有効）")
                    .define("fixLithiumDistCleaner", true);

    public static final ModConfigSpec.BooleanValue PACKET_SIZE_RELAX =
            BUILDER.comment("パケットサイズ上限を緩和する（falseでvanillaの上限のまま。巨大な同期データによる「DecoderException / Payload may not be larger than」切断を防ぐ）")
                    .define("packetSizeRelax", true);

    public static final ModConfigSpec.IntValue MAX_UNCOMPRESSED_PACKET_SIZE =
            BUILDER.comment("パケット展開後サイズの上限（バイト）。vanillaは8388608（8MB）。下限はvanilla値に固定")
                    .defineInRange("maxUncompressedPacketSize", 33554432, 8388608, 268435456);

    public static final ModConfigSpec.IntValue MAX_CUSTOM_PAYLOAD_SIZE =
            BUILDER.comment("未登録カスタムペイロードの上限（バイト）。vanillaは受信32767（32KB）・送信1048576（1MB）。下限はvanilla値に固定")
                    .defineInRange("maxCustomPayloadSize", 1048576, 32767, 268435455);

    public static final ModConfigSpec SPEC = BUILDER.build();

    private CrashKeeperConfig() {
    }
}
