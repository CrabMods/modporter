package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Preserve the plain command token slice, not Brigadier parsing or command execution. */
final class NativeCommandWordsJavacPair {
    private static final String OLD="net.minecraft.command.CommandBase";
    private static final String HELPER="modporter$legacyPlainCommandWords";
    private static final String STRING="java.lang.String";
    private static final String BUILDER="java.lang.StringBuilder";
    private static final String BODY="private static "+STRING+" "+HELPER+"("+STRING+"[] args, int start) {\n"
        +"        "+BUILDER+" value = new "+BUILDER+"();\n"
        +"        for (int i = start; i < args.length; i++) {\n"
        +"            if (i > start) value.append(' ');\n"
        +"            value.append(args[i]);\n"
        +"        }\n        return value.toString();\n    }";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy||!raw.contains(HELPER));
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var source=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(source));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Plain command words attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var old=task.getElements().getTypeElement(OLD);
            check(legacy?old!=null&&trees.getPath(old)==null:old==null);
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree top&&top.getKind()==Tree.Kind.CLASS);
                var top=(ClassTree)unit.getTypeDecls().get(0);var author=trees.getElement(TreePath.getPath(unit,top));
                var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var helpers=new int[1];
                new TreePathScanner<Void,Void>() {
                    Element sym(TreePath p){return trees.getElement(p);}
                    int start(Tree t){return (int)trees.getSourcePositions().getStartPosition(unit,t);}
                    int end(Tree t){return (int)trees.getSourcePositions().getEndPosition(unit,t);}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    boolean contract(ExecutableElement e){
                        var a=e.getParameters();
                        return e.getModifiers().contains(Modifier.STATIC)&&e.getReturnType().toString().equals(STRING)&&
                            a.size()==2&&a.get(0).asType().toString().equals(STRING+"[]")&&a.get(1).asType().getKind()==TypeKind.INT;
                    }
                    boolean legacyCall(ExecutableElement e){
                        return legacy&&old.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals("buildString")&&
                            e.getModifiers().contains(Modifier.PUBLIC)&&contract(e);
                    }
                    boolean helper(ExecutableElement e){
                        return !legacy&&author.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(HELPER)&&
                            e.getModifiers().contains(Modifier.PRIVATE)&&contract(e);
                    }
                    void rejectReflection(ExecutableElement e){
                        var d=e.getEnclosingElement().toString();
                        check(!d.equals("java.lang.Class")&&!d.startsWith("java.lang.reflect.")&&!d.startsWith("java.lang.invoke.")&&
                            (!d.equals("java.lang.Object")||!e.getSimpleName().contentEquals("getClass")));
                    }
                    void use(TreePath p){
                        if(legacy&&old.equals(sym(p)))check(allowed.contains(p.getLeaf()));
                    }
                    @Override public Void visitImport(ImportTree t,Void v){
                        var q=child(getCurrentPath(),t.getQualifiedIdentifier());
                        if(legacy&&old.equals(sym(q))){
                            check(!t.isStatic()&&span(q.getLeaf()).equals(OLD));
                            edits.add(new Edit(start(t),end(t),span(t),""));
                            return null;
                        }
                        return super.visitImport(t,v);
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v){use(getCurrentPath());return super.visitIdentifier(t,v);}
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(getCurrentPath());return super.visitMemberSelect(t,v);}
                    @Override public Void visitLiteral(LiteralTree t,Void v){
                        if(t.getValue() instanceof String s)check(!Set.of(OLD,HELPER).contains(s));
                        return super.visitLiteral(t,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var resolved=sym(p);check(resolved instanceof ExecutableElement);
                        var e=(ExecutableElement)resolved;rejectReflection(e);
                        if(legacyCall(e)||helper(e)){
                            check(t.getArguments().size()==2&&t.getTypeArguments().isEmpty());
                            var s=t.getMethodSelect();
                            if(legacy){
                                check(s instanceof MemberSelectTree m&&old.equals(sym(child(child(p,m),m.getExpression()))));
                                var qualifier=((MemberSelectTree)s).getExpression();allowed.add(qualifier);
                                var text=span(s);check(Set.of(OLD+".buildString","CommandBase.buildString").contains(text));
                                edits.add(new Edit(start(s),end(s),text,HELPER));
                            }else check(s instanceof IdentifierTree);
                            sites.add(span(t.getArguments().get(0))+"\n"+span(t.getArguments().get(1)));
                        }else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var s=sym(getCurrentPath());check(s instanceof ExecutableElement);
                        var e=(ExecutableElement)s;rejectReflection(e);check(!legacyCall(e)&&!helper(e));
                        surrounding.add("ref:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                        return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var path=getCurrentPath();
                        if(!legacy&&sym(path) instanceof ExecutableElement e&&helper(e)){
                            check(++helpers[0]==1&&span(t).equals(BODY));var actual=new ArrayList<String>();
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitNewClass(NewClassTree c,Void x){
                                    var s=sym(getCurrentPath());
                                    check(s instanceof ExecutableElement ctor&&ctor.getEnclosingElement().toString().equals(BUILDER)&&ctor.getParameters().isEmpty());
                                    actual.add("builder");return super.visitNewClass(c,x);
                                }
                                @Override public Void visitMethodInvocation(MethodInvocationTree c,Void x){
                                    var s=sym(getCurrentPath());check(s instanceof ExecutableElement);
                                    var f=(ExecutableElement)s;check(f.getEnclosingElement().toString().equals(BUILDER));
                                    actual.add(f.getSimpleName()+":"+f.getParameters().stream().map(a->a.asType().toString()).toList());
                                    return super.visitMethodInvocation(c,x);
                                }
                            }.scan(child(path,t.getBody()),null);
                            check(actual.equals(List.of("builder","append:[char]","append:[java.lang.String]","toString:[]")));
                            return null;
                        }
                        return super.visitMethod(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        var e=sym(getCurrentPath());check(e!=null);
                        surrounding.add("new:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                        return super.visitNewClass(t,v);
                    }
                }.scan(unit,null);
                check(!sites.isEmpty());
                if(legacy){
                    int at=(int)trees.getSourcePositions().getEndPosition(unit,top)-1;
                    check(at>=0&&raw.charAt(at)=='}');
                    edits.add(new Edit(at,at,"","\n    "+BODY+"\n"));
                }else check(helpers[0]==1);
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
    private static void check(boolean truth){
        if(!truth)throw new IllegalArgumentException("Expected exact static CommandBase.buildString(String[],int), isolated from command or selector API");
    }
}
