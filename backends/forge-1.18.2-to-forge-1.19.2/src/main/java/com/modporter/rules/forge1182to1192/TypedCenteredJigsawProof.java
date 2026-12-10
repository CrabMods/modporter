package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import javax.lang.model.element.*;

/** A narrow native shape proof; this never authorizes rewriting public or externally consumed ABI. */
public final class TypedCenteredJigsawProof {
  private static final String GEN="net.minecraft.world.level.levelgen.";
  private static final String SF=GEN+"feature.StructureFeature";
  private static final String CFG=GEN+"feature.configurations.JigsawConfiguration";
  private static final String ST=GEN+"structure.";
  private static final String CTX=ST+"pieces.PieceGeneratorSupplier.Context";
  private static final String POST=ST+"PostPlacementProcessor";
  private static final String POS="net.minecraft.core.BlockPos";
  private static final String VEC="net.minecraft.core.Vec3i";
  private static final String CHUNK="net.minecraft.world.level.ChunkPos";
  private static final String CG="net.minecraft.world.level.chunk.ChunkGenerator";
  private static final String HEIGHT=GEN+"Heightmap.Types";
  private static final String STEP=GEN+"GenerationStep.Decoration";
  private static final String PLACEMENT=ST+"pools.JigsawPlacement";
  private static final String PIECE=ST+"PoolElementStructurePiece";

  private TypedCenteredJigsawProof() {}
  public record Match(String exactAuthorClass, boolean exportsPublicType) {}

