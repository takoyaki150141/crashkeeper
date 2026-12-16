package dev.tako.crashkeeper.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tako.crashkeeper.SwallowLogger;
import dev.tako.crashkeeper.util.SafeLongSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.entity.Visibility;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.function.Consumer;

/**
 * Sable #384 対策: PersistentEntitySectionManager.updateChunkStatus の
 * ConcurrentModificationException を防ぐ。
 *
 * <p>updateChunkStatus はセクション内のエンティティを Stream で走査しながら
 * stopTicking / stopTracking / startTracking / startTicking を呼ぶ。
 * これらのコールバック（EntityLeaveLevelEvent のリスナーやテレポート処理など）が
 * 走査中のエンティティリストを書き換えると、次の要素で CME になりワールドtickごと落ちる。</p>
 *
 * <p>ここでは各走査の前にエンティティをスナップショットしてから処理する。
 * コールバック中に元のリストが変更されても走査は壊れず、残りのエンティティも処理できる。
 * 実際に変更が起きた（＝そのままなら CME になっていた）ときだけ prevented ログを出す。</p>
 */
@Mixin(PersistentEntitySectionManager.class)
public abstract class PersistentEntitySectionManagerMixin {

    @Shadow
    @Final
    EntitySectionStorage<EntityAccess> sectionStorage;

    @Shadow
    @Final
    private Long2ObjectMap<Visibility> chunkVisibility;

    @Shadow
    @Mutable
    private LongSet chunksToUnload;

    @Shadow
    private void ensureChunkQueuedForLoad(long chunkKey) {
    }

    @Shadow
    abstract void stopTicking(EntityAccess entity);

    @Shadow
    abstract void startTicking(EntityAccess entity);

    @Shadow
    abstract void stopTracking(EntityAccess entity);

    @Shadow
    abstract void startTracking(EntityAccess entity);

    /**
     * TLM #1146: chunksToUnload を走査中に変更されても壊れない Set に差し替える。
     * TLM の PersistentEntitySectionManagerMixin は chunksToUnload.forEach の最中に
     * メイドをテレポートして Set を構造変更するため、fastutil のイテレータが
     * ArrayIndexOutOfBoundsException / ConcurrentModificationException を投げる。
     * 該当Mixinのコード自体は書き換えられないので、走査側の Set 実装を安全にする。
     */
    @Inject(method = "<init>", at = @At("RETURN"))
    private void crashkeeper$installSafeChunksToUnload(CallbackInfo ci) {
        if (!SwallowLogger.fixEntitySectionCme()) {
            return;
        }
        LongSet current = this.chunksToUnload;
        if (!(current instanceof SafeLongSet)) {
            this.chunksToUnload = new SafeLongSet(current);
        }
    }

    @WrapMethod(method = "updateChunkStatus(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/entity/Visibility;)V")
    @SuppressWarnings("unchecked")
    private void crashkeeper$safeUpdateChunkStatus(ChunkPos pos, Visibility newVisibility, Operation<Void> original) {
        if (!SwallowLogger.fixEntitySectionCme()) {
            original.call(pos, newVisibility);
            return;
        }

        long chunkKey = pos.toLong();
        if (newVisibility == Visibility.HIDDEN) {
            this.chunkVisibility.remove(chunkKey);
            this.chunksToUnload.add(chunkKey);
        } else {
            this.chunkVisibility.put(chunkKey, newVisibility);
            this.chunksToUnload.remove(chunkKey);
            this.ensureChunkQueuedForLoad(chunkKey);
        }

        List<EntitySection<EntityAccess>> sections =
                this.sectionStorage.getExistingSectionsInChunk(chunkKey).toList();
        for (EntitySection<EntityAccess> section : sections) {
            Visibility oldVisibility = section.updateChunkStatus(newVisibility);
            boolean wasAccessible = oldVisibility.isAccessible();
            boolean nowAccessible = newVisibility.isAccessible();
            boolean wasTicking = oldVisibility.isTicking();
            boolean nowTicking = newVisibility.isTicking();

            if (wasTicking && !nowTicking) {
                crashkeeper$snapshotEach(section, this::stopTicking, pos, oldVisibility, newVisibility);
            }
            if (wasAccessible && !nowAccessible) {
                crashkeeper$snapshotEach(section, this::stopTracking, pos, oldVisibility, newVisibility);
            } else if (!wasAccessible && nowAccessible) {
                crashkeeper$snapshotEach(section, this::startTracking, pos, oldVisibility, newVisibility);
            }
            if (!wasTicking && nowTicking) {
                crashkeeper$snapshotEach(section, this::startTicking, pos, oldVisibility, newVisibility);
            }
        }
    }

    @Unique
    private void crashkeeper$snapshotEach(EntitySection<EntityAccess> section, Consumer<EntityAccess> action,
                                          ChunkPos pos, Visibility oldVisibility, Visibility newVisibility) {
        List<EntityAccess> snapshot = section.getEntities().filter(e -> !e.isAlwaysTicking()).toList();
        if (snapshot.isEmpty()) {
            return;
        }
        for (EntityAccess entity : snapshot) {
            action.accept(entity);
        }
        List<EntityAccess> after = section.getEntities().filter(e -> !e.isAlwaysTicking()).toList();
        if (snapshot.size() != after.size() || !snapshot.equals(after)) {
            SwallowLogger.prevented("fix.entitySectionCme",
                    "クラッシュを回避しました: updateChunkStatus の走査中にエンティティリストが変更されました (chunk "
                            + pos.x + ", " + pos.z + " / " + oldVisibility + "→" + newVisibility
                            + " / " + snapshot.size() + "→" + after.size() + "件 / スナップショットで継続)",
                    true);
        }
    }
}
