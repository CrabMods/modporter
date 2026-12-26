package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.TypeParameter;
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * A model light passed through a self-typed fluent setter and read only via
 * getSerializedName() has the same representation at the legacy BlockModel owner.
 * The enum move does not establish rendering, texture or model graph equivalence.
 */
final class NeoBackportModelLight {
    static final String SOURCE = "net.minecraft.client.resources.model.UnbakedModel";
    private static final String TARGET = "net.minecraft.client.renderer.block.model.BlockModel";
    private static final String JSON = "com.google.gson.JsonObject";
    private static final Set<String> REFLECTION = Set.of("forName", "loadClass", "findClass", "findVirtual",
        "findSpecial", "findStatic", "findGetter", "findSetter", "findVarHandle", "getMethods",
        "getDeclaredMethods", "getFields", "getDeclaredFields", "getField", "getDeclaredField",
        "getMethod", "getDeclaredMethod", "getDeclaredClasses", "getClasses", "privateLookupIn");

    private NeoBackportModelLight() {}

    static boolean candidate(CompilationUnit unit) {
        return imported(unit, SOURCE) && unit.findAll(ClassOrInterfaceType.class).stream()
            .anyMatch(t -> t.getNameWithScope().equals("UnbakedModel.GuiLight"));
    }

    // Do not infer the absence of project callers from an incomplete Java-only scan.
    // In particular, a source path component named "build" may be a Java package.
    static void requireModelSources(Path root, Map<Path, CompilationUnit> project) {
        Path src = root.resolve("src");
        Path main = src.resolve("main/java");
        require(!Files.isSymbolicLink(root) && !Files.isSymbolicLink(src) &&
            project.keySet().stream().allMatch(f -> f.startsWith(main)), "noncanonical project source");
        try (var walk = Files.walk(src)) {
            // Bound the walk even on non-Java resources; do not follow directory links.
            var paths = walk.limit(65537L).toList();
            require(paths.size() <= 65536 && paths.stream().noneMatch(f -> {
                if (Files.isSymbolicLink(f)) return true;
                if (Files.isDirectory(f)) return false;
                String name = f.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                return !Files.isRegularFile(f) || name.endsWith(".java") && !project.containsKey(f) ||
                    Set.of("kt", "kts", "groovy", "scala", "class", "jar").contains(name.substring(name.lastIndexOf('.')+1));
            }), "unbounded, linked or unaccounted project source");
        } catch (IOException e) {
            throw new IllegalArgumentException("Model GuiLight: cannot enumerate model caller roots", e);
        }
    }

    static List<Edit> edits(Path root, Path file, String source, CompilationUnit unit,
                            List<Integer> starts, Map<Path, CompilationUnit> project) {
        return edits(root, file, source, unit, starts, project, false);
    }

