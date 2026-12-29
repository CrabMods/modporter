package com.modporter.names1201;

import com.google.gson.stream.*;
import java.io.*;
import java.util.*;
import javax.lang.model.SourceVersion;
import static com.modporter.names1201.PairedNames.require;

/** Only common, explicitly registered, Java 17 configurations with no existing refmap or plugin. */
public final class MixinConfig {
    private MixinConfig() {}

    public static Set<String> sources(String text) throws IOException {
        try (var in = new JsonReader(new StringReader(text))) {
            Set<String> keys = new HashSet<>(), classes = new HashSet<>();
            String pkg = null;
            in.beginObject();
            while (in.hasNext()) {
                String key = in.nextName();
                require(keys.add(key), "Duplicate Mixin key");
                switch (key) {
                    case "package" -> pkg = string(in);
                    case "compatibilityLevel" -> require(string(in).equals("JAVA_17"), "Expected JAVA_17");
                    case "required" -> require(in.nextBoolean(), "Optional Mixin configuration");
                    case "mixins" -> {
                        in.beginArray();
                        while (in.hasNext()) require(classes.add(string(in)), "Duplicate Mixin class");
                        in.endArray();
                    }
                    default -> throw new IllegalArgumentException("Unowned Mixin key " + key);
                }
            }
            in.endObject();
            require(in.peek() == JsonToken.END_DOCUMENT && keys.size() == 4 && pkg != null &&
                    SourceVersion.isName(pkg) && !classes.isEmpty(), "Incomplete Mixin config");
            Set<String> paths = new HashSet<>();
            for (var name : classes) {
                require(SourceVersion.isName(name), "Invalid Mixin source name");
                paths.add("src/main/java/" + (pkg + "." + name).replace('.', '/') + ".java");
            }
            return Set.copyOf(paths);
        } catch (IllegalStateException e) {
            throw new IllegalArgumentException("Invalid Mixin config", e);
        }
    }

    private static String string(JsonReader in) throws IOException {
        require(in.peek() == JsonToken.STRING, "Expected Mixin string");
        return in.nextString();
    }
}
