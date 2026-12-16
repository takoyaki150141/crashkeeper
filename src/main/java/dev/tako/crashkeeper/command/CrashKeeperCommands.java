package dev.tako.crashkeeper.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.tako.crashkeeper.CrashKeeperMod;
import dev.tako.crashkeeper.SwallowLogger;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/** /crashkeeper コマンド（status: 統計表示、testcrash: 動作テスト）。OPレベル2以上。 */
public final class CrashKeeperCommands {
    private CrashKeeperCommands() {
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register((LiteralArgumentBuilder<CommandSourceStack>) Commands.literal("crashkeeper")
                .requires(src -> src.hasPermission(2))
                .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
                .then(Commands.literal("testcrash").executes(ctx -> testCrash(ctx.getSource()))));
    }

    private static int status(CommandSourceStack source) {
        long total = SwallowLogger.total();
        long prevented = SwallowLogger.preventedTotal();
        long ticks = SwallowLogger.processedTicks();
        source.sendSuccess(() -> Component.literal(String.format(
                "[CrashKeeper] 有効:%s / 処理tick:%d / 握り潰し合計:%d / 修正・緩和による回避:%d",
                SwallowLogger.isEnabled() ? "yes" : "no", ticks, total, prevented)), false);

        for (SwallowLogger.SignatureStats s : SwallowLogger.top(5)) {
            String msg = s.lastMessage();
            if (msg != null && msg.length() > 90) {
                msg = msg.substring(0, 90) + "...";
            }
            long count = s.count();
            String finalMsg = msg;
            source.sendSuccess(() -> Component.literal(String.format("  x%d %s", count, finalMsg)), false);
        }

        for (String line : SwallowLogger.recent()) {
            source.sendSuccess(() -> Component.literal("  recent: " + line), false);
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int testCrash(CommandSourceStack source) {
        CrashKeeperMod.requestTestCrash();
        source.sendSuccess(() -> Component.literal(
                "[CrashKeeper] 次のtickで意図的なNullPointerExceptionを投げます。握り潰されて続行するはずです"), false);
        return Command.SINGLE_SUCCESS;
    }
}