    static List<Edit> edits(Path root, Path file, String source, CompilationUnit unit,
                            List<Integer> starts, Map<Path, CompilationUnit> project, boolean resolved) {
        if (resolved) {
            var resolvedOut = tryResolvedEdits(source, unit, starts);
            if (resolvedOut != null) return resolvedOut;
        }
        requireModelSources(root, project);
        require(project.containsKey(file) && text(project.get(file)).equals(source), "unaccounted primary source");
        var owner = top(unit);
        String builder = owner.getNameAsString();
        require(!pkg(unit).isEmpty() && !owner.isInterface() && owner.isAbstract() && owner.isPublic() &&
            owner.getTypeParameters().size() == 1 && owner.getImplementedTypes().isEmpty() &&
            owner.getExtendedTypes().size() == 1 && owner.getExtendedTypes(0).getScope().isEmpty() &&
            owner.getExtendedTypes(0).getTypeArguments().isEmpty(), "unresolved model inheritance");
        String base = owner.getExtendedTypes(0).getNameAsString();
        var param = owner.getTypeParameters().get(0);
        String self = param.getNameAsString();
        require(!Set.of("BlockModel","GuiLight","UnbakedModel","String","JsonObject").contains(base),
            "shadowed native base");
        require(param.getTypeBound().size() == 1 && param.getTypeBound().get(0).asString().equals(builder+"<"+self+">"),
            "model builder is not self typed");
        var parent = unique(project.values().stream().filter(c -> pkg(c).equals(pkg(unit)) &&
            c.getTypes().stream().anyMatch(d -> d.getNameAsString().equals(base))).toList(), "unbound base");
        var parentType = top(parent);
        require(!parentType.isInterface() && parentType.getExtendedTypes().isEmpty() &&
            parentType.getImplementedTypes().isEmpty() && parentType.getTypeParameters().isEmpty(),
            "unresolved model base");
        require(unit.findAll(com.github.javaparser.ast.expr.Name.class).stream().noneMatch(n ->
            n.getIdentifier().equals("BlockModel") || n.getIdentifier().equals("GuiLight") ||
            n.getIdentifier().equals("UnbakedModel") && !n.asString().equals(SOURCE)), "unbound model owner expression");
        require(unit.getImports().stream().noneMatch(i -> i.isAsterisk() || i.isStatic() ||
            Set.of("BlockModel", "GuiLight", base, "String").contains(i.getName().getIdentifier()) ||
            i.getName().getIdentifier().equals("UnbakedModel") && !i.getNameAsString().equals(SOURCE)),
            "ambiguous native imports");
        var imp = unique(unit.getImports().stream().filter(i -> i.getNameAsString().equals(SOURCE)).toList(),
            "missing native import");
        var uses = unit.findAll(ClassOrInterfaceType.class).stream()
            .filter(t -> t.getNameWithScope().equals("UnbakedModel.GuiLight")).toList();
        require(uses.size()==2 && uses.stream().allMatch(t -> t.getAnnotations().isEmpty() &&
            t.getTypeArguments().isEmpty() && t.getScope().orElseThrow().getAnnotations().isEmpty()),
            "expected one field and one setter use");
        var field = unique(owner.getFields().stream().filter(f -> f.getVariables().size()==1 &&
            isLight(f.getVariable(0).getType(), uses)).toList(), "missing native field");
        var value = field.getVariable(0);
        String name = value.getNameAsString();
        require(field.isProtected() && !field.isStatic() && !field.isVolatile() && !field.isFinal() &&
            value.getInitializer().isEmpty() && field.getAnnotations().isEmpty(), "field must start unset");
        var setter = unique(owner.getMethods().stream().filter(m -> m.getParameters().size()==1 &&
            isLight(m.getParameter(0).getType(), uses)).toList(), "missing native setter");
        String set = setter.getNameAsString();
        require(setter.isPublic() && !setter.isStatic() && setter.getType().asString().equals(self) &&
            !setter.getParameter(0).isVarArgs() && setter.getTypeParameters().isEmpty() &&
            setter.getAnnotations().isEmpty() && setter.getParameter(0).getAnnotations().isEmpty() &&
            setter.getBody().isPresent() && setter.getBody().orElseThrow().getStatements().size()==2,
            "not a simple fluent setter");
        var body = setter.getBody().orElseThrow();
        require(body.getStatement(0).isExpressionStmt() && body.getStatement(0).asExpressionStmt().getExpression().isAssignExpr() &&
            body.getStatement(1).isReturnStmt(), "setter must store and return");
        var write = body.getStatement(0).asExpressionStmt().getExpression().asAssignExpr();
        require(write.getOperator()==AssignExpr.Operator.ASSIGN && write.getTarget() instanceof FieldAccessExpr f &&
            f.getScope().isThisExpr() && f.getScope().asThisExpr().getTypeName().isEmpty() && f.getNameAsString().equals(name) &&
            write.getValue().isNameExpr() && write.getValue().asNameExpr().getNameAsString().equals(setter.getParameter(0).getNameAsString()),
            "setter must retain the supplied value");
        var result = body.getStatement(1).asReturnStmt().getExpression().orElse(null);
        require(result instanceof MethodCallExpr call && local(call), "unbound fluent result");
        var identity = unique(owner.getMethodsByName(((MethodCallExpr)result).getNameAsString()), "nonunique fluent result");
        require(identity.isFinal() && !identity.isStatic() && identity.getParameters().isEmpty() &&
            identity.getTypeParameters().isEmpty() && identity.getType().asString().equals(self) &&
            returned(identity) instanceof CastExpr cast && cast.getType().asString().equals(self) &&
            cast.getExpression().isThisExpr() && cast.getExpression().asThisExpr().getTypeName().isEmpty(),
            "fluent result must retain this");
        var reader = unique(owner.getMethods().stream().filter(m -> m.isProtected() && m.isFinal() && !m.isStatic() &&
            m.getParameters().isEmpty() && m.getTypeParameters().isEmpty() && m.getType().asString().equals("String") &&
            returned(m) instanceof ConditionalExpr c && c.getCondition() instanceof BinaryExpr b &&
            b.getOperator()==BinaryExpr.Operator.EQUALS && named(b.getLeft(), name) && b.getRight().isNullLiteralExpr() &&
            c.getThenExpr().isNullLiteralExpr() && c.getElseExpr() instanceof MethodCallExpr get &&
            get.getNameAsString().equals("getSerializedName") && get.getArguments().isEmpty() && get.getTypeArguments().isEmpty() &&
            get.getScope().filter(s -> named(s,name)).isPresent()).toList(), "missing null-preserving native serializer");
        String read = reader.getNameAsString();
        require(!read.equals(set) && !read.equals(name), "ambiguous serialization hooks");
        Set<String> members = new HashSet<>(List.of(name,set,read));
        require(members.stream().noneMatch(n -> n.equals(setter.getParameter(0).getNameAsString())), "shadowing setter argument");
        var allowed = Collections.newSetFromMap(new IdentityHashMap<SimpleName,Boolean>());
        allowed.add(value.getName()); allowed.add(setter.getName()); allowed.add(reader.getName());
        allowed.add(write.getTarget().asFieldAccessExpr().getName());
        returned(reader).findAll(NameExpr.class).stream().filter(n -> n.getNameAsString().equals(name))
            .forEach(n -> allowed.add(n.getName()));
        require(allowed.size()==6, "ambiguous getter references");
        for (var use : uses) {
            allowed.add(use.getName()); allowed.add(use.getScope().orElseThrow().getName());
        }
        for (var id : unit.findAll(SimpleName.class)) {
            require(allowed.contains(id) || !members.contains(id.asString()) &&
                !Set.of("BlockModel","UnbakedModel","GuiLight").contains(id.asString()),
                "another use of the native value, setter or owner");
        }
        checkClosure(file, project, unit, members, builder, base, read);
        var out = new ArrayList<Edit>();
        out.add(token(source,starts,imp.getName(),SOURCE,TARGET));
        for (var use : uses) out.add(token(source,starts,use.getScope().orElseThrow().getName(),"UnbakedModel","BlockModel"));
        return List.copyOf(out);
    }

