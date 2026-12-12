package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

/**
 * Identity projection of an active, stock-registered EntityType, never a defaulted lookup.
 * This is not authority to replace an assigned pre-registration Forge name, a registry
 * override, or a key on an arbitrary dictionary. The operator selects the stable phase.
 */
final class TypedRegisteredEntityName {
    private static final String MC = "net.minecraft.";
    private static final String ENTITY = MC+"world.entity.EntityType";
    private static final String LOCATION = MC+"resources.ResourceLocation";
    private static final String KEY = MC+"resources.ResourceKey";
    private static final String PKG = "net.minecraftforge.registries.";
    private static final String ENTRY = PKG+"ForgeRegistryEntry";
    private static final String REGISTRY = PKG+"IForgeRegistry";
    private static final String HANDLE = PKG+"ForgeRegistries";
    private static final String LOCAL = "modporter$entityType";
    private static final String QUALIFIER = HANDLE+".ENTITY_TYPES";

    record Binding(String path, String owner, String method, String field, String expression,
                   List<String> stores) {}
    record Region(String path, int first, int last) {}
    record Plan(List<TypedNativeDataSchedule.Edit> edits, List<Binding> members,
                List<Region> zones, List<String> origins, Map<String,String> sources) {
        boolean protectedAt(String file, long offset) {
            return zones.stream().anyMatch(z -> z.path().equals(file) && offset>=z.first() && offset<z.last());
        }
        void verify(List<HistoricJavaAttribution.Unit> units) {
            var next = inspect(units, true);
            check(next.edits.isEmpty() && members.equals(next.members) && origins.equals(next.origins), "Entity identity owner, field or stores changed");
        }
    }
    private static void check(boolean ok,String why) { if(!ok) throw new IllegalArgumentException(why); }
    private static String owner(Element e) { return e instanceof TypeElement c ? c.getQualifiedName().toString() : ""; }
    private static String name(TypeMirror t) {
        return t instanceof DeclaredType d && t.getKind()==TypeKind.DECLARED ? owner(d.asElement()) : "";
    }
    private final boolean after;
    private final Map<String,String> sources = new TreeMap<>();
    private final List<TypedNativeDataSchedule.Edit> changes = new ArrayList<>();
    private final List<Binding> selected = new ArrayList<>();
    private final List<Region> zones = new ArrayList<>();
    private final Set<Element> subclasses = new HashSet<>();
    private final Set<Element> holders = new HashSet<>();
    private final Set<Element> setters = new HashSet<>();
    private final Set<Element> clients = new HashSet<>();
    private final Map<Element,SortedSet<Integer>> constructors = new HashMap<>();
    private final Set<Element> reached = new HashSet<>();
    private final Set<Tree> handles = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Tree> claimed = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<String> uses = new ArrayList<>();
    private TypedRegisteredEntityName(boolean after) { this.after=after; }
    static Plan inspect(List<HistoricJavaAttribution.Unit> units, boolean after) {
        var p = new TypedRegisteredEntityName(after);
        for (var unit: units) {
            String pkg = unit.tree().getPackageName()+".";
            for(String reserved:List.of("java.","javax.","net.minecraft.","net.minecraftforge.","com.mojang.",
                    "org.openzen.","com.blamejared.","mezz.jei."))
                check(!pkg.startsWith(reserved),"Source replaces a platform or publisher declaration");
            check(p.sources.put(unit.relativePath(),unit.source())==null,"Repeated entity source");
            p.new Reader(unit).scan(unit.tree(), null);
        }
        check(!p.selected.isEmpty() && (after || p.selected.size()==p.changes.size()),"No verified registered entity getter");
        check(Collections.disjoint(p.clients,p.constructors.keySet()),"An indirect constructor can bypass registry lookup");
        if (!p.constructors.isEmpty()) {
            for (var unit: units) p.new Reader(unit).verifyClients();
            check(p.reached.equals(p.constructors.keySet()),"Unobserved entity constructor");
            Collections.sort(p.uses);
        }
        check(p.handles.equals(p.claimed),"An entity registry handle outside the observed inputs needs separate proof");
        check(Collections.disjoint(p.subclasses,p.holders),"An authored subclass can change the getter contract");
        check(Collections.disjoint(p.clients,p.setters),"An authored caller can supply a non-stock registry value");
        p.selected.sort(Comparator.comparing(Binding::path).thenComparing(Binding::owner).thenComparing(Binding::method));
        p.changes.sort(Comparator.comparing(TypedNativeDataSchedule.Edit::path).thenComparingInt(TypedNativeDataSchedule.Edit::start));
        p.zones.sort(Comparator.comparing(Region::path).thenComparingInt(Region::first));
        return new Plan(List.copyOf(p.changes),List.copyOf(p.selected),List.copyOf(p.zones),List.copyOf(p.uses),Map.copyOf(p.sources));
    }

