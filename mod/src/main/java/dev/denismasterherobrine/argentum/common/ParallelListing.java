package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
//? if <26.3
import java.util.function.Predicate;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.FallbackResourceManager;
//? if >=26.3
/*import net.minecraft.server.packs.resources.ResourceManager;*/

public final class ParallelListing {
    private static final int MIN_NAMESPACES = 16;
    private static final int SORT_AT_ONCE = 1024;
    private static final long PATIENCE_SECONDS = 10;
    private static final ThreadLocal<Boolean> INSIDE = new ThreadLocal<>();
    private static volatile boolean broken;
    private static volatile boolean marked;

    private ParallelListing() {}

    public record ExtensionFilter(String extension) implements /*? if >=26.3 {*/ /*ResourceManager.Selector *//*?} else {*/ Predicate<ResourceLocation> /*?}*/ {
        @Override
        public boolean /*? if >=26.3 {*/ /*isIncluded *//*?} else {*/ test /*?}*/(ResourceLocation location) {
            return location.getPath().endsWith(this.extension);
        }
    }

    public static <V> boolean fill(Map<ResourceLocation, V> into, Collection<FallbackResourceManager> namespaces,
                                   Function<FallbackResourceManager, Map<ResourceLocation, V>> lister, Object filter) {
        if (broken || !(filter instanceof ExtensionFilter) || namespaces.size() < MIN_NAMESPACES || INSIDE.get() != null
                || !LaunchBridge.feature("parallel_resource_listing", true)) {
            return false;
        }
        if (!(into instanceof TreeMap<ResourceLocation, V> sorted) || !sorted.isEmpty() || sorted.comparator() != null) {
            return false;
        }
        long start = System.nanoTime();
        List<FallbackResourceManager> managers = new ArrayList<>(namespaces);
        @SuppressWarnings("unchecked")
        Map<ResourceLocation, V>[] results = new Map[managers.size()];
        Set<Thread> listing = ConcurrentHashMap.newKeySet();
        ForkJoinTask<Void> all = ParallelWork.pool().submit(new Range<>(managers, lister, results, listing, 0, managers.size()));
        while (!all.isDone()) {
            try {
                all.get(PATIENCE_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                // A slow disk can take minutes, but then threads are reading. Given up when all of them wait for something, which this thread may hold.
                if (!all.isDone() && listing.stream().noneMatch(thread -> thread.getState() == Thread.State.RUNNABLE)) {
                    broken = true;
                    LogUtils.getLogger().warn("Listing resources on several threads made no progress; they are listed by the calling thread from now on");
                    return false;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (Exception e) {
                return false;
            }
        }
        if (all.isCompletedAbnormally()) {
            return false;
        }
        int total = 0;
        for (Map<ResourceLocation, V> r : results) {
            total += r.size();
        }
        if (total < SORT_AT_ONCE) {
            for (Map<ResourceLocation, V> r : results) {
                sorted.putAll(r);
            }
        } else {
            @SuppressWarnings("unchecked")
            Map.Entry<ResourceLocation, V>[] entries = new Map.Entry[total];
            int n = 0;
            for (Map<ResourceLocation, V> r : results) {
                for (Map.Entry<ResourceLocation, V> e : r.entrySet()) {
                    entries[n++] = e;
                }
            }
            Arrays.parallelSort(entries, Map.Entry.comparingByKey());
            int unique = keepLastOfEachKey(entries);
            sorted.putAll(new SortedEntries<>(unique == total ? entries : Arrays.copyOf(entries, unique)));
        }
        if (LaunchBridge.feature("verify", false)) {
            verify(sorted, managers, lister);
        }
        if (total > 50_000 && !marked) {
            marked = true;
            LaunchBridge.mark("resources.listing on all cores (" + total + " files of " + managers.size() + " namespaces, "
                    + (System.nanoTime() - start) / 1_000_000L + " ms)");
        }
        return true;
    }

    // A pack may list keys outside the namespace it was asked for, so duplicates do occur; the last one wins.
    private static <V> int keepLastOfEachKey(Map.Entry<ResourceLocation, V>[] entries) {
        int n = 0;
        for (int i = 0; i < entries.length; i++) {
            if (i + 1 < entries.length && entries[i].getKey().compareTo(entries[i + 1].getKey()) == 0) {
                continue;
            }
            entries[n++] = entries[i];
        }
        return n;
    }

    private static <V> void verify(TreeMap<ResourceLocation, V> mine, List<FallbackResourceManager> managers,
                                   Function<FallbackResourceManager, Map<ResourceLocation, V>> lister) {
        Map<ResourceLocation, V> theirs = new TreeMap<>();
        for (FallbackResourceManager m : managers) {
            theirs.putAll(lister.apply(m));
        }
        boolean same = mine.size() == theirs.size();
        Iterator<Map.Entry<ResourceLocation, V>> a = mine.entrySet().iterator();
        Iterator<Map.Entry<ResourceLocation, V>> b = theirs.entrySet().iterator();
        while (same && a.hasNext()) {
            Map.Entry<ResourceLocation, V> x = a.next();
            Map.Entry<ResourceLocation, V> y = b.next();
            same = x.getKey().equals(y.getKey()) && sources(x.getValue()).equals(sources(y.getValue()));
        }
        if (!same) {
            LogUtils.getLogger().error("VERIFY MISMATCH: a listing on all cores differs ({} instead of {} resources)", mine.size(), theirs.size());
        }
    }

    private static String sources(Object value) {
        if (value instanceof net.minecraft.server.packs.resources.Resource r) {
            return r.sourcePackId();
        }
        if (value instanceof List<?> list) {
            StringBuilder sb = new StringBuilder();
            list.forEach(o -> sb.append(sources(o)).append('|'));
            return sb.toString();
        }
        return String.valueOf(value);
    }

    private static final class Range<V> extends RecursiveAction {
        private final List<FallbackResourceManager> managers;
        private final transient Function<FallbackResourceManager, Map<ResourceLocation, V>> lister;
        private final transient Map<ResourceLocation, V>[] results;
        private final transient Set<Thread> listing;
        private final int from;
        private final int to;

        Range(List<FallbackResourceManager> managers, Function<FallbackResourceManager, Map<ResourceLocation, V>> lister, Map<ResourceLocation, V>[] results,
              Set<Thread> listing, int from, int to) {
            this.managers = managers;
            this.lister = lister;
            this.results = results;
            this.listing = listing;
            this.from = from;
            this.to = to;
        }

        @Override
        protected void compute() {
            if (this.to - this.from > 1) {
                int middle = this.from + this.to >>> 1;
                invokeAll(new Range<>(this.managers, this.lister, this.results, this.listing, this.from, middle),
                        new Range<>(this.managers, this.lister, this.results, this.listing, middle, this.to));
                return;
            }
            boolean nested = INSIDE.get() != null;
            INSIDE.set(Boolean.TRUE);
            this.listing.add(Thread.currentThread());
            try {
                this.results[this.from] = this.lister.apply(this.managers.get(this.from));
            } finally {
                if (!nested) {
                    this.listing.remove(Thread.currentThread());
                    INSIDE.remove();
                }
            }
        }
    }

    private static final class SortedEntries<V> extends AbstractMap<ResourceLocation, V> implements SortedMap<ResourceLocation, V> {
        private final Map.Entry<ResourceLocation, V>[] entries;

        SortedEntries(Map.Entry<ResourceLocation, V>[] entries) {
            this.entries = entries;
        }

        @Override
        public Comparator<? super ResourceLocation> comparator() {
            return null;
        }

        @Override
        public int size() {
            return this.entries.length;
        }

        @Override
        public Set<Map.Entry<ResourceLocation, V>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public Iterator<Map.Entry<ResourceLocation, V>> iterator() {
                    return Arrays.asList(SortedEntries.this.entries).iterator();
                }

                @Override
                public int size() {
                    return SortedEntries.this.entries.length;
                }
            };
        }

        @Override
        public ResourceLocation firstKey() {
            return this.entries[0].getKey();
        }

        @Override
        public ResourceLocation lastKey() {
            return this.entries[this.entries.length - 1].getKey();
        }

        @Override
        public SortedMap<ResourceLocation, V> subMap(ResourceLocation from, ResourceLocation to) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SortedMap<ResourceLocation, V> headMap(ResourceLocation to) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SortedMap<ResourceLocation, V> tailMap(ResourceLocation from) {
            throw new UnsupportedOperationException();
        }
    }
}