    private static List<Edit> tryResolvedEdits(String source, CompilationUnit unit, List<Integer> starts) {
        var uses = unit.findAll(ClassOrInterfaceType.class).stream()
            .filter(t -> t.getNameWithScope().equals("UnbakedModel.GuiLight") || t.getNameWithScope().equals(SOURCE + ".GuiLight"))
            .toList();
        if (uses.isEmpty()) return List.of();
        for (var use : uses) {
            String resolvedName;
            try {
                resolvedName = use.resolve().asReferenceType().getQualifiedName();
            } catch (RuntimeException ex) {
                return null;
            }
            if (!(SOURCE + ".GuiLight").equals(resolvedName)) {
                return null;
            }
        }
        // Check whether BlockModel is shadowed or conflicts with another import in this unit.
        boolean blockModelConflict = unit.getImports().stream().anyMatch(i ->
            !i.isStatic() && !i.isAsterisk() && i.getName().getIdentifier().equals("BlockModel") && !i.getNameAsString().equals(TARGET)) ||
            unit.findAll(TypeDeclaration.class).stream().anyMatch(t -> t.getNameAsString().equals("BlockModel")) ||
            unit.findAll(TypeParameter.class).stream().anyMatch(t -> t.getNameAsString().equals("BlockModel"));
        var unbakedImport = unit.getImports().stream()
            .filter(i -> !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(SOURCE))
            .findFirst().orElse(null);
        // Check if UnbakedModel is referenced anywhere outside these GuiLight type uses.
        var guiLightScopes = Collections.newSetFromMap(new IdentityHashMap<Node, Boolean>());
        for (var use : uses) use.getScope().ifPresent(guiLightScopes::add);
        boolean otherUnbakedUses = unit.findAll(ClassOrInterfaceType.class).stream()
            .anyMatch(t -> (t.getNameWithScope().equals("UnbakedModel") || t.getNameWithScope().equals(SOURCE)) && !guiLightScopes.contains(t)) ||
            unit.findAll(FieldAccessExpr.class).stream().anyMatch(f -> f.getScope().toString().equals("UnbakedModel") || f.getScope().toString().equals(SOURCE)) ||
            unit.findAll(MethodCallExpr.class).stream().anyMatch(c -> c.getScope().map(s -> s.toString().equals("UnbakedModel") || s.toString().equals(SOURCE)).orElse(false));
        var out = new ArrayList<Edit>();
        if (!blockModelConflict && !otherUnbakedUses && unbakedImport != null) {
            out.add(token(source, starts, unbakedImport.getName(), SOURCE, TARGET));
            for (var use : uses) {
                var scope = use.getScope().orElseThrow();
                String spelling = scope.getNameWithScope();
                if (spelling.equals("UnbakedModel")) {
                    out.add(token(source, starts, scope, "UnbakedModel", "BlockModel"));
                } else if (spelling.equals(SOURCE)) {
                    out.add(token(source, starts, scope, SOURCE, TARGET));
                } else {
                    return null;
                }
            }
        } else {
            for (var use : uses) {
                var scope = use.getScope().orElseThrow();
                String spelling = scope.getNameWithScope();
                if (spelling.equals("UnbakedModel") || spelling.equals(SOURCE)) {
                    out.add(token(source, starts, scope, spelling, TARGET));
                } else {
                    return null;
                }
            }
        }
        return List.copyOf(out);
    }

