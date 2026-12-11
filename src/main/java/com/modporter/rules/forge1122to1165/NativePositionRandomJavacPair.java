package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Only exact BlockPos nominal callers; getters remain virtual and ordered. */
final class NativePositionRandomJavacPair {
    private static final String MATH = "net.minecraft.util.math.MathHelper";
    private static final String POS = "net.minecraft.util.math.BlockPos";
    private static final String OLD_VEC = "net.minecraft.util.math.Vec3i";
    private static final String NEXT_VEC = "net.minecraft.util.math.vector.Vector3i";
    private static final String OLD_METHOD = "getPositionRandom";
    private static final String HELPER = "modporter$legacyPositionRandom";
    private static final String BODY = "private static long " + HELPER + "(" + POS + " position) {\n"
        + "        int x = position.getX();\n"
        + "        int y = position.getY();\n"
        + "        int z = position.getZ();\n"
        + "        long seed = (long) (x * 3129871) ^ (long) z * 116129781L ^ (long) y;\n"
        + "        return seed * seed * 42317861L + seed * 11L;\n"
        + "    }";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libraries, String file, String raw, boolean legacy) throws Exception {
        if(legacy)check(!raw.contains(HELPER),"Compatibility helper already used");
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libraries);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+file,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native positional random attribution: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(MATH));
            var position=Objects.requireNonNull(task.getElements().getTypeElement(POS));
            var ancestor=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD_VEC:NEXT_VEC));
            for(var nativeType:List.of(owner,position,ancestor))check(trees.getPath(nativeType)==null,"Source shadow of native seed owner");
            check(task.getTypes().isSubtype(position.asType(),ancestor.asType()),"BlockPos is not the pinned native subtype");
            var axisOwners = new HashMap<String,ExecutableElement>();
            for(var m:ancestor.getEnclosedElements()){
                if(m instanceof ExecutableElement e && Set.of("getX","getY","getZ").contains(e.getSimpleName().toString())
                   && e.getParameters().isEmpty() && e.getReturnType().getKind()==TypeKind.INT && e.getEnclosingElement().equals(ancestor)
                   && e.getModifiers().contains(Modifier.PUBLIC) && !e.getModifiers().contains(Modifier.STATIC))
                    axisOwners.put(e.getSimpleName().toString(),e);
            }
            check(axisOwners.size()==3,"BlockPos getter ownership diverged");
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units) {
                check(unit.getTypeDecls().size()==1 && unit.getTypeDecls().get(0) instanceof ClassTree,"Expected one top-level class");
                var cls=(ClassTree)unit.getTypeDecls().get(0);
                check(cls.getKind()==Tree.Kind.CLASS,"Expected a class declaration");
                var author=trees.getElement(TreePath.getPath(unit,cls));
                boolean[] helperSeen={false};
                new TreePathScanner<Void,Void>(){
                    Element sym(TreePath p){return trees.getElement(p);}
                    ExecutableElement fn(TreePath p){var e=sym(p);check(e instanceof ExecutableElement,"Unresolved callable");return (ExecutableElement)e;}
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length(),"Unstable source span");return raw.substring(a,b);}
                    boolean exact(ExecutableElement e,String param){
                        return e.getModifiers().contains(Modifier.STATIC) && e.getReturnType().getKind()==TypeKind.LONG
                            && e.getParameters().size()==1 && e.getParameters().get(0).asType().toString().equals(param);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void ignored){
                        var p=getCurrentPath();var e=fn(p);
                        boolean before=legacy && owner.equals(e.getEnclosingElement()) && OLD_METHOD.contentEquals(e.getSimpleName());
                        boolean after=!legacy && author.equals(e.getEnclosingElement()) && HELPER.contentEquals(e.getSimpleName());
                        if(before||after){
                            check(t.getTypeArguments().isEmpty() && t.getArguments().size()==1
                                  && exact(e,before?OLD_VEC:POS),"Unexpected positional seed descriptor");
                            var arg=t.getArguments().get(0);
                            var a=child(p,arg);
                            check(task.getTypes().isSameType(trees.getTypeMirror(a),position.asType()),"Requires exact nominal BlockPos expression");
                            // Context-dependent argument typing could change when Vec3i becomes a BlockPos parameter.
                            check(!Set.of(Tree.Kind.CONDITIONAL_EXPRESSION,Tree.Kind.METHOD_INVOCATION,Tree.Kind.NEW_CLASS,
                                          Tree.Kind.PARENTHESIZED).contains(arg.getKind()) ||
                                  arg instanceof MethodInvocationTree && fn(a).getTypeParameters().isEmpty()
                                  && task.getTypes().isSameType(fn(a).getReturnType(),position.asType()),
                                  "Poly or context-dependent BlockPos producer held");
                            TreePath enclosing=p;
                            while(enclosing!=null && !(enclosing.getLeaf() instanceof ClassTree))enclosing=enclosing.getParentPath();
                            check(enclosing!=null && enclosing.getLeaf()==cls,"Nested author class held");
                            var select=t.getMethodSelect();
                            if(before){
                                check(select instanceof MemberSelectTree,"Static import held");
                                var sel=(MemberSelectTree)select;
                                check(owner.equals(sym(child(child(p,sel),sel.getExpression()))),"Value-qualified static seed held");
                                String spelling=span(select);
                                check(spelling.equals("MathHelper."+OLD_METHOD)||spelling.equals(MATH+"."+OLD_METHOD),"Unexpected native seed spelling");
                                edits.add(new Edit(start(select),end(select),spelling,HELPER));
                            }else check(span(select).equals(HELPER),"Unexpected generated positional seed binding");
                            sites.add(span(arg));
                        }else surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType()+":"+trees.getTypeMirror(p));
                        return super.visitMethodInvocation(t,ignored);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void ignored){
                        var e=fn(getCurrentPath());
                        check(!owner.equals(e.getEnclosingElement())||!OLD_METHOD.contentEquals(e.getSimpleName()),"Method reference held");
                        surrounding.add("reference:"+e.getEnclosingElement()+"#"+e);
                        return super.visitMemberReference(t,ignored);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void ignored){
                        var e=fn(getCurrentPath());
                        surrounding.add("new:"+e.getEnclosingElement()+"#"+e);
                        return super.visitNewClass(t,ignored);
                    }
                    @Override public Void visitMethod(MethodTree t,Void ignored){
                        var p=getCurrentPath();var e=fn(p);
                        if(!legacy && author.equals(e.getEnclosingElement()) && HELPER.contentEquals(e.getSimpleName())){
                            check(!helperSeen[0] && span(t).equals(BODY) && exact(e,POS) && e.getModifiers().contains(Modifier.PRIVATE),
                                  "Unexpected generated positional seed helper");
                            var visited=new ArrayList<ExecutableElement>();
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitMethodInvocation(MethodInvocationTree invocation,Void v){
                                    var mm=fn(getCurrentPath());visited.add(mm);return super.visitMethodInvocation(invocation,v);
                                }
                            }.scan(child(p,t.getBody()),null);
                            check(visited.equals(List.of(axisOwners.get("getX"),axisOwners.get("getY"),axisOwners.get("getZ"))),
                                  "Generated positional seed getter binding/order differs");
                            helperSeen[0]=true;return null;
                        }
                        surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());
                        return super.visitMethod(t,ignored);
                    }
                }.scan(unit,null);
                if(legacy){
                    int at=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,cls))-1;
                    check(at>0&&raw.charAt(at)=='}',"Missing top-level class boundary");
                    edits.add(new Edit(at,at,"","\n    "+BODY+"\n"));
                }else check(helperSeen[0],"Missing exact target seed helper");
            }
            check(!sites.isEmpty(),"No exact native positional seed sites");
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null,"Missing source path");return new TreePath(p,t);}
    private static void check(boolean ok,String s){if(!ok)throw new IllegalArgumentException(s);}
}
