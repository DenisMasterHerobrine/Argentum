package dev.denismasterherobrine.argentum.launch.layer;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModOrder {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/layer");
    private static final Map<String, String> UNDECLARED = Map.of("i_architecture", "create");
    private static boolean done;

    private ModOrder() {}

    public static synchronized void orderDependents() {
        LaunchConfig config = LaunchConfig.get();
        if (done || config.disabled || !config.feature("ordered_dependents")) {
            return;
        }
        done = true;
        try {
            LoadingModList list = LoadingModList.get();
            Field field = LoadingModList.class.getDeclaredField("modDependencies");
            @SuppressWarnings("unchecked")
            Map<ModInfo, List<ModInfo>> declared = (Map<ModInfo, List<ModInfo>>) Internals.getField(list, LoadingModList.class, "modDependencies", Map.class);
            List<ModInfo> sorted = list.getMods();
            Map<String, ModInfo> byId = new HashMap<>();
            Map<ModInfo, Integer> position = new IdentityHashMap<>();
            for (ModInfo mod : sorted) {
                position.put(mod, position.size());
                byId.put(mod.getModId(), mod);
            }
            Map<ModInfo, List<ModInfo>> ordered = new HashMap<>(declared);
            int added = 0;
            for (ModInfo mod : sorted) {
                List<ModInfo> before = new ArrayList<>(declared.getOrDefault(mod, List.of()));
                int known = before.size();
                for (IModInfo.ModVersion dependency : mod.getDependencies()) {
                    ModInfo target = byId.get(dependency.getModId());
                    if (target != null && target != mod && dependency.getOrdering() == IModInfo.Ordering.NONE
                            && (dependency.getType() == IModInfo.DependencyType.REQUIRED || dependency.getType() == IModInfo.DependencyType.OPTIONAL)
                            && position.get(target) < position.get(mod) && !before.contains(target)) {
                        before.add(target);
                    }
                }
                ModInfo undeclared = byId.get(UNDECLARED.get(mod.getModId()));
                if (undeclared != null && position.get(undeclared) < position.get(mod) && !before.contains(undeclared)) {
                    before.add(undeclared);
                }
                if (before.size() > known) {
                    LOG.debug("{} also waits for {}", mod.getModId(), before.subList(known, before.size()).stream().map(ModInfo::getModId).toList());
                    added += before.size() - known;
                    ordered.put(mod, List.copyOf(before));
                }
            }
            if (added > 0) {
                Internals.setField(list, field, ordered);
                StartupTimeline.mark("mods.ordered_dependents (" + added + " declared without an order)");
            }
        } catch (Throwable t) {
            LOG.warn("Mods wait for their ordered dependencies only, as usual: FML's mod list is not as expected", t);
        }
    }
}