    private static void checkClosure(Path file, Map<Path,CompilationUnit> project, CompilationUnit primary,
                                     Set<String> members, String builder, String base, String read) {
        int jsonWrites = 0;
        Set<String> protectedNames = new HashSet<>(members);
        // A dynamic public lookup using a parameter is only admitted in a
        // closed private forwarding method. Also rule out reflective entry
        // into that forwarding method from any of the inspected units.
        for (var u : project.values()) for (var c : u.findAll(MethodCallExpr.class)) {
            if (c.getNameAsString().equals("getMethod") && !c.getArguments().isEmpty() &&
                !c.getArgument(0).isStringLiteralExpr()) {
                var f=ancestor(c,MethodDeclaration.class);
                require(f!=null, "unbound reflective bridge");
                protectedNames.add(f.getNameAsString());
            }
        }
        for (var entry : project.entrySet()) {
            CompilationUnit u = entry.getValue();
            String p = pkg(u);
            String raw = text(u);
            require(!raw.contains("\\u") && raw.codePoints().noneMatch(Character::isIdentifierIgnorable) &&
                !p.matches("(net\\.minecraft|com\\.google\\.gson|java)(\\..*)?"), "unresolved native package or escaped binding");
            boolean samePackage = p.equals(pkg(primary));
            for (var t : u.findAll(TypeDeclaration.class)) {
                String n=t.getNameAsString();
                require(!Set.of("BlockModel","UnbakedModel","GuiLight","BlockModel$GuiLight","UnbakedModel$GuiLight").contains(n)
                    && (!samePackage || !Set.of("String","JsonObject").contains(n)), "native owner shadow");
                if (samePackage && (n.equals(builder) || n.equals(base))) require(
                    t.getParentNode().orElse(null)==u && (!n.equals(builder) || file.equals(entry.getKey())),
                    "nested or duplicate builder/base name");
            }
            require(u.findAll(TypeParameter.class).stream().noneMatch(t ->
                    Set.of("BlockModel","UnbakedModel","GuiLight","String", "JsonObject").contains(t.getNameAsString())),
                "shadowing type parameter");
            require(u.findAll(LiteralStringValueExpr.class).stream().noneMatch(s ->
                members.stream().anyMatch(s.getValue()::contains) || s.getValue().contains("GuiLight")),
                "string-based model access");
            require(u.findAll(MethodReferenceExpr.class).stream().noneMatch(r ->
                REFLECTION.contains(r.getIdentifier()) || members.contains(r.getIdentifier())), "unresolved member reference");
            for (var c : u.findAll(MethodCallExpr.class)) {
                if (REFLECTION.contains(c.getNameAsString())) require(disjoint(c,u,protectedNames,builder), "dynamic model lookup");
            }
            require(u.findAll(TypeDeclaration.class).stream().noneMatch(t ->
                t.getNameAsString().equals(builder) && !entry.getKey().equals(file) && samePackage), "duplicate owner");
            if (entry.getKey().equals(file)) continue;
            require(u.getImports().stream().noneMatch(i -> members.contains(i.getName().getIdentifier()) ||
                i.getName().getIdentifier().equals("GuiLight")), "ambiguous model import");
            for (var n : u.findAll(SimpleName.class)) {
                String s=n.asString();
                require(!Set.of("GuiLight", "BlockModel$GuiLight", "UnbakedModel$GuiLight").contains(s), "unresolved enum use");
                if (!members.contains(s)) continue;
                require(s.equals(read) && n.getParentNode().orElse(null) instanceof MethodCallExpr c &&
                    c.getName()==n && local(c), "unresolved field or method access");
            }
            for (var c : u.findAll(MethodCallExpr.class)) {
                if (c.getNameAsString().equals(read) && serialization(c,read,builder,u,samePackage)) jsonWrites++;
            }
        }
        require(jsonWrites>0, "missing bound gui_light JSON writer");
    }

