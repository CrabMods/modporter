package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Prove a static native facing result is consumed only by a named-case switch or native index. */
final class NativeFacingVectorJavacPair {
    private static final String OLD="net.minecraft.util.EnumFacing", NEW="net.minecraft.util.Direction";
    private static final String METHOD="getFacingFromVector";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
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
                throw new IllegalArgumentException("Native facing vector attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);
            
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath path){return trees.getElement(path);}
                ExecutableElement fn(TreePath path){var e=sym(path);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                String span(Tree t){
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                    check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);
                }
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                private boolean consumedAsLegacyIndex(MethodInvocationTree outer, TreePath p) {
                    if (!(outer.getMethodSelect() instanceof MemberSelectTree sel) ||
                            !outer.getArguments().isEmpty() || !outer.getTypeArguments().isEmpty()) return false;
                    var index=fn(p);
                    if (!owner.equals(index.getEnclosingElement()) || index.getReturnType().getKind()!=TypeKind.INT ||
                            !index.getSimpleName().contentEquals("getIndex")) return false;
                    if (!(sel.getExpression() instanceof MethodInvocationTree)) return false;
                    var input=fn(child(child(p,sel),sel.getExpression()));
                    return owner.equals(input.getEnclosingElement()) && input.getSimpleName().contentEquals(METHOD);
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    if(legacy && !t.isStatic() && t.getQualifiedIdentifier().toString().equals(OLD)){
                        // A target compiler error holds any other old enum use, retaining this import and all code.
                        check(span(t).equals("import "+OLD+";"));
                        edits.add(new Edit(start(t),end(t),span(t),""));
                    }
                    return super.visitImport(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    if(owner.equals(e.getEnclosingElement())&&METHOD.contentEquals(e.getSimpleName())){
                        check(t.getTypeArguments().isEmpty() && t.getArguments().size()==3
                            && e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))
                            && task.getTypes().isSameType(e.getReturnType(),owner.asType())
                            && e.getParameters().size()==3
                            && e.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.FLOAT));
                        check(t.getMethodSelect() instanceof MemberSelectTree);
                        var sel=(MemberSelectTree)t.getMethodSelect();
                        check(owner.equals(sym(child(child(p,sel),sel.getExpression()))));
                        var syntax=span(sel);
                        var parent=p.getParentPath();
                        var top=(Tree)t;
                        while(parent!=null && parent.getLeaf() instanceof ParenthesizedTree group && group.getExpression()==top){
                            top=parent.getLeaf();parent=parent.getParentPath();
                        }
                        check(parent!=null);
                        String consumer;
                        if(parent.getLeaf() instanceof SwitchTree statement && statement.getExpression()==top){
                            consumer="switch";
                            for(var branch:statement.getCases())for(var label:branch.getExpressions()){
                                var labelPath=child(child(parent,branch),label);
                                var constant=sym(labelPath);
                                check(constant!=null && constant.getKind()==ElementKind.ENUM_CONSTANT && owner.equals(constant.getEnclosingElement()));
                                consumer+=":"+constant.getSimpleName();
                            }
                        } else {
                            check(parent.getLeaf() instanceof MemberSelectTree indexSelect && indexSelect.getExpression()==t);
                            var call=parent.getParentPath();
                            check(call!=null && call.getLeaf() instanceof MethodInvocationTree outer &&
                                  outer.getMethodSelect()==parent.getLeaf() && consumedAsLegacyIndex(outer,call));
                            consumer="index";
                        }
                        if(legacy){
                            check(syntax.equals("EnumFacing."+METHOD)||syntax.equals(OLD+"."+METHOD));
                            edits.add(new Edit(start(sel),end(sel),syntax,NEW+"."+METHOD));
                        } else check(syntax.equals(NEW+"."+METHOD));
                        sites.add(consumer+"\n"+span(t.getArguments().get(0))+"\n"+span(t.getArguments().get(1))+"\n"+span(t.getArguments().get(2)));
                    } else if (!consumedAsLegacyIndex(t,p)) surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());check(!owner.equals(e.getEnclosingElement())||!METHOD.contentEquals(e.getSimpleName()));
                    surrounding.add("reference:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=fn(getCurrentPath());surrounding.add("new:"+e.getEnclosingElement()+":"+e);return super.visitNewClass(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=fn(getCurrentPath());surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                }
            }.scan(unit,null);
            check(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected a directly qualified native float facing vector used by a named switch or getIndex");}
}
