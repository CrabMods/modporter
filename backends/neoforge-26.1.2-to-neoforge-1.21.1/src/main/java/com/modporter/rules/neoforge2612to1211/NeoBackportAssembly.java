package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.TypeParameter;
import javax.lang.model.SourceVersion;
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit;
import java.nio.file.Path;
import java.util.*;

/**
 * The 1.21.1 Recipe interface dispatches assemble(input, lookup), whereas
 * 26.1.2 dispatches assemble(input). Keep BOTH existing public overloads
 * and every authored statement. Only move the SOURCE-retention Override
 * marker, after proving that the old callback still executes the same work.
 */
final class NeoBackportAssembly {
    static final String SECTION = "backport-recipe-assembly";
    static final String POLICY = "Rebind only the SOURCE-retention Override marker. Preserve both assemble overloads, " +
        "including lookup, order, aliasing and copy behavior. The legacy callback delegates with the same input " +
        "or returns the same field expression. Requires stock recipe bindings and inspected concrete owners; " +
        "external overrides, runtime weaving, stack inspection and recipe loading remain unverified.";
    private static final String RECIPE = "net.minecraft.world.item.crafting.";
    private static final String STACK = "net.minecraft.world.item.ItemStack";
    private static final String WRAPPER = "net.neoforged.neoforge.items.wrapper.RecipeWrapper";
    private static final String CORE = "net.minecraft.core.";
    private static final Set<String> RESERVED = Set.of("net", "java", "javax", "Override", "Nonnull", "ItemStack",
        "CraftingInput", "CustomRecipe", "HolderLookup", "RecipeWrapper", "Recipe", "RecipeInput", "NonNullList");
    private static final Set<String> FRAME_READS = Set.of("getStackTrace", "getAllStackTraces",
        "getCallerClass", "getClassContext");
    private static final Set<String> LOOKUPS = Set.of("getMethod", "getDeclaredMethod",
        "getMethods", "getDeclaredMethods", "findSpecial", "findVirtual", "unreflect");
    private NeoBackportAssembly() {}

    static boolean candidate(CompilationUnit u) {
        if (u.getTypes().size()!=1 || !(u.getType(0) instanceof ClassOrInterfaceDeclaration t) ||
            t.isInterface() || t.getExtendedTypes().size()!=1) return false;
        var ms=t.getMethodsByName("assemble");
        if (!bound(u,t.getExtendedTypes(0).getNameWithScope(),RECIPE+"CustomRecipe")) {
            // An unrelated class can import RecipeWrapper for a different
            // operation. Require a native-looking callback pair, not its import.
            if (!imported(u,WRAPPER) || ms.stream().filter(m->
                (m.getParameters().size()==1 || m.getParameters().size()==2) &&
                bound(u,m.getTypeAsString(),STACK) && bound(u,m.getParameter(0).getTypeAsString(),WRAPPER)
            ).count()<2) return false;
        }
        return ms.stream().anyMatch(m->m.getParameters().size()==1 && hasOverride(m)) &&
            ms.stream().anyMatch(m->m.getParameters().size()==2);
    }