    // The only allowed direct calls other than the setter's own body are to the
    // protected final string reader. Require a concrete serializer that writes
    // precisely the non-null value to a local Gson object, not a changed enum name.
    private static boolean serialization(MethodCallExpr getter, String read, String builder, CompilationUnit u, boolean same) {
        if (!(getter.getParentNode().orElse(null) instanceof MethodCallExpr add) ||
            !add.getNameAsString().equals("addProperty") || add.getArguments().size()!=2 ||
            !literal(add.getArgument(0),"gui_light") || add.getArgument(1)!=getter) return false;
        if (!(add.getParentNode().orElse(null) instanceof ExpressionStmt line) ||
            !(line.getParentNode().orElse(null) instanceof IfStmt test) || test.getThenStmt()!=line ||
            test.getElseStmt().isPresent() || !(test.getCondition() instanceof BinaryExpr b) ||
            b.getOperator()!=BinaryExpr.Operator.NOT_EQUALS || !b.getRight().isNullLiteralExpr() ||
            !(b.getLeft() instanceof MethodCallExpr check) || !check.getNameAsString().equals(read) || !local(check)) return false;
        if (!(test.getParentNode().orElse(null) instanceof BlockStmt body) ||
            !(body.getParentNode().orElse(null) instanceof MethodDeclaration method) ||
            !(method.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration type)) return false;
        if (!same || !imported(u,JSON) ||
            u.findAll(TypeDeclaration.class).stream().anyMatch(t -> t.getNameAsString().equals(builder)) ||
            u.findAll(TypeParameter.class).stream().anyMatch(t -> t.getNameAsString().equals(builder)) || !method.isPublic() || method.isStatic() || !method.getType().asString().equals("JsonObject") ||
            !method.getParameters().isEmpty() || !method.getNameAsString().equals("toJson") ||
            type.getExtendedTypes().size()!=1 || !type.getExtendedTypes(0).asString().equals(builder+"<"+type.getNameAsString()+">") ||
            u.getImports().stream().anyMatch(i -> i.isStatic() || i.isAsterisk() || i.getName().getIdentifier().equals(builder) ||
                i.getName().getIdentifier().equals("JsonObject") && !i.getNameAsString().equals(JSON))) return false;
        if (!(add.getScope().orElse(null) instanceof NameExpr obj) || body.getStatements().isEmpty() ||
            !(body.getStatement(0) instanceof ExpressionStmt init) || !(init.getExpression() instanceof VariableDeclarationExpr vars) ||
            vars.getVariables().size()!=1 || !(body.getStatement(body.getStatements().size()-1) instanceof ReturnStmt end)) return false;
        var v=vars.getVariable(0);
        if (method.findAll(StringLiteralExpr.class).stream().filter(t -> t.asString().equals("gui_light")).count()!=1)
            return false;
        return v.getType().asString().equals("JsonObject") && v.getNameAsString().equals(obj.getNameAsString()) &&
            v.getInitializer().orElse(null) instanceof ObjectCreationExpr make && make.getType().asString().equals("JsonObject") &&
            make.getScope().isEmpty() && make.getAnonymousClassBody().isEmpty() && make.getArguments().isEmpty() &&
            named(end.getExpression().orElse(null),obj.getNameAsString()) &&
            method.findAll(AssignExpr.class).stream().noneMatch(a -> named(a.getTarget(),obj.getNameAsString()));
    }

