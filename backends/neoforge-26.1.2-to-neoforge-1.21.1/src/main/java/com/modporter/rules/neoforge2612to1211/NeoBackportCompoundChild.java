package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.TypeParameter;
import java.util.*;

/** Backport the ordinary native compound read only; a ListTag index is a different API. */
final class NeoBackportCompoundChild {
    private static final String COMPOUND = "net.minecraft.nbt.CompoundTag";
    private static final String LIST = "net.minecraft.nbt.ListTag";
    private static final String CUSTOM = "net.minecraft.world.item.component.CustomData";
    private static final String STACK = "net.minecraft.world.item.ItemStack";
    private static final String COMPONENTS = "net.minecraft.core.component.DataComponents";
    private static final String JAVA_STRING = "java.lang.String";
    private static final String FROM = "getCompoundOrEmpty";
    private static final String TO = "getCompound";
    private static final Set<String> TYPES = Set.of(COMPOUND, LIST, CUSTOM, STACK, COMPONENTS);
    private static final Set<String> SHADOW = Set.of("net", "java", "CompoundTag", "ListTag", "CustomData", "ItemStack", "DataComponents");
    private NeoBackportCompoundChild() {}

    static List<NeoBackportCompoundString.Edit> edits(String source, CompilationUnit unit) {
        return edits(source, unit, false);
    }