    static List<Edit> edits(Path root, Path file, String source, CompilationUnit u, List<Integer> starts,
                            Map<Path,CompilationUnit> project, boolean hasCategoryFlow) {
        NeoBackportModelLight.requireModelSources(root, project);
        require(project.containsKey(file) && project.get(file).getTokenRange().orElseThrow().toString().equals(source),
            "unaccounted assembly owner");
        var t=owner(u);
        var base=t.getExtendedTypes(0);
        boolean custom=bound(u,base.getNameWithScope(),RECIPE+"CustomRecipe");
        require(t.isPublic() && !t.isAbstract() && !t.isInterface() && t.getImplementedTypes().isEmpty() &&
            t.getTypeParameters().isEmpty() && base.getTypeArguments().isEmpty(), "unsupported assembly inheritance");
        if (custom) require(hasCategoryFlow, "unproven CustomRecipe constructor");
        var owners=new HashSet<>(Set.of("Recipe", "RecipeInput", "CraftingRecipe", "CustomRecipe",
            "CraftingInput", "RecipeWrapper", "HolderLookup"));
        owners.add(t.getNameAsString());
        if (!custom) wrapperBase(u,base,project.values(),owners);
        var ms=t.getMethodsByName("assemble");
        require(ms.size()==2,"ambiguous overload set");
        var one=only(ms.stream().filter(m->m.getParameters().size()==1).toList(),"missing modern callback");
        var two=only(ms.stream().filter(m->m.getParameters().size()==2).toList(),"missing legacy callback");
        String input=custom?RECIPE+"CraftingInput":WRAPPER;
        require(signature(u,one,input) && signature(u,two,input) && provider(u,two.getParameter(1)) &&
            one.getModifiers().stream().allMatch(m->m.getKeyword()==com.github.javaparser.ast.Modifier.Keyword.PUBLIC) &&
            two.getModifiers().stream().allMatch(m->m.getKeyword()==com.github.javaparser.ast.Modifier.Keyword.PUBLIC),
            "unbound native input or registry lookup");
        if (custom) {
            require(!hasOverride(two) && forwards(two) &&
                one.findAll(MethodCallExpr.class).stream().noneMatch(c->c.getNameAsString().equals("assemble")) &&
                one.findAll(MethodReferenceExpr.class).stream().noneMatch(r->r.getIdentifier().equals("assemble")),
                "old overload must delegate only the same input");
        } else {
            require(hasOverride(two) && sameResult(u,t,one,two),
                "the two assembly bodies must return the same native result");
        }
        checkProject(t,file,project,owners);
        var marker=only(one.getAnnotations().stream().filter(a->a.getNameAsString().equals("Override")).toList(),
            "expected a simple Override marker");
        int from=offset(starts,marker),to=offset(starts,two);
        require(marker.isMarkerAnnotationExpr() && source.startsWith("@Override",from) &&
            offset(starts,marker.getEnd().orElseThrow())==from+8 && to!=from, "noncanonical Override token");
        // Consume only a stand-alone marker line or the marker token. Keep mixed
        // line endings, comments, other annotations and both method bodies intact.
        int line=starts.get(marker.getBegin().orElseThrow().line-1);
        int end=from+9;
        while (end<source.length() && (source.charAt(end)==' ' || source.charAt(end)=='\t')) end++;
        boolean alone=source.substring(line,from).isBlank() && end<source.length() &&
            (source.charAt(end)=='\r' || source.charAt(end)=='\n');
        if (alone) end+=source.startsWith("\r\n",end)?2:1;
        else if (from>0 && !Character.isWhitespace(source.charAt(from-1))) end=from+9;
        var remove=alone ? new Edit(line,source.substring(line,end),"") :
            new Edit(from,source.substring(from,end),"");
        return custom ? List.of(remove,new Edit(to,"","@Override ")) : List.of(remove);
    }

    private static boolean forwards(MethodDeclaration m) {
        var body=m.getBody().orElseThrow();
        return body.getStatements().size()==1 && body.getStatement(0) instanceof ReturnStmt r &&
            r.getExpression().orElse(null) instanceof MethodCallExpr c && c.getScope().isEmpty() &&
            c.getTypeArguments().isEmpty() && c.getNameAsString().equals("assemble") &&
            c.getArguments().size()==1 && c.getArgument(0) instanceof NameExpr n &&
            n.getNameAsString().equals(m.getParameter(0).getNameAsString());
    }

    // The other form retains two identical bodies. Only direct ItemStack
    // fields, original copies, and first elements of NonNullList are covered.
    // Never infer equivalence by comparing arbitrary bodies or parameter names.
    private static boolean sameResult(CompilationUnit u,ClassOrInterfaceDeclaration owner,
                                      MethodDeclaration one, MethodDeclaration two) {
        var a=one.getBody().orElseThrow();
        var b=two.getBody().orElseThrow();
        if (!a.equals(b)) return false;
        for (var m : List.of(one,two)) {
            if (m.getParameters().stream().anyMatch(p->RESERVED.contains(p.getNameAsString()))) return false;
        }
        for (var field:owner.getFields()) {
            if (field.isStatic() || field.getVariables().size()!=1) continue;
            var value=field.getVariable(0);
            String expression="this."+value.getNameAsString();
            if (a.getStatements().size()==1 && a.getStatement(0) instanceof ReturnStmt result) {
                String formula=result.getExpression().map(Object::toString).orElse("");
                if (bound(u,value.getTypeAsString(),STACK) &&
                    (formula.equals(expression) || formula.equals(expression+".copy()"))) return true;
                if (list(u,value) && formula.equals(expression+".get(0).copy()")) return true;
            }
            if (list(u,value) && a.getStatements().size()==2 && a.getStatement(0) instanceof IfStmt test &&
                test.getElseStmt().isEmpty() && test.getCondition().toString().equals(expression+".size() > 0") &&
                test.getThenStmt() instanceof ReturnStmt first &&
                first.getExpression().map(Object::toString).orElse("").equals(expression+".get(0).copy()") &&
                a.getStatement(1) instanceof ReturnStmt last &&
                last.getExpression().map(Object::toString).orElse("").equals("ItemStack.EMPTY")) return true;
        }
        return false;
    }

