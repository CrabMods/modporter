package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.type.TypeParameter;
import java.util.*;

/** A bounded local input query; does not convert handlers, callbacks, key bindings, or transmission. */
final class NeoBackportLocalKeyQueries {
    private static final String IN = "com.mojang.blaze3d.platform.InputConstants";
    private static final String MC = "net.minecraft.client.Minecraft";
    private static final String KEY = "net.minecraft.client.input.KeyEvent";
    private static final Set<String> NAMES = Set.of("isKeyDown","getKey");
    private NeoBackportLocalKeyQueries() {}

    record Edit(int offset, String before, String after) {}
    private record Span(int start,int end) {}

    static List<Edit> edits(String source,CompilationUnit unit) {
        var out=new TreeMap<Integer,Edit>();
        var starts=new ArrayList<Integer>(); starts.add(0);
        for(int i=0;i<source.length();i++) {
            char c=source.charAt(i);
            if(c=='\n' || c=='\r' && (i+1==source.length() || source.charAt(i+1)!='\n')) starts.add(i+1);
        }
        require(unit.getImports().stream().noneMatch(i -> i.isStatic() &&
            (i.getNameAsString().equals(IN+".getKey") || i.getNameAsString().equals(IN+".isKeyDown") ||
             i.isAsterisk() && i.getNameAsString().equals(IN))), "Static native key imports need independent binding");
        for (var ref:unit.findAll(MethodReferenceExpr.class))
            if (NAMES.contains(ref.getIdentifier()) && bound(unit,ref.getScope().toString(),IN))
                throw new IllegalArgumentException("Native local key method reference needs target functional signature");
        for(var call:unit.findAll(MethodCallExpr.class)) {
            if(!NAMES.contains(call.getNameAsString()) ||
                !call.getScope().map(x->bound(unit,x.toString(),IN)).orElse(false)) continue;
            require(call.getTypeArguments().isEmpty(),"Unexpected generic native local key lookup");
            require(unit.getImports().stream().noneMatch(i->i.isAsterisk() || i.isStatic() ||
                Set.of("com","net","InputConstants","Minecraft","KeyEvent").contains(i.getName().getIdentifier()) &&
                !Set.of(IN,MC,KEY).contains(i.getNameAsString())),"Ambiguous native key adapter import");
            require(unit.getPackageDeclaration().map(p-> !Set.of("com","net","net.minecraft","com.mojang")
                .contains(p.getNameAsString()) && !p.getNameAsString().startsWith("net.minecraft.") &&
                !p.getNameAsString().startsWith("com.mojang.")).orElse(true),"Native key package not isolated");
            require(unit.findAll(SimpleName.class).stream().noneMatch(n->
                Set.of("com","net","InputConstants","Minecraft","KeyEvent").contains(n.asString()) &&
                n.getParentNode().map(p->p instanceof VariableDeclarator || p instanceof Parameter ||
                    p instanceof TypeDeclaration<?> || p instanceof EnumConstantDeclaration ||
                    p instanceof TypeParameter).orElse(false)),"Native key lookup owner shadowed");
            if(call.getNameAsString().equals("isKeyDown")) {
                require(call.getArguments().size()==2,"Unsupported native isKeyDown overload");
                var first=call.getArgument(0);
                var window=windowCall(unit,first);
                if(window==null) {
                    var already=zero(first,"getWindow");
                    require(already!=null && already.getScope().filter(x->windowCall(unit,x)!=null).isPresent(),
                        "Native isKeyDown requires the proven vanilla window-producing expression");
                    continue;
                }
                // Append only the exact original 1.21.1 native handle accessor; do not duplicate a receiver or key expression.
                var span=span(starts,first);
                require(span.end<=source.length() && source.charAt(span.end-1)==')',"Window expression source position drift");
                // Use one kept character as the edit anchor; the canonical transaction checks its original bytes.
                out.put(span.end-1,new Edit(span.end-1,")",").getWindow()"));
            } else {
                if (call.getArguments().size()==2) continue;
                require(call.getArguments().size()==1 && call.getArgument(0).isObjectCreationExpr(),
                    "Native getKey requires the original ordinary KeyEvent bundle");
                var e=call.getArgument(0).asObjectCreationExpr();
                require(e.getType().getNameWithScope().equals(KEY) && e.getScope().isEmpty() &&
                    e.getTypeArguments().isEmpty() && e.getType().getTypeArguments().isEmpty() &&
                    e.getAnonymousClassBody().isEmpty() && e.getArguments().size()==3,
                    "Key lookup needs a fully qualified native KeyEvent without shared import ownership");
                require(e.getArgument(2).isIntegerLiteralExpr() && e.getArgument(2).toString().equals("0"),
                    "Non-neutral modifiers need their own original event semantics");
                var all=span(starts,e);
                var a=span(starts,e.getArgument(0)); var b=span(starts,e.getArgument(1));
                require(all.start<a.start && a.end<b.start && b.end<all.end &&
                    source.substring(a.end,b.start).strip().equals(","),
                    "Native KeyEvent argument separator or trivia is not canonical");
                require(noComments(source.substring(all.start,a.start)) && noComments(source.substring(b.end,all.end)),
                    "Cannot discard native KeyEvent construction trivia");
                require(source.substring(all.start,a.start).stripLeading().startsWith("new "),
                    "KeyEvent source positions do not bind the constructor token");
                out.put(all.start,new Edit(all.start,source.substring(all.start,a.start),""));
                out.put(b.end,new Edit(b.end,source.substring(b.end,all.end),""));
            }
        }
        return List.copyOf(out.values());
    }