    static List<NeoBackportCompoundString.Edit> edits(String source, CompilationUnit unit, boolean resolved) {
        var calls = unit.findAll(MethodCallExpr.class).stream().filter(c -> c.getNameAsString().equals(FROM)).toList();
        var refs = unit.findAll(MethodReferenceExpr.class).stream().filter(c -> c.getIdentifier().equals(FROM)).toList();
        if (calls.isEmpty() && refs.isEmpty()) return List.of();
        var starts = new ArrayList<Integer>();
        starts.add(0);
        for (int i=0; i<source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\n' || c == '\r' && (i+1 == source.length() || source.charAt(i+1) != '\n')) starts.add(i+1);
        }
        if (resolved) {
            var resolvedOut = new ArrayList<NeoBackportCompoundString.Edit>();
            for (var call : calls) {
                String owner;
                int paramCount;
                String param0;
                try {
                    var sym = call.resolve();
                    owner = sym.declaringType().getQualifiedName();
                    paramCount = sym.getNumberOfParams();
                    param0 = paramCount == 1 ? sym.getParam(0).getType().describe() : "";
                } catch (RuntimeException ex) {
                    owner = call.getScope().map(sc -> {
                        try {
                            var rt = sc.calculateResolvedType();
                            return rt.isReferenceType() ? rt.asReferenceType().getQualifiedName() : null;
                        } catch (RuntimeException ignored) {
                            return null;
                        }
                    }).orElse(null);
                    paramCount = call.getArguments().size();
                    param0 = paramCount == 1 ? call.getArgument(0).calculateResolvedType().describe() : "";
                }
                if (LIST.equals(owner)) continue; // Handled by NeoBackportListTag
                if (owner != null && !COMPOUND.equals(owner)) continue;
                require(COMPOUND.equals(owner) && paramCount == 1 && JAVA_STRING.equals(param0) && call.getTypeArguments().isEmpty() && call.getArguments().size() == 1,
                    "Compound child receiver is not a proven native CompoundTag");
                require(refs.isEmpty(), "Compound child reference requires resolved owner and function type");
                var range = call.getName().getRange().orElseThrow();
                int start = starts.get(range.begin.line-1)+range.begin.column-1;
                int end = starts.get(range.end.line-1)+range.end.column;
                require(start>=0 && end <= source.length() && source.substring(start,end).equals(FROM),
                    "Compound child token does not match source");
                resolvedOut.add(new NeoBackportCompoundString.Edit(start,FROM,TO));
            }
            return List.copyOf(resolvedOut);
        }
        var imports = new HashMap<String, String>();
        for (var imp : unit.getImports()) {
            if (!imp.isAsterisk() && !imp.isStatic()) {
                var name = imp.getNameAsString();
                var prior = imports.put(imp.getName().getIdentifier(), name);
                require(prior == null || prior.equals(name), "Duplicate simple type imports");
            }
        }
        boolean possibleNative = imports.containsValue(COMPOUND) || imports.containsValue(LIST) || imports.containsValue(CUSTOM) ||
            unit.getImports().stream().anyMatch(i -> i.isAsterisk() &&
                Set.of("net.minecraft.nbt", "net.minecraft.world.item.component").contains(i.getNameAsString())) ||
            unit.findAll(ClassOrInterfaceType.class).stream().anyMatch(t -> Set.of(COMPOUND,LIST,CUSTOM).contains(t.getNameWithScope())) ||
            unit.findAll(FieldAccessExpr.class).stream().anyMatch(e -> e.toString().equals(CUSTOM));
        if (!possibleNative) return List.of();
        require(refs.isEmpty(), "Compound child reference requires resolved owner and function type");
        require(unit.getImports().stream().noneMatch(i -> i.isAsterisk() || i.isStatic()),
            "Compound child wildcard/static imports need resolved ownership");
        require(unit.getPackageDeclaration().map(p -> !Set.of("net","net.minecraft").contains(p.getNameAsString()) &&
            !p.getNameAsString().startsWith("net.minecraft.")).orElse(true), "Compound child native package shadow");
        require(unit.findAll(SimpleName.class).stream().noneMatch(n -> SHADOW.contains(n.asString()) &&
            n.getParentNode().map(p -> p instanceof VariableDeclarator || p instanceof Parameter ||
                p instanceof TypeDeclaration<?> || p instanceof TypeParameter || p instanceof EnumConstantDeclaration).orElse(false)),
            "Compound child native owner is shadowed");
        var out = new ArrayList<NeoBackportCompoundString.Edit>();
        for (var call : calls) {
            var receiver = call.getScope().orElseThrow(() -> new IllegalArgumentException("Undeclared compound child receiver"));
            var callable = ancestor(call, CallableDeclaration.class);
            require(callable != null, "No bounded compound child callable");
            require(callable.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration,
                "Compound child enclosing type needs resolved inheritance");
            var enclosing = (ClassOrInterfaceDeclaration) callable.getParentNode().orElseThrow();
            require(enclosing.getParentNode().orElse(null) == unit && !enclosing.isInterface() &&
                enclosing.getExtendedTypes().isEmpty() && enclosing.getImplementedTypes().isEmpty(),
                "Compound child enclosing type needs resolved inheritance");
            LambdaExpr lambda = null;
            for (Node at=call; at!=callable; at=at.getParentNode().orElseThrow()) {
                require(!(at instanceof TypeDeclaration<?>) &&
                    !(at instanceof ObjectCreationExpr x && x.getAnonymousClassBody().isPresent()),
                    "Nested compound child receiver needs resolved ownership");
                if (at instanceof LambdaExpr l) {
                    require(lambda == null, "Nested compound child callback needs resolved ownership");
                    lambda = l;
                }
            }
            String owner = exactReceiver(receiver, call, callable, imports);
            var receiverDecl = declaredType(receiver,call,callable);
            if (isLocallyDeclaredForeign(call,receiverDecl,imports,unit)) continue;
            if (LIST.equals(owner)) continue; // Handled by NeoBackportListTag
            if (lambda != null) {
                require(isNativeUpdate(lambda, callable, imports), "Compound child callback is not native CustomData.update");
                if (receiver.isNameExpr() && lambda.getParameter(0).getNameAsString().equals(receiver.asNameExpr().getNameAsString()))
                    owner = COMPOUND;
            }
            require(COMPOUND.equals(owner), "Compound child receiver is not a proven native CompoundTag");
            require(call.getTypeArguments().isEmpty() && call.getArguments().size()==1 &&
                isProvenString(call.getArgument(0),call,callable,enclosing,imports,unit),
                "Only a proven String argument to native CompoundTag.getCompoundOrEmpty can move");
            var range=call.getName().getRange().orElseThrow();
            int start=starts.get(range.begin.line-1)+range.begin.column-1;
            int end=starts.get(range.end.line-1)+range.end.column;
            require(start>=0 && end <= source.length() && source.substring(start,end).equals(FROM),
                "Compound child token does not match source");
            out.add(new NeoBackportCompoundString.Edit(start,FROM,TO));
        }
        return List.copyOf(out);
    }

    private static String exactReceiver(Expression e, Node use, CallableDeclaration<?> callable, Map<String,String> imports) {
        if (e.isMethodCallExpr() && isCopy(e.asMethodCallExpr(),use,callable,imports)) return COMPOUND;
        if (!e.isNameExpr()) return "";
        var owner = declared(e,use,callable,imports);
        if (LIST.equals(owner)) return LIST;
        if (!COMPOUND.equals(owner)) return "";
        var name=e.asNameExpr().getNameAsString();
        var vars=callable.findAll(VariableDeclarator.class).stream().filter(v -> v.getNameAsString().equals(name)).toList();
        if (vars.size()!=1 || vars.get(0).getInitializer().isEmpty() ||
            callable.findAll(AssignExpr.class).stream().anyMatch(a -> a.getTarget().isNameExpr() &&
                a.getTarget().asNameExpr().getNameAsString().equals(name))) return "";
        var init=vars.get(0).getInitializer().get();
        if (init.isMethodCallExpr() && isCopy(init.asMethodCallExpr(),init,callable,imports)) return COMPOUND;
        if (init.isObjectCreationExpr()) {
            var ctor=init.asObjectCreationExpr();
            if (COMPOUND.equals(nativeType(ctor.getType(),imports)) && ctor.getArguments().isEmpty() &&
                ctor.getAnonymousClassBody().isEmpty() && ctor.getScope().isEmpty() && ctor.getTypeArguments().isEmpty())
                return COMPOUND;
        }
        return "";
    }

