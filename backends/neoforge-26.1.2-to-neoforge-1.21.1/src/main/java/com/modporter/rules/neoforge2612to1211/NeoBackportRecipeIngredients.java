package com.modporter.rules.neoforge2612to1211;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Lossless projection of the direct vanilla ingredient carrier for exactly NeoForge 26.1.2 -> 1.21.1. */
final class NeoBackportRecipeIngredients {
    private static final String SHAPED = "minecraft:crafting_shaped";
    private static final String SHAPELESS = "minecraft:crafting_shapeless";
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Set<String> CATEGORIES = Set.of("building", "redstone", "equipment", "misc");
    private static final Set<String> COOKING = Set.of("minecraft:smelting", "minecraft:blasting",
        "minecraft:smoking", "minecraft:campfire_cooking");
    private static final Set<String> COOKING_CATEGORIES = Set.of("food", "blocks", "misc");
    private static final Gson OUTPUT = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final long MAX_RECIPE_BYTES = 1_048_576;
    // Version-owned stock registry evidence already shared in the packaged engine.
    // Reuse these exact repository facts, rather than ship a second list that may drift.
    private static final String ITEM_EVIDENCE =
        "/rules/neoforge2612to1211/vanilla-item-ids.json";
    private static final Pattern STOCK_ID = Pattern.compile("minecraft:[a-z0-9_./-]+");
    private static final Pattern SHA256 = Pattern.compile("[a-f0-9]{64}");
    private static final Pattern STOCK_FIELD = Pattern.compile("[A-Z][A-Z0-9_]*");
    private NeoBackportRecipeIngredients() {}

    record Edit(Path file, String before, String after) {}
    record Plan(List<Edit> edits, List<String> errors) {
        Plan { edits = List.copyOf(edits); errors = List.copyOf(errors); }
    }

    static Plan plan(Path module) throws IOException {
        return plan(module, null);
    }

    static Plan plan(Path module, NeoBackportStaticItemFactories.RecipeResultIdentity owned) throws IOException {
        if (owned != null) owned.checkStage(module);
        return plan(module, owned, Map.of());
    }

    static Plan plan(Path module, NeoBackportStaticItemFactories.RecipeResultIdentity owned,
                     Map<String, Integer> modOwnedItems) throws IOException {
        if (owned != null) owned.checkStage(module);
        var edits = new ArrayList<Edit>();
        var errors = new ArrayList<String>();
        var logicalIds = new HashSet<String>();
        Path src = module.resolve("src");
        require(!Files.isSymbolicLink(module) && !Files.isSymbolicLink(src), "linked recipe source root");
        if (!Files.exists(src)) return new Plan(edits, errors);
        require(Files.isDirectory(src), "source root is not a directory");
        Set<String> itemIdentity = commonStockItemIds();
        try (var sets = Files.list(src)) {
            for (Path set : sets.sorted().toList()) {
                Path resources = set.resolve("resources");
                require(!Files.isSymbolicLink(set) && !Files.isSymbolicLink(resources), "linked resource source set");
                Path data = resources.resolve("data");
                require(!Files.isSymbolicLink(data), "linked recipe data root");
                if (!Files.isDirectory(data)) continue;
                try (var namespaces = Files.list(data)) {
                    for (Path ns : namespaces.sorted().toList()) {
                        require(!Files.isSymbolicLink(ns), "linked data namespace");
                        if (!Files.isDirectory(ns)) continue;
                        Path recipes = ns.resolve("recipe");
                        require(!Files.isSymbolicLink(recipes), "linked recipe root");
                        if (!Files.isDirectory(recipes)) continue;
                        try (Stream<Path> paths = Files.walk(recipes)) {
                            for (Path file : paths.sorted().toList()) {
                                require(!Files.isSymbolicLink(file), "linked recipe input");
                                if (!Files.isRegularFile(file) || !file.getFileName().toString().endsWith(".json")) continue;
                                try {
                                    require(set.getFileName().toString().equals("main") ||
                                        set.getFileName().toString().equals("generated"),
                                        "recipe source ownership is not conventional main/generated; resolve its actual Gradle ownership first");
                                    String suffix = recipes.relativize(file).toString().replace('\\', '/');
                                    String recipeId = ns.getFileName() + ":" + suffix.substring(0, suffix.length() - 5);
                                    require(ID.matcher(recipeId).matches() && logicalIds.add(recipeId), "invalid or duplicate recipe id");
                                    require(Files.size(file) <= MAX_RECIPE_BYTES, "recipe exceeds bounded review size");
                                    String before = Files.readString(file);
                                    String after = project(before, itemIdentity, owned, modOwnedItems, ns.getFileName().toString());
                                    if (!before.equals(after)) edits.add(new Edit(file, before, after));
                                } catch (IllegalArgumentException | IOException e) {
                                    errors.add(module.relativize(file) + ": " + e.getMessage());
                                }
                            }
                        }
                    }
                }
            }
        }
        return new Plan(edits, errors);
    }

