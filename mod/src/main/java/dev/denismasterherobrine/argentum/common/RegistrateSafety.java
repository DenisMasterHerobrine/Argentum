package dev.denismasterherobrine.argentum.common;

import com.google.common.collect.ListMultimap;
import com.google.common.collect.Multimap;
import com.google.common.collect.Multimaps;
import com.google.common.collect.SetMultimap;
import com.google.common.collect.Table;
import com.google.common.collect.Tables;
import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;

public final class RegistrateSafety {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String ABSTRACT_REGISTRATE = "com.tterrag.registrate.AbstractRegistrate";
    private static volatile boolean logged;

    private RegistrateSafety() {}

    public static void synchronize(Object registrate) {
        Class<?> c = registrate.getClass();
        while (c != null && !c.getName().equals(ABSTRACT_REGISTRATE)) {
            c = c.getSuperclass();
        }
        if (c == null) {
            return;
        }
        int wrapped = 0;
        for (Field f : c.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            try {
                f.setAccessible(true);
                Object value = f.get(registrate);
                if (value == null || value.getClass().getName().contains("Synchronized")) {
                    continue;
                }
                Object safe = safe(f.getType(), value);
                if (safe != null) {
                    f.set(registrate, safe);
                    wrapped++;
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                LOGGER.debug("Registrate field {} left as it is: {}", f.getName(), e.toString());
            }
        }
        if (!logged && wrapped > 0) {
            logged = true;
            LOGGER.info("Registrate made safe for parallel mod construction ({} collections per registrate)", wrapped);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object safe(Class<?> declared, Object value) {
        if (declared == Table.class && value instanceof Table t) {
            return Tables.synchronizedTable(t);
        }
        if (declared == ListMultimap.class && value instanceof ListMultimap m) {
            return Multimaps.synchronizedListMultimap(m);
        }
        if (declared == SetMultimap.class && value instanceof SetMultimap m) {
            return Multimaps.synchronizedSetMultimap(m);
        }
        if (declared == Multimap.class && value instanceof Multimap m) {
            return Multimaps.synchronizedMultimap(m);
        }
        if (declared == Set.class && value instanceof Set s) {
            return Collections.synchronizedSet(s);
        }
        if (declared == List.class && value instanceof List l) {
            return Collections.synchronizedList(l);
        }
        if (declared == Map.class && value instanceof Map m) {
            return Collections.synchronizedMap(m);
        }
        return null;
    }
}
