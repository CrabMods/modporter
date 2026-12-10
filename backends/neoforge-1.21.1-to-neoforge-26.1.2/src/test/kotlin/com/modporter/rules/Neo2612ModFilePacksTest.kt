package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612ModFilePacks
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Neo2612ModFilePacksTest {
    @TempDir lateinit var temp: Path

    private data class Bound(
        val root: Path,
        val paths: LinkedHashMap<String, Path>,
        val units: List<CompilationUnit>,
        val solver: CombinedTypeSolver,
        val parser: JavaParser
    )

    private fun put(root: Path, name: String, value: String, exact: Boolean = false): Path = root.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(if (exact) value else value.trimIndent())
    }

    private fun bind(name: String, sources: Map<String, String>, target: Boolean = false, modId: String = "smc"): Bound {
        val root = temp.resolve(name)
        put(root, "settings.gradle.kts", "rootProject.name = \"$modId\"")
        val api = root.resolve("api")
        val src = root.resolve("src")
        api(target).forEach { (path, text) -> put(api, path, text) }
        val paths = linkedMapOf<String, Path>()
        sources.forEach { (path, text) ->
            val filename = path.replace("com/modporter/generated/smc/", "com/modporter/generated/$modId/")
            val rebound = text.replace("com.modporter.generated.smc.", "com.modporter.generated.$modId.")
            paths[path] = put(src, filename, rebound, path == SUPPLIER)
        }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(src, config))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        return Bound(root, paths, paths.values.map { LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow()) }, solver, parser)
    }

    private fun transform(bound: Bound, family: Neo2612ModFilePacks): Map<String, String> {
        bound.units.forEach { unit -> family.plan(unit).forEach { it() } }
        bound.units.forEach { unit -> family.lateActions(unit).forEach { it() } }
        return bound.paths.keys.zip(bound.units).associate { (path, unit) ->
            if (path == SUPPLIER) {
                path to bound.paths.getValue(path).readText()
            } else {
                var printed = family.printed(unit, LexicalPreservingPrinter.print(unit))
                printed = Neo2612PrintedSource.restoreLostComments(unit, printed, bound.parser).first
                Neo2612PrintedSource.verify(unit, printed, bound.parser)
                path to printed
            }
        }
    }

    @Test fun `canonical generated subclass transports complete JarContents and preserves source body and caller`() {
        val bound = bind("canonical", canonicalSources())
        val before = bound.units.map(LexicalPreservingPrinter::print)
        val family = Neo2612ModFilePacks(bound.root, bound.units, bound.solver)
        assertEquals(before, bound.units.map(LexicalPreservingPrinter::print), "binding must not mutate source")

        val transformed = transform(bound, family)
        val owner = transformed.getValue(OWNER)
        assertTrue(owner.contains("extends com.modporter.generated.smc.v2612.resource.LegacyModFilePackResources"))
        assertTrue(owner.contains("super(name, true, modFile.getContents(), sourcePath);"))
        assertTrue(owner.contains("String value = \"upstream-metadata-body\";"))
        assertTrue(owner.contains("return value;"))
        assertTrue(!owner.contains("findResource"))
        assertTrue(!owner.contains("protected Path resolve"))
        assertEquals(canonicalSources().getValue(CALLER).trimIndent(), transformed.getValue(CALLER).trim())
        assertEquals(1, family.generated().size)
        assertTrue(family.generated().values.single().contains("contents.visitContent"))
        assertTrue(family.notes().any { it.section == "Mod-file pack JarContents transport" })

        val targetSources = transformed + mapOf(
            "com/modporter/generated/smc/v2612/resource/LegacyModFilePackResources.java" to family.generated().values.single()
        )
        val rebound = bind("idempotent", targetSources, target = true)
        val second = Neo2612ModFilePacks(rebound.root, rebound.units, rebound.solver)
        assertTrue(rebound.units.all { second.plan(it).isEmpty() && second.lateActions(it).isEmpty() })
        val twice = transform(rebound, second)
        assertEquals(owner.trim(), twice.getValue(OWNER).trim())
        assertEquals(family.generated().values.single(), second.generated().values.single())
    }

    @Test fun `noncanonical parent caller type closure resolve and subclasses fail before edits`() {
        val cases = linkedMapOf<String, Map<String, String>>()
        cases["custom-parent-method"] = canonicalSources().toMutableMap().also { sources ->
            sources[PARENT] = sources.getValue(PARENT).replace(
                "public Path root() { return this.root; }",
                "public Path root() { return this.root; } public Path escape() { return this.root; }"
            )
        }
        cases["custom-parent-hidden"] = canonicalSources().toMutableMap().also { sources ->
            sources[PARENT] = sources.getValue(PARENT).replace("return this.hidden;", "return !this.hidden;")
        }
        cases["custom-parent-constructor"] = canonicalSources().toMutableMap().also { sources ->
            sources[PARENT] = sources.getValue(PARENT).replace("this(location, false, root);", "this(location, true, root);")
        }
        cases["custom-resolve"] = canonicalSources().toMutableMap().also { sources ->
            sources[OWNER] = sources.getValue(OWNER).replace(
                "System.arraycopy(paths, 0, allPaths, 1, paths.length);",
                "System.arraycopy(paths, 0, allPaths, 0, paths.length);"
            )
        }
        cases["shadowed-system"] = canonicalSources() + mapOf("example/System.java" to """
            package example;
            public final class System {
                public static void arraycopy(Object source, int sourcePosition, Object target, int targetPosition, int length) {}
            }
        """)
        cases["dynamic-prefix"] = canonicalSources().toMutableMap().also { sources ->
            sources[CALLER] = sources.getValue(CALLER)
                .replace("IModFile file) {", "IModFile file, String prefix) {")
                .replace("\"resourcepacks/legacy\"", "prefix")
        }
        cases["noncanonical-caller"] = canonicalSources().toMutableMap().also { sources ->
            sources[CALLER] = """
                package example;
                public final class Caller {
                    public static net.minecraft.server.packs.PackResources open(net.neoforged.neoforgespi.locating.IModFile file) {
                        return new ModFilePackResources("legacy", file, "resourcepacks/legacy");
                    }
                }
            """
        }
        cases["root-observer"] = canonicalSources() + mapOf("example/Observer.java" to """
            package example;
            public final class Observer {
                public static java.nio.file.Path root(ModFilePackResources resources) { return resources.root(); }
            }
        """)
        cases["parent-type-escape"] = canonicalSources() + mapOf("example/Escape.java" to """
            package example;
            public final class Escape {
                public static com.modporter.generated.smc.compat.PathPackResources hold(ModFilePackResources resources) {
                    return resources;
                }
            }
        """)
        cases["class-literal"] = canonicalSources() + mapOf("example/Reflect.java" to """
            package example;
            public final class Reflect { public static Class<?> owner() { return ModFilePackResources.class; } }
        """)
        cases["dynamic-reflection"] = canonicalSources() + mapOf("example/ReflectiveLoad.java" to """
            package example;
            public final class ReflectiveLoad {
                public static Class<?> load(String name) throws Exception { return Class.forName(name); }
            }
        """)
        cases["root-method-reference"] = canonicalSources() + mapOf("example/Reference.java" to """
            package example;
            public final class Reference {
                public static java.util.function.Function<ModFilePackResources, java.nio.file.Path> root() {
                    return ModFilePackResources::root;
                }
            }
        """)
        cases["subclass"] = canonicalSources() + mapOf("example/Derived.java" to """
            package example;
            public final class Derived extends ModFilePackResources {
                public Derived(String id, net.neoforged.neoforgespi.locating.IModFile file, String prefix) { super(id, file, prefix); }
            }
        """)
        cases["extra-find-resource"] = canonicalSources() + mapOf("example/Escape.java" to """
            package example;
            public final class Escape {
                public static java.nio.file.Path get(net.neoforged.neoforgespi.locating.IModFile file) { return file.findResource("other"); }
            }
        """)
        cases["resolve-comment"] = canonicalSources().toMutableMap().also { sources ->
            sources[OWNER] = sources.getValue(OWNER).replace("@Override\n                protected Path resolve", "// retained path contract\n                @Override\n                protected Path resolve")
        }
        cases["altered-supplier-body"] = canonicalSources().toMutableMap().also { sources ->
            sources[SUPPLIER] = sources.getValue(SUPPLIER).replace(
                "return this.factory.apply(location.id());",
                "java.lang.System.setProperty(\"modporter.supplier.sideeffect\", location.id()); return this.factory.apply(location.id());"
            )
        }

        for ((name, sources) in cases) {
            val bound = bind("refuse-$name", sources)
            val before = bound.units.map(LexicalPreservingPrinter::print)
            assertFailsWith<IllegalArgumentException>(name) { Neo2612ModFilePacks(bound.root, bound.units, bound.solver) }
            assertEquals(before, bound.units.map(LexicalPreservingPrinter::print), "$name must fail before mutation")
        }
    }

    @Test fun `the exact first-hop supplier may bind to another mod package`() {
        val bound = bind("different-package", canonicalSources(), modId = "create")
        val family = Neo2612ModFilePacks(bound.root, bound.units, bound.solver)
        val transformed = transform(bound, family)
        assertTrue(transformed.getValue(OWNER).contains("com.modporter.generated.create.v2612.resource.LegacyModFilePackResources"))
        assertEquals(canonicalSources().getValue(SUPPLIER).replace("generated.smc.", "generated.create."), transformed.getValue(SUPPLIER))
    }

    @Test fun `an unreferenced pack class keeps its constructor without a synthetic supplier call`() {
        val bound = bind("standalone-pack", canonicalSources() - CALLER, modId = "create")
        val family = Neo2612ModFilePacks(bound.root, bound.units, bound.solver)
        val transformed = transform(bound, family)
        val owner = transformed.getValue(OWNER)
        assertTrue(owner.contains("public ModFilePackResources(String name, IModFile modFile, String sourcePath)"), owner)
        assertTrue(owner.contains("super(name, true, modFile.getContents(), sourcePath);"), owner)
        assertEquals(1, family.generated().size)
    }

    @Test fun `a resolve method reference on an unrelated type keeps its original binding`() {
        val component = """
            package example;
            record DynamicComponent(String value) {
                String resolve() { return value; }
                static java.util.function.Function<DynamicComponent, String> mapper() { return DynamicComponent::resolve; }
            }
        """.trimIndent()
        val path = "example/DynamicComponent.java"
        val bound = bind("unrelated-resolve-reference", canonicalSources() + (path to component))
        val family = Neo2612ModFilePacks(bound.root, bound.units, bound.solver)
        assertEquals(component, transform(bound, family).getValue(path).trim())
    }

    @Test fun `generated executable model keeps merged roots old prefix boundaries retained suppliers and ownership`() {
        val bound = bind("model-family", canonicalSources())
        val family = Neo2612ModFilePacks(bound.root, bound.units, bound.solver)
        transform(bound, family)
        val helper = family.generated().values.single()
        val result = compileAndRun(buildMap {
            putAll(runtimeApi())
            put("com/modporter/generated/smc/v2612/resource/LegacyModFilePackResources.java", helper)
            put("probe/Driver.java", driver())
        })
        assertEquals("ok", result)
    }

    private fun canonicalSources(): Map<String, String> = linkedMapOf(
        PARENT to """
            package com.modporter.generated.smc.compat;
            import java.nio.file.Path;
            import net.minecraft.network.chat.Component;
            import net.minecraft.server.packs.PackLocationInfo;
            import net.minecraft.server.packs.repository.PackSource;
            public class PathPackResources extends net.minecraft.server.packs.PathPackResources {
                private final boolean hidden;
                private final Path root;
                public PathPackResources(String id, boolean hidden, Path root) {
                    this(new PackLocationInfo(id, Component.literal(id), PackSource.BUILT_IN, java.util.Optional.empty()), hidden, root);
                }
                public PathPackResources(PackLocationInfo location, Path root) { this(location, false, root); }
                public PathPackResources(PackLocationInfo location, boolean hidden, Path root) {
                    super(location, root); this.hidden = hidden; this.root = root;
                }
                @Override public boolean isHidden() { return this.hidden; }
                public Path root() { return this.root; }
                protected Path resolve(String... paths) {
                    Path resolved = this.root;
                    for (String path : paths) {
                        resolved = resolved.resolve(path);
                    }
                    return resolved;
                }
            }
        """,
        OWNER to """
            package example;
            import net.neoforged.neoforgespi.locating.IModFile;
            import com.modporter.generated.smc.compat.PathPackResources;
            import java.nio.file.Path;
            public class ModFilePackResources extends PathPackResources {
                protected final IModFile modFile;
                protected final String sourcePath;
                public ModFilePackResources(String name, IModFile modFile, String sourcePath) {
                    super(name, true, modFile.findResource(sourcePath));
                    this.modFile = modFile;
                    this.sourcePath = sourcePath;
                }
                @Override
                public String metadataBody() {
                    String value = "upstream-metadata-body";
                    return value;
                }
                @Override
                protected Path resolve(String... paths) {
                    String[] allPaths = new String[paths.length + 1];
                    allPaths[0] = sourcePath;
                    System.arraycopy(paths, 0, allPaths, 1, paths.length);
                    return modFile.findResource(allPaths);
                }
            }
        """,
        CALLER to """
            package example;
            import com.modporter.generated.smc.compat.LegacyPackResourcesSupplier;
            import net.minecraft.network.chat.Component;
            import net.minecraft.server.packs.PackLocationInfo;
            import net.minecraft.server.packs.PackSelectionConfig;
            import net.minecraft.server.packs.PackType;
            import net.minecraft.server.packs.repository.Pack;
            import net.minecraft.server.packs.repository.PackSource;
            public final class Caller {
                public static Pack open(net.neoforged.neoforgespi.locating.IModFile file) {
                    return Pack.readMetaAndCreate(
                        new PackLocationInfo("legacy", Component.literal("legacy"), PackSource.BUILT_IN, java.util.Optional.empty()),
                        new LegacyPackResourcesSupplier(id -> new ModFilePackResources(id, file, "resourcepacks/legacy")),
                        PackType.CLIENT_RESOURCES,
                        new PackSelectionConfig(false, Pack.Position.TOP, false));
                }
            }
        """,
        SUPPLIER to pinnedSupplierSource()
    )

    private fun pinnedSupplierSource(): String = """
        package com.modporter.generated.smc.compat;

        import java.util.Objects;
        import java.util.function.Function;
        import net.minecraft.server.packs.PackLocationInfo;
        import net.minecraft.server.packs.PackResources;
        import net.minecraft.server.packs.repository.Pack;

        /**
         * Adapter generated by modporter for old single-method Pack.ResourcesSupplier
         * lambdas. It preserves the old supplier contract and exposes it through the
         * Minecraft 1.21 openPrimary/openFull interface.
         */
        public record LegacyPackResourcesSupplier(Function<String, ? extends PackResources> factory) implements Pack.ResourcesSupplier {
            public LegacyPackResourcesSupplier {
                Objects.requireNonNull(factory, "factory");
            }

            @Override
            public PackResources openPrimary(PackLocationInfo location) {
                return this.factory.apply(location.id());
            }

            @Override
            public PackResources openFull(PackLocationInfo location, Pack.Metadata metadata) {
                return this.openPrimary(location);
            }
        }
    """.trimIndent() + "\n"

    private fun api(target: Boolean): Map<String, String> = buildMap {
        put("net/minecraft/network/chat/Component.java", """
            package net.minecraft.network.chat;
            public final class Component { public static Component literal(String value) { return new Component(); } }
        """)
        put("net/minecraft/server/packs/repository/PackSource.java", "package net.minecraft.server.packs.repository; public enum PackSource { BUILT_IN }")
        put("net/minecraft/server/packs/PackLocationInfo.java", """
            package net.minecraft.server.packs;
            public record PackLocationInfo(String id, net.minecraft.network.chat.Component title,
                net.minecraft.server.packs.repository.PackSource source, java.util.Optional<Object> knownPackInfo) {}
        """)
        put("net/minecraft/server/packs/PackResources.java", """
            package net.minecraft.server.packs;
            public interface PackResources extends AutoCloseable {
                default boolean isHidden() { return false; }
                default String metadataBody() { return "vanilla"; }
                default void close() {}
            }
        """)
        put("net/minecraft/server/packs/PathPackResources.java", """
            package net.minecraft.server.packs;
            public class PathPackResources implements PackResources {
                public PathPackResources(PackLocationInfo location, java.nio.file.Path root) {}
            }
        """)
        put("net/minecraft/server/packs/PackType.java", """
            package net.minecraft.server.packs;
            public enum PackType { CLIENT_RESOURCES, SERVER_DATA }
        """)
        put("net/minecraft/server/packs/PackSelectionConfig.java", """
            package net.minecraft.server.packs;
            public record PackSelectionConfig(boolean required, net.minecraft.server.packs.repository.Pack.Position position, boolean fixed) {}
        """)
        put("net/minecraft/server/packs/repository/PackCompatibility.java",
            "package net.minecraft.server.packs.repository; public enum PackCompatibility { COMPATIBLE }")
        put("net/minecraft/world/flag/FeatureFlagSet.java",
            "package net.minecraft.world.flag; public final class FeatureFlagSet {}")
        put("net/minecraft/server/packs/repository/Pack.java", """
            package net.minecraft.server.packs.repository;
            import net.minecraft.server.packs.*;
            public final class Pack {
                // Minecraft 1.21.1 Pack.java SHA-256 40e3f72c9e8f6049da1edb2513b934d6b6b5e96ad2c9de8e13e0fd5a2c105e.
                public static record Metadata(net.minecraft.network.chat.Component description,
                    PackCompatibility compatibility, net.minecraft.world.flag.FeatureFlagSet requestedFeatures,
                    java.util.List<String> overlays, boolean isHidden) {}
                public enum Position { TOP, BOTTOM }
                public interface ResourcesSupplier {
                    PackResources openPrimary(PackLocationInfo location);
                    PackResources openFull(PackLocationInfo location, Pack.Metadata metadata);
                }
                public static Pack readMetaAndCreate(PackLocationInfo location, ResourcesSupplier supplier,
                    PackType type, PackSelectionConfig config) { return new Pack(); }
            }
        """)
        if (target) {
            putAll(runtimeApi())
            put("net/neoforged/neoforgespi/locating/IModFile.java", """
                package net.neoforged.neoforgespi.locating;
                public interface IModFile { net.neoforged.fml.jarcontents.JarContents getContents(); }
            """)
        } else {
            put("net/neoforged/neoforgespi/locating/IModFile.java", """
                package net.neoforged.neoforgespi.locating;
                public interface IModFile { java.nio.file.Path findResource(String... paths); }
            """)
        }
    }

    private fun runtimeApi(): Map<String, String> = buildMap {
        put("org/jspecify/annotations/Nullable.java", "package org.jspecify.annotations; public @interface Nullable {}")
        put("net/minecraft/network/chat/Component.java", """
            package net.minecraft.network.chat;
            public final class Component { public static Component literal(String value) { return new Component(); } }
        """)
        put("net/minecraft/server/packs/repository/PackSource.java", "package net.minecraft.server.packs.repository; public enum PackSource { BUILT_IN }")
        put("net/minecraft/server/packs/PackLocationInfo.java", """
            package net.minecraft.server.packs;
            public record PackLocationInfo(String id, net.minecraft.network.chat.Component title,
                net.minecraft.server.packs.repository.PackSource source, java.util.Optional<Object> knownPackInfo) {}
        """)
        put("net/minecraft/server/packs/resources/IoSupplier.java", """
            package net.minecraft.server.packs.resources;
            public interface IoSupplier<T> { T get() throws java.io.IOException; }
        """)
        put("net/minecraft/resources/Identifier.java", """
            package net.minecraft.resources;
            public final class Identifier {
                private final String namespace, path;
                public Identifier(String namespace, String path) { this.namespace=namespace; this.path=path; }
                public String getNamespace(){return namespace;} public String getPath(){return path;}
                public static boolean isValidNamespace(String value){return value.matches("[-._a-z0-9]+");}
                public static Identifier tryBuild(String namespace,String path){
                    return isValidNamespace(namespace) && path.matches("[-./_a-z0-9]+") ? new Identifier(namespace,path) : null;
                }
                @Override public String toString(){return namespace+":"+path;}
            }
        """)
        put("net/minecraft/server/packs/PackType.java", """
            package net.minecraft.server.packs;
            public enum PackType { CLIENT_RESOURCES("assets"), SERVER_DATA("data");
                private final String directory; PackType(String directory){this.directory=directory;} public String getDirectory(){return directory;} }
        """)
        put("net/minecraft/server/packs/PackResources.java", """
            package net.minecraft.server.packs;
            public interface PackResources extends AutoCloseable {
                net.minecraft.server.packs.resources.IoSupplier<java.io.InputStream> getRootResource(String... path);
                net.minecraft.server.packs.resources.IoSupplier<java.io.InputStream> getResource(PackType type, net.minecraft.resources.Identifier id);
                void listResources(PackType type,String namespace,String prefix,ResourceOutput output);
                java.util.Set<String> getNamespaces(PackType type); PackLocationInfo location(); default boolean isHidden(){return false;} void close();
                interface ResourceOutput { void accept(net.minecraft.resources.Identifier id, net.minecraft.server.packs.resources.IoSupplier<java.io.InputStream> supplier); }
            }
        """)
        put("net/minecraft/server/packs/AbstractPackResources.java", """
            package net.minecraft.server.packs;
            public abstract class AbstractPackResources implements PackResources {
                private final PackLocationInfo location; protected AbstractPackResources(PackLocationInfo location){this.location=location;}
                public PackLocationInfo location(){return location;}
                public String metadataBody(){return "vanilla";}
            }
        """)
        put("net/neoforged/fml/jarcontents/JarResource.java", """
            package net.neoforged.fml.jarcontents;
            public interface JarResource { java.io.InputStream open() throws java.io.IOException; JarResource retain(); }
        """)
        put("net/neoforged/fml/jarcontents/JarResourceVisitor.java", """
            package net.neoforged.fml.jarcontents;
            public interface JarResourceVisitor { void visit(String path, JarResource resource); }
        """)
        put("net/neoforged/fml/jarcontents/JarContents.java", """
            package net.neoforged.fml.jarcontents;
            public interface JarContents extends java.io.Closeable {
                JarResource get(String path); void visitContent(String prefix, JarResourceVisitor visitor);
                default java.nio.file.Path getPrimaryPath(){throw new AssertionError("primary path must not be selected");}
                default java.util.Collection<java.nio.file.Path> getContentRoots(){throw new AssertionError("content roots must not be selected");}
            }
        """)
    }

    private fun driver(): String = """
        package probe;
        import java.io.*;
        import java.nio.charset.StandardCharsets;
        import java.util.*;
        import net.minecraft.resources.Identifier;
        import net.minecraft.server.packs.*;
        import net.minecraft.server.packs.resources.IoSupplier;
        import net.neoforged.fml.jarcontents.*;
        import com.modporter.generated.smc.v2612.resource.LegacyModFilePackResources;
        public final class Driver {
            private static final class Resource implements JarResource {
                static int retained;
                final byte[] bytes;
                Resource(String value){this(value.getBytes(StandardCharsets.UTF_8));}
                Resource(byte[] bytes){this.bytes=bytes;}
                public InputStream open(){return new ByteArrayInputStream(bytes);}
                public JarResource retain(){retained++;return new Resource(bytes.clone());}
            }
            private static final class BorrowedResource implements JarResource {
                Resource current;
                public InputStream open(){if(current==null)throw new IllegalStateException("borrow ended");return current.open();}
                public JarResource retain(){if(current==null)throw new IllegalStateException("borrow ended");return current.retain();}
            }
            private static final class Contents implements JarContents {
                final List<LinkedHashMap<String,Resource>> roots = new ArrayList<>(); int closes;
                Contents(Map<String,String> first,Map<String,String> second){roots.add(load(first));roots.add(load(second));}
                private static LinkedHashMap<String,Resource> load(Map<String,String> source){
                    LinkedHashMap<String,Resource> result=new LinkedHashMap<>();source.forEach((k,v)->result.put(k,new Resource(v)));return result;
                }
                public JarResource get(String path){for(Map<String,Resource> root:roots){Resource r=root.get(path);if(r!=null)return r;}return null;}
                public void visitContent(String prefix,JarResourceVisitor visitor){
                    BorrowedResource borrowed=new BorrowedResource();Set<String> seen=new HashSet<>();
                    for(Map<String,Resource> root:roots)for(var e:root.entrySet())if(e.getKey().startsWith(prefix.endsWith("/")?prefix:prefix+"/")&&seen.add(e.getKey())){
                        borrowed.current=e.getValue();visitor.visit(e.getKey(),borrowed);
                    }
                    borrowed.current=null;
                }
                public void close(){closes++;}
            }
            private static LinkedHashMap<String,String> map(String... pairs){
                LinkedHashMap<String,String> result=new LinkedHashMap<>();for(int i=0;i<pairs.length;i+=2)result.put(pairs[i],pairs[i+1]);return result;
            }
            private static String read(IoSupplier<InputStream> supplier) throws Exception {
                if(supplier==null)return null;try(InputStream in=supplier.get()){return new String(in.readAllBytes(),StandardCharsets.UTF_8);}
            }
            private static LinkedHashMap<String,String> readAll(Map<String,IoSupplier<InputStream>> suppliers) throws Exception {
                LinkedHashMap<String,String> result=new LinkedHashMap<>();
                for(var entry:suppliers.entrySet())result.put(entry.getKey(),read(entry.getValue()));
                return result;
            }
            public static String run() throws Exception {
                String p="resourcepacks/legacy/";
                Contents contents=new Contents(
                    map(p+"pack.mcmeta","primary-meta",p+"assets/smc/models/item/a.json","primary",p+"assets/smc/models2/no.json","sibling",p+"assets/rogue","direct",p+"assets/BadNs/x","bad"),
                    map(p+"assets/smc/models/item/a.json","secondary",p+"assets/smc/models/item/b.json","second",p+"assets/extra/lang/en_us.json","extra"));
                LegacyModFilePackResources pack=new LegacyModFilePackResources("legacy",true,contents,"resourcepacks/legacy");
                if(!pack.isHidden())return "hidden";
                if(!"primary-meta".equals(read(pack.getRootResource("pack.mcmeta"))))return "root";
                if(!"primary".equals(read(pack.getResource(PackType.CLIENT_RESOURCES,new Identifier("smc","models/item/a.json")))))return "precedence";
                if(!"second".equals(read(pack.getResource(PackType.CLIENT_RESOURCES,new Identifier("smc","models/item/b.json")))))return "merged-root";
                Set<String> namespaces=pack.getNamespaces(PackType.CLIENT_RESOURCES);
                if(!namespaces.equals(new HashSet<>(Arrays.asList("smc","extra","rogue"))))return "namespaces:"+namespaces;
                LinkedHashMap<String,IoSupplier<InputStream>> suppliers=new LinkedHashMap<>();
                pack.listResources(PackType.CLIENT_RESOURCES,"smc","models",(id,s)->suppliers.put(id.toString(),s));
                LinkedHashMap<String,String> listed=readAll(suppliers);
                if(!listed.equals(map("smc:models/item/a.json","primary","smc:models/item/b.json","second")))return "directory-list:"+listed;
                suppliers.clear();
                pack.listResources(PackType.CLIENT_RESOURCES,"smc","models/item/a.json",(id,s)->suppliers.put(id.toString(),s));
                listed=readAll(suppliers);
                if(!listed.equals(map("smc:models/item/a.json","primary")))return "exact-file:"+listed;
                suppliers.clear();pack.listResources(PackType.CLIENT_RESOURCES,"smc","",(id,s)->suppliers.put(id.toString(),s));
                if(!suppliers.isEmpty())return "empty-prefix";
                pack.listResources(PackType.CLIENT_RESOURCES,"smc","../models",(id,s)->suppliers.put(id.toString(),s));
                if(!suppliers.isEmpty())return "invalid-prefix";
                if(pack.getResource(PackType.CLIENT_RESOURCES,new Identifier("smc","../secret"))!=null)return "invalid-location";
                try{pack.getRootResource("..");return "invalid-root";}catch(IllegalArgumentException expected){}
                if(Resource.retained!=3)return "retained:"+Resource.retained;
                pack.close();if(contents.closes!=0)return "ownership";
                return "ok";
            }
        }
    """

    private fun compileAndRun(inputs: Map<String, String>): String {
        val root = temp.resolve("compiled-model")
        val source = root.resolve("src")
        val output = root.resolve("classes").also { it.createDirectories() }
        val files = inputs.map { (name, text) -> put(source, name, text) }
        val compiler = ToolProvider.getSystemJavaCompiler()
        compiler.getStandardFileManager(null, null, null).use { manager ->
            val units = manager.getJavaFileObjectsFromPaths(files)
            val ok = compiler.getTask(null, manager, null, listOf("--release", Runtime.version().feature().toString(), "-d", output.toString()), null, units).call()
            assertTrue(ok, "generated JarContents pack model must compile")
        }
        URLClassLoader(arrayOf(output.toUri().toURL()), javaClass.classLoader).use { loader ->
            return loader.loadClass("probe.Driver").getMethod("run").invoke(null) as String
        }
    }

    private companion object {
        const val PARENT = "com/modporter/generated/smc/compat/PathPackResources.java"
        const val SUPPLIER = "com/modporter/generated/smc/compat/LegacyPackResourcesSupplier.java"
        const val OWNER = "example/ModFilePackResources.java"
        const val CALLER = "example/Caller.java"
    }
}