    private static boolean list(CompilationUnit u,VariableDeclarator field) {
        return field.getTypeAsString().equals("NonNullList<ItemStack>") &&
            imported(u,CORE+"NonNullList") && imported(u,STACK);
    }

    // Resolve the class and interface by imports/qualified names in the
    // inspected source set; neither their package nor their simple name is fixed.
    private static void wrapperBase(CompilationUnit unit, ClassOrInterfaceType base,
                                    Collection<CompilationUnit> project, Set<String> owners) {
        var parent=resolve(unit,base,project);
        var t=owner(parent);
        require(t.isPublic() && !t.isInterface() && t.isAbstract() && t.getExtendedTypes().isEmpty() &&
            t.getTypeParameters().isEmpty() && t.getMethodsByName("assemble").isEmpty() &&
            t.getImplementedTypes().size()==2 && imported(parent,WRAPPER) && imported(parent,RECIPE+"Recipe") &&
            t.getImplementedTypes(0).asString().equals("Recipe<RecipeWrapper>"), "unproven Recipe<RecipeWrapper> base");
        var other=t.getImplementedTypes(1);
        require(other.getTypeArguments().isPresent() && other.getTypeArguments().get().size()==1 &&
            other.getTypeArguments().get().get(0).asString().equals("RecipeWrapper"), "unproven second interface");
        var api=resolve(parent,other,project);
        var iface=owner(api);
        owners.add(t.getNameAsString());
        owners.add(iface.getNameAsString());
        require(iface.isPublic() && iface.isInterface() && iface.getExtendedTypes().size()==1 &&
            iface.getTypeParameters().size()==1 && imported(api,RECIPE+"RecipeInput") && imported(api,RECIPE+"Recipe"),
            "expected a project Recipe interface");
        var x=iface.getTypeParameters().get(0);
        String type=x.getNameAsString();
        require(x.getTypeBound().size()==1 && x.getTypeBound().get(0).asString().equals("RecipeInput") &&
            iface.getExtendedTypes(0).asString().equals("Recipe<"+type+">"), "unproven recipe parameter");
        var sig=only(iface.getMethodsByName("assemble"),"ambiguous recipe contract");
        require(sig.getBody().isEmpty() && !sig.isStatic() && !sig.isPrivate() && sig.getTypeParameters().isEmpty() &&
            sig.getParameters().size()==2 && !sig.getParameter(0).isVarArgs() && sig.getParameter(0).getTypeAsString().equals(type) &&
            provider(api,sig.getParameter(1)) && bound(api,sig.getTypeAsString(),STACK), "interface does not own the two-argument contract");
    }

    private static CompilationUnit resolve(CompilationUnit u,ClassOrInterfaceType type,Collection<CompilationUnit> project) {
        String name=type.getNameAsString();
        var imports=u.getImports().stream().filter(i->i.getName().getIdentifier().equals(name)).toList();
        String fq=type.getNameWithScope();
        if (type.getScope().isEmpty()) {
            fq=imports.isEmpty()?pkg(u)+"."+name:only(imports,"ambiguous import").getNameAsString();
        }
        String target=fq;
        var matches=project.stream().filter(c->(pkg(c)+"."+name).equals(target) &&
            c.getTypes().stream().anyMatch(t->t.getNameAsString().equals(name))).toList();
        return only(matches,"unresolved recipe ancestor");
    }

