package com.modporter.rules.forge1182to1192;

import com.modporter.rules.forge1182to1192.HistoricalBiomeStrictJson.NumberToken;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.charset.StandardCharsets.UTF_16LE;

/**
 * A closed family of native, stationary block assets and simple self-drop data.
 * No loaders, opaque model parents, conditions, scripts, overlays or external texture graphs.
 */
final class GeneratedBlockGraph {
    private static final String TOML = "META-INF/mods.toml";
    private static final String CACHE = ".cache/cache";
    private static final String TOKEN = "[a-z0-9_][a-z0-9_-]{0,127}";
    private static final Set<String> VIEWS = Set.of("gui", "ground", "fixed", "head",
            "firstperson_righthand", "thirdperson_righthand", "firstperson_lefthand", "thirdperson_lefthand");
    private static final Set<String> FACES = Set.of("north", "south", "east", "west", "up", "down");

    private GeneratedBlockGraph() {}

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("Unverified native block-resource graph");
    }

    private static String text(byte[] bytes) throws Exception {
        require(bytes != null);
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static Map<String,Object> parse(byte[] bytes) throws Exception {
        require(bytes != null && bytes.length <= 1024 * 1024);
        return HistoricalBiomeStrictJson.parseObject(bytes);
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> object(Object value) {
        require(value instanceof Map<?,?>);
        return (Map<String,Object>)value;
    }

    private static String string(Object value) {
        require(value instanceof String && !((String)value).isBlank());
        return (String)value;
    }

    private static void keys(Map<String,Object> map, String... names) {
        require(map.keySet().equals(Set.of(names)));
    }

    private static String local(String resource, String prefix) {
        require(resource.startsWith(prefix));
        String leaf = resource.substring(prefix.length());
        require(leaf.matches(TOKEN));
        return leaf;
    }

    /** Only a single javafml mod with implicit aggregate resource-pack visibility. */
    static Map<String,String> declaration(byte[] bytes) throws Exception {
        String[] rows = text(bytes).replace("\r\n", "\n").split("\n");
        var key = Pattern.compile("([a-zA-Z]+)\\s*=\\s*(?:\"([^\"\\\\\\p{Cntrl}]*)\"|(true|false))");
        var info = new HashMap<String,String>();
        var top = new HashMap<String,String>();
        var section = top;
        for (int i = 0; i < rows.length; ++i) {
            String row = rows[i].strip();
            if (row.isEmpty() || row.startsWith("#")) continue;
            if (row.equals("[[mods]]")) {
                require(section == top);
                section = info;
                continue;
            }
            if (row.equals("[[dependencies." + info.get("modId") + "]]")) {
                require(section != top && info.containsKey("modId"));
                section = new HashMap<>();
                continue;
            }
            if (section == info && row.matches("description\\s*=\\s*'''")) {
                require(section.putIfAbsent("description", "") == null);
                while (++i < rows.length && !rows[i].strip().equals("'''")) require(!rows[i].contains("'''"));
                require(i < rows.length);
                continue;
            }
            var field = key.matcher(row);
            require(field.matches());
            String name = field.group(1);
            require((section == top ? Set.of("modLoader", "loaderVersion", "license", "issueTrackerURL") :
                    section == info ? Set.of("modId", "version", "displayName", "displayURL", "logoFile",
                            "credits", "authors", "description", "updateJSONURL") :
                    Set.of("modId", "mandatory", "versionRange", "ordering", "side")).contains(name));
            require((field.group(3) != null) == name.equals("mandatory"));
            require(section.putIfAbsent(name, field.group(2) == null ? field.group(3) : field.group(2)) == null);
        }
        require("javafml".equals(top.get("modLoader")) && top.containsKey("loaderVersion")
                && top.containsKey("license") && info.containsKey("version"));
        String ns = string(info.get("modId"));
        require(ns.matches("[a-z][a-z0-9_]{1,63}") && !Set.of("minecraft", "forge").contains(ns));
        return info;
    }

    private static double[] vector(Object value, int arity, double min, double max) {
        require(value instanceof List<?> && ((List<?>)value).size() == arity);
        double[] result = new double[arity];
        for (int i = 0; i < arity; ++i) {
            Object atom = ((List<?>)value).get(i);
            require(atom instanceof NumberToken);
            double x = Double.parseDouble(((NumberToken)atom).exact());
            require(x >= min && x <= max);
            result[i] = x;
        }
        return result;
    }

    private static Set<String> geometry(Map<String,Object> model) {
        require(model.containsKey("elements") && Set.of("display", "elements").containsAll(model.keySet()));
        for (var view : object(model.getOrDefault("display", Map.of())).entrySet()) {
            require(VIEWS.contains(view.getKey()));
            var pose = object(view.getValue());
            keys(pose, "rotation", "translation", "scale");
            vector(pose.get("rotation"), 3, -360, 360);
            vector(pose.get("translation"), 3, -16, 16);
            vector(pose.get("scale"), 3, 0, 4);
        }
        var used = new HashSet<String>();
        require(model.get("elements") instanceof List<?>);
        List<?> elements = (List<?>)model.get("elements");
        require(!elements.isEmpty() && elements.size() <= 1024);
        for (Object element : elements) {
            var box = object(element);
            keys(box, "from", "to", "faces");
            double[] from = vector(box.get("from"), 3, -16, 32);
            double[] to = vector(box.get("to"), 3, -16, 32);
            for (int i = 0; i < 3; ++i) require(from[i] <= to[i]);
            var faces = object(box.get("faces"));
            require(!faces.isEmpty() && FACES.containsAll(faces.keySet()));
            for (Object raw : faces.values()) {
                var side = object(raw);
                keys(side, "texture", "uv");
                vector(side.get("uv"), 4, 0, 16);
                used.add(local(string(side.get("texture")), "#"));
            }
        }
        return used;
    }

    private static void png(byte[] bytes) {
        require(bytes != null && bytes.length >= 45);
        var data = ByteBuffer.wrap(bytes);
        require(data.getLong() == 0x89504e470d0a1a0aL && data.getInt() == 13 && data.getInt() == 0x49484452);
        int width = data.getInt(), height = data.getInt();
        require(width > 0 && width <= 4096 && height == width);
        require(data.getLong(bytes.length - 8) == 0x49454e44ae426082L);
    }

    /** Cache hashes are the old generator's UTF-16LE character hashes, not file-byte hashes. */
    private static void cache(Map<String,byte[]> generated, Set<String> produced) throws Exception {
        if (!generated.containsKey(CACHE)) return;
        var listed = new HashSet<String>();
        for (String line : text(generated.get(CACHE)).replace("\r\n", "\n").split("\n")) {
            require(line.matches("[0-9a-f]{40} [a-z0-9_/.-]+"));
            String name = line.substring(41);
            require(produced.contains(name) && listed.add(name));
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1")
                    .digest(text(generated.get(name)).getBytes(UTF_16LE)));
            require(line.startsWith(digest));
        }
        require(listed.equals(produced));
        produced.add(CACHE);
    }

    static int validate(Map<String,byte[]> main, Map<String,byte[]> generated) throws Exception {
        var info = declaration(main.get(TOML));
        String ns = info.get("modId"), assets = "assets/" + ns + "/";
        var observed = new HashSet<>(Set.of(TOML, "pack.mcmeta"));
        if (info.containsKey("logoFile")) {
            String logo = info.get("logoFile");
            require(logo.matches("[a-zA-Z0-9_-]+\\.png"));
            png(main.get(logo));
            observed.add(logo);
        }
        for (String path : main.keySet()) {
            if (path.matches(assets + "lang/[a-z]{2,3}_[a-z]{2,3}\\.json")) {
                var lang = parse(main.get(path));
                require(!lang.isEmpty() && lang.values().stream().allMatch(String.class::isInstance));
                observed.add(path);
            }
        }
        var produced = new HashSet<String>();
        var parents = new HashMap<String,Set<String>>();
        String states = assets + "blockstates/";
        int count = 0;
        for (String state : generated.keySet()) {
            if (!state.startsWith(states) || !state.endsWith(".json")) continue;
            String id = state.substring(states.length(), state.length() - 5);
            require(id.matches(TOKEN) && ++count <= 512);
            String item = assets + "models/item/" + id + ".json";
            String block = assets + "models/block/" + id + ".json";
            String loot = "data/" + ns + "/loot_tables/blocks/" + id + ".json";
            String model = ns + ":block/" + id;
            require(parse(generated.get(state)).equals(Map.of("variants", Map.of("", Map.of("model", model)))));
            require(parse(generated.get(item)).equals(Map.of("parent", model)));
            require(parse(generated.get(loot)).equals(Map.of("type", "minecraft:block", "pools", List.of(Map.of(
                    "rolls", new NumberToken("1.0"), "bonus_rolls", new NumberToken("0.0"),
                    "entries", List.of(Map.of("type", "minecraft:item", "name", ns + ":" + id)),
                    "conditions", List.of(Map.of("condition", "minecraft:survives_explosion")))))));
            var derived = parse(generated.get(block));
            keys(derived, "parent", "textures");
            String owner = local(string(derived.get("parent")), ns + ":block/");
            String path = assets + "models/block/" + owner + ".json";
            if (!parents.containsKey(path)) parents.put(path, geometry(parse(main.get(path))));
            observed.add(path);
            var textures = object(derived.get("textures"));
            var used = new HashSet<>(parents.get(path));
            require(!used.contains("particle") && used.contains(local(string(textures.get("particle")), "#")));
            for (String slot : used) {
                String texture = string(textures.get(slot));
                require(texture.startsWith(ns + ":blocks/") || texture.startsWith(ns + ":block/"));
                local(texture, texture.startsWith(ns + ":blocks/") ? ns + ":blocks/" : ns + ":block/");
                String image = assets + "textures/" + texture.substring(ns.length() + 1) + ".png";
                png(main.get(image));
                observed.add(image);
            }
            used.add("particle");
            require(used.equals(textures.keySet()));
            produced.addAll(Set.of(state, item, block, loot));
        }
        require(count > 0);
        cache(generated, produced);
        require(produced.equals(generated.keySet()) && observed.equals(main.keySet()));
        return count;
    }

    static GeneratedPackArtifacts.Edit metadata(byte[] pristine, byte[] actual, int blocks) throws Exception {
        return splice(pristine, actual, blocks, false);
    }

    static GeneratedPackArtifacts.Edit bootstrap(byte[] pristine, byte[] actual) throws Exception {
        return splice(pristine, actual, 0, true);
    }

    private static GeneratedPackArtifacts.Edit splice(byte[] pristine, byte[] actual, int blocks,
                                                       boolean bootstrap) throws Exception {
        var document = parse(pristine);
        keys(document, "pack");
        var pack = object(document.get("pack"));
        require(Set.of("description", "pack_format", "_comment").containsAll(pack.keySet()));
        string(pack.get("description"));
        if (pack.containsKey("_comment")) require(pack.get("_comment") instanceof String);
        require(Set.of(new NumberToken("3"), new NumberToken("8")).contains(pack.get("pack_format")));
        if (bootstrap) require(new NumberToken("8").equals(pack.get("pack_format")));
        String source = text(pristine);
        // Validate the whole object both before and after the single token splice.
        String delimiter = bootstrap ? "[ \\t\\r\\n]*[,}]" : "[ \\t]*[,}]";
        var field = Pattern.compile("(?m)^[ \\t]*\"pack_format\"[ \\t]*:[ \\t]*([38])(?=" + delimiter + ")")
                .matcher(source);
        require(field.find());
        int start = field.start(1), end = field.end(1);
        String indent = source.substring(field.start(), source.indexOf('"', field.start()));
        require(!field.find());
        String sep = source.contains("\r\n") ? "\r\n" : "\n";
        String target = source.substring(0, start) + "9," + sep + indent + "\"forge:resource_pack_format\": 9,"
                + sep + indent + "\"forge:data_pack_format\": 10" + source.substring(end);
        var expected = new HashMap<>(pack);
        expected.put("pack_format", new NumberToken("9"));
        expected.put("forge:resource_pack_format", new NumberToken("9"));
        expected.put("forge:data_pack_format", new NumberToken("10"));
        require(parse(target.getBytes(UTF_8)).equals(Map.of("pack", expected)));
        require(Arrays.equals(pristine, actual) || Arrays.equals(target.getBytes(UTF_8), actual));
        int line = 1 + (int)source.substring(0, start).chars().filter(c -> c == '\n').count();
        return new GeneratedPackArtifacts.Edit(text(actual), target, line, blocks);
    }
}
