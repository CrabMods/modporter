package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.lang.model.element.*;

/**
 * Plan source changes for one verified old DeferredRegister declaration and all its private
 * alias slots. Never deletes the historical feature source or writes a project. The caller
 * must independently establish the project/dependency closure and atomic resource transaction.
 */
public final class TypedCenteredJigsawRegisterEdits {
    private static final String FEATURE="net.minecraft.world.level.levelgen.feature.StructureFeature";
    private static final String DEFERRED="net.minecraftforge.registries.DeferredRegister";
    private static final String MOD_BUS="net.minecraftforge.eventbus.api.IEventBus";
    private static final String REGOBJ="net.minecraftforge.registries.RegistryObject";
    private static final String TYPE="net.minecraft.world.level.levelgen.structure.StructureType<?>";
    private static final String COMPAT="com.modporter.compat.forge1182.jigsaw.CenteredJigsawCompatibility";
    private TypedCenteredJigsawRegisterEdits(){}

    public record Edit(long from,long to,String before,String after){}
    public record Plan(String sourceSha256,List<String> aliases,List<Edit> edits){}

    public static Optional<Plan> plan(Trees t,CompilationUnitTree unit,String snapshot,TreePath deferred,
       Map<TreePath,TypedCenteredJigsawProof.Match> suite) {
       if(suite.isEmpty() || deferred.getCompilationUnit()!=unit ||
          !(deferred.getLeaf() instanceof VariableTree variable))return Optional.empty();
       try { if(!unit.getSourceFile().getCharContent(true).toString().equals(snapshot))return Optional.empty(); }
       catch (java.io.IOException invalid){return Optional.empty();}
       if(!(t.getElement(deferred) instanceof VariableElement root))return Optional.empty();
       var aliases=new TreeSet<String>();var slots=new HashSet<Element>();
       var allowedRefs=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
       var allowedNativeTypeRoots=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
       var edits=new ArrayList<Edit>();
       if(!(variable.getInitializer() instanceof MethodInvocationTree creator)||creator.getArguments().size()!=2)return Optional.empty();
       allowedNativeTypeRoots.add(variable.getType());
       if(!span(t,unit,snapshot,variable.getType(),DEFERRED+"<"+TYPE+">",edits)||
          !span(t,unit,snapshot,creator.getArguments().get(0),"net.minecraft.core.Registry.STRUCTURE_TYPE_REGISTRY",edits))
           return Optional.empty();

       for(var row:suite.entrySet()){
         var path=row.getKey();
         if(path.getCompilationUnit()!=unit || !(path.getLeaf() instanceof VariableTree slot))return Optional.empty();
         var result=TypedCenteredJigsawRegistration.inspect(t,path,deferred,row.getValue());
         if(result.isEmpty()||!slots.add(result.get().entry())||!aliases.add(result.get().originalRegistryId()))return Optional.empty();
         var call=(MethodInvocationTree)slot.getInitializer();var select=(MemberSelectTree)call.getMethodSelect();
         allowedRefs.add(select.getExpression());allowedNativeTypeRoots.add(slot.getType());
         if(!span(t,unit,snapshot,slot.getType(),REGOBJ+"<"+TYPE+">",edits)||
            !span(t,unit,snapshot,call.getArguments().get(1),COMPAT+"::newAliasType",edits))
              return Optional.empty();
       }

       class Gate extends TreePathScanner<Void,Void>{
          boolean good=true;int busCalls=0;
          @Override public Void visitImport(ImportTree x,Void p){
             var q=x.getQualifiedIdentifier();
             var e=t.getElement(new TreePath(getCurrentPath(),q));
             if(e instanceof TypeElement type&&type.getQualifiedName().contentEquals(FEATURE)&&t.getPath(type)==null
                 &&!span(t,unit,snapshot,x,"",edits))good=false;
             // Import locations alone are not project source references.
             return null;
          }
          @Override public Void visitMethodInvocation(MethodInvocationTree x,Void p){
             var sel=x.getMethodSelect();
             if(x.getArguments().size()==1&&sel instanceof MemberSelectTree ms&&
                 t.getElement(new TreePath(new TreePath(getCurrentPath(),sel),ms.getExpression()))==root){
               var e=t.getElement(getCurrentPath());
               if(e instanceof ExecutableElement call&&call.getSimpleName().contentEquals("register")&&
                  call.getEnclosingElement() instanceof TypeElement type&&type.getQualifiedName().contentEquals(DEFERRED)&&
                  t.getPath(type)==null&&call.getParameters().size()==1&&call.getParameters().get(0).asType().toString().equals(MOD_BUS)){
                   allowedRefs.add(ms.getExpression());busCalls++;
               }
             }
             return super.visitMethodInvocation(x,p);
          }
          @Override public Void visitIdentifier(IdentifierTree x,Void p){ check(x);return super.visitIdentifier(x,p); }
          @Override public Void visitMemberSelect(MemberSelectTree x,Void p){ check(x);return super.visitMemberSelect(x,p); }
          private void check(Tree leaf){
            var p=getCurrentPath();
            var e=t.getElement(p);
            if(e==null)return;
            if(slots.contains(e)||e.equals(root)&&!allowedRefs.contains(leaf))good=false;
            if(e instanceof TypeElement type&&type.getQualifiedName().contentEquals(FEATURE)){
              boolean editCovers=false;
              for(var q=p;q!=null;q=q.getParentPath())if(allowedNativeTypeRoots.contains(q.getLeaf())){editCovers=true;break;}
              if(!editCovers)good=false;
            }
          }
       }
       var gate=new Gate();gate.scan(unit,null);
       if(!gate.good||gate.busCalls!=1)return Optional.empty();
       edits.sort(Comparator.comparingLong(Edit::from));
       long last=0;
       for(var e:edits){if(last>e.from)return Optional.empty();last=e.to;}
       try {
          var sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(snapshot.getBytes(StandardCharsets.UTF_8)));
          return Optional.of(new Plan(sha,List.copyOf(aliases),List.copyOf(edits)));
       }catch(Exception impossible){throw new IllegalStateException(impossible);}
    }
    private static boolean span(Trees t,CompilationUnitTree u,String original,Tree node,String after,List<Edit> edits){
      var sp=t.getSourcePositions();long from=sp.getStartPosition(u,node),to=sp.getEndPosition(u,node);
      if(from<0||to<=from||to>original.length())return false;
      edits.add(new Edit(from,to,original.substring((int)from,(int)to),after));return true;
    }
}
