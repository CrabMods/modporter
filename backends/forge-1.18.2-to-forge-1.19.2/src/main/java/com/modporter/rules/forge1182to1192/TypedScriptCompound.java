package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/**
 * One exported script signature, not a global relocation of the IData hierarchy.
 * Both pinned publisher APIs expose the same Zen name and Tag-returning method.
 * A source-root caller, subclass, second type use or competing binding is not a script boundary.
 */
final class TypedScriptCompound {
    private static final String API = "com.blamejared.crafttweaker.api.";
    private static final String OLD = API + "data.base.IData";
    private static final String NEW = API + "data.IData";
    private static final String SCRIPT = "crafttweaker.api.data.IData";
    private static final String REGISTER = API + "annotation.ZenRegister";
    private static final String ZEN = "org.openzen.zencode.java.ZenCodeType.";
    private static final String COMPOUND = "net.minecraft.nbt.CompoundTag";
    private static final String TAG = "net.minecraft.nbt.Tag";

    record Signature(String path, String host, String scriptType, String method, String parameter,
                     String field, String exposed, String declaration) {}
    record Zone(String path, int first, int last) {
        boolean contains(String file, long position) {
            return file.equals(path) && position >= first && position < last;
        }
    }
    record Plan(List<TypedNativeDataSchedule.Edit> edits, List<Signature> signatures,
                List<Zone> protectedRanges, Map<String,String> sources) {
        void verify(List<HistoricJavaAttribution.Unit> units) {
            var after = inspect(units, true);
            require(signatures.equals(after.signatures()), "Changed script registration, receiver or NBT projection");
        }
        boolean protectedAt(String file, long position) {
            return protectedRanges.stream().anyMatch(zone -> zone.contains(file,position));
        }
    }

    private static String qn(Element e) {
        return e instanceof TypeElement t ? t.getQualifiedName().toString() : "";
    }
    private static String name(TypeMirror t) {
        return t instanceof DeclaredType d && t.getKind() == TypeKind.DECLARED ? qn(d.asElement()) : "";
    }
    private static void require(boolean yes, String why) {
        if (!yes) throw new IllegalArgumentException(why);
    }

    private final boolean post;
    private final String data;
    private final Map<String,String> sources = new TreeMap<>();
    private final List<TypedNativeDataSchedule.Edit> edits = new ArrayList<>();
    private final List<Signature> entries = new ArrayList<>();
    private final List<Zone> zones = new ArrayList<>();
    private final Set<Element> declarations = new HashSet<>();
    private final Set<Element> referenced = new HashSet<>();
    private final Set<Element> parents = new HashSet<>();
    private final Map<String,Integer> scriptOwners = new HashMap<>();

