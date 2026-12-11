package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Static vanilla slot metadata only; no live inventory, armor, or open enum ABI. */
final class NativeSlotMetadataJavacPair {
    private static final String OLD="net.minecraft.inventory.EntityEquipmentSlot";
    private static final String NEXT="net.minecraft.inventory.EquipmentSlotType";
    private static final Set<String> NAMES=Set.of("MAINHAND","OFFHAND","FEET","LEGS","CHEST","HEAD");
    private static final Map<String,String> ACCESSORS=Map.of("getIndex","int","getSlotIndex","int","getName","java.lang.String");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> cp,String file,String raw,boolean legacy)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+file,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native slot metadata attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEXT));
            check(trees.getPath(owner)==null&&owner.getKind()==ElementKind.ENUM&&owner.getModifiers().contains(Modifier.FINAL),
                  "Untrusted or mutable slot enum owner");
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                ExecutableElement fn(TreePath p){
                    var e=sym(p);check(e instanceof ExecutableElement,"Unattributed slot caller");return (ExecutableElement)e;
                }
                int begin(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){
                    int a=begin(t),b=end(t);check(a>=0&&b>a&&b<=raw.length(),"Unstable slot qualifier");
                    return raw.substring(a,b);
                }
                void qualifier(TreePath select){
                    var node=select.getLeaf();
                    check(node instanceof MemberSelectTree,"Static-imported owner is held");
                    var p=child(select,((MemberSelectTree)node).getExpression());
                    check(owner.equals(sym(p)),"Value-qualified slot access held");
                    var selector=span(p.getLeaf());
                    check(selector.equals(owner.toString())||selector.equals(owner.getSimpleName().toString()),"Unproved equipment slot qualifier");
                    if(legacy)edits.add(new Edit(begin(p.getLeaf()),end(p.getLeaf()),selector,NEXT));
                    allowed.add(p.getLeaf());
                }
                String binding(TreePath p){
                    while(p.getLeaf() instanceof ParenthesizedTree b)p=child(p,b.getExpression());
                    var e=sym(p);
                    if(e instanceof VariableElement f&&f.getKind()==ElementKind.ENUM_CONSTANT&&owner.equals(f.getEnclosingElement())){
                        check(NAMES.contains(f.getSimpleName().toString())&&
                              task.getTypes().isSameType(f.asType(),owner.asType()),"Unknown equipment slot literal");
                        qualifier(p);allowed.add(p.getLeaf());
                        return f.getSimpleName().toString();
                    }
                    check(p.getLeaf() instanceof MethodInvocationTree,"Open slot value is held");
                    var t=(MethodInvocationTree)p.getLeaf();var f=fn(p);
                    check(owner.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals("fromString")
                        &&f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))
                        &&f.getParameters().size()==1&&f.getParameters().get(0).asType().toString().equals("java.lang.String")
                        &&task.getTypes().isSameType(f.getReturnType(),owner.asType())
                        &&t.getTypeArguments().isEmpty()&&t.getArguments().size()==1,"Unproved slot-producing expression held");
                    qualifier(child(p,t.getMethodSelect()));allowed.add(t);
                    return "fromString:"+span(t.getArguments().get(0));
                }
                @Override public Void visitImport(ImportTree t,Void ignored){
                    var s=t.getQualifiedIdentifier().toString();
                    if(legacy&&(s.equals(OLD)||s.startsWith(OLD+"."))){
                        check(!t.isStatic()&&span(t).equals("import "+OLD+";"),"Static slot imports are held");
                        edits.add(new Edit(begin(t),end(t),span(t),""));
                        return null;
                    }
                    return super.visitImport(t,ignored);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void ignored){
                    var p=getCurrentPath();var e=fn(p);
                    if(owner.equals(e.getEnclosingElement())){
                        if(allowed.contains(t))return super.visitMethodInvocation(t,ignored);
                        var n=e.getSimpleName().toString();
                        check(ACCESSORS.containsKey(n)&&ACCESSORS.get(n).equals(e.getReturnType().toString())
                              &&e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)
                              &&e.getParameters().isEmpty()&&t.getArguments().isEmpty()&&t.getTypeArguments().isEmpty()
                              &&t.getMethodSelect() instanceof MemberSelectTree,"Equipment slot enum, ordinal or live equipment operation held");
                        var m=(MemberSelectTree)t.getMethodSelect();
                        sites.add(n+":"+binding(child(child(p,m),m.getExpression())));
                    }else surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());
                    return super.visitMethodInvocation(t,ignored);
                }
                void permitOnlyBound(Tree t){
                    var e=sym(getCurrentPath());
                    if(owner.equals(e)||e instanceof VariableElement f&&owner.equals(f.getEnclosingElement()))
                        check(allowed.contains(t),"Equipment slot identity/type escapes scalar observation");
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void ignored){
                    permitOnlyBound(t);return super.visitIdentifier(t,ignored);
                }
                @Override public Void visitMemberSelect(MemberSelectTree t,Void ignored){
                    permitOnlyBound(t);return super.visitMemberSelect(t,ignored);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void ignored){
                    var e=fn(getCurrentPath());check(!owner.equals(e.getEnclosingElement()),"Equipment slot references held");
                    surrounding.add("ref:"+e.getEnclosingElement()+"#"+e);return super.visitMemberReference(t,ignored);
                }
                @Override public Void visitNewClass(NewClassTree t,Void ignored){
                    var e=fn(getCurrentPath());surrounding.add("new:"+e.getEnclosingElement()+"#"+e);return super.visitNewClass(t,ignored);
                }
                @Override public Void visitMethod(MethodTree t,Void ignored){
                    var e=fn(getCurrentPath());surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());return super.visitMethod(t,ignored);
                }
            }.scan(unit,null);
            check(!sites.isEmpty(),"No closed equipment slot metadata");
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean valid,String message){if(!valid)throw new IllegalArgumentException(message);}
}
