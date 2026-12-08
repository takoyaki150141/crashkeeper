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

    public static final ModConfigSpec SPEC = BUILDER.build();

    private CrashKeeperConfig() {
    }
}
