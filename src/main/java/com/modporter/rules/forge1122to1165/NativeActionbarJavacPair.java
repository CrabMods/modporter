package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Dual native attribution for an unstyled, nonescaping literal or String concatenation. */
final class NativeActionbarJavacPair {
    private static final String OLD_PLAYER="net.minecraft.entity.player.EntityPlayer";
    private static final String NEW_PLAYER="net.minecraft.entity.player.PlayerEntity";
    private static final String OLD_TEXT="net.minecraft.util.text.TextComponentString";
    private static final String NEW_TEXT="net.minecraft.util.text.StringTextComponent";
    private static final String SINK="sendStatusMessage";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception{
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native actionbar attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var player=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD_PLAYER:NEW_PLAYER));
            var text=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD_TEXT:NEW_TEXT));
            check(trees.getPath(player)==null&&trees.getPath(text)==null);
            var admittedTypes=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var receivers=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var admittedValues=new HashSet<Element>();
            var usedValues=new HashSet<Element>();
            var ctorSites=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                ExecutableElement method(TreePath p){var e=sym(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                String canon(String s){return s.replace(legacy?OLD_PLAYER:NEW_PLAYER,"<native-player>");}
                void type(TreePath p,Element want,String before,String after){
                    check(want.equals(sym(p)));
                    Tree t=p.getLeaf();admittedTypes.add(t);
                    String a=before.substring(before.lastIndexOf('.')+1),b=after.substring(after.lastIndexOf('.')+1);
                    String from=t.toString();
                    check(from.equals(legacy?before:after)||from.equals(legacy?a:b));
                    if(legacy) {
                        int lo=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                        int hi=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                        check(lo>=0&&hi>lo&&hi<=raw.length()&&raw.substring(lo,hi).equals(from));
                        edits.add(new Edit(lo,hi,from,from.equals(before)?after:b));
                    }
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(player.equals(sym(p))){check(!t.isStatic());type(p,player,OLD_PLAYER,NEW_PLAYER);}
                    if(text.equals(sym(p))){check(!t.isStatic());type(p,text,OLD_TEXT,NEW_TEXT);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var p=getCurrentPath();var e=method(p);
                    for(var param:t.getParameters()){
                        var pp=child(p,param);var tp=child(pp,param.getType());
                        if(player.equals(sym(tp))){
                            check(e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC)));
                            check(param.getModifiers().getAnnotations().isEmpty());
                            type(tp,player,OLD_PLAYER,NEW_PLAYER);admittedValues.add(sym(pp));
                        }
                    }
                    surrounding.add(canon("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType()));
                    return super.visitMethod(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=method(p);
                    if(player.equals(e.getEnclosingElement())&&SINK.contentEquals(e.getSimpleName())){
                        check(getCurrentPath().getParentPath().getLeaf() instanceof ExpressionStatementTree);
                        check(t.getMethodSelect() instanceof MemberSelectTree&&t.getArguments().size()==2&&
                            t.getTypeArguments().isEmpty()&&e.getReturnType().getKind()==TypeKind.VOID&&
                            e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)&&
                            e.getParameters().get(0).asType().toString().equals("net.minecraft.util.text.ITextComponent")&&
                            e.getParameters().get(1).asType().getKind()==TypeKind.BOOLEAN);
                        var select=(MemberSelectTree)t.getMethodSelect();
                        var r=child(child(p,select),select.getExpression());
                        check(r.getLeaf() instanceof IdentifierTree&&admittedValues.contains(sym(r)));
                        var receiver=sym(r);
                        usedValues.add(receiver);
                        var enclosing=p;
                        while(!(enclosing.getLeaf() instanceof MethodTree)) {
                            check(!(enclosing.getLeaf() instanceof LambdaExpressionTree)&&!(enclosing.getLeaf() instanceof ClassTree));
                            enclosing=enclosing.getParentPath();
                            check(enclosing!=null);
                        }
                        check(receiver.getEnclosingElement().equals(sym(enclosing)));
                        receivers.add(r.getLeaf());
                        check(t.getArguments().get(1) instanceof LiteralTree overlay&&Boolean.TRUE.equals(overlay.getValue()));
                        check(t.getArguments().get(0) instanceof NewClassTree);
                        var n=(NewClassTree)t.getArguments().get(0);var np=child(p,n);var ctor=method(np);
                        check(text.equals(ctor.getEnclosingElement())&&ctor.getParameters().size()==1&&
                            ctor.getParameters().get(0).asType().toString().equals("java.lang.String")&&
                            n.getArguments().size()==1&&n.getClassBody()==null&&n.getEnclosingExpression()==null&&n.getTypeArguments().isEmpty());
                        var payload=n.getArguments().get(0);var pl=child(np,payload);
                        check(trees.getTypeMirror(pl).toString().equals("java.lang.String")&&
                            ((payload instanceof LiteralTree l&&l.getValue() instanceof String)||payload.getKind()==Tree.Kind.PLUS));
                        type(child(np,n.getIdentifier()),text,OLD_TEXT,NEW_TEXT);
                        ctorSites.add(n);sites.add(payload.toString());
                    } else surrounding.add(canon("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType()));
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=method(getCurrentPath());
                    if(!ctorSites.contains(t)){
                        check(!player.equals(e.getEnclosingElement())&&!text.equals(e.getEnclosingElement()));
                        surrounding.add(canon("new:"+e.getEnclosingElement()+":"+e));
                    }
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=method(getCurrentPath());check(!player.equals(e.getEnclosingElement())&&!text.equals(e.getEnclosingElement()));
                    surrounding.add(canon("reference:"+e.getEnclosingElement()+":"+e));return super.visitMemberReference(t,v);
                }
                void ref(Tree t){
                    var e=sym(getCurrentPath());
                    if(player.equals(e)||text.equals(e)) check(admittedTypes.contains(t));
                    if(admittedValues.contains(e))check(receivers.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){ref(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){ref(t);return super.visitMemberSelect(t,v);}
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!Set.of(OLD_PLAYER,NEW_PLAYER,OLD_TEXT,NEW_TEXT,"EntityPlayer","PlayerEntity","TextComponentString","StringTextComponent",SINK).contains(s));
                    return super.visitLiteral(t,v);
                }
            }.scan(unit,null);
            check(!sites.isEmpty()&&usedValues.equals(admittedValues));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }

    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Not a closed native literal/concatenated actionbar dispatch");}
}