    /**
     * Exact inverse of the locally bound Screen three-scalar callback and its separate neutral
     * KeyMapping.matches bundle. No other GUI event, draw, key binding or packet call is touched.
     */
    static List<Edit> screenKeyEdits(String source, CompilationUnit unit) {
        final String screen = "net.minecraft.client.gui.screens.Screen";
        var out = new ArrayList<Edit>();
        var starts = new ArrayList<Integer>();
        starts.add(0);
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\n' || c == '\r' && (i + 1 == source.length() || source.charAt(i + 1) != '\n')) starts.add(i + 1);
        }
        for (var type : unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration.class)) {
            if (type.isInterface() || !type.isTopLevelType() || type.getExtendedTypes().size() != 1 ||
                !bound(unit, type.getExtendedTypes().get(0).getNameWithScope(), screen)) continue;
            for (var method : type.getMethodsByName("keyPressed")) {
                if (method.getParameters().size() != 1 ||
                    !bound(unit, method.getParameter(0).getTypeAsString(), KEY)) continue;
                var parameter = method.getParameter(0);
                require(method.isPublic() && !method.isStatic() &&
                    method.getAnnotations().size() == 1 &&
                    Set.of("Override", "java.lang.Override").contains(method.getAnnotations().get(0).getNameAsString()) &&
                    method.getAnnotations().get(0).isMarkerAnnotationExpr() && method.getTypeAsString().equals("boolean") &&
                    method.getTypeParameters().isEmpty() && method.getThrownExceptions().isEmpty() &&
                    type.getMethodsByName("keyPressed").size() == 1 &&
                    parameter.getTypeAsString().equals(KEY) && parameter.getAnnotations().isEmpty() &&
                    parameter.getModifiers().isEmpty() && !parameter.isVarArgs(),
                    "Noncanonical native screen key signature");
                require(unit.getImports().stream().noneMatch(i -> i.isAsterisk() || i.isStatic() ||
                    Set.of("Screen", "Minecraft", "KeyEvent", "Override", "net", "java").contains(i.getName().getIdentifier()) &&
                    !Set.of(screen, MC, KEY, "java.lang.Override").contains(i.getNameAsString())),
                    "Ambiguous native screen key import");
                require(unit.getPackageDeclaration().map(p -> !p.getNameAsString().equals("net") &&
                    !p.getNameAsString().startsWith("net.") && !p.getNameAsString().equals("java") &&
                    !p.getNameAsString().startsWith("java.")).orElse(false), "Native screen ownership is not isolated");
                require(unit.findAll(SimpleName.class).stream().noneMatch(n ->
                    Set.of("Screen", "Minecraft", "KeyEvent", "Override", "net", "java").contains(n.asString()) &&
                    n.getParentNode().map(p -> p instanceof VariableDeclarator || p instanceof Parameter ||
                        p instanceof TypeDeclaration<?> || p instanceof EnumConstantDeclaration ||
                        p instanceof TypeParameter).orElse(false)), "Native screen key type or value shadowed");
                var body = method.getBody().orElseThrow();
                require(body.getStatements().size() == 4, "Unsupported native screen key control flow");
                var names = new ArrayList<String>();
                String bundle = parameter.getNameAsString();
                var accessors = List.of("key", "scancode", "modifiers");
                for (int n = 0; n < accessors.size(); n++) {
                    var stmt = body.getStatement(n);
                    require(stmt.isExpressionStmt() && stmt.asExpressionStmt().getExpression().isVariableDeclarationExpr(),
                        "Native screen key accessor locals are missing");
                    var decl = stmt.asExpressionStmt().getExpression().asVariableDeclarationExpr();
                    require(decl.getVariables().size() == 1 && decl.getModifiers().isEmpty() && decl.getAnnotations().isEmpty(),
                        "Unexpected native screen key declaration");
                    var var = decl.getVariable(0);
                    String accessor = accessors.get(n);
                    var call = var.getInitializer().map(x -> zero(x, accessor)).orElse(null);
                    require(var.getTypeAsString().equals("int") && call != null &&
                        call.getScope().map(x -> local(x, bundle)).orElse(false), "Unproved native screen key or modifier order");
                    names.add(var.getNameAsString());
                }
                require(new HashSet<>(names).size() == 3 && !names.contains(bundle), "Native screen key locals overlap");
                var statement = body.getStatement(3);
                require(statement.isIfStmt(), "Native screen key decision is not conditional");
                var test = statement.asIfStmt();
                require(test.getCondition().isMethodCallExpr(), "Native screen key decision is not direct");
                var mapping = test.getCondition().asMethodCallExpr();
                require(mapping.getNameAsString().equals("matches") && mapping.getTypeArguments().isEmpty() &&
                    mapping.getArguments().size() == 1 && mapping.getArgument(0).isObjectCreationExpr(),
                    "Native screen key decision is not the neutral inventory lookup");
                var receiver = mapping.getScope().orElseThrow();
                require(receiver.isFieldAccessExpr() && receiver.asFieldAccessExpr().getNameAsString().equals("keyInventory"),
                    "Inventory mapping owner is not native");
                var options = receiver.asFieldAccessExpr().getScope();
                require(options.isFieldAccessExpr() && options.asFieldAccessExpr().getNameAsString().equals("options"),
                    "Inventory options owner is not native");
                var minecraft = zero(options.asFieldAccessExpr().getScope(), "getInstance");
                require(minecraft != null && minecraft.getScope().map(x -> bound(unit, x.toString(), MC)).orElse(false),
                    "Inventory key has an unproved Minecraft instance");
                var made = mapping.getArgument(0).asObjectCreationExpr();
                require(made.getType().getNameWithScope().equals(KEY) && made.getScope().isEmpty() &&
                    made.getTypeArguments().isEmpty() && made.getType().getTypeArguments().isEmpty() &&
                    made.getAnonymousClassBody().isEmpty() && made.getArguments().size() == 3 &&
                    local(made.getArgument(0), names.get(0)) && local(made.getArgument(1), names.get(1)) &&
                    made.getArgument(2).isIntegerLiteralExpr() && made.getArgument(2).toString().equals("0"),
                    "Inventory key query needs exactly the original key, scancode and neutral modifier");
                var hit = test.getThenStmt();
                var miss = test.getElseStmt().orElseThrow();
                require(hit.isBlockStmt() && hit.asBlockStmt().getStatements().size() == 2 &&
                    hit.asBlockStmt().getStatement(0).isExpressionStmt() &&
                    hit.asBlockStmt().getStatement(1).isReturnStmt() &&
                    hit.asBlockStmt().getStatement(1).asReturnStmt().getExpression()
                        .map(x -> x.isBooleanLiteralExpr() && x.asBooleanLiteralExpr().getValue()).orElse(false) &&
                    miss.isBlockStmt() && miss.asBlockStmt().getStatements().size() == 1 &&
                    miss.asBlockStmt().getStatement(0).isReturnStmt(),
                    "Unsupported native screen key result or delegation");
                var close = zero(hit.asBlockStmt().getStatement(0).asExpressionStmt().getExpression(), "onClose");
                var delegated = miss.asBlockStmt().getStatement(0).asReturnStmt().getExpression().orElseThrow();
                require(close != null && close.getScope().map(x -> x.isThisExpr() &&
                    x.asThisExpr().getTypeName().isEmpty()).orElse(false) &&
                    delegated.isMethodCallExpr(), "Native screen close/return ownership not established");
                var other = delegated.asMethodCallExpr();
                require(other.getNameAsString().equals("keyPressed") && other.getTypeArguments().isEmpty() &&
                    other.getScope().map(x -> x.isSuperExpr() && x.asSuperExpr().getTypeName().isEmpty()).orElse(false) &&
                    other.getArguments().size() == 1 && local(other.getArgument(0), bundle),
                    "Native screen key miss must return the original immediate super dispatch");

                require(unit.findAll(MethodReferenceExpr.class).stream().noneMatch(x -> x.getIdentifier().equals("keyPressed")) &&
                    unit.findAll(MethodCallExpr.class).stream().filter(x -> x.getNameAsString().equals("keyPressed"))
                        .allMatch(x -> x == other),
                    "Additional screen key calls or references need resolved dispatch ownership");
                require(unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration.class).stream()
                    .filter(otherType -> otherType != type)
                    .noneMatch(otherType -> otherType.getExtendedTypes().stream()
                        .anyMatch(parent -> parent.getNameAsString().equals(type.getNameAsString()))),
                    "Additional Screen subclass needs resolved key callback inheritance");
                require(unit.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr.class).stream()
                    .noneMatch(creation -> creation.getType().getNameAsString().equals(type.getNameAsString()) &&
                        creation.getAnonymousClassBody().isPresent()),
                    "Anonymous Screen subclass needs resolved key callback inheritance");
                require(type.getMethodsByName("onClose").isEmpty() &&
                    type.getImplementedTypes().isEmpty(),
                    "Custom screen close or inherited default needs independent parity");
                var param = span(starts, parameter);
                var leading = span(starts, body.getStatement(0)).start;
                var decision = span(starts, test).start;
                var constructor = span(starts, made);
                var callArg = span(starts, other.getArgument(0));
                var matcherPair = names.get(0) + ", " + names.get(1);
                addScreenEdit(source, out, param.start, param.end,
                    "int " + names.get(0) + ", int " + names.get(1) + ", int " + names.get(2));
                addScreenEdit(source, out, leading, decision, "");
                addScreenEdit(source, out, constructor.start, constructor.end, matcherPair);
                addScreenEdit(source, out, callArg.start, callArg.end, matcherPair + ", " + names.get(2));
            }
        }
        return List.copyOf(out);
    }

    private static boolean local(Expression x, String name) {
        return x.isNameExpr() && x.asNameExpr().getNameAsString().equals(name);
    }

    private static void addScreenEdit(String original, List<Edit> out, int start, int end, String after) {
        require(start >= 0 && start < end && end <= original.length(), "Native screen key source offsets drifted");
        var before = original.substring(start, end);
        require(noComments(before), "Cannot discard authored native screen key trivia");
        out.add(new Edit(start, before, after));
    }

    private static MethodCallExpr windowCall(CompilationUnit u, Expression first) {
        var call=zero(first,"getWindow");
        if(call==null) return null;
        var singleton=call.getScope().map(x->zero(x,"getInstance")).orElse(null);
        return singleton!=null && singleton.getScope().map(x->bound(u,x.toString(),MC)).orElse(false) ? call:null;
    }
    private static MethodCallExpr zero(Expression x,String name) {
        if(!x.isMethodCallExpr()) return null;
        var m=x.asMethodCallExpr();
        return m.getNameAsString().equals(name) && m.getArguments().isEmpty() &&
            m.getTypeArguments().isEmpty() && m.getScope().isPresent() ? m:null;
    }
    private static boolean bound(CompilationUnit u,String name,String fq) {
        return name.equals(fq) || name.equals(fq.substring(fq.lastIndexOf('.')+1)) &&
            u.getImports().stream().anyMatch(i->!i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(fq));
    }
    private static Span span(List<Integer> starts,Node n) {
        var rg=n.getRange().orElseThrow();
        return new Span(starts.get(rg.begin.line-1)+rg.begin.column-1,starts.get(rg.end.line-1)+rg.end.column);
    }
    private static boolean noComments(String gap) {return !gap.contains("/*") && !gap.contains("//");}
    private static void require(boolean ok,String error) {if(!ok) throw new IllegalArgumentException(error);}
}