    /** Same item field and native registration key in both audited vanilla versions. */
    private static Set<String> commonStockItemIds() throws IOException {
        try (var resource = NeoBackportRecipeIngredients.class.getResourceAsStream(ITEM_EVIDENCE)) {
            require(resource != null, "missing shared 1.21.1/26.1.2 stock item registration evidence");
            byte[] bytes = resource.readNBytes((int) MAX_RECIPE_BYTES + 1);
            require(bytes.length <= MAX_RECIPE_BYTES, "stock item registration evidence is too large");
            return readItemProof(new String(bytes, StandardCharsets.UTF_8));
        }
    }

    /** A positive identity table only: no inference about names, limits, tag membership, or mods. */
    static Set<String> readItemProof(String evidence) throws IOException {
        JsonObject document = readObject(evidence, "stock item registration evidence");
        require(document.keySet().equals(Set.of("description", "sources", "items")), "unexpected registry evidence schema");
        require(!text(document.get("description"), "stock item registration description").isEmpty(),
            "missing stock item registration description");
        var sources = obj(document.get("sources"), "versioned sources");
        require(sources.keySet().equals(Set.of("1.21.1", "26.1.2")), "wrong stock registry versions");
        for (String version : sources.keySet()) {
            var source = obj(sources.get(version), version);
            require(source.keySet().equals(Set.of("Items", "Blocks")), "incomplete stock item provenance: " + version);
            for (String owner : source.keySet())
                require(SHA256.matcher(text(source.get(owner), owner)).matches(), "invalid source digest");
        }
        Set<String> keys = new HashSet<>();
        var items = obj(document.get("items"), "common stock item registrations");
        for (String field : items.keySet()) {
            String id = text(items.get(field), "stock item registration");
            require(STOCK_FIELD.matcher(field).matches() && STOCK_ID.matcher(id).matches() && keys.add(id),
                "invalid or ambiguous stock item registration");
        }
        require(keys.remove("minecraft:air") && !keys.isEmpty(), "incomplete stock item registry comparison");
        return Set.copyOf(keys);
    }

    /** Public game item identities only for this proof slice, not production readiness. */
    private static void requireItemIdentity(String id, Set<String> itemIdentity, String role) {
        require(itemIdentity.contains(id), "no source/target stock item identity evidence for " + role + ": " + id);
    }

    static String project(String before) throws IOException {
        return project(before, commonStockItemIds(), null, Map.of(), null);
    }

