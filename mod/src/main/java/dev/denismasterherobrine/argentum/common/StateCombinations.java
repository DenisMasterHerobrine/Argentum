package dev.denismasterherobrine.argentum.common;

import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.minecraft.world.level.block.state.properties.Property;

public final class StateCombinations {
    public static final boolean VERIFY = LaunchBridge.feature("verify", false);

    private StateCombinations() {}

    public static void forEach(Collection<Property<?>> properties, Consumer<List<Pair<Property<?>, Comparable<?>>>> action) {
        int n = properties.size();
        @SuppressWarnings("unchecked")
        Pair<Property<?>, Comparable<?>>[][] choices = new Pair[n][];
        int p = 0;
        for (Property<?> property : properties) {
            Collection<? extends Comparable<?>> values = property.getPossibleValues();
            @SuppressWarnings("unchecked")
            Pair<Property<?>, Comparable<?>>[] own = new Pair[values.size()];
            int v = 0;
            for (Comparable<?> value : values) {
                own[v++] = Pair.of(property, value);
            }
            if (v == 0) {
                return;
            }
            choices[p++] = own;
        }
        @SuppressWarnings("unchecked")
        Pair<Property<?>, Comparable<?>>[] current = new Pair[n];
        int[] index = new int[n];
        for (int i = 0; i < n; i++) {
            current[i] = choices[i][0];
        }
        List<Pair<Property<?>, Comparable<?>>> view = Arrays.asList(current);
        while (true) {
            action.accept(view);
            int i = n - 1;
            while (i >= 0 && ++index[i] == choices[i].length) {
                index[i] = 0;
                current[i] = choices[i][0];
                i--;
            }
            if (i < 0) {
                return;
            }
            current[i] = choices[i][index[i]];
        }
    }

    public static Stream<?> verified(Stream<?> vanilla, Collection<Property<?>> properties) {
        List<Object> theirs = new ArrayList<>(vanilla.toList());
        List<Object> mine = new ArrayList<>();
        forEach(properties, c -> mine.add(new ArrayList<>(c)));
        if (!theirs.equals(mine)) {
            LogUtils.getLogger().error("VERIFY MISMATCH: the combinations of {} differ", properties);
        }
        return theirs.stream();
    }
}
