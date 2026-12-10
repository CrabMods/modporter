package com.modporter.rules.backport;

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