    private static ClassOrInterfaceDeclaration owner(CompilationUnit u) {
        require(u.getTypes().size()==1 && u.getType(0) instanceof ClassOrInterfaceDeclaration &&
            u.getType(0).getAnnotations().isEmpty() &&
            u.findAll(TypeDeclaration.class).size()==1 && !pkg(u).isEmpty() &&
            u.getImports().stream().noneMatch(i -> i.isStatic() || i.isAsterisk() ||
                i.getName().getIdentifier().equals("Override") && !i.getNameAsString().equals("java.lang.Override")) &&
            u.findAll(TypeParameter.class).stream().noneMatch(t->RESERVED.contains(t.getNameAsString())) &&
            u.findAll(SimpleName.class).stream().noneMatch(n->RESERVED.contains(n.asString()) &&
                (n.getParentNode().orElse(null) instanceof VariableDeclarator ||
                 n.getParentNode().orElse(null) instanceof Parameter ||
                 n.getParentNode().orElse(null) instanceof TypePatternExpr ||
                 n.getParentNode().orElse(null) instanceof TypeDeclaration<?>)), "shadowed native or unbound recipe owner");
        return u.getType(0).asClassOrInterfaceDeclaration();
    }

    private static boolean unrelatedTarget(Expression x, Set<String> owners) {
        if (x instanceof ArrayInitializerExpr array) {
            return array.getValues().stream().allMatch(e -> unrelatedTarget(e,owners));
        }
        if (x instanceof ClassExpr cls && cls.getType() instanceof ClassOrInterfaceType type) {
            return !owners.contains(type.getNameAsString());
        }
        if (x instanceof StringLiteralExpr s) {
            String n=s.asString().replace('/','.');
            return SourceVersion.isName(n) &&
                !owners.contains(n.substring(n.lastIndexOf('.')+1));
        }
        return false;
    }

    private static boolean targetsOutsideRecipe(AnnotationExpr a, Set<String> owners) {
        if (a instanceof SingleMemberAnnotationExpr one) return unrelatedTarget(one.getMemberValue(),owners);
        if (!(a instanceof NormalAnnotationExpr normal)) return false;
        var targets=normal.getPairs().stream().filter(p->Set.of("value","targets").contains(p.getNameAsString())).toList();
        return !targets.isEmpty() && targets.stream().allMatch(p->unrelatedTarget(p.getValue(),owners));
    }

    private static void checkProject(ClassOrInterfaceDeclaration t,Path path,Map<Path,CompilationUnit> project,
                                     Set<String> owners) {
        String name=t.getNameAsString();
        for (var entry:project.entrySet()) {
            var u=entry.getValue();
            String raw=u.getTokenRange().orElseThrow().toString();
            require(!pkg(u).matches("(net\\.minecraft|net\\.neoforged|java|javax\\.annotation)(\\..*)?") &&
                !raw.contains("\\u") && raw.codePoints().noneMatch(Character::isIdentifierIgnorable) &&
                u.getTypes().stream().noneMatch(d->d.getNameAsString().equals("Override") ||
                    d.getNameAsString().equals(name) && !path.equals(entry.getKey())), "potential native owner or duplicate type");
            // Explicitly targeted weaving or an extra observable forwarding frame
            // is not covered by a local dispatch proof. Do not reject unrelated
            // Mixin class literals or reflection in unrelated client helpers.
            if (raw.contains("Mixin")) require(u.findAll(AnnotationExpr.class).stream()
                .filter(a->a.getName().getIdentifier().equals("Mixin")).allMatch(a->targetsOutsideRecipe(a,owners)),
                "assembly target may be woven by a project Mixin");
            if (raw.contains("StackWalker") || FRAME_READS.stream().anyMatch(raw::contains)) {
                require(u.findAll(SimpleName.class).stream().noneMatch(n->n.asString().equals("StackWalker")) &&
                    u.findAll(MethodCallExpr.class).stream().noneMatch(c->FRAME_READS.contains(c.getNameAsString())) &&
                    u.findAll(MethodReferenceExpr.class).stream().noneMatch(r->FRAME_READS.contains(r.getIdentifier())) &&
                    u.getImports().stream().noneMatch(i->i.getNameAsString().startsWith("java.lang.StackWalker")),
                    "stack inspection in project code");
            }
            if ((owners.stream().anyMatch(raw::contains) || raw.contains("assemble")) &&
                LOOKUPS.stream().anyMatch(raw::contains)) {
                require(u.findAll(MethodCallExpr.class).stream().noneMatch(c->LOOKUPS.contains(c.getNameAsString())) &&
                    u.findAll(MethodReferenceExpr.class).stream().noneMatch(r->LOOKUPS.contains(r.getIdentifier())),
                    "reflection in recipe code");
            }
            if (raw.contains(name)) require(
                u.findAll(ClassOrInterfaceDeclaration.class).stream().noneMatch(d->d.getExtendedTypes().stream()
                    .anyMatch(b->b.getNameAsString().equals(name))) &&
                u.findAll(ObjectCreationExpr.class).stream().noneMatch(c->c.getAnonymousClassBody().isPresent() &&
                    c.getType().getNameAsString().equals(name)), "a project subtype can override either overload");
            if (raw.contains("assemble")) require(u.findAll(MethodReferenceExpr.class).stream()
                .noneMatch(r->r.getIdentifier().equals("assemble")) &&
                u.findAll(LiteralStringValueExpr.class).stream().noneMatch(s->s.getValue().contains("assemble") && !diagnostic(s)),
                "unresolved assembly reference");
        }
    }

