package dev.tako.crashkeeper.util;

import it.unimi.dsi.fastutil.longs.AbstractLongIterator;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongConsumer;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongPredicate;
import it.unimi.dsi.fastutil.longs.LongSet;

import java.util.Collection;
import java.util.NoSuchElementException;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * {@link LongOpenHashSet} を内部に持つ、走査をスナップショット方式にした {@link LongSet}。
 *
 * <p>fastutil の LongOpenHashSet は走査中に構造変更（rehash を伴う add/remove）があると、
 * イテレータが古い配列を新しい mask で参照して ArrayIndexOutOfBoundsException を投げたり、
 * 逆に新しい配列を古い mask で参照して不整合を起こしたりする。
 * TLM の {@code PersistentEntitySectionManagerMixin}（chunksToUnload.forEach 中に
 * メイドのテレポートで chunksToUnload が変更される）や、同じパターンを使うMODの対策として、
 * 走査前に配列へコピーし、各要素の処理前に現在も含まれているか確認する。</p>
 */
public final class SafeLongSet implements LongSet {

    private final LongOpenHashSet delegate;

    public SafeLongSet(LongSet source) {
        this.delegate = new LongOpenHashSet(source);
    }

    // ---- 走査（スナップショット） ----

    @Override
    public void forEach(LongConsumer action) {
        long[] snapshot = this.delegate.toLongArray();
        for (long value : snapshot) {
            if (this.delegate.contains(value)) {
                action.accept(value);
            }
        }
    }

    @Override
    public void forEach(Consumer<? super Long> action) {
        long[] snapshot = this.delegate.toLongArray();
        for (long value : snapshot) {
            if (this.delegate.contains(value)) {
                action.accept(value);
            }
        }
    }

    @Override
    public boolean removeIf(LongPredicate filter) {
        long[] snapshot = this.delegate.toLongArray();
        boolean changed = false;
        for (long value : snapshot) {
            if (this.delegate.contains(value) && filter.test(value)) {
                if (this.delegate.remove(value)) {
                    changed = true;
                }
            }
        }
        return changed;
    }

    @Override
    public boolean removeIf(Predicate<? super Long> filter) {
        long[] snapshot = this.delegate.toLongArray();
        boolean changed = false;
        for (long value : snapshot) {
            if (this.delegate.contains(value) && filter.test(value)) {
                if (this.delegate.remove(value)) {
                    changed = true;
                }
            }
        }
        return changed;
    }

    @Override
    public LongIterator iterator() {
        long[] snapshot = this.delegate.toLongArray();
        return new AbstractLongIterator() {
            private int index;
            private boolean hasLast;
            private long last;

            @Override
            public boolean hasNext() {
                while (this.index < snapshot.length && !SafeLongSet.this.delegate.contains(snapshot[this.index])) {
                    this.index++;
                }
                return this.index < snapshot.length;
            }

            @Override
            public long nextLong() {
                if (!this.hasNext()) {
                    throw new NoSuchElementException();
                }
                this.last = snapshot[this.index++];
                this.hasLast = true;
                return this.last;
            }

            @Override
            public void remove() {
                if (!this.hasLast) {
                    throw new IllegalStateException();
                }
                SafeLongSet.this.delegate.remove(this.last);
                this.hasLast = false;
            }
        };
    }

    // ---- LongCollection / Set の委譲 ----

    @Override
    public int size() {
        return this.delegate.size();
    }

    @Override
    public boolean isEmpty() {
        return this.delegate.isEmpty();
    }

    @Override
    public void clear() {
        this.delegate.clear();
    }

    @Override
    public boolean add(long k) {
        return this.delegate.add(k);
    }

    @Override
    public boolean contains(long k) {
        return this.delegate.contains(k);
    }

    @Override
    public boolean remove(long k) {
        return this.delegate.remove(k);
    }

    @Override
    public boolean rem(long k) {
        return this.delegate.rem(k);
    }

    @Override
    public long[] toLongArray() {
        return this.delegate.toLongArray();
    }

    @Override
    public long[] toLongArray(long[] a) {
        return this.delegate.toLongArray(a);
    }

    @Override
    public long[] toArray(long[] a) {
        return this.delegate.toArray(a);
    }

    @Override
    public Object[] toArray() {
        return this.delegate.toArray();
    }

    @Override
    public <T> T[] toArray(T[] a) {
        return this.delegate.toArray(a);
    }

    @Override
    public boolean addAll(LongCollection c) {
        return this.delegate.addAll(c);
    }

    @Override
    public boolean containsAll(LongCollection c) {
        return this.delegate.containsAll(c);
    }

    @Override
    public boolean removeAll(LongCollection c) {
        return this.delegate.removeAll(c);
    }

    @Override
    public boolean retainAll(LongCollection c) {
        return this.delegate.retainAll(c);
    }

    @Override
    public boolean addAll(Collection<? extends Long> c) {
        return this.delegate.addAll(c);
    }

    @Override
    public boolean containsAll(Collection<?> c) {
        return this.delegate.containsAll(c);
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        return this.delegate.removeAll(c);
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        return this.delegate.retainAll(c);
    }

    @Override
    public boolean contains(Object o) {
        return this.delegate.contains(o);
    }

    @Override
    public boolean add(Long k) {
        return this.delegate.add(k);
    }

    @Override
    public boolean remove(Object o) {
        return this.delegate.remove(o);
    }

    @Override
    public boolean equals(Object o) {
        return this.delegate.equals(o);
    }

    @Override
    public int hashCode() {
        return this.delegate.hashCode();
    }
}
