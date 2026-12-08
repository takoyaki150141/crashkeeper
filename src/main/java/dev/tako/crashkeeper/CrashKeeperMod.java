package dev.tako.crashkeeper;

import dev.tako.crashkeeper.command.CrashKeeperCommands;
import dev.tako.crashkeeper.config.CrashKeeperConfig;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * CrashKeeper
 *
 * <p>サーバーtick中に発生した例外を握り潰してログだけ残し、原因MODのNPEでも
 * サーバーを落とさず続行させる。握った例外の統計は /crashkeeper status で確認できる。</p>
 */
@Mod(CrashKeeperMod.MOD_ID)
public final class CrashKeeperMod {
    public static final String MOD_ID = "crashkeeper";
    public static final Logger LOGGER = LoggerFactory.getLogger("CrashKeeper");

    /** /crashkeeper testcrash 用フラグ。次のサーバーtickで意図的な例外を投げる。 */
    private static volatile boolean testCrashPending = false;

    public CrashKeeperMod(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.SERVER, CrashKeeperConfig.SPEC);

        NeoForge.EVENT_BUS.register(CrashKeeperMod.class);
        NeoForge.EVENT_BUS.register(CrashKeeperCommands.class);

        LOGGER.info("CrashKeeper initialized");
    }

    /** 次のサーバーtickで意図的なNullPointerExceptionを投げる（握り潰しの動作テスト用）。 */
    public static void requestTestCrash() {
        testCrashPending = true;
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (testCrashPending) {
            testCrashPending = false;
            // この例外は runServer 内の tickServer 握り（最後の防衛線）で捕まるはず
            throw new NullPointerException("CrashKeeper test crash (intentional NPE)");
        }
    }
}
