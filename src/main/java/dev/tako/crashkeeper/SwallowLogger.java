package dev.tako.crashkeeper;

import com.mojang.logging.LogUtils;
import dev.tako.crashkeeper.config.CrashKeeperConfig;
import net.minecraft.ReportedException;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 例外握り潰しの記録・スロットル・安全弁。
 *
 * <p>握るかどうかの判断（config確認）はMixin側で行い、このクラスは記録とログに専念する。
 * このクラス自体が握り対象のクリティカルパスにいるため、config参照も防御する
 * （config未ロード時は既定値で動作）。</p>
 */
public final class SwallowLogger {
    public static final Logger LOGGER = LogUtils.getLogger();

    /**
     * 個別スイッチで握りを無効化された例外のマーク。
     * 最後の防衛線（サーバーtick全体握り）ではこの例外を握り直さない。
     */
    public static final class Disabled extends RuntimeException {
        public Disabled(Throwable cause) {
            super(cause);
        }
    }

    /** 署名ごとの統計（status表示用）。 */
    public record SignatureStats(String lastMessage, long count, long firstMs, long lastMs, String signature) {
    }

    private static final int RECENT_LIMIT = 10;
    private static final Object RECENT_LOCK = new Object();

    /** signature -> [count, firstMs, lastMs]。 */
    private static final Map<String, long[]> COUNTS = new ConcurrentHashMap<>();
    private static final Map<String, String> LAST_MESSAGES = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_LOG_MS = new ConcurrentHashMap<>();
    private static final AtomicLong TOTAL = new AtomicLong();
    private static final AtomicLong PREVENTED = new AtomicLong();
    private static final Map<String, long[]> PREVENTED_COUNTS = new ConcurrentHashMap<>();
    private static final Deque<String> RECENT = new ArrayDeque<>();

    // 安全弁カウンタ（サーバースレッド専用・beginTick()でリセット）
    private static long processedTicks = 0;
    private static int swallowsThisTick = 0;

    private SwallowLogger() {
    }

    /** 各tickの開始時にMixinから呼ぶ。tickあたりの安全弁カウンタをリセットする。 */
    public static void beginTick() {
        processedTicks++;
        swallowsThisTick = 0;
    }

    /**
     * 例外を握って記録する。同一tickでの握り上限を超えた場合は RuntimeException で投げ直し、
     * サーバーを通常どおりクラッシュさせる（無限握りの安全弁）。
     */
    public static void record(Throwable thrown, String context) {
        long now = System.currentTimeMillis();
        Throwable cause = unwrap(thrown);
        // JVMの致命的なエラーは握らず通常どおりクラッシュさせる（スタック溢れだけは回復可能なので握る）
        if (cause instanceof VirtualMachineError && !(cause instanceof StackOverflowError)) {
            throw (Error) cause;
        }
        String signature = signature(cause);
        String message = cause.toString();

        long total = TOTAL.incrementAndGet();
        long[] stats = COUNTS.computeIfAbsent(signature, k -> new long[]{0, now, now});
        synchronized (stats) {
            stats[0]++;
            stats[2] = now;
        }
        LAST_MESSAGES.put(signature, message);
        pushRecent("[" + total + "] " + context + ": " + message);

        // 安全弁
        int limit = intOf(() -> CrashKeeperConfig.MAX_SWALLOWS_PER_TICK.get(), 3);
        swallowsThisTick++;
        if (swallowsThisTick > limit) {
            LOGGER.error("[CrashKeeper] 同一tickでの握り上限({})を超えたため例外を投げ直します（サーバーは通常どおりクラッシュします）",
                    limit, thrown);
            throw new RuntimeException("[CrashKeeper] swallow limit exceeded this tick", thrown);
        }

        // ログ（スロットル付き）。抑制した回は最終出力時刻を更新せず、
        // throttleSec 経過ごとに再度WARNを出す（その間はDEBUGで全件記録）。
        int throttleSec = intOf(() -> CrashKeeperConfig.LOG_THROTTLE_SECONDS.get(), 60);
        String logKey = "swallow:" + signature;
        Long lastLog = LAST_LOG_MS.get(logKey);
        boolean first = lastLog == null;
        boolean suppressed = !first && throttleSec > 0 && now - lastLog < throttleSec * 1000L;

        if (first) {
            LAST_LOG_MS.put(logKey, now);
            LOGGER.error("[CrashKeeper] クラッシュを阻止して続行します: {} の例外を握りました（この原因は合計{}回目）", context, stats[0], cause);
        } else if (suppressed) {
            LOGGER.debug("[CrashKeeper] {} で同種の例外を握り続けています（{}回、{}秒以内の抑制中）",
                    context, stats[0], throttleSec, cause);
        } else {
            LAST_LOG_MS.put(logKey, now);
            LOGGER.warn("[CrashKeeper] クラッシュを阻止して続行します: {} の例外を握りました（この原因は合計{}回目）", context, stats[0], cause);
        }
    }

