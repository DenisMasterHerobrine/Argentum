package dev.denismasterherobrine.argentum.common;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ForkJoinTask;

public final class ExtraSoundsCache {
    private record Parsed(String text, JsonObject json) {}

    private static volatile ForkJoinTask<Parsed> task;

    private ExtraSoundsCache() {}

    public static void start(String minecraftVersion) {
        if (!LaunchBridge.feature("mod_runtime_fixes", true) || !OtherMods.loaded("extrasounds")) {
            return;
        }
        Path file = Path.of(System.getProperty("java.io.tmpdir"), ".minecraft", minecraftVersion, "NeoForge", "extrasounds.cache");
        task = ParallelWork.pool().submit(() -> {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            StringBuilder text = new StringBuilder((int) Files.size(file));
            try (BufferedReader reader = Files.newBufferedReader(file)) {
                for (String line; (line = reader.readLine()) != null; ) {
                    text.append(line);
                }
            }
            String s = text.toString();
            return new Parsed(s, JsonParser.parseString(s).getAsJsonObject());
        });
    }

    public static JsonObject take(CharSequence text) {
        ForkJoinTask<Parsed> t = task;
        task = null;
        if (t == null) {
            return null;
        }
        try {
            Parsed parsed = t.join();
            if (parsed != null && parsed.text().contentEquals(text)) {
                LaunchBridge.mark("compat.extrasounds.cache parsed ahead (" + parsed.json().size() + " entries)");
                return parsed.json();
            }
        } catch (RuntimeException | Error e) {
            // ExtraSounds parses it itself and reports the problem
        }
        return null;
    }
}