  public static Optional<Match> verify(Trees t, TreePath cls) {
    if(!(cls.getLeaf() instanceof ClassTree c) || !(t.getElement(cls) instanceof TypeElement author)
        || author.getNestingKind()!=NestingKind.TOP_LEVEL || c.getKind()!=Tree.Kind.CLASS
        || !c.getTypeParameters().isEmpty() || !c.getImplementsClause().isEmpty()
        || !c.getPermitsClause().isEmpty() || c.getExtendsClause()==null) return Optional.empty();
    var parent=path(cls,c.getExtendsClause());
    if(!(parent.getLeaf() instanceof ParameterizedTypeTree pp) || pp.getTypeArguments().size()!=1
        || !sameClass(t,path(parent,pp.getType()),SF)
        || !sameClass(t,path(parent,pp.getTypeArguments().get(0)),CFG))return Optional.empty();
    if(c.getMembers().size()!=3 || !c.getModifiers().getAnnotations().isEmpty())return Optional.empty();
    TreePath ctor=null, step=null, generate=null;
    for(var node:c.getMembers()){
      if(!(node instanceof MethodTree m) || m.getBody()==null || !m.getTypeParameters().isEmpty() || !m.getThrows().isEmpty())return Optional.empty();
      var mp=path(cls,m);
      if(m.getName().contentEquals("<init>"))ctor=mp;
      else if(m.getName().contentEquals("step"))step=mp;
      else if(m.getModifiers().getFlags().contains(Modifier.STATIC))generate=mp;
      else return Optional.empty();
    }
    if(ctor==null||step==null||generate==null)return Optional.empty();
    var ct=(MethodTree)ctor.getLeaf();var sl=(MethodTree)step.getLeaf();var g=(MethodTree)generate.getLeaf();
    if(!ct.getParameters().isEmpty()||!sl.getParameters().isEmpty()||g.getParameters().size()!=1
        || !ct.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC))
        || !sl.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC))
        || !g.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC,Modifier.STATIC))
        || !annotations(t,ctor,Set.of()) || !annotations(t,step,Set.of("java.lang.Override"))
        || !annotations(t,generate,Set.of("org.jetbrains.annotations.NotNull")))return Optional.empty();
    var cs=ct.getBody().getStatements();var st=sl.getBody().getStatements();var gs=g.getBody().getStatements();
    if(cs.size()!=1||st.size()!=1||gs.size()!=4)return Optional.empty();
    if(!(cs.get(0) instanceof ExpressionStatementTree init)||
       !(init.getExpression() instanceof MethodInvocationTree sup)||sup.getArguments().size()!=3)return Optional.empty();
    var initPath=path(path(ctor,ct.getBody()),init);var supPath=path(initPath,sup);
    var cargs=sup.getArguments();
    if(!owned(t,supPath,SF,"<init>",3)
        || !owned(t,path(supPath,cargs.get(0)),CFG,"CODEC",-1)
        || !Objects.equals(t.getElement(path(supPath,cargs.get(1))),t.getElement(generate))
        || !owned(t,path(supPath,cargs.get(2)),POST,"NONE",-1))return Optional.empty();
    if(!(st.get(0) instanceof ReturnTree sr)||
        !owned(t,path(path(path(step,sl.getBody()),sr),sr.getExpression()),STEP,"SURFACE_STRUCTURES",-1))return Optional.empty();
    var body=path(generate,g.getBody());
    if(!(gs.get(0) instanceof VariableTree p) || !(gs.get(1) instanceof VariableTree h)
        || !(gs.get(2) instanceof ExpressionStatementTree stmt)
        || !(stmt.getExpression() instanceof AssignmentTree assign)
        || !(gs.get(3) instanceof ReturnTree ret))return Optional.empty();
    var pp0=path(body,p);var hh=path(body,h);var ctx=t.getElement(path(generate,g.getParameters().get(0)));
    var pos=t.getElement(pp0);var max=t.getElement(hh);
    if(ctx==null||pos==null||max==null||p.getInitializer()==null||h.getInitializer()==null)return Optional.empty();
    var place=invoke(t,path(pp0,p.getInitializer()),CHUNK,"getMiddleBlockPosition",1);
    if(place==null||!literal(arg(place,0),0)||!context(t,recv(place),ctx,"chunkPos"))return Optional.empty();
    var height=invoke(t,path(hh,h.getInitializer()),CG,"getFirstFreeHeight",4);
    if(height==null||!context(t,recv(height),ctx,"chunkGenerator")
        || !ref(t,recv(invoke(t,arg(height,0),VEC,"getX",0)),pos)
        || !ref(t,recv(invoke(t,arg(height,1),VEC,"getZ",0)),pos)
        || !owned(t,arg(height,2),HEIGHT,"WORLD_SURFACE_WG",-1)
        || !context(t,arg(height,3),ctx,"heightAccessor"))return Optional.empty();
    var ap=path(path(body,stmt),assign);
    var above=invoke(t,path(ap,assign.getExpression()),POS,"above",1);
    if(!ref(t,path(ap,assign.getVariable()),pos)||!ref(t,recv(above),pos)||!ref(t,arg(above,0),max))return Optional.empty();
    var call=invoke(t,path(path(body,ret),ret.getExpression()),PLACEMENT,"addPieces",5);
    if(call==null||!ref(t,arg(call,0),ctx)||!owned(t,arg(call,1),PIECE,"<init>",6)
       ||!ref(t,arg(call,2),pos)||!literal(arg(call,3),false)||!literal(arg(call,4),false))return Optional.empty();
    return Optional.of(new Match(author.getQualifiedName().toString(),author.getModifiers().contains(Modifier.PUBLIC)));
  }

  private static TreePath path(TreePath p,Tree n){return p==null||n==null?null:new TreePath(p,n);}
  private static TreePath arg(TreePath p,int i){return p==null?null:path(p,((MethodInvocationTree)p.getLeaf()).getArguments().get(i));}
  private static TreePath recv(TreePath p){
    if(p==null)return null;
    var sel=((MethodInvocationTree)p.getLeaf()).getMethodSelect();
    return sel instanceof MemberSelectTree m?path(path(p,sel),m.getExpression()):null;
  }
  private static TreePath invoke(Trees t,TreePath p,String owner,String name,int arity){
    return p!=null&&p.getLeaf() instanceof MethodInvocationTree m&&m.getTypeArguments().isEmpty()&&m.getArguments().size()==arity
       &&owned(t,p,owner,name,arity)?p:null;
  }
  private static boolean context(Trees t,TreePath p,Element ctx,String n){return ref(t,recv(invoke(t,p,CTX,n,0)),ctx);}
  private static boolean literal(TreePath p,Object x){return p!=null&&p.getLeaf() instanceof LiteralTree l&&Objects.equals(l.getValue(),x);}
  private static boolean ref(Trees t,TreePath p,Element e){return p!=null&&p.getLeaf() instanceof IdentifierTree&&Objects.equals(t.getElement(p),e);}
  private static boolean sameClass(Trees t,TreePath p,String f){
    return p!=null&&t.getElement(p) instanceof TypeElement e&&e.getQualifiedName().contentEquals(f)&&t.getPath(e)==null;
  }
  private static boolean owned(Trees t,TreePath p,String owner,String n,int count){
    if(p==null)return false;
    var e=t.getElement(p);
    if(e==null||!e.getSimpleName().contentEquals(n)||!(e.getEnclosingElement() instanceof TypeElement ty)
        || !ty.getQualifiedName().contentEquals(owner)||t.getPath(ty)!=null)return false;
    return count<0?e.getKind()==ElementKind.FIELD||e.getKind()==ElementKind.ENUM_CONSTANT:
      e instanceof ExecutableElement f&&f.getParameters().size()==count;
  }
  private static boolean annotations(Trees t,TreePath p,Set<String> allowed){
    var owner=t.getElement(p);
    return owner!=null&&owner.getAnnotationMirrors().stream().allMatch(m->
      m.getElementValues().isEmpty()&&m.getAnnotationType().asElement() instanceof TypeElement e
          &&allowed.contains(e.getQualifiedName().toString())&&t.getPath(e)==null);
  }
}