    private static boolean isCopy(MethodCallExpr copy, Node use, CallableDeclaration<?> callable, Map<String,String> imports) {
        if (!signature(copy,"copyTag",0) || copy.getScope().isEmpty() || !copy.getScope().get().isMethodCallExpr()) return false;
        var read=copy.getScope().get().asMethodCallExpr();
        return signature(read,"getOrDefault",2) && read.getScope().isPresent() &&
            STACK.equals(declared(read.getScope().get(), use, callable, imports)) &&
            staticField(read.getArgument(0),COMPONENTS,"CUSTOM_DATA",imports) &&
            staticField(read.getArgument(1),CUSTOM,"EMPTY",imports);
    }

    private static boolean isNativeUpdate(LambdaExpr lambda, CallableDeclaration<?> callable, Map<String,String> imports) {
        if (!(lambda.getParentNode().orElse(null) instanceof MethodCallExpr update) ||
            !signature(update,"update",3) || update.getArgument(2)!=lambda || update.getScope().isEmpty() ||
            !staticOwner(update.getScope().get(), CUSTOM, imports) ||
            !staticField(update.getArgument(0),COMPONENTS,"CUSTOM_DATA",imports) ||
            !STACK.equals(declared(update.getArgument(1),update,callable,imports)) ||
            lambda.getParameters().size()!=1 || lambda.getParameter(0).isVarArgs()) return false;
        var type=lambda.getParameter(0).getType();
        if (!type.isUnknownType() && !COMPOUND.equals(nativeType(type,imports))) return false;
        var name=lambda.getParameter(0).getNameAsString();
        return callable.findAll(Parameter.class).stream().filter(p -> p.getNameAsString().equals(name)).count()==1 &&
            callable.findAll(VariableDeclarator.class).stream().noneMatch(v -> v.getNameAsString().equals(name)) &&
            callable.findAll(AssignExpr.class).stream().noneMatch(a -> a.getTarget().isNameExpr() &&
                a.getTarget().asNameExpr().getNameAsString().equals(name));
    }

    private static String declared(Expression e, Node use, CallableDeclaration<?> callable, Map<String,String> imports) {
        return nativeType(declaredType(e,use,callable),imports);
    }

    private static Type declaredType(Expression e, Node use, CallableDeclaration<?> callable) {
        if (!e.isNameExpr()) return null;
        var name=e.asNameExpr().getNameAsString();
        var ps=callable.findAll(Parameter.class).stream().filter(p -> p.getNameAsString().equals(name)).toList();
        var vs=callable.findAll(VariableDeclarator.class).stream().filter(v -> v.getNameAsString().equals(name)).toList();
        if (ps.size()==1 && vs.isEmpty() && ps.get(0).getParentNode().orElse(null)==callable && !ps.get(0).isVarArgs())
            return ps.get(0).getType();
        if (!ps.isEmpty() || vs.size()!=1) return null;
        var decl=vs.get(0);
        if (!(decl.getParentNode().orElse(null) instanceof VariableDeclarationExpr expression) ||
            !(expression.getParentNode().orElse(null) instanceof com.github.javaparser.ast.stmt.ExpressionStmt statement) ||
            !(statement.getParentNode().orElse(null) instanceof BlockStmt scope)) return null;
        Node child=use;
        while (child.getParentNode().isPresent() && child.getParentNode().get()!=scope)
            child=child.getParentNode().get();
        if (child.getParentNode().orElse(null)!=scope) return null;
        for (var next : scope.getStatements()) {
            if (next==statement) return next!=child ? decl.getType() : null;
            if (next==child) return null;
        }
        return null;
    }