    private static String project(String before, Set<String> itemIdentity,
                                  NeoBackportStaticItemFactories.RecipeResultIdentity owned,
                                  Map<String, Integer> modOwnedItems,
                                  String recipeNamespace) throws IOException {
        JsonObject recipe = readObject(before, "recipe", true);
        String type = text(recipe.get("type"), "serializer id");
        boolean cooking = COOKING.contains(type);
        require(type.equals(SHAPED) || type.equals(SHAPELESS) || cooking, "unsupported recipe serializer: " + type);
        Set<String> allowed = cooking ? Set.of("type","category","group","ingredient","result","experience","cookingtime") :
            type.equals(SHAPED) ? Set.of("type","category","group","key","pattern","result","show_notification") :
            Set.of("type","category","group","ingredients","result");
        require(allowed.containsAll(recipe.keySet()), "unknown recipe fields");
        if (recipe.has("group")) text(recipe.get("group"), "group");
        if (recipe.has("category"))
            require((cooking ? COOKING_CATEGORIES : CATEGORIES).contains(text(recipe.get("category"), "category")), "unknown category");
        if (recipe.has("show_notification")) {
            var n = recipe.get("show_notification");
            require(n.isJsonPrimitive() && n.getAsJsonPrimitive().isBoolean(), "non-boolean notification");
        }
        JsonObject result = obj(recipe.get("result"), "result");
        require(Set.of("id","count").containsAll(result.keySet()), "result components need their own compatibility proof");
        String resultId = text(result.get("id"), "result id");
        require(ID.matcher(resultId).matches(), "non-namespaced result");
        // A candidate-local receipt or verified same-mod DeferredRegister witness admits same-owner items.
        boolean ownedByWitness = owned != null && owned.permitsResult(recipeNamespace, resultId);
        Integer modStackLimit = (recipeNamespace != null && resultId.startsWith(recipeNamespace + ":"))
            ? modOwnedItems.get(resultId) : null;
        if (!ownedByWitness && modStackLimit == null)
            requireItemIdentity(resultId, itemIdentity, "result");
        // Equality of registry identity does not establish the same stack capacity.
        // Preserve omitted or explicit single counts; for proven mod-owned items permit 1..provenMaxStackSize.
        if (result.has("count")) {
            String countRaw = result.get("count").toString();
            if (countRaw.equals("1")) {
                // Always allowed when identity is proven.
            } else if (modStackLimit != null && countRaw.matches("[1-9][0-9]?")) {
                int countVal = Integer.parseInt(countRaw);
                require(countVal >= 1 && countVal <= modStackLimit,
                    "result count " + countVal + " exceeds proven stack limit " + modStackLimit + " for " + resultId);
            } else {
                throw new IllegalArgumentException("result count has no common stack-limit evidence");
            }
        }
        if (cooking) {
            require(recipe.has("category") && recipe.has("experience") && recipe.has("cookingtime"),
                "cooking recipe needs explicit category, experience and time");
            JsonElement xp = recipe.get("experience");
            require(xp.isJsonPrimitive() && xp.getAsJsonPrimitive().isNumber(), "invalid cooking experience");
            BigDecimal experience = xp.getAsBigDecimal();
            require(experience.signum() >= 0 && experience.compareTo(BigDecimal.valueOf(1_000_000)) <= 0 &&
                (experience.signum() == 0 || experience.floatValue() > 0) && Float.isFinite(experience.floatValue()),
                "cooking experience is outside the proven finite nonnegative range");
            JsonElement time = recipe.get("cookingtime");
            require(time.isJsonPrimitive() && time.getAsJsonPrimitive().isNumber() && time.toString().matches("[1-9][0-9]{0,9}") &&
                time.getAsBigDecimal().compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) <= 0, "invalid positive cooking time");
            recipe.add("ingredient", ingredient(recipe.get("ingredient"), itemIdentity, modOwnedItems, recipeNamespace));
        } else if (type.equals(SHAPED)) {
            JsonObject key = obj(recipe.get("key"), "key");
            JsonArray pattern = arr(recipe.get("pattern"), "pattern");
            require(!pattern.isEmpty() && pattern.size() <= 3, "unsupported pattern height");
            Set<String> seen = new HashSet<>();
            int width = -1;
            for (JsonElement row : pattern) {
                String line = text(row, "pattern row");
                if (width < 0) width = line.length();
                require(width >= 1 && width <= 3 && line.length() == width, "unsupported pattern width");
                for (int i = 0; i < line.length(); i++) if (line.charAt(i) != ' ') seen.add(line.substring(i, i+1));
            }
            require(!seen.isEmpty() && seen.equals(key.keySet()), "recipe key and pattern differ");
            for (String glyph : List.copyOf(key.keySet())) key.add(glyph, ingredient(key.get(glyph), itemIdentity, modOwnedItems, recipeNamespace));
        } else {
            var sequence = arr(recipe.get("ingredients"), "ingredients");
            require(!sequence.isEmpty() && sequence.size() <= 9, "unsupported shapeless ingredient count");
            for (int i = 0; i < sequence.size(); i++) sequence.set(i, ingredient(sequence.get(i), itemIdentity, modOwnedItems, recipeNamespace));
        }
        return OUTPUT.toJson(recipe) + "\n";
    }

    private static JsonElement ingredient(JsonElement x, Set<String> itemIdentity,
                                          Map<String, Integer> modOwnedItems, String recipeNamespace) {
        if (x != null && x.isJsonArray()) {
            return alternativeIngredients(x.getAsJsonArray(), itemIdentity, modOwnedItems, recipeNamespace);
        }
        if (x != null && x.isJsonObject()) {
            JsonObject obj = x.getAsJsonObject();
            if (obj.keySet().equals(Set.of("neoforge:ingredient_type", "children")) &&
                text(obj.get("neoforge:ingredient_type"), "compound ingredient type").equals("neoforge:compound")) {
                return alternativeIngredients(arr(obj.get("children"), "compound ingredient children"),
                    itemIdentity, modOwnedItems, recipeNamespace);
            }
        }
        String value = text(x, "direct vanilla ingredient");
        return singleItemIngredient(value, itemIdentity, modOwnedItems, recipeNamespace);
    }

    private static JsonArray alternativeIngredients(JsonArray children, Set<String> itemIdentity,
                                                      Map<String, Integer> modOwnedItems, String recipeNamespace) {
        require(!children.isEmpty(), "empty compound/alternative ingredient");
        var out = new JsonArray();
        for (JsonElement child : children) {
            out.add(singleItemIngredient(text(child, "alternative item ingredient"), itemIdentity, modOwnedItems, recipeNamespace));
        }
        return out;
    }

    private static JsonObject singleItemIngredient(String value, Set<String> itemIdentity,
                                                   Map<String, Integer> modOwnedItems, String recipeNamespace) {
        // Registry tags are data-pack inputs. A shared tag name alone cannot establish membership.
        require(!value.startsWith("#"), "no source/target ingredient tag membership evidence: " + value);
        require(ID.matcher(value).matches(), "unproven ingredient id: " + value);
        boolean owned = recipeNamespace != null && value.startsWith(recipeNamespace + ":") && modOwnedItems.containsKey(value);
        if (!owned) requireItemIdentity(value, itemIdentity, "ingredient");
        var out = new JsonObject();
        out.addProperty("item", value);
        return out;
    }

    /** Only the exact native dual resource/data pack envelope with an ordinary literal description. */
    static String packMetadata(String before, int sourceResources, int sourceResourcesMinor, int sourceData,
                               int sourceDataMinor, int targetResources, int targetData) throws IOException {
        var root = readObject(before, "pack metadata");
        require(root.keySet().equals(Set.of("pack")), "pack filters, overlays or other ownership need a dedicated proof");
        var pack = obj(root.get("pack"), "pack");
        var keys = pack.keySet();
        require(keys.equals(Set.of("description", "min_format", "max_format")) ||
            keys.equals(Set.of("description", "min_format", "max_format", "_comment")), "unknown native pack metadata shape");
        // NeoForge 1.21.1's mod-pack codec reads only description, pack_format and supported_formats.
        // Retain a literal authored documentation field exactly as a decoded string; no other extension is admitted.
        if (keys.contains("_comment")) text(pack.get("_comment"), "simple pack documentation");
        text(pack.get("description"), "simple pack description");
        require(formatMatches(pack.get("min_format"), sourceResources, sourceResourcesMinor) &&
            formatMatches(pack.get("max_format"), sourceData, sourceDataMinor), "pack format does not bind source platform");
        pack.remove("min_format");
        pack.remove("max_format");
        pack.addProperty("pack_format", targetData);
        var compatible = new JsonObject();
        compatible.addProperty("min_inclusive", targetResources);
        compatible.addProperty("max_inclusive", targetData);
        pack.add("supported_formats", compatible);
        return OUTPUT.toJson(root) + "\n";
    }

    private static boolean formatMatches(JsonElement node, int major, int minor) {
        var pair = arr(node, "pack format pair");
        return pair.size() == 2 && pair.get(0).toString().equals(Integer.toString(major)) &&
            pair.get(1).toString().equals(Integer.toString(minor));
    }

    static JsonObject readObject(String text, String name) throws IOException {
        return readObject(text, name, false);
    }

    private static JsonObject readObject(String text, String name, boolean recipe) throws IOException {
        return obj(readDocument(text, recipe), name);
    }

    static JsonElement readDocument(String text, boolean recipe) throws IOException {
        try (var reader = new JsonReader(new StringReader(text))) {
            reader.setLenient(false);
            JsonElement result = read(reader, 0, recipe, false);
            require(reader.peek() == JsonToken.END_DOCUMENT, "trailing JSON data");
            return result;
        }
    }

    /** Streaming with explicit duplicate rejection; an ordinary tree parser can discard duplicate input. */
    private static JsonElement read(JsonReader reader, int depth, boolean recipe, boolean preserveNumberToken) throws IOException {
        require(depth <= 20, "JSON nesting exceeds review limit");
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                var o = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String member = reader.nextName();
                    require(!o.has(member), "duplicate JSON member: " + member);
                    // The cooking codec decodes a float; decimal normalization loses signed zero.
                    o.add(member, read(reader, depth + 1, recipe, recipe && depth == 0 && member.equals("experience")));
                }
                reader.endObject();
                yield o;
            }
            case BEGIN_ARRAY -> {
                var a = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) a.add(read(reader, depth + 1, recipe, false));
                reader.endArray();
                yield a;
            }
            case STRING -> new JsonPrimitive(reader.nextString());
            case NUMBER -> {
                String n = reader.nextString();
                require(n.length() <= 30 && !n.toLowerCase(Locale.ROOT).contains("e"), "unsupported numeric form");
                yield preserveNumberToken ? JsonParser.parseString(n) : new JsonPrimitive(new BigDecimal(n));
            }
            case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
            case NULL -> { reader.nextNull(); yield JsonNull.INSTANCE; }
            default -> throw new IllegalArgumentException("invalid JSON value");
        };
    }

    private static JsonObject obj(JsonElement v, String what) {
        require(v != null && v.isJsonObject(), "expected object: " + what);
        return v.getAsJsonObject();
    }
    private static JsonArray arr(JsonElement v, String what) {
        require(v != null && v.isJsonArray(), "expected array: " + what);
        return v.getAsJsonArray();
    }
    private static String text(JsonElement v, String what) {
        require(v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString(), "expected string: " + what);
        return v.getAsString();
    }
    private static void require(boolean valid, String warning) {
        if (!valid) throw new IllegalArgumentException(warning);
    }
}