    private static boolean disjoint(MethodCallExpr c, CompilationUnit u, Set<String> members, String builder) {
        var kind = c.getNameAsString();
        if (kind.equals("getDeclaredField") && c.getScope().orElse(null) instanceof ClassExpr type &&
            type.getType().isClassOrInterfaceType() &&
            !type.getType().asClassOrInterfaceType().getNameAsString().equals(builder)) return true;
        if (Set.of("getField","getDeclaredField","getMethod","getDeclaredMethod").contains(kind) &&
            !c.getArguments().isEmpty() && c.getArgument(0) instanceof StringLiteralExpr s) return !members.contains(s.asString());
        if (kind.equals("getMethod")) return closedLiteralLookup(c,u,members);
        if (!kind.equals("getDeclaredMethods") || !c.getArguments().isEmpty() ||
            !(c.getScope().orElse(null) instanceof NameExpr owner) || !(c.getParentNode().orElse(null) instanceof ForEachStmt each) ||
            each.getIterable()!=c || !(each.getBody() instanceof BlockStmt loop) || loop.getStatements().size()!=1 ||
            !(loop.getStatement(0) instanceof IfStmt test) || test.getElseStmt().isPresent()) return false;
        // The reflective receiver traverses a BlockState's Block ancestry, never a model builder.
        var forLoop = ancestor(each, ForStmt.class);
        if (forLoop==null || forLoop.getInitialization().size()!=1 || forLoop.getUpdate().size()!=1 ||
            !(forLoop.getInitialization().get(0) instanceof VariableDeclarationExpr vars) || vars.getVariables().size()!=1 ||
            !(forLoop.getUpdate().get(0) instanceof AssignExpr update) || !(forLoop.getBody() instanceof BlockStmt body) ||
            !body.getStatements().contains(each)) return false;
        var v=vars.getVariable(0);
        var method=ancestor(forLoop,MethodDeclaration.class);
        if (method==null || !method.isStatic() || method.getParameters().size()!=1 ||
            !imported(u,"net.minecraft.world.level.block.state.BlockState") || !imported(u,"java.lang.reflect.Method") ||
            !method.getParameter(0).getType().asString().equals("BlockState")) return false;
        var name=owner.getNameAsString();
        String field=each.getVariable().getVariable(0).getNameAsString();
        String value=method.getParameter(0).getNameAsString();
        return v.getNameAsString().equals(name) && v.getType().asString().equals("Class<?>") &&
            v.getInitializer().map(Object::toString).orElse("").equals(value+".getBlock().getClass()") &&
            update.toString().equals(name+" = "+name+".getSuperclass()") &&
            method.findAll(AssignExpr.class).stream().noneMatch(a -> a!=update && named(a.getTarget(),name)) &&
            disjointFilter(test,field,members);
    }

    // The read-only filter compares the reflected method name to an unrelated
    // literal before examining parameter metadata. No Method may escape the loop.
    private static boolean disjointFilter(IfStmt test,String field,Set<String> members) {
        if (test.getThenStmt().findAll(NameExpr.class).stream().anyMatch(n->named(n,field))) return false;
        var literals=test.getCondition().findAll(StringLiteralExpr.class);
        if (literals.size()!=1 || members.contains(literals.get(0).asString())) return false;
        String first=field+".getName().equals("+literals.get(0)+")";
        return test.getCondition().toString().equals(first+" && "+field+".getParameterCount() == 1 && "+
            field+".getParameterTypes()[0] == BlockState.class");
    }

