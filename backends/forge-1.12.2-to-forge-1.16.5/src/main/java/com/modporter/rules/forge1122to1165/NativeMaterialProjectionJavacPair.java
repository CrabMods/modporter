package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Mapping stock singleton identity or directly observed scalar getters; the full Material object never substitutes. */
final class NativeMaterialProjectionJavacPair {
    private static final String MATERIAL="net.minecraft.block.material.Material";
    private static final Map<String,String> OLD_TO_NEW=Map.of(
        "GRASS","ORGANIC","GROUND","EARTH","CIRCUITS","MISCELLANEOUS",
        "CLOTH","WOOL","VINE","TALL_PLANTS","CRAFTED_SNOW","SNOW_BLOCK");
    private static final Set<String> SOURCE_COMMON=Set.of("ROCK","ICE","PLANTS");
    private static final Set<String> BOOLEAN_GETTERS=Set.of(
        "isLiquid","isSolid","blocksMovement","isReplaceable","isOpaque");
    record Edit(int start,int end,String before,String after){}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding){}
    static Proof inspect(Path jar,String file,String source,boolean legacy)throws Exception{
        var javac=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=javac.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,List.of(jar));
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+file,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignore){return source;}
            };
            var task=(JavacTask)javac.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Material old/target javac attribution: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var material=Objects.requireNonNull(task.getElements().getTypeElement(MATERIAL));
            check(trees.getPath(material)==null,"Material is not from the authenticated binary");
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units) {
                class Scope extends TreePathScanner<Void,Void>{
                    TreePath path(Tree t){return TreePath.getPath(unit,t);}
                    Element symbol(Tree t){return trees.getElement(path(t));}
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String text(Tree t){return source.substring(start(t),end(t));}
                    void rename(MemberSelectTree t,String before,String after){
                        int pos=end(t)-before.length();
                        check(pos>=start(t.getExpression())&&source.substring(pos,end(t)).equals(before),"Exact selector bytes not found");
                        edits.add(new Edit(pos,end(t),before,after));
                    }
                    String oldField(String n){
                        if(legacy)return OLD_TO_NEW.containsKey(n)?n:null;
                        return OLD_TO_NEW.entrySet().stream().filter(x->x.getValue().equals(n)).map(Map.Entry::getKey).findFirst().orElse(null);
                    }
                    boolean field(Element e){
                        return e!=null&&e.getKind()==ElementKind.FIELD&&e.getEnclosingElement().equals(material)
                            && e.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.PUBLIC,Modifier.FINAL))
                            && e.asType().toString().equals(MATERIAL);
                    }
                    boolean typeQualifier(MemberSelectTree m){
                        return material.equals(symbol(m.getExpression()))&&Set.of(MATERIAL,"Material").contains(text(m.getExpression()));
                    }
                    boolean acceptedPeer(ExpressionTree p){
                        while(p instanceof ParenthesizedTree e)p=e.getExpression();
                        if(p.getKind()==Tree.Kind.NULL_LITERAL)return true;
                        var e=symbol(p);
                        if(p instanceof IdentifierTree)return e!=null&&e.asType().toString().equals(MATERIAL)
                            &&Set.of(ElementKind.LOCAL_VARIABLE,ElementKind.PARAMETER).contains(e.getKind());
                        return p instanceof MemberSelectTree s&&field(e)&&typeQualifier(s);
                    }
                    boolean exactGetter(ExecutableElement f){
                        return f.getEnclosingElement().equals(material)&&!f.getModifiers().contains(Modifier.STATIC)
                            &&f.getModifiers().contains(Modifier.PUBLIC)&&f.getParameters().isEmpty()
                            &&f.getReturnType().getKind()==TypeKind.BOOLEAN;
                    }
                    String signature(ExecutableElement f){
                        return f.getEnclosingElement()+"."+f.getSimpleName()+f.getParameters().stream().map(x->x.asType().toString()).toList()+":"+f.getReturnType();
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                        var e=symbol(t);
                        if(field(e)){
                            var original=oldField(t.getIdentifier().toString());
                            if(original!=null){
                                check(typeQualifier(t),"Value-qualified or shadowed Material selector");
                                Tree tested=t;var parent=path(t).getParentPath();
                                while(parent.getLeaf() instanceof ParenthesizedTree){tested=parent.getLeaf();parent=parent.getParentPath();}
                                if(parent.getLeaf() instanceof BinaryTree bin&&Set.of(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO).contains(bin.getKind())){
                                    var peer=bin.getLeftOperand()==tested?bin.getRightOperand():bin.getLeftOperand();
                                    check((bin.getLeftOperand()==tested||bin.getRightOperand()==tested)&&acceptedPeer(peer),
                                        "Open world/material call or identity peer not proved");
                                    sites.add("ref:"+original+":"+bin.getKind());
                                }else if(parent.getLeaf() instanceof MemberSelectTree sel&&sel.getExpression()==tested
                                    &&parent.getParentPath().getLeaf() instanceof MethodInvocationTree call&&call.getMethodSelect()==sel
                                    &&symbol(call) instanceof ExecutableElement f&&exactGetter(f)
                                    &&(BOOLEAN_GETTERS.contains(f.getSimpleName().toString())
                                    ||f.getSimpleName().contentEquals(legacy?"getCanBurn":"isFlammable"))) {
                                    sites.add("stock-bool:"+original);
                                }else throw new IllegalArgumentException("Material object escape or unsupported stock receiver/getter");
                                if(legacy)rename(t,original,OLD_TO_NEW.get(original));
                            }
                        }
                        return super.visitMemberSelect(t,v);
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v){
                        var e=symbol(t);
                        check(!field(e)||oldField(t.getName().toString())==null,"Static-imported Material singleton is held");
                        return super.visitIdentifier(t,v);
                    }
                    @Override public Void visitImport(ImportTree t,Void v){
                        check(!t.isStatic()||!t.getQualifiedIdentifier().toString().startsWith(MATERIAL+"."),
                            "Static Material imports are held");
                        return super.visitImport(t,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var f=(ExecutableElement)symbol(t);
                        var n=f.getSimpleName().toString();
                        if(f.getEnclosingElement().equals(material)&&n.equals(legacy?"getCanBurn":"isFlammable")){
                            check(exactGetter(f)&&t.getMethodSelect() instanceof MemberSelectTree,
                                "Exact stock Material burn getter required");
                            var sel=(MemberSelectTree)t.getMethodSelect();var r=sel.getExpression();
                            while(r instanceof ParenthesizedTree p)r=p.getExpression();
                            var e=symbol(r);
                            check(r instanceof MemberSelectTree m&&field(e)&&typeQualifier(m)
                                &&(oldField(e.getSimpleName().toString())!=null||SOURCE_COMMON.contains(e.getSimpleName().toString())),
                                "Borrowed/custom Material virtual getter is held");
                            sites.add("stock-burn");
                            if(legacy)rename(sel,n,"isFlammable");
                        }else surrounding.add("call:"+signature(f));
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var e=(ExecutableElement)symbol(t);
                        check(!e.getEnclosingElement().equals(material),"Open Material method reference");
                        surrounding.add("reference:"+signature(e));
                        return super.visitMemberReference(t,v);
                    }
                }
                new Scope().scan(unit,null);
            }
            check(!sites.isEmpty(),"No proven old and target Material roles");
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static void check(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}