    private static boolean isProvenString(Expression e, Node use, CallableDeclaration<?> callable,
                                          ClassOrInterfaceDeclaration owner,Map<String,String> imports,CompilationUnit unit) {
        if (e.isStringLiteralExpr() || e.isTextBlockLiteralExpr()) return true;
        if (!e.isNameExpr()) return false;
        var name=e.asNameExpr().getNameAsString();
        Type type=declaredType(e,use,callable);
        if (type!=null) {
            // On the proven native receiver the 26.1.2 method only accepts java.lang.String.
            // For a valid source call an unshadowed String parameter/local is therefore the same key type.
            return isJavaString(type,imports,unit);
        }
        if (callable.findAll(VariableDeclarator.class).stream().anyMatch(v -> v.getNameAsString().equals(name)) ||
            callable.findAll(Parameter.class).stream().anyMatch(p -> p.getNameAsString().equals(name))) return false;
        var exact=owner.getFields().stream().filter(f -> f.isPrivate() && f.isStatic() && f.isFinal())
            .flatMap(f -> f.getVariables().stream()).filter(v -> v.getNameAsString().equals(name)).toList();
        return exact.size()==1 && isJavaString(exact.get(0).getType(),imports,unit) &&
            exact.get(0).getInitializer().filter(Expression::isStringLiteralExpr).isPresent();
    }

    private static boolean isJavaString(Type type,Map<String,String> imports,CompilationUnit unit) {
        if (!type.isClassOrInterfaceType() || type.asClassOrInterfaceType().getTypeArguments().isPresent()) return false;
        String name=type.asClassOrInterfaceType().getNameWithScope();
        if (name.equals(JAVA_STRING)) return true;
        if (!name.equals("String")) return false;
        return JAVA_STRING.equals(imports.getOrDefault("String",JAVA_STRING)) &&
            unit.findAll(TypeDeclaration.class).stream().noneMatch(x -> x.getNameAsString().equals("String")) &&
            unit.findAll(TypeParameter.class).stream().noneMatch(x -> x.getNameAsString().equals("String"));
    }

    private static boolean isLocallyDeclaredForeign(MethodCallExpr call,Type type,Map<String,String> imports,CompilationUnit unit) {
        if (type==null || !type.isClassOrInterfaceType() || type.asClassOrInterfaceType().getTypeArguments().isPresent()) return false;
        var name=type.asClassOrInterfaceType().getNameWithScope();
        var pkg=unit.getPackageDeclaration().map(p -> p.getNameAsString()+".").orElse("");
        var local=unit.getTypes().stream().filter(x -> x instanceof ClassOrInterfaceDeclaration t &&
            (name.equals(t.getNameAsString()) && !imports.containsKey(name) ||
                !pkg.isEmpty() && name.equals(pkg+t.getNameAsString())))
            .map(x -> (ClassOrInterfaceDeclaration)x).toList();
        if (local.size()!=1 || local.get(0).isInterface() || !local.get(0).getExtendedTypes().isEmpty() ||
            !local.get(0).getImplementedTypes().isEmpty()) return false;
        var target=local.get(0);
        if (unit.findAll(TypeDeclaration.class).stream().anyMatch(x -> x!=target && x.getNameAsString().equals(target.getNameAsString())) ||
            unit.findAll(TypeParameter.class).stream().anyMatch(x -> x.getNameAsString().equals(target.getNameAsString()))) return false;
        return target.getMethodsByName(FROM).stream().filter(m -> m.getParameters().size()==call.getArguments().size() &&
            m.getParameters().stream().noneMatch(Parameter::isVarArgs) && m.getTypeParameters().isEmpty()).count()==1;
    }

    // Keep the return type a string: a local can be inside a differently named, but lexically nested block.
    private static String nativeType(Type t, Map<String,String> imports) {
        if (t==null || !t.isClassOrInterfaceType() || t.asClassOrInterfaceType().getTypeArguments().isPresent()) return "";
        var name=t.asClassOrInterfaceType().getNameWithScope();
        if (!name.contains(".")) name=imports.getOrDefault(name,"");
        return TYPES.contains(name) ? name : "";
    }

    private static boolean staticOwner(Expression e, String owner, Map<String,String> imports) {
        return e.isFieldAccessExpr() && e.toString().equals(owner) ||
            e.isNameExpr() && owner.equals(imports.get(e.asNameExpr().getNameAsString()));
    }

    private static boolean staticField(Expression e,String owner,String field,Map<String,String> imports) {
        return e.isFieldAccessExpr() && e.asFieldAccessExpr().getNameAsString().equals(field) &&
            staticOwner(e.asFieldAccessExpr().getScope(),owner,imports);
    }

    private static boolean signature(MethodCallExpr e,String name,int args) {
        return e.getNameAsString().equals(name) && e.getArguments().size()==args && e.getTypeArguments().isEmpty();
    }

    private static <T extends Node> T ancestor(Node n, Class<T> type) {
        for (var p=n.getParentNode(); p.isPresent(); p=p.get().getParentNode())
            if (type.isInstance(p.get())) return type.cast(p.get());
        return null;
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalArgumentException(reason);
    }
}
