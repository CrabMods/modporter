package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Keep the exact legacy double overload, not the target float approximation. */
final class NativeFastInverseSqrtJavacPair {
    private static final String OLD="net.minecraft.util.math.MathHelper", NEW=OLD;
    private static final String METHOD="fastInvSqrt";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,int count,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native inverse square root attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);
            String name=METHOD;
            var edits=new ArrayList<Edit>();var sites=new int[1];var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath path){return trees.getElement(path);}
                ExecutableElement fn(TreePath path){var e=sym(path);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                String span(Tree t){
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                    check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    if(owner.equals(e.getEnclosingElement())&&name.contentEquals(e.getSimpleName())){
                        check(t.getTypeArguments().isEmpty()&&t.getArguments().size()==1&&
                            e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))&&e.getReturnType().getKind()==TypeKind.DOUBLE&&
                            e.getParameters().size()==1&&e.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE));
                        check(t.getMethodSelect() instanceof MemberSelectTree);
                        var sel=(MemberSelectTree)t.getMethodSelect();
                        check(owner.equals(sym(child(child(p,sel),sel.getExpression()))));
                        var syntax=span(sel);
                        check(syntax.equals("MathHelper."+METHOD)||syntax.equals(OLD+"."+METHOD));
                        var argument=t.getArguments().get(0);
                        var kind=trees.getTypeMirror(child(p,argument)).getKind();
                        check(Set.of(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,
                            TypeKind.LONG,TypeKind.FLOAT,TypeKind.DOUBLE).contains(kind));
                        if(legacy&&kind!=TypeKind.DOUBLE){
                            var value=span(argument);
                            int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,argument));
                            edits.add(new Edit(a,a+value.length(),value,"(double) ("+value+")"));
                        }else check(kind==TypeKind.DOUBLE);
                        sites[0]++;
                    } else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());check(!owner.equals(e.getEnclosingElement())||!name.contentEquals(e.getSimpleName()));
                    surrounding.add("reference:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=fn(getCurrentPath());surrounding.add("new:"+e.getEnclosingElement()+":"+e);return super.visitNewClass(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=fn(getCurrentPath());surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                }
            }.scan(unit,null);
            check(sites[0]>0);
            return new Proof(List.copyOf(edits),sites[0],List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected a directly qualified native MathHelper double inverse square root");}
}