    private TypedScriptCompound(boolean post) { this.post = post; data = post ? NEW : OLD; }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units, boolean post) {
        var p = new TypedScriptCompound(post);
        for (var u : units) {
            var pkg = u.tree().getPackageName() + ".";
            for (String reserved : List.of("java.", "javax.", "net.minecraft.", "net.minecraftforge.",
                    "com.mojang.", "com.blamejared.", "org.openzen.", "mezz.jei."))
                require(!pkg.startsWith(reserved), "Authored declaration in a platform or vendor package");
            require(p.sources.put(u.relativePath(), u.source()) == null, "Conflicting script source");
            p.new Reader(u).read();
        }
        require(!p.entries.isEmpty() && (post || p.edits.size() == p.entries.size()),
            "Need a closed script-only compound projection");
        for (Signature entry : p.entries)
            require(p.scriptOwners.getOrDefault(entry.scriptType(),0)==1, "Competing script type declaration");
        for (Element e : p.declarations) {
            require(!p.parents.contains(e.getEnclosingElement()), "Authored subclass changes the script ABI");
            require(!p.referenced.contains(e), "A Java caller or reference cannot use this script-only move");
        }
        p.entries.sort(Comparator.comparing(Signature::path));
        p.edits.sort(Comparator.comparing(TypedNativeDataSchedule.Edit::path));
        p.zones.sort(Comparator.comparing(Zone::path).thenComparingInt(Zone::first));
        return new Plan(List.copyOf(p.edits), List.copyOf(p.entries), List.copyOf(p.zones), Map.copyOf(p.sources));
    }

    private final class Reader {
        final HistoricJavaAttribution.Unit u;
        Reader(HistoricJavaAttribution.Unit u) { this.u = u; }
        TreePath path(Tree t) { return Objects.requireNonNull(TreePath.getPath(u.tree(), t)); }
        Element symbol(Tree t) { return u.trees().getElement(path(t)); }
        boolean stock(Element e, String owner) {
            return qn(e).equals(owner) && u.trees().getPath(e) == null;
        }
        int begin(Tree t) { return Math.toIntExact(u.trees().getSourcePositions().getStartPosition(u.tree(),t)); }
        int end(Tree t) { return Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),t)); }
        String text(Tree t) {
            int a = begin(t), b = end(t);
            require(a >= 0 && b > a && b <= u.source().length(), "Missing source range");
            return u.source().substring(a,b);
        }
        void protect(Tree t) { text(t); zones.add(new Zone(u.relativePath(), begin(t), end(t))); }

        AnnotationMirror annotation(Element e, String owner) {
            var matches = e.getAnnotationMirrors().stream()
                .filter(a -> stock(a.getAnnotationType().asElement(),owner)).toList();
            require(matches.size()==1, "Missing or ambiguous publisher annotation " + owner);
            return matches.get(0);
        }
        String label(Element e, String kind) {
            var a = annotation(e,ZEN + kind);
            var values = u.elements().getElementValuesWithDefaults(a).entrySet().stream()
                .filter(it -> it.getKey().getSimpleName().contentEquals("value")).toList();
            require(values.size()==1 && values.get(0).getValue().getValue() instanceof String, "Unknown script label");
            return (String) values.get(0).getValue().getValue();
        }

        void read() {
            var imports = new ArrayList<ImportTree>();
            for (var i : u.tree().getImports()) {
                String n = i.getQualifiedIdentifier().toString();
                if (n.equals(NEW) || n.equals(OLD)) {
                    require(n.equals(data) && !i.isStatic() && text(i.getQualifiedIdentifier()).equals(data),
                        "Mixed, shadowed or noncanonical script data import");
                    imports.add(i);
                } else require(!n.startsWith(API+"data.") || !n.endsWith(".*"), "Ambiguous script data wildcard");
            }
            var uses = new ArrayList<IdentifierTree>();
            new TreePathScanner<Void,Void>() {
                @Override public Void visitImport(ImportTree t, Void x) { return null; }
                @Override public Void visitClass(ClassTree t, Void x) {
                    if (u.trees().getElement(getCurrentPath()) instanceof TypeElement owner) {
                        require(!owner.getSimpleName().contentEquals("IData"), "Authored data type shadow");
                        if (owner.getAnnotationMirrors().stream().anyMatch(a -> stock(a.getAnnotationType().asElement(),ZEN+"Name")))
                            scriptOwners.merge(label(owner, "Name"),1,Integer::sum);
                        var base = u.types().asElement(owner.getSuperclass());
                        if (base != null) parents.add(base);
                        var publisher = u.elements().getTypeElement(data);
                        require(publisher!=null && !u.types().isSubtype(owner.asType(),publisher.asType()),
                            "Authored IData implementations are not stock script inputs");
                    }
                    return super.visitClass(t,x);
                }
                @Override public Void visitIdentifier(IdentifierTree t, Void x) {
                    if (t.getName().contentEquals("IData")) uses.add(t);
                    return super.visitIdentifier(t,x);
                }
                @Override public Void visitMemberSelect(MemberSelectTree t, Void x) {
                    require(!t.getIdentifier().contentEquals("IData"), "Qualified script data reference");
                    return super.visitMemberSelect(t,x);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t, Void x) {
                    referenced.add(u.trees().getElement(getCurrentPath()));
                    return super.visitMethodInvocation(t,x);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t, Void x) {
                    referenced.add(u.trees().getElement(getCurrentPath()));
                    return super.visitMemberReference(t,x);
                }
            }.scan(u.tree(),null);
            if (imports.isEmpty() && uses.isEmpty()) return;
            require(imports.size()==1 && uses.size()==1, "Exactly one named script parameter per imported unit");
            var use = uses.get(0);
            var info = symbol(use);
            require(stock(info,data) && info.getKind()==ElementKind.INTERFACE &&
                SCRIPT.equals(label(info,"Name")), "Not the publisher's IData Zen type");
            annotation(info, REGISTER);
            var field = imports.get(0).getQualifiedIdentifier();
            require(info.equals(symbol(field)), "Import did not resolve to the script data publisher");
            require(path(use).getParentPath().getLeaf() instanceof VariableTree &&
                path(use).getParentPath().getParentPath().getLeaf() instanceof MethodTree,
                "The imported type may only be the script setter parameter");
            var method = (MethodTree) path(use).getParentPath().getParentPath().getLeaf();
            bind(method,use);
            protect(imports.get(0));
            if (!post) edits.add(new TypedNativeDataSchedule.Edit(u.relativePath(),u.sourceSha(),u.source(),
                (int)u.tree().getLineMap().getLineNumber(begin(field)),begin(field),end(field),NEW));
        }

        void bind(MethodTree t, IdentifierTree dataUse) {
            var m = (ExecutableElement) symbol(t);
            var host = (TypeElement) m.getEnclosingElement();
            require(host.getKind()==ElementKind.CLASS && host.getNestingKind()==NestingKind.TOP_LEVEL &&
                host.getModifiers().contains(Modifier.PUBLIC) &&
                (host.getModifiers().size()==1 || host.getModifiers().equals(Set.of(Modifier.PUBLIC,Modifier.FINAL))) &&
                host.getTypeParameters().isEmpty() && host.getInterfaces().isEmpty() &&
                name(host.getSuperclass()).equals("java.lang.Object"),
                "Script projection requires a concrete, independent top-level Java class");
            var c = u.trees().getTree(host);
            var className = label(host,"Name");
            require(!className.isBlank() &&
                annotation(host,REGISTER).getElementValues().isEmpty(), "Conflicting or nondefault script host");
            require(t.getBody()!=null && m.getModifiers().equals(Set.of(Modifier.PUBLIC)) &&
                m.getParameters().size()==1 && t.getParameters().get(0).getType()==dataUse &&
                m.getTypeParameters().isEmpty() && t.getReceiverParameter()==null &&
                m.getThrownTypes().isEmpty() && !m.isVarArgs() &&
                name(m.getReturnType()).equals(qn(host)) && m.getAnnotationMirrors().size()==1 &&
                t.getParameters().get(0).getModifiers().getAnnotations().isEmpty() &&
                host.getEnclosedElements().stream().filter(e -> e.getKind()==ElementKind.METHOD &&
                    e.getSimpleName().contentEquals(m.getSimpleName())).count()==1,
                "Require one public, non-overloaded, fluent exported method");
            require(annotation(m,ZEN+"Method").getElementValues().isEmpty(), "Custom export name");
            for (Element peer : host.getEnclosedElements())
                if (!m.equals(peer) && peer.getKind()==ElementKind.METHOD &&
                        peer.getAnnotationMirrors().stream().anyMatch(a -> stock(a.getAnnotationType().asElement(),ZEN+"Method")))
                    require(!label(peer,"Method").equals(m.getSimpleName().toString()), "Competing named script method");
            var value = label(m,"Method");
            var body = t.getBody().getStatements();
            require(body.size()==2 && body.get(0) instanceof ExpressionStatementTree s &&
                s.getExpression() instanceof AssignmentTree &&
                body.get(1) instanceof ReturnTree r && r.getExpression() instanceof IdentifierTree id &&
                id.getName().contentEquals("this") && name(u.trees().getTypeMirror(path(id))).equals(qn(host)),
                "Expected a direct assignment and return this");
            var assign = (AssignmentTree) ((ExpressionStatementTree)body.get(0)).getExpression();
            require(assign.getVariable() instanceof MemberSelectTree left &&
                left.getExpression() instanceof IdentifierTree ref && ref.getName().contentEquals("this") &&
                symbol(left) instanceof VariableElement e && e.getKind()==ElementKind.FIELD &&
                e.getEnclosingElement().equals(host) && e.getModifiers().equals(Set.of(Modifier.PRIVATE)) &&
                name(e.asType()).equals(COMPOUND) && assign.getExpression() instanceof TypeCastTree,
                "Expected a private instance CompoundTag destination with an explicit cast");
            var dest = (VariableElement)symbol(assign.getVariable());
            var cast = (TypeCastTree)assign.getExpression();
            require(stock(symbol(cast.getType()),COMPOUND) && cast.getExpression() instanceof MethodInvocationTree call &&
                call.getArguments().isEmpty() && call.getTypeArguments().isEmpty() &&
                call.getMethodSelect() instanceof MemberSelectTree select &&
                select.getExpression() instanceof IdentifierTree id && m.getParameters().get(0).equals(symbol(id)) &&
                symbol(call) instanceof ExecutableElement get && stock(get.getEnclosingElement(),data) &&
                get.getSimpleName().contentEquals("getInternal") && get.getParameters().isEmpty() &&
                get.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.ABSTRACT)) &&
                name(get.getReturnType()).equals(TAG) && !get.isVarArgs(),
                "Not the declared stock IData.getInternal():Tag projection");
            protect(t); protect(u.trees().getTree(dest)); protect(c.getModifiers());
            require(declarations.add(m), "Duplicate script projection");
            entries.add(new Signature(u.relativePath(), qn(host), className, m.getSimpleName().toString(),
                m.getParameters().get(0).getSimpleName().toString(), dest.getSimpleName().toString(), value, text(t)));
        }
    }
}
