import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.nio.file.*;
import java.util.*;

/** Run under the source JDK, without class generation or annotation processing. */
class ColorBindings {
    private static final String CORE = "de.maxhenkel.corelib.FontColorUtils";
    private static final String COLOR = "net.minecraft.network.chat.TextColor";

    public static void main(String[] args) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, java.nio.charset.StandardCharsets.UTF_8)) {
            var inputs = Files.readAllLines(Path.of(args[0]));
            var options = List.of("-proc:none", "-classpath", inputs.get(0), "-sourcepath", "");
            var task = (JavacTask) compiler.getTask(null, files, diagnostics, options, null,
                files.getJavaFileObjectsFromStrings(inputs.subList(1, inputs.size())));
            var units = task.parse();
            task.analyze();
            if (diagnostics.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR))
                throw new IllegalArgumentException("Source attribution failed");
            var trees = Trees.instance(task);
            var hits = new ArrayList<String>();
            for (var unit : units) {
                String source = unit.getSourceFile().getCharContent(false).toString();
                var path = Path.of(unit.getSourceFile().toUri());
                new TreePathScanner<Void, Void>() {
                    private boolean type(ExpressionTree qualifier, String name) {
                        var symbol = trees.getElement(TreePath.getPath(unit, qualifier));
                        return symbol instanceof TypeElement t && t.getQualifiedName().contentEquals(name)
                            && trees.getPath(t) == null;
                    }

                    @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                        if (call.getMethodSelect() instanceof MemberSelectTree select &&
                            select.getIdentifier().contentEquals("getFontColor") && call.getArguments().size() == 1 &&
                            call.getArguments().get(0) instanceof MemberSelectTree arg &&
                            type(select.getExpression(), CORE) && type(arg.getExpression(), COLOR) &&
                            trees.getElement(getCurrentPath()) instanceof ExecutableElement method &&
                            method.getEnclosingElement().toString().equals(CORE) &&
                            method.getModifiers().contains(Modifier.STATIC) && method.getParameters().size() == 1 &&
                            method.getParameters().get(0).asType().toString().equals(COLOR) &&
                            method.getReturnType().getKind() == javax.lang.model.type.TypeKind.INT &&
                            trees.getElement(TreePath.getPath(unit, arg)) instanceof VariableElement field &&
                            field.getEnclosingElement().toString().equals(COLOR) &&
                            field.getModifiers().containsAll(Set.of(Modifier.STATIC, Modifier.FINAL)) &&
                            field.asType().toString().equals(COLOR)) {
                            // A generated fully qualified ChatFormatting access must still start with a package.
                            for (TreePath p = getCurrentPath(); p != null; p = p.getParentPath()) {
                                if (p.getLeaf() instanceof ClassTree && trees.getElement(p) instanceof TypeElement owner &&
                                    task.getElements().getAllMembers(owner).stream().anyMatch(e -> e.getSimpleName().contentEquals("net")))
                                    return null;
                            }
                            int start = Math.toIntExact(trees.getSourcePositions().getStartPosition(unit, call));
                            int column = start - source.lastIndexOf('\n', start - 1);
                            hits.add(path + "\t" + unit.getLineMap().getLineNumber(start) + "\t" + column + "\t" + arg.getIdentifier());
                        }
                        return super.visitMethodInvocation(call, unused);
                    }
                }.scan(unit, null);
            }
            Files.write(Path.of(args[1]), hits);
        }
    }
}
