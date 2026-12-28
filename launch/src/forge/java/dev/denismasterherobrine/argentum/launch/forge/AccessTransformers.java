package dev.denismasterherobrine.argentum.launch.forge;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.cache.ClassBytes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraftforge.accesstransformer.AccessTransformer;
import net.minecraftforge.accesstransformer.AccessTransformerEngine;
import net.minecraftforge.accesstransformer.Target;
import net.minecraftforge.accesstransformer.parser.AccessTransformerList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Forge looks through every entry of every mod for each class it loads: which classes have entries, and what those say.
final class AccessTransformers {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/gate");

    private record Index(int entries, Map<String, Long> byClass) {}

    private static volatile Index index;
    private static volatile Map<Target<?>, AccessTransformer> all;
    private static volatile boolean broken;

    private AccessTransformers() {}

    // Null if that is not known.
    static Boolean has(String internalName) {
        Index known = index();
        return known == null ? null : known.byClass().containsKey(internalName);
    }

    // 0 if that is not known.
    static long fingerprint(String internalName) {
        Index known = index();
        Long entries = known == null ? null : known.byClass().get(internalName);
        return known == null ? 0 : entries == null ? 1 : entries;
    }

    private static Index index() {
        if (broken) {
            return null;
        }
        try {
            Map<Target<?>, AccessTransformer> entries = all;
            if (entries == null) {
                entries = entries();
                all = entries;
            }
            Index known = index;
            if (known == null || known.entries() != entries.size()) {
                known = make(entries);
                index = known;
            }
            return known;
        } catch (Throwable t) {
            broken = true;
            LOG.info("Forge's access transformers could not be indexed; they are looked up as usual ({})", t.toString());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Target<?>, AccessTransformer> entries() throws Throwable {
        Object list = Internals.getField(AccessTransformerEngine.INSTANCE, AccessTransformerEngine.class, "masterList", AccessTransformerList.class);
        return (Map<Target<?>, AccessTransformer>) Internals.getField(list, AccessTransformerList.class, "accessTransformers", Map.class);
    }

    private static synchronized Index make(Map<Target<?>, AccessTransformer> entries) throws Throwable {
        var lookup = Internals.lookup();
        var access = lookup.findGetter(AccessTransformer.class, "targetAccess", AccessTransformer.Modifier.class);
        var fin = lookup.findGetter(AccessTransformer.class, "targetFinalState", AccessTransformer.FinalState.class);
        Map<String, List<String>> texts = new HashMap<>();
        int size = entries.size();
        for (Map.Entry<Target<?>, AccessTransformer> e : entries.entrySet()) {
            Target<?> target = e.getKey();
            Object modifier = access.invoke(e.getValue());
            Object finality = fin.invoke(e.getValue());
            texts.computeIfAbsent(target.getASMType().getInternalName(), k -> new ArrayList<>())
                    .add(target.getType() + " " + target.targetName() + " " + modifier + " " + finality);
        }
        Map<String, Long> byClass = new HashMap<>(texts.size() * 2);
        texts.forEach((name, lines) -> {
            lines.sort(null);
            long h = 0x41543437L;
            for (String line : lines) {
                h = ClassBytes.mixStrong(h, line);
            }
            byClass.put(name, h == 0 || h == 1 ? 2 : h);
        });
        return new Index(size, byClass);
    }
}