    // A private bridge receives a method name as its first parameter and forwards
    // it without rebinding. All possible in-project calls must supply disjoint literals.
    private static boolean closedLiteralLookup(MethodCallExpr lookup, CompilationUnit u, Set<String> members) {
        MethodDeclaration f = ancestor(lookup,MethodDeclaration.class);
        if (f==null || !f.isPrivate() || f.isStatic() || f.getParameters().isEmpty() ||
            !f.getParameter(0).getType().asString().equals("String") || lookup.getArguments().size()!=2 ||
            !named(lookup.getArgument(0),f.getParameter(0).getNameAsString()) ||
            !(f.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration owner) || !owner.isFinal() ||
            owner.getMethodsByName(f.getNameAsString()).size()!=1) return false;
        String methodName=f.getNameAsString();
        if (f.findAll(AssignExpr.class).stream().anyMatch(a -> named(a.getTarget(),f.getParameter(0).getNameAsString())) ||
            u.findAll(MethodReferenceExpr.class).stream().anyMatch(r->r.getIdentifier().equals(methodName))) return false;
        int uses=0;
        for (var call : u.findAll(MethodCallExpr.class)) if (call.getNameAsString().equals(methodName)) {
            if (!(call.getScope().orElse(null) instanceof ThisExpr scope) || scope.getTypeName().isPresent() ||
                ancestor(call,ClassOrInterfaceDeclaration.class)!=owner ||
                call.getArguments().isEmpty() || !(call.getArgument(0) instanceof StringLiteralExpr s) ||
                members.contains(s.asString()) || s.asString().equals(methodName)) return false;
            uses++;
        }
        return uses > 0;
    }

    private static <T extends Node> T ancestor(Node node, Class<T> kind) {
        for (Node p=node.getParentNode().orElse(null); p!=null; p=p.getParentNode().orElse(null))
            if (kind.isInstance(p)) return kind.cast(p);
        return null;
    }

    private static ClassOrInterfaceDeclaration top(CompilationUnit unit) {
        require(unit.getTypes().size()==1 && unit.getType(0).isClassOrInterfaceDeclaration(), "not one top-level model type");
        return unit.getType(0).asClassOrInterfaceDeclaration();
    }
    private static boolean imported(CompilationUnit u, String name) {
        return u.getImports().stream().filter(i -> !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(name)).count()==1;
    }
    private static boolean local(MethodCallExpr call) {
        return call.getArguments().isEmpty() && call.getTypeArguments().isEmpty() && call.getScope().isEmpty();
    }
    private static boolean named(Expression e,String s) { return e instanceof NameExpr n && n.getNameAsString().equals(s); }
    private static boolean literal(Expression e,String s) { return e instanceof StringLiteralExpr x && x.asString().equals(s); }
    private static boolean isLight(Node n,List<ClassOrInterfaceType> uses) { return uses.stream().anyMatch(t -> t==n); }
    private static Expression returned(MethodDeclaration m) {
        if (m.getBody().isEmpty() || m.getBody().get().getStatements().size()!=1 ||
            !(m.getBody().get().getStatement(0) instanceof ReturnStmt r)) return null;
        return r.getExpression().orElse(null);
    }
    private static String pkg(CompilationUnit u) { return u.getPackageDeclaration().map(x->x.getNameAsString()).orElse(""); }
    private static String text(CompilationUnit u) { return u.getTokenRange().orElseThrow().toString(); }
    private static <T> T unique(List<T> list, String reason) {
        require(list.size()==1,reason);
        return list.get(0);
    }
    private static Edit token(String code,List<Integer> lines,Node n,String before,String after) {
        var range=n.getRange().orElseThrow();
        int start=lines.get(range.begin.line-1)+range.begin.column-1, end=lines.get(range.end.line-1)+range.end.column;
        require(start>=0 && end<=code.length() && end-start==before.length() && code.startsWith(before,start),
            "non-contiguous source token");
        return new Edit(start,before,after);
    }
    private static void require(boolean ok,String reason) {
        if (!ok) throw new IllegalArgumentException("Model GuiLight: "+reason);
    }
}