    // The literal may be part of a thrown diagnostic, not a reflective selector.
    // Reject any other string-based reference, including dynamic signature descriptors.
    private static boolean diagnostic(LiteralStringValueExpr s) {
        if (!(s instanceof StringLiteralExpr lit) || !lit.asString().contains(" ")) return false;
        Node n=s;
        while (n.getParentNode().orElse(null) instanceof BinaryExpr add &&
            add.getOperator()==BinaryExpr.Operator.PLUS) n=add;
        return n.getParentNode().orElse(null) instanceof ObjectCreationExpr call &&
            call.getType().asString().equals("IllegalStateException") && call.getArguments().size()==1 &&
            call.getArgument(0)==n && call.getAnonymousClassBody().isEmpty() &&
            call.getParentNode().orElse(null) instanceof ThrowStmt;
    }

    private static boolean signature(CompilationUnit unit, MethodDeclaration method, String input) {
        return method.isPublic() && method.getBody().isPresent() && method.getThrownExceptions().isEmpty() &&
            method.getTypeParameters().isEmpty() && method.getReceiverParameter().isEmpty() &&
            method.getParameters().stream().allMatch(p->!p.isVarArgs() && p.getAnnotations().stream()
                .allMatch(a->a.isMarkerAnnotationExpr() && a.getNameAsString().equals("Nonnull") &&
                    imported(unit,"javax.annotation.Nonnull"))) &&
            method.getAnnotations().stream().allMatch(a->a.isMarkerAnnotationExpr() &&
                (a.getNameAsString().equals("Override") || a.getNameAsString().equals("Nonnull") &&
                    imported(unit,"javax.annotation.Nonnull"))) &&
            method.getAnnotations().stream().filter(a->a.getNameAsString().equals("Override")).count()<=1 &&
            bound(unit,method.getTypeAsString(),STACK) && bound(unit,method.getParameter(0).getTypeAsString(),input);
    }
    private static boolean hasOverride(MethodDeclaration m) {
        return m.getAnnotations().stream().anyMatch(a->a.getName().getIdentifier().equals("Override"));
    }
    private static boolean provider(CompilationUnit u, Parameter p) {
        return !p.isVarArgs() && (bound(u,p.getTypeAsString(),CORE+"HolderLookup.Provider") ||
            p.getTypeAsString().equals("HolderLookup.Provider") && imported(u,CORE+"HolderLookup"));
    }
    private static boolean bound(CompilationUnit u,String spelling,String expected) {
        return spelling.equals(expected) || spelling.equals(expected.substring(expected.lastIndexOf('.')+1)) && imported(u,expected);
    }
    private static boolean imported(CompilationUnit u,String name) {
        return u.getImports().stream().filter(i->!i.isStatic() && !i.isAsterisk() &&
            i.getName().getIdentifier().equals(name.substring(name.lastIndexOf('.')+1)))
            .map(i->i.getNameAsString()).toList().equals(List.of(name));
    }
    private static String pkg(CompilationUnit u) {return u.getPackageDeclaration().map(p->p.getNameAsString()).orElse("");}
    private static int offset(List<Integer> lines, Node n) {return offset(lines,n.getBegin().orElseThrow());}
    private static int offset(List<Integer> lines,com.github.javaparser.Position p) {return lines.get(p.line-1)+p.column-1;}
    private static <T> T only(List<T> values,String reason) {require(values.size()==1,reason);return values.get(0);}
    private static void require(boolean ok,String reason) {
        if(!ok)throw new IllegalArgumentException("Recipe assembly: "+reason);
    }
}
