package dev.tako.crashkeeper.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tako.crashkeeper.SwallowLogger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.lang.reflect.Method;

/**
 * Lithium のクラス解析（ReflectionUtil.hasMethodOverride）が、クライアント専用クラスを
 * 参照するメソッドシグネチャに当たったときのクラッシュを防ぐ。
 *
 * <p>TACZ Turrets 4.4.x/4.5.0 の TurretEntity は hasMinigun() 内のラムダの合成メソッドが
 * クライアント専用の GunDisplayInstance を引数に持つ。専用サーバーで
 * Class.getDeclaredMethod がそのメソッドを解決すると、NeoForge の RuntimeDistCleaner が
 * {@code RuntimeException: Attempted to load class ... for invalid dist} を投げる。</p>
 *
 * <p>Lithium は本来 NoClassDefFoundError を捕まえて「解析できないクラス」として安全に諦めるが、
 * RuntimeException は別の catch (Throwable) に入り ReportedException: Lithium Class Analysis として
 * 致命的になる。ここでは dist cleaner 由来の RuntimeException だけを NoClassDefFoundError に
 * 変換し、Lithium 本来のフォールバック経路に乗せる。</p>
 */
@Mixin(targets = "net.caffeinemc.mods.lithium.common.reflection.ReflectionUtil", remap = false)
public abstract class LithiumReflectionPatchMixin {

    @WrapOperation(
            method = "hasMethodOverride",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/lang/Class;getDeclaredMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;"
            ),
            remap = false
    )
    private static Method crashkeeper$handleDistCleaner(Class<?> clazz, String methodName, Class<?>[] methodArgs,
                                                         Operation<Method> original) throws NoSuchMethodException {
        try {
            return original.call(clazz, methodName, methodArgs);
        } catch (RuntimeException e) {
            if (!SwallowLogger.fixLithiumDistCleaner() || !isDistCleanerFailure(e)) {
                throw e;
            }
            SwallowLogger.prevented("fix.lithium.distCleaner",
                    "クラッシュを回避しました: Lithiumのクラス解析でクライアント専用クラスへの参照を検出 ("
                            + clazz.getName() + "#" + methodName + " / " + firstMessage(e) + ")",
                    false);
            NoClassDefFoundError replacement = new NoClassDefFoundError(e.getMessage());
            replacement.initCause(e);
            throw replacement;
        }
    }

    private static boolean isDistCleanerFailure(Throwable throwable) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            String message = current.getMessage();
            if (message != null && message.startsWith("Attempted to load class") && message.contains("for invalid dist")) {
                return true;
            }
        }
        return false;
    }

    private static String firstMessage(Throwable throwable) {
        String message = throwable.getMessage();
        return message != null ? message : throwable.getClass().getName();
    }
}
