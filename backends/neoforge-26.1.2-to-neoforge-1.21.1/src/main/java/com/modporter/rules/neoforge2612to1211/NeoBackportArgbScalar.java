package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.Name;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import java.util.ArrayList;
import java.util.List;

/** Exact 26.1.2 float-to-packed-ARGB scalar; not a renderer or dynamic type adapter. */
final class NeoBackportArgbScalar {
    private static final String OWNER = "net.minecraft.util.ARGB";
    private static final String TARGET_IMPORT = "import java.lang.Math;";
    private static final String SOURCE_IMPORT = "import " + OWNER + ";";
    private NeoBackportArgbScalar() {}

    static List<NeoBackportItemPredicateOwner.Edit> edits(String source, CompilationUnit unit) {
        var imports = unit.getImports().stream().filter(i ->
            !i.isAsterisk() && !i.isStatic() && i.getNameAsString().equals(OWNER)).toList();
        if (imports.isEmpty()) return List.of();  // Only explicit import and simple, not package/value-looking chains.
        var calls = unit.findAll(MethodCallExpr.class).stream().filter(c ->
            c.getNameAsString().equals("colorFromFloat") && c.getScope().filter(e ->
            e.isNameExpr() && e.asNameExpr().getNameAsString().equals("ARGB")).isPresent()).toList();
        if (calls.isEmpty()) return List.of();
        require(imports.size()==1 && unit.getPackageDeclaration().map(p ->
                !p.getNameAsString().matches("(java|net)(\\..*)?")).orElse(false) &&
            unit.getImports().stream().noneMatch(i -> i.isStatic() || i.isAsterisk() ||
                i.getName().getIdentifier().equals("ARGB") && !i.getNameAsString().equals(OWNER)),
            "ARGB scalar requires an exact unambiguous import");
        require(!source.contains("\\u"), "ARGB scalar cannot prove all tokens through Java Unicode escapes");
        var imp=imports.get(0);
        var allowedNames=new ArrayList<Node>();
        allowedNames.add(imp.getName());
        for(var c:calls) allowedNames.add(c.getScope().orElseThrow().asNameExpr().getName());
        // Reject even an unrelated preexisting Math reference rather than alter its owner.
        // The inserted single-type import binds java.lang.Math over same-package external types.
        require(unit.findAll(SimpleName.class).stream().noneMatch(n -> n.asString().equals("Math")) &&
            unit.findAll(Name.class).stream().noneMatch(n -> n.getIdentifier().equals("Math")) &&
            unit.findAll(SimpleName.class).stream().noneMatch(n -> n.asString().equals("ARGB") &&
                allowedNames.stream().noneMatch(a -> a==n)) &&
            unit.findAll(Name.class).stream().noneMatch(n -> n.getIdentifier().equals("ARGB") &&
                allowedNames.stream().noneMatch(a -> a==n)),
            "ARGB scalar cannot change another ARGB or Math binding");

        var positions=new ArrayList<Integer>(); positions.add(0);
        for(int i=0;i<source.length();i++)
            if(source.charAt(i)=='\n'||source.charAt(i)=='\r'&&(i+1==source.length()||source.charAt(i+1)!='\n')) positions.add(i+1);
        var span=span(positions,imp);
        require(source.substring(span[0],span[1]).equals(SOURCE_IMPORT),"ARGB import lexemes drifted");
        var edits=new ArrayList<NeoBackportItemPredicateOwner.Edit>();
        edits.add(new NeoBackportItemPredicateOwner.Edit(span[0],SOURCE_IMPORT,TARGET_IMPORT));
        for(var call:calls) {
            require(call.getTypeArguments().isEmpty() && call.getArguments().size()==4,
                "ARGB scalar requires the four native float channels");
            Node cursor=call;
            var ancestry=new ArrayList<Node>();
            while(!(cursor instanceof MethodDeclaration)){
                ancestry.add(cursor);
                cursor=cursor.getParentNode().orElseThrow(() -> new IllegalArgumentException("ARGB scalar requires a method parameter scope"));
            }
            var method=(MethodDeclaration)cursor;
            require(method.getParentNode().filter(p -> p instanceof ClassOrInterfaceDeclaration t && !t.isInterface() && t.getExtendedTypes().isEmpty() &&
                t.getImplementedTypes().isEmpty() && t.getParentNode().orElse(null)==unit).isPresent() &&
                ancestry.stream().noneMatch(p -> p instanceof TypeDeclaration<?> ||
                    p instanceof com.github.javaparser.ast.expr.LambdaExpr ||
                    p instanceof com.github.javaparser.ast.expr.ObjectCreationExpr o && o.getAnonymousClassBody().isPresent()),
                "ARGB scalar cannot infer nested or deferred lexical binding");
            var args=new ArrayList<String>();
            for(var arg:call.getArguments()) {
                var p=span(positions,arg);
                String a=source.substring(p[0],p[1]);
                if(arg.isNameExpr()){
                    var params=method.getParameters().stream().filter(t -> t.getNameAsString().equals(a)).toList();
                    require(a.matches("[a-zA-Z_$][a-zA-Z0-9_$]*") && params.size()==1 && !params.get(0).isVarArgs() &&
                        params.get(0).getType().isPrimitiveType() &&
                        params.get(0).getType().asPrimitiveType().getType() == com.github.javaparser.ast.type.PrimitiveType.Primitive.FLOAT,
                        "ARGB scalar argument is not an exact float parameter");
                    require(method.findAll(VariableDeclarationExpr.class).stream().noneMatch(t ->
                        t.getVariables().stream().anyMatch(v -> v.getNameAsString().equals(a))) &&
                        method.findAll(com.github.javaparser.ast.body.Parameter.class).stream().noneMatch(t ->
                            t.getNameAsString().equals(a)&&t!=params.get(0)) &&
                        method.findAll(com.github.javaparser.ast.expr.TypePatternExpr.class).stream().noneMatch(t ->
                            t.getNameAsString().equals(a)),
                        "ARGB scalar argument has another lexical binding");
                } else require(arg.isDoubleLiteralExpr() &&
                    a.matches("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?[fF]"),
                    "ARGB scalar argument requires a minimally typed float literal or parameter");
                args.add(a);
            }
            var range=span(positions,call);
            String before=source.substring(range[0],range[1]);
            var comma=String.join(", *",args.stream().map(java.util.regex.Pattern::quote).toList());
            require(before.matches("ARGB\\.colorFromFloat\\(" + comma + "\\)"),"ARGB scalar call lexemes drifted");
            edits.add(new NeoBackportItemPredicateOwner.Edit(range[0],before,projection(args)));
        }
        return List.copyOf(edits);
    }

    // Java evaluation of bitwise OR operands is left-to-right, each primitive argument
    // occurs once. Float rounding must happen before widening to Math.floor(double).
    static String projection(List<String> expressions) {
        require(expressions.size()==4, "Need four channels");
        var operands=new ArrayList<String>();
        for(int i=0;i<4;i++) {
            String value="((int) Math.floor(("+expressions.get(i)+") * 255.0F) & 255)";
            operands.add(i==3 ? value : "("+value+" << "+(24-i*8)+")");
        }
        return "("+String.join(" | ",operands)+")";
    }

    private static int[] span(List<Integer> lines,Node node) {
        var r=node.getRange().orElseThrow();
        return new int[]{lines.get(r.begin.line-1)+r.begin.column-1,lines.get(r.end.line-1)+r.end.column};
    }

    private static void require(boolean ok,String error) {
        if(!ok) throw new IllegalArgumentException(error);
    }
}
