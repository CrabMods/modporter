package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** Attributes only the native registry overload and its live read-only view. */
final class NativeLootRegistrationJavacPair {
    static final String OLD="net.minecraft.world.storage.loot.LootTableList";
    static final String NEW="net.minecraft.loot.LootTables";
    static final String RESOURCE="net.minecraft.util.ResourceLocation";
    private static final String SET="java.util.Set<"+RESOURCE+">";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> calls,List<String> surrounding) {}

    static Proof inspect(List<Path> paths,String filename,String source,boolean legacy,NativeRegistryCompilerCompanions.Scope scope)throws Exception{
        String owner=legacy?OLD:NEW;
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,paths);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=NativeRegistryCompilerCompanions.unit(filename,source);
            var javac=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=javac.parse();javac.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Loot registration attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(javac);var unit=units.iterator().next();
            var edits=new ArrayList<Edit>();var calls=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var selectors=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            new TreePathScanner<Void,Void>(){
                void require(boolean x){if(!x)throw new IllegalArgumentException("Expected direct native LootTables static registration or live-view use");}
                Element symbol(TreePath p){return trees.getElement(p);}
                TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
                boolean isOwner(Element e){return e instanceof TypeElement&&e.toString().equals(owner)&&trees.getPath(e)==null;}
                boolean owned(Element e){return e!=null&&isOwner(e.getEnclosingElement());}
                void edit(Tree t,String replacement){
                    long a=trees.getSourcePositions().getStartPosition(unit,t),z=trees.getSourcePositions().getEndPosition(unit,t);
                    require(a>=0&&z>a&&z<=source.length());
                    String old=source.substring((int)a,(int)z);
                    require(!old.contains("//")&&!old.contains("/*"));
                    if(!old.equals(replacement))edits.add(new Edit((int)a,(int)z,old,replacement));
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var name=t.getQualifiedIdentifier();
                    if(name.toString().equals(owner)&&!t.isStatic()){
                        require(isOwner(symbol(child(getCurrentPath(),name))));
                        if(legacy)edit(name,NEW);
                        return null;
                    }
                    require(!t.isStatic()||!name.toString().startsWith(owner+"."));
                    return super.visitImport(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var sym=symbol(p);
                    if(!owned(sym)){
                        if(sym instanceof ExecutableElement)surrounding.add(sym.getEnclosingElement()+":"+sym.getSimpleName()+":"+sym.asType());
                        return super.visitMethodInvocation(t,v);
                    }
                    require(sym instanceof ExecutableElement&&t.getTypeArguments().isEmpty()&&t.getMethodSelect() instanceof MemberSelectTree);
                    var fn=(ExecutableElement)sym;var select=(MemberSelectTree)t.getMethodSelect();
                    require(fn.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))&&
                        isOwner(symbol(child(child(p,select),select.getExpression()))));
                    String kind=select.getIdentifier().toString();
                    boolean registration=kind.equals("register");
                    if(registration){
                        require(fn.getParameters().size()==1&&t.getArguments().size()==1&&
                            fn.getParameters().get(0).asType().toString().equals(RESOURCE)&&fn.getReturnType().toString().equals(RESOURCE));
                    }else require(kind.equals(legacy?"getAll":"getReadOnlyLootTables")&&fn.getParameters().isEmpty()&&t.getArguments().isEmpty()&&
                          fn.getReturnType().toString().equals(SET));
                    if(legacy){
                        String receiver=select.getExpression().toString();
                        require(receiver.equals("LootTableList")||receiver.equals(OLD));
                        edit(select,(receiver.equals(OLD)?NEW:"LootTables")+"."+(registration?"register":"getReadOnlyLootTables"));
                    }
                    calls.add(registration?"registerResourceLocation":"immutableLiveView");
                    selectors.add(select);selectors.add(select.getExpression());
                    return super.visitMethodInvocation(t,v);
                }
                void noEscape(Tree t){var sym=symbol(getCurrentPath());if(isOwner(sym)||owned(sym))require(selectors.contains(t));}
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){noEscape(t);return super.visitMemberReference(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){noEscape(t);return super.visitMemberSelect(t,v);}
                @Override public Void visitIdentifier(IdentifierTree t,Void v){noEscape(t);return super.visitIdentifier(t,v);}
            }.scan(unit,null);
            NativeRegistryCompilerCompanions.verifyUses(unit,trees,scope,Set.of());
            if(calls.isEmpty())throw new IllegalArgumentException("No exact native loot-table method attributed");
            edits.sort(Comparator.comparingInt(Edit::start).reversed());
            return new Proof(List.copyOf(edits),List.copyOf(calls),List.copyOf(surrounding));
        }
    }
}
