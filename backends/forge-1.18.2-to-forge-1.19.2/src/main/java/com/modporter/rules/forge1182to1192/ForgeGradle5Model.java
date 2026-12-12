package com.modporter.rules.forge1182to1192;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.modporter.rules.forge1182to1192.ForgeBuildSupply.check;

/**
 * A deliberately closed declarative subset of the MDK Groovy DSL.
 * Match dependency roles, not global strings; never evaluate a build.
 * Preserve the original spelling, comments and EOLs for everything else.
 */
final class ForgeGradle5Model {
    record Plan(String before, String after, int line, Set<String> roles, boolean layout) {}

    private static final String OLD_JEI = "mezz.jei:jei-1.18.2:9.7.0.195";
    private static final String OLD_CT = "com.blamejared.crafttweaker:CraftTweaker-forge-1.18.2:9.1.140";
    private static final String NEW_CT = "com.blamejared.crafttweaker:CraftTweaker-forge-1.19.2:10.1.56";
    private static final String DOCUMENTATION =
        "com.blamejared.crafttweaker:Crafttweaker_Annotation_Processors-1.18.2:2.0.0.99";
    private static final String RUNTIME = "com.modporter.compat:forge1192-legacy-jei-layout:0.1.0";

    private final ArrayDeque<String> blocks = new ArrayDeque<>();
    private final HashSet<String> facts = new HashSet<>();
    private final HashSet<String> roles = new HashSet<>();
    private final List<String> lines = new ArrayList<>();
    private final String eol;
    private final boolean layout;
    private boolean comment;
    private int firstChange = -1;
    private int line;

    private ForgeGradle5Model(String input, boolean layout) {
        this.layout = layout;
        this.eol = input.contains("\r\n") ? "\r\n" : "\n";
        String flat = input.replace(eol, "");
        check(flat.indexOf('\r') < 0 && flat.indexOf('\n') < 0 && flat.indexOf('\0') < 0,
            "Mixed or invalid line endings");
    }

    private void once(String key) {
        check(facts.add(key), "Repeated build role");
    }

    private boolean has(String key) {
        return facts.contains(key);
    }

    private void require(String... keys) {
        for (String key : keys) check(has(key), "Incomplete build role");
    }

    private static String coordinate(String role) {
        return "mezz.jei:jei-1.19.2-" + role + ":11.81.0.1103";
    }

    private String edit(String text) {
        if (firstChange == -1) firstChange = line;
        return text;
    }

    static Plan plan(String input, boolean layout) {
        var model = new ForgeGradle5Model(input, layout);
        for (String raw : input.split(model.eol, -1)) {
            model.line++;
            check(raw.length() <= 2048 && model.line <= 4096, "Build script is too large");
            model.lines.add(model.rewrite(raw));
        }
        check(model.blocks.isEmpty() && !model.comment, "Unterminated build statement");
        model.require("buildscript", "buildscript.dependencies", "forge-plugin", "apply-forge", "toolchain",
            "minecraft", "mappings", "dependencies", "minecraft-userdev", "jar-reobf");
        check(model.has("mixin-plugin") == model.has("apply-mixin"), "Incomplete mixin plugin");
        check(model.has("jei-compile") == model.has("jei-runtime"), "Incomplete recipe library");
        check(model.has("scripts-compile") || !model.has("scripts-processor"), "Incomplete scripting library");
        if (model.has("scripts-processor") || model.has("doc-processor") || model.has("doc-reflections")
                || model.has("doc-gson") || model.has("compileJava")) {
            model.require("doc-processor", "scripts-processor", "doc-reflections", "doc-gson", "docs-output");
            model.roles.addAll(Set.of("documentation-processor", "documentation-annotations"));
        }
        if (layout) {
            model.require("jei-compile", "repositories");
            model.roles.add("legacy-layout");
        }
        model.roles.addAll(Set.of("forge-gradle", "userdev-43.5.0"));
        return new Plan(input, String.join(model.eol, model.lines), model.firstChange, Set.copyOf(model.roles), layout);
    }

