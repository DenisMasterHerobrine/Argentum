package dev.denismasterherobrine.argentum.client;

import it.unimi.dsi.fastutil.objects.AbstractObject2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class ConcurrentObject2IntMap<K> extends AbstractObject2IntMap<K> {
    private final ConcurrentHashMap<K, Integer> map;

    public ConcurrentObject2IntMap(Object2IntMap<K> initial) {
        this.map = new ConcurrentHashMap<>(Math.max(16, initial.size() * 2));
        defaultReturnValue(initial.defaultReturnValue());
        for (Object2IntMap.Entry<K> e : initial.object2IntEntrySet()) {
            map.put(e.getKey(), e.getIntValue());
        }
    }

    @Override
    public int getInt(Object key) {
        Integer value = map.get(key);
        return value == null ? defRetValue : value;
    }

    @Override
    public int put(K key, int value) {
        Integer old = map.put(key, value);
        return old == null ? defRetValue : old;
    }

    @Override
    public int removeInt(Object key) {
        Integer old = map.remove(key);
        return old == null ? defRetValue : old;
    }

    @Override
    public boolean containsKey(Object key) {
        return map.containsKey(key);
    }

    @Override
    public int size() {
        return map.size();
    }

    @Override
    public void clear() {
        map.clear();
    }

    public Object2IntOpenHashMap<K> toOpenHashMap() {
        Object2IntOpenHashMap<K> copy = new Object2IntOpenHashMap<>(map.size());
        copy.defaultReturnValue(defRetValue);
        map.forEach((k, v) -> copy.put(k, v.intValue()));
        return copy;
    }

    @Override
    public ObjectSet<Object2IntMap.Entry<K>> object2IntEntrySet() {
        ObjectOpenHashSet<Object2IntMap.Entry<K>> entries = new ObjectOpenHashSet<>(map.size());
        for (Map.Entry<K, Integer> e : map.entrySet()) {
            entries.add(new BasicEntry<>(e.getKey(), e.getValue()));
        }
        return entries;
    }
}
