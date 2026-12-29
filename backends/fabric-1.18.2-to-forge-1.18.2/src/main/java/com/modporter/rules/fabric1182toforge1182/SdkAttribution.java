package com.modporter.rules.fabric1182toforge1182;

import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import javax.lang.model.element.TypeElement;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

/** Attribute complete in-memory snapshots, without processors, source discovery or class output. */
final class SdkAttribution {
    private static final class Source extends SimpleJavaFileObject {
        private final String text;

        Source(String key, String text) {
            super(URI.create("mem:///" + key), Kind.SOURCE);
            this.text = text;
        }

        @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return text; }
    }

    static void check(Map<String, String> sources, LockedSdk sdk, boolean fabric, boolean yarn) throws IOException {
        String side = fabric ? "Fabric source" : "Forge target";
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalArgumentException("A full JDK is required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var snapshot = sdk.new Snapshot(fabric);
             var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            var jars = snapshot.classpath(fabric && yarn);
            // javac can follow manifest Class-Path entries outside the verified lock.
            for (Path jar : jars) {
                if (!Files.isRegularFile(jar) || !jar.toRealPath().equals(jar)) {
                    throw new IOException("Missing or indirect SDK artifact");
                }
                try (var archive = new JarFile(jar.toFile())) {
                    var manifest = archive.getManifest();
                    if (manifest != null && manifest.getMainAttributes().containsKey(Attributes.Name.CLASS_PATH)) {
                        throw new IOException("SDK manifest supplies an unbound classpath");
                    }
                }
            }
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, jars);
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var inputs = sources.entrySet().stream().map(e -> new Source(e.getKey(), e.getValue())).toList();
            var task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("--release", "17", "-proc:none", "-implicit:none"), null, inputs);
            var units = task.parse();
            task.analyze();
            if (diagnostics.getDiagnostics().stream().noneMatch(d -> d.getKind() == Diagnostic.Kind.ERROR)) {
                var trees = Trees.instance(task);
                // A transitive class on the SDK classpath does not declare a project dependency.
                var owners = new TreePathScanner<Void, Void>() {
                    private void verify() {
                        if (!(trees.getElement(getCurrentPath()) instanceof TypeElement type) ||
                                trees.getPath(type) != null) return;
                        String name = type.getQualifiedName().toString();
                        var module = task.getElements().getModuleOf(type);
                        if (module != null && module.getQualifiedName().toString().startsWith("java.")) return;
                        if (name.startsWith("net.minecraft.")) return;
                        if (fabric && (name.startsWith("net.fabricmc.fabric.api.") ||
                                name.equals("net.fabricmc.api.ModInitializer") ||
                                name.equals("net.fabricmc.api.ClientModInitializer"))) return;
                        if (!fabric && (name.startsWith("net.minecraftforge.") ||
                                name.equals("io.netty.buffer.Unpooled"))) return;
                        throw new IllegalArgumentException("Unbound external type");
                    }

                    @Override public Void visitIdentifier(IdentifierTree node, Void unused) {
                        verify();
                        return null;
                    }

                    @Override public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                        verify();
                        return super.visitMemberSelect(node, unused);
                    }
                };
                for (var unit : units) owners.scan(unit, null);
            }
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException(side + " could not be attributed", failure);
        }
        for (var diagnostic : diagnostics.getDiagnostics()) {
            if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                throw new IllegalArgumentException(side + " rejected by locked SDK: " + diagnostic.getCode());
            }
        }
    }
}