    // No escaping, multiline constants, slash strings, partial block comments
    // or semicolon lists. Only explicitly admitted literals may contain '$'.
    private String rewrite(String raw) {
        String stripped = raw.strip();
        if (comment || stripped.startsWith("/*")) {
            String text = comment ? stripped : stripped.substring(2);
            check(!text.contains("/*"), "Nested build comment");
            int end = text.indexOf("*/");
            check(end < 0 || end == text.length() - 2, "Partial build comment");
            comment = end < 0;
            return raw;
        }
        char quote = 0;
        int end = raw.length();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (quote == 0 && raw.startsWith("//", i)) {
                end = i;
                break;
            }
            check(c == '\t' || c >= 32 && c < 127, "Unsupported build token");
            check(c != '\\' && c != ';' && !raw.startsWith("/*", i) && !raw.startsWith("*/", i),
                "Multiline or compound build statement");
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') {
                quote = c;
            }
        }
        check(quote == 0, "Unterminated build literal");
        String code = raw.substring(0, end).strip();
        if (code.isEmpty()) return raw;
        int start = raw.indexOf(code);
        String prefix = raw.substring(0, start);
        return prefix + statement(code, prefix) + raw.substring(start + code.length());
    }

    private String statement(String code, String indent) {
        String space = String.join(".", blocks);
        if (space.equals("jar.manifest.attributes")) {
            if (code.equals("])")) blocks.removeLast();
            else attribute(code);
            return code;
        }
        if (code.equals("}")) {
            check(!blocks.isEmpty(), "Unmatched build block");
            blocks.removeLast();
            return code;
        }
        if (code.endsWith("{")) {
            String name = code.substring(0, code.length() - 1).stripTrailing();
            check(name.matches("[a-zA-Z_][a-zA-Z_0-9]*|mavenJava\\(MavenPublication\\)"),
                "Invalid build closure");
            String scope = space.isEmpty() ? name : space + "." + name;
            if (scope.equals("publishing.publications.mavenJava(MavenPublication)")) scope = "publishing.publications.mavenJava";
            if (scope.matches("minecraft\\.runs\\.(client|server|data)\\.mods\\.[a-z][a-z0-9_]{1,63}")) {
                once(scope);
            } else if (scope.equals("repositories.maven") || scope.equals("buildscript.repositories.maven")) {
                // Multiple static repositories are allowed, but they cannot define dependency roles.
            } else {
                check(Set.of("buildscript", "buildscript.repositories", "buildscript.dependencies",
                    "repositories", "minecraft", "minecraft.runs", "dependencies", "compileJava",
                    "jar", "jar.manifest", "publishing", "publishing.publications",
                    "publishing.publications.mavenJava", "publishing.repositories",
                    "publishing.repositories.maven").contains(scope)
                    || scope.matches("minecraft\\.runs\\.(client|server|data)(\\.mods)?"), "Unknown build owner");
                once(scope);
            }
            blocks.addLast(name.equals("mavenJava(MavenPublication)") ? "mavenJava" : name);
            if (scope.equals("repositories") && layout) {
                return edit(runtimeRepository().replace("\n", eol) + code);
            }
            return code;
        }
        switch (space) {
            case "": return top(code);
            case "buildscript.dependencies": return plugin(code);
            case "dependencies": return dependency(code, indent);
            case "minecraft": return minecraft(code);
            case "buildscript.repositories", "repositories":
                check(code.matches("(?:jcenter|mavenCentral)\\(\\)")
                    || code.matches("maven\\s*\\{\\s*" + URL + "\\s*}"), "Unsupported repository");
                break;
            case "buildscript.repositories.maven", "repositories.maven":
                check(code.matches(URL) || code.matches("name\\s+(?:=\\s*)?['\"][A-Za-z0-9 _.-]+['\"]"),
                    "Unsupported repository settings");
                break;
            case "compileJava":
                check(code.equals("options.compilerArgs << \"-Acrafttweaker.processor.document.output_directory=" +
                    "${file('docsOut')}\""), "Unsupported processor options");
                once("docs-output");
                break;
            case "jar.manifest":
                check(code.equals("attributes(["), "Unknown archive attributes");
                once("attributes");
                blocks.addLast("attributes");
                break;
            case "publishing.publications.mavenJava":
                check(code.equals("artifact jar"), "Unsupported publication artifact");
                break;
            case "publishing.repositories.maven":
                check(code.matches("url \"file:///\\$\\{project\\.projectDir}/[a-zA-Z0-9_-]+\""),
                    "Unsupported publication destination");
                break;
            default:
                run(space, code);
        }
        return code;
    }
    private static final String URL = "url\\s+(?:=\\s*)?['\"]https://[A-Za-z0-9./_-]+['\"]";

    private void attribute(String code) {
        var matcher = Pattern.compile("\"((?:Specification|Implementation)-(?:Title|Version|Vendor|Timestamp))\"\\s*:\\s*(.+)").matcher(code);
        check(matcher.matches(), "Unsupported manifest entry");
        once("manifest-" + matcher.group(1));
        String value = matcher.group(2);
        if (value.endsWith(",")) value = value.substring(0, value.length() - 1);
        check(value.matches("\"[A-Za-z0-9 ._-]+\"") || value.equals("project.name")
            || value.equals("\"${version}\"") || value.equals("new Date().format(\"yyyy-MM-dd'T'HH:mm:ssZ\")"),
            "Unsupported manifest value");
    }

    private static void run(String owner, String code) {
        if (owner.matches("minecraft\\.runs\\.(?:client|server|data)\\.mods\\.[a-z][a-z0-9_]{1,63}")) {
            check(code.equals("source sourceSets.main"), "Unsupported run sources");
            return;
        }
        check(owner.matches("minecraft\\.runs\\.(?:client|server|data)") && (
            code.matches("workingDirectory project\\.file\\(['\"][a-zA-Z0-9_-]+['\"]\\)")
            || code.matches("property ['\"]forge\\.logging\\.(?:markers|console\\.level)['\"],\\s*['\"][A-Za-z_,]+['\"]")
            || owner.endsWith(".data") && code.matches("args '--mod', '[a-z][a-z0-9_]{1,63}', '--all', '--output', "
                + "file\\('src/generated/resources/?'\\), '--existing', file\\('src/main/resources/?'\\)")),
            "Unsupported run configuration");
    }

    private String top(String code) {
        if (code.matches("apply plugin:\\s*['\"]net\\.minecraftforge\\.gradle['\"]")) {
            require("forge-plugin");
            once("apply-forge");
        } else if (code.matches("apply plugin:\\s*['\"]org\\.spongepowered\\.mixin['\"]")) {
            require("mixin-plugin");
            once("apply-mixin");
        } else if (code.matches("apply plugin:\\s*['\"](?:eclipse|idea|maven-publish)['\"]")) {
            once("apply-" + code.split("['\"]")[1]);
        } else if (code.matches("(?:version|group)\\s*=\\s*['\"][a-zA-Z0-9._+-]+['\"]")) {
            once(code.substring(0, code.indexOf('=')).strip());
        } else if (code.matches("archivesBaseName\\s*=\\s*['\"][A-Za-z0-9._-]+['\"]")) {
            once("archive-name");
            if (code.contains("1.18.2")) {
                check(code.matches("archivesBaseName\\s*=\\s*['\"][A-Za-z0-9._-]+[-_]1\\.18\\.2['\"]")
                    && code.indexOf("1.18.2") == code.lastIndexOf("1.18.2"), "Ambiguous archive game suffix");
                return edit(code.replace("1.18.2", "1.19.2"));
            }
        } else if (code.matches("java\\.toolchain\\.languageVersion\\s*=\\s*JavaLanguageVersion\\.of\\(17\\)")) {
            once("toolchain");
        } else if (code.matches("jar\\.finalizedBy\\(['\"]reobfJar['\"]\\)")) {
            once("jar-reobf");
        } else if (code.matches("sourceSets\\.main\\.resources\\s*\\{\\s*srcDir\\s+['\"]src/generated/resources['\"]\\s*}")) {
            once("generated");
        } else {
            check(code.startsWith("println(") && code.endsWith(")"), "Unsupported top level build expression");
            for (String term : code.substring(8, code.length()-1).split(" \\+ ", -1)) {
                check(term.matches("'[A-Za-z :()]*'|System\\.getProperty\\('(?:java\\.version|java\\.vm\\.version|java\\.vendor|os\\.arch)'\\)"),
                    "Unsupported build diagnostic");
            }
        }
        return code;
    }

    private String plugin(String code) {
        if (code.matches("classpath\\s+['\"]org\\.spongepowered:mixingradle:0\\.7-SNAPSHOT['\"]")) {
            once("mixin-plugin");
            roles.add("mixin-gradle");
            return code;
        }
        check(code.matches("classpath\\s+['\"]net\\.minecraftforge\\.gradle:ForgeGradle:5\\.1\\.(?:\\+|77)['\"]")
            || code.matches("classpath group: 'net\\.minecraftforge\\.gradle', name: 'ForgeGradle', version: "
                + "'5\\.1\\.(?:\\+|77)'(?:, changing: true)?"), "Unsupported build classpath");
        once("forge-plugin");
        return code.contains("5.1.+") ? edit(code.replace("5.1.+", "5.1.77")) : code;
    }

    private String minecraft(String code) {
        require("apply-forge");
        if (code.matches("mappings\\s+channel:\\s*['\"]official['\"],\\s*version:\\s*['\"]1\\.18\\.2['\"]")) {
            once("mappings");
            return edit(code.replace("1.18.2", "1.19.2"));
        }
        check(code.matches("accessTransformer\\s*=\\s*file\\(['\"]src/main/resources/META-INF/accesstransformer\\.cfg['\"]\\)"),
            "Unsupported mappings or transformer");
        once("transformer");
        return code;
    }

    private String dependency(String code, String indent) {
        require("apply-forge");
        var forge = Pattern.compile("minecraft\\s+['\"]net\\.minecraftforge:forge:1\\.18\\.2-(40\\.0\\.36|40\\.3\\.0)['\"]").matcher(code);
        if (forge.matches()) {
            once("minecraft-userdev");
            roles.add("userdev-" + forge.group(1));
            return edit(code.replace("1.18.2-" + forge.group(1), "1.19.2-43.5.0"));
        }
        var named = Pattern.compile("(compileOnly|runtimeOnly|implementation)\\s+fg\\.deobf\\(['\"]([A-Za-z0-9.:-]+)['\"]\\)").matcher(code);
        if (named.matches()) {
            String library = named.group(2);
            switch (named.group(1)) {
                case "compileOnly":
                    check(library.equals(OLD_JEI), "Unsupported compile library");
                    once("jei-compile");
                    roles.addAll(Set.of("jei-source", "jei-common-api", "jei-forge-api"));
                    String result = code.replace(OLD_JEI, coordinate("common-api")) + eol + indent
                        + code.replace(OLD_JEI, coordinate("forge-api"));
                    if (layout) result += eol + indent + "implementation fg.deobf('" + RUNTIME + "')";
                    return edit(result);
                case "runtimeOnly":
                    check(library.equals(OLD_JEI), "Unsupported runtime library");
                    once("jei-runtime");
                    roles.addAll(Set.of("jei-runtime", "jei-config"));
                    // FG5 can resolve the mapped implementation with none of its Maven runtime
                    // dependencies. Its mods.toml has a mandatory BOTH-side configuration mod.
                    return edit(code.replace(OLD_JEI, coordinate("forge")) + eol + indent
                        + "runtimeOnly fg.deobf('net.mezzdev.config:mezz_config-1.19.2-forge:0.7.1')");
                default:
                    check(library.equals(OLD_CT), "Unsupported script library");
                    once("scripts-compile");
                    roles.addAll(Set.of("scripts-source", "scripts-target"));
                    return edit(code.replace(OLD_CT, NEW_CT));
            }
        }
        var ap = Pattern.compile("annotationProcessor\\s+['\"]([A-Za-z0-9._:-]+)['\"]").matcher(code);
        check(ap.matches(), "Unreviewed dependency expression");
        switch (ap.group(1)) {
            case OLD_CT:
                once("scripts-processor");
                return edit(code.replace(OLD_CT, NEW_CT));
            case DOCUMENTATION: once("doc-processor"); break;
            case "org.reflections:reflections:0.9.10": once("doc-reflections"); break;
            case "com.google.code.gson:gson:2.8.6": once("doc-gson"); break;
            default: throw new IllegalArgumentException("Unsupported processor");
        }
        return code;
    }

    private static String runtimeRepository() {
        // No absolute path from the machine that ran Port is retained. This artifact is
        // for the named development class path, not a shaded or copied release class.
        return """
            def modporterLayoutRoot = new File(project.property('modporterLegacyJeiRepo').toString())
            def modporterLayoutJar = new File(modporterLayoutRoot,
                'com/modporter/compat/forge1192-legacy-jei-layout/0.1.0/forge1192-legacy-jei-layout-0.1.0.jar')
            if (!modporterLayoutRoot.isAbsolute() || modporterLayoutJar.canonicalFile != modporterLayoutJar ||
                !modporterLayoutJar.isFile() || modporterLayoutJar.length() != 7928L ||
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance('SHA-256')
                    .digest(modporterLayoutJar.bytes)) != '@HASH@') {
                throw new GradleException('Missing or unreviewed legacy JEI development runtime')
            }
            repositories {
                maven {
                    url = modporterLayoutRoot.toURI()
                    metadataSources { artifact() }
                    content { includeModule 'com.modporter.compat', 'forge1192-legacy-jei-layout' }
                }
            }
            """.replace("@HASH@", ForgeBuildSupply.LAYOUT);
    }
}