    private final class Reader extends TreePathScanner<Void,Void> {
        final HistoricJavaAttribution.Unit u;
        Reader(HistoricJavaAttribution.Unit u) { this.u=u; }
        TreePath path(Tree t) { return Objects.requireNonNull(TreePath.getPath(u.tree(),t)); }
        Element symbol(Tree t) { return u.trees().getElement(path(t)); }
        TypeMirror type(Tree t) { return u.trees().getTypeMirror(path(t)); }
        boolean stock(Element e,String role) { return owner(e).equals(role) && u.trees().getPath(e)==null; }
        int begin(Tree t) { return Math.toIntExact(u.trees().getSourcePositions().getStartPosition(u.tree(),t)); }
        int end(Tree t) { return Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),t)); }
        String text(Tree t) {
            int a=begin(t),b=end(t);
            check(a>=0 && b>a && b<=u.source().length(),"Unknown entity getter coordinates");
            return u.source().substring(a,b);
        }
        void protect(Tree t) { text(t); zones.add(new Region(u.relativePath(),begin(t),end(t))); }
        boolean entity(TypeMirror t,boolean raw) {
            if (!(t instanceof DeclaredType d) || t.getKind()!=TypeKind.DECLARED || !stock(d.asElement(),ENTITY)) return false;
            var args=d.getTypeArguments();
            return (raw && args.isEmpty()) || (args.size()==1 && args.get(0) instanceof WildcardType a &&
                a.getSuperBound()==null && a.getExtendsBound()==null);
        }
        void verifyClients() {
            new TreePathScanner<Void,Void>() {
                @Override public Void visitNewClass(NewClassTree site,Void arg) {
                    var constructor=symbol(site);
                    if (constructors.containsKey(constructor)) {
                        check(site.getClassBody()==null && site.getEnclosingExpression()==null &&
                            site.getTypeArguments().isEmpty() && constructor instanceof ExecutableElement e &&
                            site.getArguments().size()==e.getParameters().size(), "Unsupported entity constructor site");
                        for (int argument : constructors.get(constructor)) {
                            var invocation=call(site.getArguments().get(argument),REGISTRY,"getValue",1);
                            check(name(type(invocation)).equals(ENTITY) &&
                                name(type(invocation.getArguments().get(0))).equals(LOCATION) &&
                                invocation.getArguments().get(0) instanceof NewClassTree key &&
                                key.getClassBody()==null && symbol(key) instanceof ExecutableElement creator &&
                                stock(creator.getEnclosingElement(),LOCATION) &&
                                key.getArguments().size()==1 && name(type(key.getArguments().get(0))).equals("java.lang.String"),
                                "An entity origin must be a direct stock registry lookup on a fresh location");
                            var selected=qualifier(invocation);
                            checkRegistry(selected, after ? "ENTITY_TYPES" : "ENTITIES");
                            var access=(MemberSelectTree)selected;
                            var scope=text(access.getExpression());
                            check((scope.equals("ForgeRegistries") || scope.equals(HANDLE)) &&
                                text(selected).equals(scope+"."+(after ? "ENTITY_TYPES" : "ENTITIES")),
                                "Only direct, type-qualified entity registry access is supported");
                            if(!after) {
                                check(claimed.add(selected),"One registry input has multiple entity owners");
                                int from = end(selected)-"ENTITIES".length();
                                changes.add(new TypedNativeDataSchedule.Edit(u.relativePath(),u.sourceSha(),u.source(),
                                    (int)u.tree().getLineMap().getLineNumber(from),from,end(selected),"ENTITY_TYPES"));
                            }
                            protect(site);
                            uses.add(u.relativePath()+"#"+owner(constructor.getEnclosingElement())+"#"+
                                constructor.toString()+"#"+argument+"#"+scope+"#"+text(invocation.getArguments().get(0)));
                            reached.add(constructor);
                        }
                    }
                    return super.visitNewClass(site,arg);
                }
            }.scan(u.tree(),null);
        }
        void checkRegistry(Tree tree,String expected) {
            check(tree instanceof MemberSelectTree s && stock(symbol(s.getExpression()),HANDLE) &&
                symbol(s) instanceof VariableElement f && stock(f.getEnclosingElement(),HANDLE) &&
                f.getSimpleName().contentEquals(expected) &&
                f.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)) &&
                f.asType() instanceof DeclaredType handle && stock(handle.asElement(),REGISTRY) &&
                handle.getTypeArguments().size()==1 && entity(handle.getTypeArguments().get(0),false),
                "Not the stock, exact entity registry");
        }
        @Override public Void visitImport(ImportTree t,Void arg) {
            if (!after && t.isStatic()) check(!t.getQualifiedIdentifier().toString().equals(HANDLE+".ENTITIES"),
                "An explicit legacy entity import cannot be shared with the lexical writer");
            return super.visitImport(t,arg);
        }
        void inventory(Tree t, Name n) {
            if (after || !n.contentEquals("ENTITIES")) return;
            if (symbol(t) instanceof VariableElement e && stock(e.getEnclosingElement(),HANDLE)) handles.add(t);
        }
        @Override public Void visitIdentifier(IdentifierTree t,Void arg) {
            inventory(t,t.getName());
            return super.visitIdentifier(t,arg);
        }
        @Override public Void visitMemberSelect(MemberSelectTree t,Void arg) {
            inventory(t,t.getIdentifier());
            return super.visitMemberSelect(t,arg);
        }
        @Override public Void visitClass(ClassTree t,Void arg) {
            if(symbol(t) instanceof TypeElement c && c.getSuperclass() instanceof DeclaredType d) subclasses.add(d.asElement());
            return super.visitClass(t,arg);
        }
        @Override public Void visitMemberReference(MemberReferenceTree t,Void arg) {
            var e=symbol(t);
            if(e!=null)clients.add(e);
            return super.visitMemberReference(t,arg);
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree t,Void arg) {
            var e=symbol(t);
            if(e!=null)clients.add(e);
            if (!after && t.getMethodSelect() instanceof MemberSelectTree s &&
                s.getIdentifier().contentEquals("setRegistryName") && name(type(s.getExpression())).equals(ENTITY))
                throw new IllegalArgumentException("A pre-registration entity name is not an active registry key");
            return super.visitMethodInvocation(t,arg);
        }
        @Override public Void visitMethod(MethodTree t,Void arg) {
            if (t.getBody()!=null && symbol(t) instanceof ExecutableElement e && name(e.getReturnType()).equals(LOCATION)) {
                var statements=t.getBody().getStatements();
                if (!after && statements.size()==1 && statements.get(0) instanceof ReturnTree r &&
                        r.getExpression() instanceof MethodInvocationTree msg && msg.getMethodSelect() instanceof MemberSelectTree s &&
                        s.getIdentifier().contentEquals("getRegistryName") && name(type(s.getExpression())).equals(ENTITY)) {
                    check(msg.getArguments().isEmpty() && msg.getTypeArguments().isEmpty() &&
                        symbol(msg) instanceof ExecutableElement old && stock(old.getEnclosingElement(),ENTRY) &&
                        old.getModifiers().equals(Set.of(Modifier.PUBLIC,Modifier.FINAL)) && old.getParameters().isEmpty() &&
                        name(old.getReturnType()).equals(LOCATION), "Expected the final Forge registry name getter");
                    var field=s.getExpression();
                    check(text(r).equals("return "+text(field)+".getRegistryName();"),"Comments or noncanonical entity getter");
                    bind(t,e,field);
                    check(!u.source().contains(LOCAL),"Entity local already visible");
                    changes.add(new TypedNativeDataSchedule.Edit(u.relativePath(),u.sourceSha(),u.source(),
                        (int)u.tree().getLineMap().getLineNumber(begin(r)),begin(r),end(r),replacement(text(field))));
                } else if (after && statements.size()==2 && statements.get(0) instanceof VariableTree a &&
                        a.getName().contentEquals(LOCAL) && statements.get(1) instanceof ReturnTree r) {
                    var input=verifyGenerated(a,r);
                    check(u.source().substring(begin(a),end(r)).equals(replacement(text(input))),"Changed entity getter output");
                    bind(t,e,input);
                }
            }
            return super.visitMethod(t,arg);
        }
        String replacement(String field) {
            return "final var "+LOCAL+" = java.util.Objects.requireNonNull("+field+"); return "+
                QUALIFIER+".getResourceKey("+LOCAL+").map("+KEY+"::location).orElse(null);";
        }
        MethodInvocationTree call(Tree t,String host,String operation,int n) {
            check(t instanceof MethodInvocationTree m && m.getMethodSelect() instanceof MemberSelectTree &&
                m.getTypeArguments().isEmpty() && m.getArguments().size()==n &&
                symbol(m) instanceof ExecutableElement f && stock(f.getEnclosingElement(),host) &&
                f.getSimpleName().contentEquals(operation) && f.getParameters().size()==n &&
                !f.isVarArgs() && u.trees().getPath(f)==null,"Unproved entity receiver "+host+"."+operation);
            return (MethodInvocationTree)t;
        }
        ExpressionTree qualifier(MethodInvocationTree t) {
            return ((MemberSelectTree)t.getMethodSelect()).getExpression();
        }
        ExpressionTree verifyGenerated(VariableTree variable,ReturnTree r) {
            var require=call(variable.getInitializer(),"java.util.Objects","requireNonNull",1);
            check(stock(symbol(qualifier(require)),"java.util.Objects") && variable.getModifiers().getFlags().equals(Set.of(Modifier.FINAL)),
                "Unverified entity capture");
            var result=call(r.getExpression(),"java.util.Optional","orElse",1);
            var projection=call(qualifier(result),"java.util.Optional","map",1);
            check(result.getArguments().get(0).getKind()==Tree.Kind.NULL_LITERAL && name(type(result)).equals(LOCATION),
                "Missing registry keys must not turn into a default");
            check(projection.getArguments().get(0) instanceof MemberReferenceTree mr &&
                stock(symbol(mr.getQualifierExpression()),KEY) && symbol(mr) instanceof ExecutableElement f &&
                stock(f.getEnclosingElement(),KEY) && f.getSimpleName().contentEquals("location") &&
                f.getParameters().isEmpty() && !f.getModifiers().contains(Modifier.STATIC) &&
                name(f.getReturnType()).equals(LOCATION),"Unexpected registry key projection");
            var lookup=call(qualifier(projection),REGISTRY,"getResourceKey",1);
            check(symbol(variable).equals(symbol(lookup.getArguments().get(0))),"Captured entity value changed");
            checkRegistry(qualifier(lookup),"ENTITY_TYPES");
            return require.getArguments().get(0);
        }
        void bind(MethodTree t, ExecutableElement getter, ExpressionTree input) {
            check(getter.getEnclosingElement() instanceof TypeElement,"Missing entity owner");
            var host=(TypeElement)getter.getEnclosingElement();
            check(host.getKind()==ElementKind.CLASS && host.getNestingKind()==NestingKind.TOP_LEVEL &&
                host.getInterfaces().isEmpty() && host.getTypeParameters().isEmpty() &&
                name(host.getSuperclass()).equals("java.lang.Object") &&
                !host.getModifiers().contains(Modifier.ABSTRACT) &&
                getter.getModifiers().equals(Set.of(Modifier.PUBLIC)) && getter.getParameters().isEmpty() &&
                getter.getTypeParameters().isEmpty() && getter.getThrownTypes().isEmpty() &&
                getter.getAnnotationMirrors().isEmpty(),"Unproved entity getter or inheritance");
            check(input instanceof IdentifierTree || (input instanceof MemberSelectTree s &&
                    s.getExpression() instanceof IdentifierTree self && self.getName().contentEquals("this")),
                "Entity getter requires a direct local field");
            check(symbol(input) instanceof VariableElement field && field.getEnclosingElement().equals(host) &&
                field.getKind()==ElementKind.FIELD && field.getModifiers().contains(Modifier.PRIVATE) &&
                field.getModifiers().stream().allMatch(m -> m==Modifier.PRIVATE || m==Modifier.FINAL) &&
                entity(field.asType(),false) && field.getAnnotationMirrors().isEmpty(),
                "Entity key owner is not a private EntityType<?> field");
            var field=(VariableElement)symbol(input);
            String key=field.getSimpleName().toString();
            check(Set.of(key,"this."+key).contains(text(input)),"Unsupported field qualifier or comments");
            var definition=(VariableTree)u.trees().getTree(field);
            check(definition!=null && (definition.getInitializer()==null ||
                definition.getInitializer().getKind()==Tree.Kind.NULL_LITERAL),"A live entity initializer is not a registered input");
            var stores=new ArrayList<String>();
            var cls=u.trees().getTree(host);
            check(cls!=null,"Entity source owner missing");
            new TreePathScanner<Void,Void>() {
                @Override public Void visitAssignment(AssignmentTree store, Void arg) {
                    if (field.equals(symbol(store.getVariable()))) stores.add(verifyStore(store,field,host));
                    return super.visitAssignment(store,arg);
                }
            }.scan(path(cls),null);
            check(!stores.isEmpty(),"No closed registered entity input");
            protect(t); protect(definition);
            holders.add(host);
            selected.add(new Binding(u.relativePath(),owner(host),getter.getSimpleName().toString(),key,text(input),List.copyOf(stores)));
        }
        String verifyStore(AssignmentTree write, VariableElement field, TypeElement host) {
            var enclosing=path(write).getParentPath();
            check(enclosing.getLeaf() instanceof ExpressionStatementTree &&
                enclosing.getParentPath().getLeaf() instanceof BlockTree &&
                enclosing.getParentPath().getParentPath().getLeaf() instanceof MethodTree,
                "A nested assignment is not an entity input");
            var method=(MethodTree)enclosing.getParentPath().getParentPath().getLeaf();
            var e=(ExecutableElement)symbol(method);
            check(e.getEnclosingElement().equals(host) && e.getTypeParameters().isEmpty() &&
                !e.getModifiers().contains(Modifier.STATIC) && !e.isVarArgs() &&
                write.getVariable() instanceof MemberSelectTree left && left.getExpression() instanceof IdentifierTree self &&
                self.getName().contentEquals("this") && field.equals(symbol(left)) &&
                write.getExpression() instanceof IdentifierTree &&
                symbol(write.getExpression()) instanceof VariableElement value && e.getParameters().contains(value) &&
                entity(value.asType(),true) && value.getAnnotationMirrors().isEmpty() && value.asType().getAnnotationMirrors().isEmpty(),
                "Expected a direct EntityType argument");
            var value=(VariableElement)symbol(write.getExpression());
            if(e.getKind()==ElementKind.CONSTRUCTOR) {
                check(e.getModifiers().isEmpty() && method.getBody().getStatements().stream().allMatch(
                    s -> s instanceof ExpressionStatementTree st && (st.getExpression() instanceof AssignmentTree a &&
                        a.getVariable() instanceof MemberSelectTree l && l.getExpression().toString().equals("this") &&
                        a.getExpression() instanceof IdentifierTree arg && e.getParameters().contains(symbol(arg)) ||
                        st.getExpression() instanceof MethodInvocationTree call &&
                            call.getMethodSelect().toString().equals("super") && call.getArguments().isEmpty())),
                    "Only direct package-constructor argument storage is admitted");
                constructors.computeIfAbsent(e,k -> new TreeSet<>()).add(e.getParameters().indexOf(value));
            } else {
                var statements=method.getBody().getStatements();
                check(e.getKind()==ElementKind.METHOD && e.getModifiers().equals(Set.of(Modifier.PUBLIC)) &&
                    e.getParameters().size()==1 && u.types().isSameType(e.getReturnType(),host.asType()) &&
                    statements.size()==2 && statements.get(0)==enclosing.getLeaf() &&
                    statements.get(1) instanceof ReturnTree r && r.getExpression() instanceof IdentifierTree self &&
                    self.getName().contentEquals("this"),"An entity setter must store its argument and return this");
                setters.add(e);
            }
            protect(method);
            return e.getSimpleName()+"#"+e.getParameters().indexOf(value)+":"+text(method);
        }
    }
}