    /**
     * 例外の握り潰し以外（ピンポイント修正・パケット上限緩和）で
     * クラッシュや切断を回避したことを記録する。
     *
     * <p>ログは {@code key} ごとに {@code logThrottleSeconds} で抑制し、抑制中はDEBUGで出す。
     * 初回とスロットル明けのWARNには、原因MOD特定用の呼び出し元スタックを添えられる。</p>
     *
     * @param key       抑制と回数集計の単位
     * @param message   回避した内容の説明
     * @param withStack 呼び出し元スタックをログに添えるか
     */
    public static void prevented(String key, String message, boolean withStack) {
        long now = System.currentTimeMillis();
        long total = PREVENTED.incrementAndGet();
        long[] stats = PREVENTED_COUNTS.computeIfAbsent(key, k -> new long[]{0, now, now});
        synchronized (stats) {
            stats[0]++;
            stats[2] = now;
        }
        pushRecent("[prevented " + total + "] " + message);

        int throttleSec = intOf(() -> CrashKeeperConfig.LOG_THROTTLE_SECONDS.get(), 60);
        String logKey = "prevented:" + key;
        Long lastLog = LAST_LOG_MS.get(logKey);
        boolean suppressed = lastLog != null && throttleSec > 0 && now - lastLog < throttleSec * 1000L;

        if (suppressed) {
            LOGGER.debug("[CrashKeeper] {}（{}回、{}秒以内の抑制中）", message, stats[0], throttleSec);
        } else {
            LAST_LOG_MS.put(logKey, now);
            if (withStack) {
                LOGGER.warn("[CrashKeeper] {}（この原因は合計{}回目）", message, stats[0], callerTrace());
            } else {
                LOGGER.warn("[CrashKeeper] {}（この原因は合計{}回目）", message, stats[0]);
            }
        }
    }

    /** 呼び出し元（原因MOD）を特定するためのスタック。ログに出すときだけ生成する。 */
    private static Throwable callerTrace() {
        return new Throwable("CrashKeeper: 呼び出し元スタック");
    }

    /** ピンポイント修正・上限緩和で回避した合計回数。 */
    public static long preventedTotal() {
        return PREVENTED.get();
    }

    public static long total() {
        return TOTAL.get();
    }

    public static long processedTicks() {
        return processedTicks;
    }

    /** 発生回数の多い原因を降順で返す。 */
    public static List<SignatureStats> top(int limit) {
        List<SignatureStats> list = new ArrayList<>();
        for (Map.Entry<String, long[]> e : COUNTS.entrySet()) {
            long[] s = e.getValue();
            synchronized (s) {
                list.add(new SignatureStats(LAST_MESSAGES.get(e.getKey()), s[0], s[1], s[2], e.getKey()));
            }
        }
        list.sort(Comparator.comparingLong((SignatureStats x) -> -x.count()));
        return list.subList(0, Math.min(limit, list.size()));
    }

    /** 直近の握り記録（新しい順）。 */
    public static List<String> recent() {
        synchronized (RECENT_LOCK) {
            return List.copyOf(RECENT);
        }
    }

    // ---- config の安全読み取り（未ロード時は既定値） ----

    public static boolean isEnabled() {
        return bool(() -> CrashKeeperConfig.ENABLED.get(), true);
    }

    public static boolean swallowEntityTicks() {
        return isEnabled() && bool(() -> CrashKeeperConfig.SWALLOW_ENTITY_TICKS.get(), true);
    }

    public static boolean swallowBlockEntityTicks() {
        return isEnabled() && bool(() -> CrashKeeperConfig.SWALLOW_BLOCK_ENTITY_TICKS.get(), true);
    }

    public static boolean swallowLevelTicks() {
        return isEnabled() && bool(() -> CrashKeeperConfig.SWALLOW_LEVEL_TICKS.get(), true);
    }

    public static boolean swallowConnectionTicks() {
        return isEnabled() && bool(() -> CrashKeeperConfig.SWALLOW_CONNECTION_TICKS.get(), true);
    }

    public static boolean fixVanillaNpe() {
        return bool(() -> CrashKeeperConfig.FIX_VANILLA_NPE.get(), true);
    }

    public static boolean fixStorageDrawersRay() {
        return bool(() -> CrashKeeperConfig.FIX_STORAGE_DRAWERS_RAY.get(), true);
    }

    public static boolean fixEntitySectionCme() {
        return bool(() -> CrashKeeperConfig.FIX_ENTITY_SECTION_CME.get(), true);
    }

    public static boolean fixLithiumDistCleaner() {
        return bool(() -> CrashKeeperConfig.FIX_LITHIUM_DIST_CLEANER.get(), true);
    }

    // ---- 内部 ----

    private static boolean bool(Supplier<Boolean> value, boolean def) {
        try {
            return value.get();
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static int intOf(Supplier<Integer> value, int def) {
        try {
            return value.get();
        } catch (RuntimeException e) {
            return def;
        }
    }

    /** vanillaがCrashReportにくるんだ例外（ReportedException）の中身を取り出す。 */
    private static Throwable unwrap(Throwable t) {
        if (t instanceof ReportedException re) {
            try {
                Throwable inner = re.getReport().getException();
                if (inner != null && inner != t) {
                    return inner;
                }
            } catch (RuntimeException ignored) {
                // 取り出せなければ元の例外のまま扱う
            }
        }
        return t;
    }

    /** 同一原因の判定用署名: 例外クラス + スタック上位3フレーム。 */
    private static String signature(Throwable t) {
        StackTraceElement[] st = t.getStackTrace();
        StringBuilder sb = new StringBuilder(t.getClass().getName());
        for (int i = 0; i < Math.min(3, st.length); i++) {
            sb.append('|').append(st[i].getClassName()).append('.').append(st[i].getMethodName())
                    .append(':').append(st[i].getLineNumber());
        }
        return sb.toString();
    }

    private static void pushRecent(String line) {
        synchronized (RECENT_LOCK) {
            RECENT.addFirst(line);
            while (RECENT.size() > RECENT_LIMIT) {
                RECENT.pollLast();
            }
        }
    }
}
