package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

final class NativeObjectHolderJavacPair {
    static final String OLD="net.minecraftforge.fml.common.registry.GameRegistry.ObjectHolder", NEW="net.minecraftforge.registries.ObjectHolder";
    private static final Set<String> ROLES=Set.of("net.minecraft.block.Block","net.minecraft.util.SoundEvent");
    record Edit(int start,int end,String expected,String replacement) {}
    record Slot(String field,String role,String resource,String initializer) {}
    record Proof(List<Edit> edits,String holder,String namespace,List<Slot> slots) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception{
        return inspect(libs,filename,raw,legacy,false);
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean joint)throws Exception{
        return inspect(libs,filename,raw,legacy,joint,NativeRegistryCompilerCompanions.Scope.empty());
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean joint,NativeRegistryCompilerCompanions.Scope support)throws Exception{
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,NativeRegistryCompilerCompanions.units(input,support));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native object holder attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var unit=units.iterator().next();
            check(NativeRegistryCompilerCompanions.isPrimary(unit,input));
            var allowedFactories=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();var slots=new ArrayList<Slot>();
            var approved=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var nativeType=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(nativeType)==null);
            var c=new Object(){
                int begin(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){int a=begin(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                void edit(Tree t,String post){if(legacy)edits.add(new Edit(begin(t),end(t),span(t),post));}
                TreePath annotationType(TreePath p){
                    var a=(AnnotationTree)p.getLeaf();return child(p,a.getAnnotationType());
                }
                boolean holder(TreePath p){
                    return nativeType.equals(trees.getElement(annotationType(p)));
                }
                boolean annotationNamed(TreePath p,ModifiersTree m,String name){
                    var mp=child(p,m);
                    return m.getAnnotations().stream().anyMatch(a->{
                        var sym=trees.getElement(annotationType(child(mp,a)));
                        return sym!=null&&sym.toString().equals(name);
                    });
                }
                TreePath annotation(TreePath pp,ModifiersTree m){
                    TreePath out=null;
                    var mp=child(pp,m);
                    for(var a:m.getAnnotations()){
                        var ap=child(mp,a);
                        if(holder(ap)){check(out==null);out=ap;}
                    }
                    return out;
                }
                String value(TreePath p){
                    approved.add(p.getLeaf());
                    var args=((AnnotationTree)p.getLeaf()).getArguments();
                    check(args.size()==1);
                    var arg=child(p,args.get(0));
                    if(arg.getLeaf() instanceof AssignmentTree a){
                        check(a.getVariable().toString().equals("value"));
                        arg=child(arg,a.getExpression());
                    }
                    var x=NativeRegistryCompilerCompanions.string(arg,trees,support.enabled());
                    var type=annotationType(p).getLeaf();var spelling=span(type);
                    if(!spelling.equals("ObjectHolder")){
                        check(spelling.equals(OLD)||spelling.equals(NEW)||spelling.equals("GameRegistry.ObjectHolder"));
                        edit(type,NEW);
                    }
                    return x;
                }
            };
            var root=new TreePath(unit);
            check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree);
            var top=(ClassTree)unit.getTypeDecls().get(0);
            var hosts=new ArrayList<TreePath>();
            new TreePathScanner<Void,Void>(){
                @Override public Void visitClass(ClassTree t,Void n){
                    var p=getCurrentPath();
                    if(c.annotation(p,t.getModifiers())!=null)hosts.add(p);
                    return super.visitClass(t,n);
                }
            }.scan(unit,null);
            check(hosts.size()==1);
            var cp=hosts.get(0);var holder=(ClassTree)cp.getLeaf();boolean nested=holder!=top;
            check(!nested||cp.getParentPath().getLeaf()==top);
            var flags=holder.getModifiers().getFlags();
            var subscriber="net.minecraftforge.fml.common.Mod.EventBusSubscriber";
            var subscribe=legacy?"net.minecraftforge.fml.common.eventhandler.SubscribeEvent":"net.minecraftforge.eventbus.api.SubscribeEvent";
            boolean alsoSubscribes=joint&&c.annotationNamed(cp,holder.getModifiers(),subscriber);
            var required=nested?Set.of(Modifier.PUBLIC,Modifier.STATIC):Set.of(Modifier.PUBLIC);
            var possible=EnumSet.copyOf(required);possible.add(Modifier.FINAL);
            check(holder.getKind()==Tree.Kind.CLASS&&flags.containsAll(required)&&possible.containsAll(flags)&&
                holder.getExtendsClause()==null&&holder.getImplementsClause().isEmpty()&&holder.getTypeParameters().isEmpty()&&
                holder.getModifiers().getAnnotations().size()==(alsoSubscribes?2:1));
            var classTag=Objects.requireNonNull(c.annotation(cp,holder.getModifiers()));
            var namespace=c.value(classTag);
            check(namespace.matches("[a-z][a-z0-9_]{1,63}"));
            var distinct=new HashSet<String>();
            for(var member:holder.getMembers()){
                if(member instanceof MethodTree f){
                    if(alsoSubscribes&&c.annotationNamed(child(cp,f),f.getModifiers(),subscribe))continue;
                    check(f.getReturnType()==null&&c.end(f)<0);continue;
                }
                if(joint&&member instanceof ClassTree childOwner&&
                    c.annotationNamed(child(cp,childOwner),childOwner.getModifiers(),subscriber))continue;
                check(member instanceof VariableTree);
                var v=(VariableTree)member;var vp=child(cp,v);var field=(VariableElement)trees.getElement(vp);
                var role=field.asType().toString();
                if(alsoSubscribes&&!v.getModifiers().getFlags().contains(Modifier.PUBLIC)){
                    // The independent registry proof permits only zero-initialized int bookkeeping.
                    continue;
                }
                check(ROLES.contains(role));
                check(v.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))&&
                    v.getInitializer()!=null);
                var initializer=NativeRegistryCompilerCompanions.nullFactory(child(vp,v.getInitializer()),trees,support,allowedFactories);
                var attr=c.annotation(vp,v.getModifiers());
                check(v.getModifiers().getAnnotations().size()==(attr==null?0:1));
                String name=v.getName().toString(), alias;
                if(attr==null){
                    check(name.matches("[A-Z][A-Z0-9_]*"));
                    alias=namespace+":"+name.toLowerCase(Locale.ROOT);
                }else{
                    var literal=c.value(attr);
                    if(literal.contains(":")){
                        check(literal.startsWith(namespace+":"));
                        alias=literal;
                    } else alias=namespace+":"+literal;
                }
                check(alias.matches("[a-z][a-z0-9_]{1,63}:[a-z0-9_][a-z0-9_./-]*")&&distinct.add(role+":"+alias));
                slots.add(new Slot(name,role,alias,initializer));
            }
            check(!slots.isEmpty());
            for(var i:unit.getImports()){
                var ip=child(child(root,i),i.getQualifiedIdentifier());
                if(legacy&&nativeType.equals(trees.getElement(ip))){
                    check(!i.isStatic()&&!i.getQualifiedIdentifier().toString().endsWith(".*"));
                    c.edit(i.getQualifiedIdentifier(),NEW);
                }
            }
            new TreePathScanner<Void,Void>(){
                @Override public Void visitAnnotation(AnnotationTree a,Void n){
                    if(c.holder(getCurrentPath()))check(approved.contains(a));
                    return super.visitAnnotation(a,n);
                }
            }.scan(unit,null);
            NativeRegistryCompilerCompanions.verifyUses(unit,trees,support,allowedFactories);
            return new Proof(List.copyOf(edits),((TypeElement)trees.getElement(cp)).getQualifiedName().toString(),namespace,List.copyOf(slots));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean b){if(!b)throw new IllegalArgumentException("Expected one native ObjectHolder with literal namespace and closed null-initialized Block/Sound slots");}
}
