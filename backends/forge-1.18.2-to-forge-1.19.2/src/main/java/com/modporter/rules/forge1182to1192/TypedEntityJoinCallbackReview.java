package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Syntax-and-type review only. No classpath, runtime, or write authorization is inferred from a finding. */
final class TypedEntityJoinCallbackReview {
    private static final String OLD="net.minecraftforge.event.entity.EntityJoinWorldEvent";
    private static final String TARGET="net.minecraftforge.event.entity.EntityJoinLevelEvent";
    private static final String BUS="net.minecraftforge.eventbus.api.IEventBus";
    private static final String FORGE="net.minecraftforge.common.MinecraftForge";
    private static final String EVENT="net.minecraftforge.eventbus.api.Event";
    private static final String CANCELABLE="net.minecraftforge.eventbus.api.Cancelable";
    private static final String PRIORITY="net.minecraftforge.eventbus.api.EventPriority";
    private static final String ENTITY_EVENT="net.minecraftforge.event.entity.EntityEvent";
    private static final String ENTITY="net.minecraft.world.entity.Entity";
    private static final String LEVEL="net.minecraft.world.level.Level";
    private static final String OLD_BLOCK="net.minecraftforge.event.world.BlockEvent";
    private static final String TARGET_BLOCK="net.minecraftforge.event.level.BlockEvent";
    private static final String STATE="net.minecraft.world.level.block.state.BlockState";
    private static final String ACCESSOR="net.minecraft.world.level.LevelAccessor";
    private static final String POSITION="net.minecraft.core.BlockPos";
    private static final String TICK="net.minecraftforge.event.TickEvent";
    private static final String PLAYER_EVENT="net.minecraftforge.event.entity.player.PlayerEvent";
    private static final String PLAYER="net.minecraft.world.entity.player.Player";
    private static final String SERVER_PLAYER="net.minecraft.server.level.ServerPlayer";
    private static final String TRACKING=PLAYER_EVENT+".StartTracking";
    private static final String CLONE=PLAYER_EVENT+".Clone";
    private static final String LOGOUT=PLAYER_EVENT+".PlayerLoggedOutEvent";
    private static final String COMPOUND_TAG="net.minecraft.nbt.CompoundTag";
    private static final String POTION_EVENT="net.minecraftforge.event.entity.living.PotionEvent";
    private static final String MOB_EFFECT_EVENT="net.minecraftforge.event.entity.living.MobEffectEvent";
    private static final String OLD_ADDED=POTION_EVENT+".PotionAddedEvent";
    private static final String TARGET_ADDED=MOB_EFFECT_EVENT+".Added";
    private static final String MOB_EFFECT_INSTANCE="net.minecraft.world.effect.MobEffectInstance";
    private static final String FORGE_LIVING_EVENT="net.minecraftforge.event.entity.living.LivingEvent";
    private static final String LIVING_ENTITY="net.minecraft.world.entity.LivingEntity";
    private static final Map<String,String> ADDED_GETTERS=Map.of("getPotionEffect","getEffectInstance",
        "getOldPotionEffect","getOldEffectInstance","getPotionSource","getEffectSource","getEntityLiving","getEntity");
    private static final String OLD_LEAVE="net.minecraftforge.event.entity.EntityLeaveWorldEvent";
    private static final String TARGET_LEAVE="net.minecraftforge.event.entity.EntityLeaveLevelEvent";
    private static final String WORLD_EVENT="net.minecraftforge.event.world.WorldEvent";
    private static final String LEVEL_EVENT="net.minecraftforge.event.level.LevelEvent";
    private static final String OLD_CHUNK="net.minecraftforge.event.world.ChunkEvent";
    private static final String TARGET_CHUNK="net.minecraftforge.event.level.ChunkEvent";
    private static final String CHUNK_ACCESS="net.minecraft.world.level.chunk.ChunkAccess";
    private static final String CHUNK_POS="net.minecraft.world.level.ChunkPos";
    private static final String SERVER_LEVEL="net.minecraft.server.level.ServerLevel";
    private static final String SNAPSHOT="net.minecraftforge.common.util.BlockSnapshot";

    /** Exact, independently tested callback contracts; this is not a general FQN migration switch. */
    enum Scope {
        ENTITY_JOIN(OLD,TARGET,"EntityJoinWorldEvent","EntityJoinLevelEvent",null,null),
        BLOCK_PLACE(OLD_BLOCK+".EntityPlaceEvent",TARGET_BLOCK+".EntityPlaceEvent",
            "EntityPlaceEvent","EntityPlaceEvent",OLD_BLOCK,TARGET_BLOCK),
        LEVEL_TICK(TICK+".WorldTickEvent",TICK+".LevelTickEvent","WorldTickEvent","LevelTickEvent",TICK,TICK),
        LEVEL_LIFETIME(WORLD_EVENT,LEVEL_EVENT,"WorldEvent","LevelEvent",WORLD_EVENT,LEVEL_EVENT),
        ENTITY_LEAVE(OLD_LEAVE,TARGET_LEAVE,"EntityLeaveWorldEvent","EntityLeaveLevelEvent",null,null),
        PLAYER_TRACKING(TRACKING,TRACKING,"StartTracking","StartTracking",PLAYER_EVENT,PLAYER_EVENT),
        CHUNK_LIFETIME(OLD_CHUNK,TARGET_CHUNK,"ChunkEvent","ChunkEvent",OLD_CHUNK,TARGET_CHUNK),
        PLAYER_CLONE(CLONE,CLONE,"Clone","Clone",PLAYER_EVENT,PLAYER_EVENT),
        PLAYER_LOGOUT(LOGOUT,LOGOUT,"PlayerLoggedOutEvent","PlayerLoggedOutEvent",PLAYER_EVENT,PLAYER_EVENT),
        EFFECT_ADDED(OLD_ADDED,TARGET_ADDED,"PotionAddedEvent","Added",POTION_EVENT,MOB_EFFECT_EVENT);
        final String oldOwner,targetOwner,oldSimple,targetSimple,oldUmbrella,targetUmbrella;
        Scope(String oldOwner,String targetOwner,String oldSimple,String targetSimple,String oldUmbrella,String targetUmbrella){
            this.oldOwner=oldOwner;this.targetOwner=targetOwner;this.oldSimple=oldSimple;
            this.targetSimple=targetSimple;this.oldUmbrella=oldUmbrella;this.targetUmbrella=targetUmbrella;
        }
    }
    record Span(String path,String digest,int start,int end,String before,String after) {}
    record Callback(String path,long line,String identity,boolean closed,String reason,List<Span> shapeSpans) {}
    private record Method(HistoricJavaAttribution.Unit u,TreePath path,MethodTree syntax,ExecutableElement symbol,VariableElement param){}
    private record Use(HistoricJavaAttribution.Unit u,TreePath path) {}
    private record Edge(Use use,TreePath tokenType) {}
    private record ExactServerGuard(TreePath exactClass, Tree classGetter, Tree actorGetter) {}
    private static final class Hold extends RuntimeException {Hold(String why){super(why);}}

    static List<Callback> review(List<HistoricJavaAttribution.Unit> units,boolean target) {
        return review(units,target,Scope.ENTITY_JOIN);
    }

    static List<Callback> review(List<HistoricJavaAttribution.Unit> units,boolean target,Scope scope) {
        String owner=target?scope.targetOwner:scope.oldOwner;
        String umbrella=target?scope.targetUmbrella:scope.oldUmbrella;
        boolean clone=scope==Scope.PLAYER_CLONE;
        boolean logout=scope==Scope.PLAYER_LOGOUT;
        boolean playerScope=clone||logout||scope==Scope.PLAYER_TRACKING;
        boolean added=scope==Scope.EFFECT_ADDED;
        String nextGetter=playerScope||added?"getEntity":"getLevel";
        String getter=target?nextGetter:playerScope?"getPlayer":added?"getEntityLiving":"getWorld";
        boolean chunk=scope==Scope.CHUNK_LIFETIME;
        boolean lifetime=scope==Scope.LEVEL_LIFETIME||chunk;
        String actorOwner=chunk?(target?LEVEL_EVENT:WORLD_EVENT):playerScope?PLAYER_EVENT:owner;
        var methods=new ArrayList<Method>();
        var uses=new HashMap<Element,List<Use>>();
        var typeUses=new ArrayList<Use>();
        var nominalObservers=new ArrayList<Use>();
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethod(MethodTree tree,Void unused){
                var path=getCurrentPath();
                if(u.trees().getElement(path) instanceof ExecutableElement e && e.getParameters().size()==1){
                    var param=e.getParameters().get(0);
                    if(relevantLeaf(u,param.asType(),owner,scope))methods.add(new Method(u,path,tree,e,param));
                }
                return super.visitMethod(tree,unused);
            }
            @Override public Void visitMemberReference(MemberReferenceTree tree,Void unused){
                recordSymbol(getCurrentPath());
                return super.visitMemberReference(tree,unused);
            }
            @Override public Void visitMemberSelect(MemberSelectTree tree,Void unused){
                recordSymbol(getCurrentPath());
                return super.visitMemberSelect(tree,unused);
            }
            @Override public Void visitIdentifier(IdentifierTree tree,Void unused){
                recordSymbol(getCurrentPath());
                return super.visitIdentifier(tree,unused);
            }
            private void recordSymbol(TreePath path){
                var e=u.trees().getElement(path);
                if(e instanceof ExecutableElement x) {
                    var usage=new Use(u,path);
                    uses.computeIfAbsent(e,ignored->new ArrayList<>()).add(usage);
                    if(observesPrivateSignature(u,x))nominalObservers.add(usage);
                }
                if(e instanceof TypeElement eType&&(relevantLeaf(u,eType.asType(),owner,scope)||
                    umbrella!=null&&scope!=Scope.LEVEL_TICK&&!playerScope&&type(u,eType.asType(),umbrella)))typeUses.add(new Use(u,path));
            }
        }.scan(u.tree(),null);

        var out=new ArrayList<Callback>();
        var proof=new ArrayList<Span>();
        var authorizedUses=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
        boolean allClosed=true;
        for(var method:methods){
            var u=method.u;
            long line=u.tree().getLineMap().getLineNumber(u.trees().getSourcePositions().getStartPosition(u.tree(),method.syntax));
            var symbolOwner=(TypeElement)method.symbol.getEnclosingElement();
            String identity=symbolOwner.getQualifiedName()+"#"+method.symbol.getSimpleName();
            try{
                require(!symbolOwner.getQualifiedName().isEmpty(),"local or anonymous listener owner");
                require(nominalObservers.isEmpty(),"project uses native Java private method metadata or MethodHandles lookup");
                var modifiers=method.symbol.getModifiers();
                require(modifiers.containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))&&
                    !modifiers.contains(Modifier.SYNCHRONIZED)&&method.symbol.getReturnType().getKind()==TypeKind.VOID&&
                    method.syntax.getBody()!=null&&method.symbol.getAnnotationMirrors().isEmpty(),
                    "externally callable or annotated listener signature; no nominal ABI rewrite");
                var eventType=((DeclaredType)method.param.asType()).asElement();
                boolean canceled=eventType.getAnnotationMirrors().stream().anyMatch(a->type(u,a.getAnnotationType(),CANCELABLE));
                if(scope!=Scope.LEVEL_TICK&&!lifetime&&scope!=Scope.ENTITY_LEAVE&&!playerScope&&!added)
                    require(canceled,"native event no longer promises cancellation");
                if(scope==Scope.LEVEL_TICK)require(serverDominated(method,owner,target?"level":"world"),
                    "no side-effect-free initial ServerLevel or !isClientSide guard for the entire callback");
                String leaf=lifetime?((TypeElement)eventType).getQualifiedName().toString():owner;
                boolean exactServer=lifetime||scope==Scope.ENTITY_LEAVE||playerScope;
                ExactServerGuard guarded=added?existingEffectServerGuard(method,leaf,getter):
                    exactServer?existingExactServerGuard(method,leaf,actorOwner,getter,playerScope?SERVER_PLAYER:SERVER_LEVEL):null;
                require(!added||guarded!=null,"existing exact Added class and its native unbound ServerLevel owner guard required");
                require(!chunk||guarded!=null&&hasUnboundActorGuard(method),
                    "existing exact stock class and unbound ServerLevel guard required; no live level escape");
                require(!clone||guarded!=null&&hasUnboundActorGuard(method),
                    "existing exact stock class and unbound ServerPlayer guard required; no clone actor escape");
                require(!exactServer||guarded!=null,playerScope?
                    "existing exact stock class check and ensuing ServerPlayer gate are required before any author effects":
                    "existing exact stock class check and ensuing ServerLevel gate are required before any author effects");
                var candidates=uses.getOrDefault(method.symbol,List.of());
                require(candidates.size()==1,"callback must have exactly one static, attributed registration edge");
                var edge=edge(method,candidates.get(0),leaf,scope);
                var paramType=method.syntax.getParameters().get(0).getType();
                require(paramType instanceof IdentifierTree||paramType instanceof MemberSelectTree,"unsupported nominal callback type syntax");
                authorizeType(u,new TreePath(new TreePath(method.path,method.syntax.getParameters().get(0)),paramType),umbrella,authorizedUses);
                authorizeType(edge.use.u,edge.tokenType,umbrella,authorizedUses);
                var spans=new ArrayList<Span>();
                if(guarded!=null)authorizeType(u,guarded.exactClass,umbrella,authorizedUses);
                if(!target){
                    if(lifetime){
                        lifetimeType(u,paramType,leaf,scope,spans);
                        lifetimeType(edge.use.u,edge.tokenType.getLeaf(),leaf,scope,spans);
                        lifetimeType(u,guarded.exactClass.getLeaf(),leaf,scope,spans);
                    } else if(!playerScope) {
                        replacementType(u,paramType,scope,spans);
                        replacementType(edge.use.u,edge.tokenType.getLeaf(),scope,spans);
                        if(guarded!=null)replacementType(u,guarded.exactClass.getLeaf(),scope,spans);
                    }
                }
                var cloneWrites=new int[]{0};
                var addedReads=new int[]{0};
                var scanRoot=new TreePath(method.path,method.syntax.getBody());
                new TreePathScanner<Void,Void>(){
                    @Override public Void visitIdentifier(IdentifierTree tree,Void unused){
                        var p=getCurrentPath();
                        if(!method.param.equals(u.trees().getElement(p)))return super.visitIdentifier(tree,unused);
                        for(var q=p.getParentPath();q!=null&&q.getLeaf()!=method.syntax;q=q.getParentPath())
                            require(!(q.getLeaf() instanceof LambdaExpressionTree)&&!(q.getLeaf() instanceof ClassTree),
                                "event handle escapes the synchronous listener body");
                        var selected=p.getParentPath();
                        var called=selected.getParentPath();
                        if(scope==Scope.LEVEL_TICK&&selected.getLeaf() instanceof MemberSelectTree access&&access.getExpression()==tree&&
                            u.trees().getElement(selected) instanceof VariableElement field){
                            var role=field.getSimpleName().toString();
                            boolean level=role.equals(target?"level":"world")&&owns(u,field,owner)&&type(u,field.asType(),LEVEL);
                            boolean invariant=owns(u,field,TICK)&&((role.equals("phase")&&type(u,field.asType(),TICK+".Phase"))||
                                (role.equals("side")&&type(u,field.asType(),"net.minecraftforge.fml.LogicalSide")));
                            require((level||invariant)&&field.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&
                                !field.getModifiers().contains(Modifier.STATIC),
                                "tick field role changes native type, level, side or phase observation");
                            if(level&&!target){
                                int end=Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),access));
                                spans.add(span(u,end-role.length(),end,role,"level"));
                            }
                            return super.visitIdentifier(tree,unused);
                        }
                        require(selected.getLeaf() instanceof MemberSelectTree s&&s.getExpression()==tree&&
                            called.getLeaf() instanceof MethodInvocationTree invoke&&invoke.getMethodSelect()==s,
                            "event object escapes or is observed as a nominal class");
                        var s=(MemberSelectTree)selected.getLeaf();
                        var invoke=(MethodInvocationTree)called.getLeaf();
                        var e=u.trees().getElement(selected);
                        require(e instanceof ExecutableElement,"unattributed event accessor");
                        var x=(ExecutableElement)e;
                        if(guarded!=null&&invoke==guarded.classGetter&&owns(u,x,"java.lang.Object")&&
                            x.getSimpleName().contentEquals("getClass")&&invoke.getArguments().isEmpty())
                            return super.visitIdentifier(tree,unused);
                        var name=x.getSimpleName().toString();
                        require(s.getIdentifier().contentEquals(name)&&sameAccessor(u,x,owner,umbrella,scope,getter,invoke.getArguments().size()),
                            "event accessor or cancellation operation outside proved native contract");
                        if(chunk){
                            if(name.equals(getter))require(invoke==guarded.actorGetter,
                                "chunk owner is only read by the existing initial ServerLevel guard");
                            else require(exactChunkPositionRead(u,called,invoke),
                                "live chunk object must only feed a synchronous attributed ChunkAccess.getPos()");
                        }
                        if(logout)require(invoke==guarded.actorGetter,
                            "logout Player reference may only originate in the existing exact event and ServerPlayer guard");
                        if(clone&&!name.equals("isWasDeath")&&invoke!=guarded.actorGetter){
                            require(exactCloneScalarTransfer(method,called,invoke,name.equals("getOriginal"),getter,guarded),
                                "clone persistent copy requires a native same-literal int get/put; live actors, non-scalar tags and lifecycle mutations are not covered");
                            if(name.equals(getter))cloneWrites[0]++;
                        }
                        if(added){
                            if(name.equals(getter))require(invoke==guarded.actorGetter,"live effect actor must not escape the initial level guard");
                            else {
                                boolean source=name.equals(target?"getEffectSource":"getPotionSource");
                                boolean prior=name.equals(target?"getOldEffectInstance":"getOldPotionEffect");
                                var scalar=source?null:scalarEffectRead(u,called,invoke);
                                require(scalar!=null||(source||prior)&&identityNullTest(called,invoke),
                                    "Added payload is only proved for native duration/amplifier observation or nullable prior/source tests");
                                addedReads[0]++;
                            }
                        }
                        String replacement=added?ADDED_GETTERS.get(name):
                            name.equals(getter)?nextGetter:null;
                        if(!target&&replacement!=null){
                            int end=Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),s));
                            spans.add(span(u,end-name.length(),end,name,replacement));
                        }
                        return super.visitIdentifier(tree,unused);
                    }
                }.scan(scanRoot,null);
                require(!clone||cloneWrites[0]>0,"no witnessed native clone scalar transfer in callback");
                require(!added||addedReads[0]>0,"no witnessed Added scalar or nullable payload observation");
                proof.addAll(spans);
                out.add(new Callback(u.relativePath(),line,identity,true,"Explicit native global bus + private static callback",List.copyOf(spans)));
            }catch(Hold reason){
                allClosed=false;
                out.add(new Callback(u.relativePath(),line,identity,false,reason.getMessage(),List.of()));
            }
        }

        // Neither a second event participant nor a forgotten import occurrence may be rebound by an isolated edit.
        for(var spot:typeUses) {
            var parent=spot.path.getParentPath();
            if(parent.getLeaf() instanceof ImportTree i && !i.isStatic()&&i.getQualifiedIdentifier()==spot.path.getLeaf()){
                var symbol=spot.u.trees().getElement(spot.path);
                if(!target && !playerScope && symbol instanceof TypeElement t) {
                    if(lifetime&&relevantLeaf(spot.u,t.asType(),owner,scope))
                        lifetimeType(spot.u,spot.path.getLeaf(),t.getQualifiedName().toString(),scope,proof);
                    else if(type(spot.u,t.asType(),owner))proof.add(span(spot.u,spot.path.getLeaf(),scope.oldOwner,scope.targetOwner));
                    else proof.add(span(spot.u,spot.path.getLeaf(),scope.oldUmbrella,scope.targetUmbrella));
                }
                authorizeType(spot.u,spot.path,umbrella,authorizedUses);
            } else if(!authorizedUses.contains(spot.path.getLeaf())) {
                allClosed=false;
            }
        }
        if(methods.isEmpty())return List.of();
        if(!allClosed)return out.stream().map(x->x.closed?new Callback(x.path,x.line,x.identity,false,
            "Whole-source native event uses are not closed in this reviewed cohort",List.of()):x).toList();
        // The sole returned plan is whole-cohort data; the remaining rows report distinct callbacks only.
        var first=out.get(0);
        out.set(0,new Callback(first.path,first.line,first.identity,true,first.reason,List.copyOf(proof)));
        for(int i=1;i<out.size();i++){
            var a=out.get(i);
            out.set(i,new Callback(a.path,a.line,a.identity,true,a.reason,List.of()));
        }
        return List.copyOf(out);
    }

    private static ExpressionTree bare(ExpressionTree e){
        while(e instanceof ParenthesizedTree p)e=p.getExpression();
        return e;
    }
    // The target can produce CLIENT callbacks. No other work may be evaluated before this guard,
    // and the callback must terminate on that path. Side checks later in the body are not evidence.
    private static boolean serverDominated(Method method,String event,String world){
        var u=method.u;
        var body=method.syntax.getBody();
        if(body.getStatements().size()!=1||!(body.getStatements().get(0) instanceof IfTree guard)||guard.getElseStatement()!=null)
            return false;
        var condition=bare(guard.getCondition());
        while(condition instanceof BinaryTree and&&and.getKind()==Tree.Kind.CONDITIONAL_AND)
            condition=bare(and.getLeftOperand());
        if(condition instanceof InstanceOfTree pattern){
            var syntax=pattern.getType();
            if(syntax==null&&pattern.getPattern() instanceof BindingPatternTree binding) syntax=binding.getVariable().getType();
            return syntax!=null&&type(u,u.trees().getTypeMirror(TreePath.getPath(u.tree(),syntax)),SERVER_LEVEL)&&
                tickLevel(method,bare(pattern.getExpression()),event,world);
        }
        if(condition instanceof UnaryTree not&&not.getKind()==Tree.Kind.LOGICAL_COMPLEMENT&&
            bare(not.getExpression()) instanceof MemberSelectTree flag&&
            u.trees().getElement(TreePath.getPath(u.tree(),flag)) instanceof VariableElement f)
            return owns(u,f,LEVEL)&&f.getSimpleName().contentEquals("isClientSide")&&
                f.asType().getKind()==TypeKind.BOOLEAN&&f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&
                !f.getModifiers().contains(Modifier.STATIC)&&tickLevel(method,bare(flag.getExpression()),event,world);
        return false;
    }

    private static boolean relevantLeaf(HistoricJavaAttribution.Unit u,TypeMirror t,String owner,Scope scope) {
        if(scope==Scope.LEVEL_LIFETIME||scope==Scope.CHUNK_LIFETIME)
            return type(u,t,owner+".Load")||type(u,t,owner+".Unload");
        return type(u,t,owner);
    }

    private static ExactServerGuard existingExactServerGuard(Method m,String leaf,String owner,String getter,String guardType) {
        var u=m.u;
        var body=m.syntax.getBody();
        if(body.getStatements().size()!=1||!(body.getStatements().get(0) instanceof IfTree guard)||guard.getElseStatement()!=null)
            return null;
        var terms=new ArrayList<ExpressionTree>();
        flattenAnd(bare(guard.getCondition()),terms);
        if(terms.size()<2||!(terms.get(0) instanceof BinaryTree equality)||equality.getKind()!=Tree.Kind.EQUAL_TO)
            return null;
        var left=bare(equality.getLeftOperand());var right=bare(equality.getRightOperand());
        if(!(left instanceof MethodInvocationTree clazz)||!(right instanceof MemberSelectTree token)||
            !token.getIdentifier().contentEquals("class")||!directAccessor(m,clazz,"java.lang.Object","getClass"))
            return null;
        var nominal=TreePath.getPath(u.tree(),token.getExpression());
        if(nominal==null||!type(u,u.trees().getTypeMirror(nominal),leaf)||
            !(terms.get(1) instanceof InstanceOfTree filter)||
            !(bare(filter.getExpression()) instanceof MethodInvocationTree level)||!directAccessor(m,level,owner,getter))
            return null;
        var st=filter.getType();
        if(st==null&&filter.getPattern() instanceof BindingPatternTree b)st=b.getVariable().getType();
        if(st==null||!type(u,u.trees().getTypeMirror(TreePath.getPath(u.tree(),st)),guardType))return null;
        return new ExactServerGuard(nominal,clazz,level);
    }

    private static ExactServerGuard existingEffectServerGuard(Method m,String leaf,String getter){
        var u=m.u;
        var body=m.syntax.getBody();
        if(body.getStatements().size()!=1||!(body.getStatements().get(0) instanceof IfTree guard)||guard.getElseStatement()!=null)
            return null;
        var terms=new ArrayList<ExpressionTree>();
        flattenAnd(bare(guard.getCondition()),terms);
        if(terms.size()<2||!(terms.get(0) instanceof BinaryTree eq)||eq.getKind()!=Tree.Kind.EQUAL_TO||
            !(bare(eq.getLeftOperand()) instanceof MethodInvocationTree clazz)||!directAccessor(m,clazz,"java.lang.Object","getClass")||
            !(bare(eq.getRightOperand()) instanceof MemberSelectTree literal)||!literal.getIdentifier().contentEquals("class"))return null;
        var token=TreePath.getPath(u.tree(),literal.getExpression());
        if(token==null||!type(u,u.trees().getTypeMirror(token),leaf)||
            !(terms.get(1) instanceof InstanceOfTree filter)||filter.getPattern()!=null||
            !(bare(filter.getExpression()) instanceof MemberSelectTree lev)||
            !(bare(lev.getExpression()) instanceof MethodInvocationTree actor)||!directAccessor(m,actor,FORGE_LIVING_EVENT,getter))
            return null;
        if(!(u.trees().getElement(TreePath.getPath(u.tree(),lev)) instanceof VariableElement field)||!owns(u,field,ENTITY)||
            !field.getSimpleName().contentEquals("level")||!type(u,field.asType(),LEVEL)||
            field.getModifiers().contains(Modifier.STATIC)||!field.getModifiers().contains(Modifier.PUBLIC))return null;
        return filter.getType()!=null&&type(u,u.trees().getTypeMirror(TreePath.getPath(u.tree(),filter.getType())),SERVER_LEVEL)?
            new ExactServerGuard(token,clazz,actor):null;
    }

    private static TreePath scalarEffectRead(HistoricJavaAttribution.Unit u,TreePath p,MethodInvocationTree call){
        var duration=methodInvokedOn(u,p,call,MOB_EFFECT_INSTANCE,"getDuration","int",0);
        return duration!=null?duration:methodInvokedOn(u,p,call,MOB_EFFECT_INSTANCE,"getAmplifier","int",0);
    }

    private static boolean identityNullTest(TreePath p,MethodInvocationTree call){
        for(var parent=p.getParentPath();parent!=null;parent=parent.getParentPath()){
            if(parent.getLeaf() instanceof ParenthesizedTree)continue;
            if(!(parent.getLeaf() instanceof BinaryTree b)||b.getKind()!=Tree.Kind.EQUAL_TO&&b.getKind()!=Tree.Kind.NOT_EQUAL_TO)
                return false;
            return bare(b.getLeftOperand())==call&&bare(b.getRightOperand()).getKind()==Tree.Kind.NULL_LITERAL||
                bare(b.getRightOperand())==call&&bare(b.getLeftOperand()).getKind()==Tree.Kind.NULL_LITERAL;
        }
        return false;
    }

    private static boolean hasUnboundActorGuard(Method m){
        var guard=(IfTree)m.syntax.getBody().getStatements().get(0);
        var terms=new ArrayList<ExpressionTree>();
        flattenAnd(bare(guard.getCondition()),terms);
        return terms.get(1) instanceof InstanceOfTree filter&&filter.getPattern()==null;
    }

    /** Only direct same-key scalar transfers between the original and replacement native data tags. */
    private static boolean exactCloneScalarTransfer(Method m,TreePath actorPath,MethodInvocationTree actor,boolean original,
                                                   String getter,ExactServerGuard guard) {
        var u=m.u;
        var data=methodInvokedOn(u,actorPath,actor,ENTITY,"getPersistentData",COMPOUND_TAG,0);
        if(data==null)return false;
        var nbt=methodInvokedOn(u,data,(MethodInvocationTree)data.getLeaf(),COMPOUND_TAG,original?"getInt":"putInt",
            original?"int":"void",original?1:2);
        if(nbt==null)return false;
        var n=(MethodInvocationTree)nbt.getLeaf();
        if(!(n.getArguments().get(0) instanceof LiteralTree literal)||!(literal.getValue() instanceof String key)||
            key.isEmpty()||key.equals("PlayerPersisted"))return false;
        if(original){
            var enclosing=nbt.getParentPath();
            if(enclosing==null||!(enclosing.getLeaf() instanceof MethodInvocationTree put)||
                put.getArguments().size()!=2||put.getArguments().get(1)!=n||
                !(put.getArguments().get(0) instanceof LiteralTree dest)||!key.equals(dest.getValue())||
                !(put.getMethodSelect() instanceof MemberSelectTree s)||
                !(s.getExpression() instanceof MethodInvocationTree tag)||
                !(tag.getMethodSelect() instanceof MemberSelectTree tagMember)||
                !(tagMember.getExpression() instanceof MethodInvocationTree replacement)||replacement==guard.actorGetter||
                !directAccessor(m,replacement,PLAYER_EVENT,getter)) return false;
            // The peer invocation is also enumerated by the outer scanner. Prove it here
            // before admitting either accessor so no inexact NBT owner or overloaded call is paired.
            return exactCloneScalarTransfer(m,TreePath.getPath(u.tree(),replacement),replacement,false,getter,guard);
        }
        if(!(n.getArguments().get(1) instanceof MethodInvocationTree get)||
            !(get.getArguments().size()==1&&get.getArguments().get(0) instanceof LiteralTree value&&key.equals(value.getValue()))||
            !(get.getMethodSelect() instanceof MemberSelectTree gs)||
            !(gs.getExpression() instanceof MethodInvocationTree op)||
            !(op.getMethodSelect() instanceof MemberSelectTree ds)||
            !(ds.getExpression() instanceof MethodInvocationTree old)||!directAccessor(m,old,CLONE,"getOriginal"))
            return false;
        var oldPath=TreePath.getPath(u.tree(),old);
        var tag=methodInvokedOn(u,oldPath,old,ENTITY,"getPersistentData",COMPOUND_TAG,0);
        if(tag==null||tag.getLeaf()!=op)return false;
        var read=methodInvokedOn(u,tag,op,COMPOUND_TAG,"getInt","int",1);
        return read!=null&&read.getLeaf()==get;
    }

    private static TreePath methodInvokedOn(HistoricJavaAttribution.Unit u,TreePath receiverPath,Tree receiver,
                                             String owner,String name,String returns,int args){
        if(receiverPath==null)return null;
        var select=receiverPath.getParentPath();
        if(select==null||!(select.getLeaf() instanceof MemberSelectTree s)||s.getExpression()!=receiver||
            !(u.trees().getElement(select) instanceof ExecutableElement x)||!owns(u,x,owner)||
            !x.getSimpleName().contentEquals(name)||x.getModifiers().contains(Modifier.STATIC)||x.getParameters().size()!=args||
            (returns.equals("int")?x.getReturnType().getKind()!=TypeKind.INT:
                returns.equals("void")?x.getReturnType().getKind()!=TypeKind.VOID:!type(u,x.getReturnType(),returns)))return null;
        var invoke=select.getParentPath();
        if(invoke==null||!(invoke.getLeaf() instanceof MethodInvocationTree m)||m.getMethodSelect()!=s||m.getArguments().size()!=args)
            return null;
        if(args>0&&!type(u,x.getParameters().get(0).asType(),"java.lang.String"))return null;
        if(args==2&&x.getParameters().get(1).asType().getKind()!=TypeKind.INT)return null;
        return invoke;
    }

    private static boolean exactChunkPositionRead(HistoricJavaAttribution.Unit u,TreePath called,MethodInvocationTree invoke){
        var selector=called.getParentPath();
        if(selector==null||!(selector.getLeaf() instanceof MemberSelectTree select)||select.getExpression()!=invoke||
            !(u.trees().getElement(selector) instanceof ExecutableElement x)||!owns(u,x,CHUNK_ACCESS)||
            !x.getSimpleName().contentEquals("getPos")||!x.getParameters().isEmpty()||!type(u,x.getReturnType(),CHUNK_POS))return false;
        var parent=selector.getParentPath();
        return parent!=null&&parent.getLeaf() instanceof MethodInvocationTree access&&access.getMethodSelect()==select&&access.getArguments().isEmpty();
    }

    private static boolean directAccessor(Method m,MethodInvocationTree invocation,String owner,String name) {
        var u=m.u;
        return invocation.getArguments().isEmpty()&&invocation.getMethodSelect() instanceof MemberSelectTree select&&
            select.getExpression() instanceof IdentifierTree id&&m.param.equals(u.trees().getElement(TreePath.getPath(u.tree(),id)))&&
            u.trees().getElement(TreePath.getPath(u.tree(),select)) instanceof ExecutableElement method&&
            owns(u,method,owner)&&method.getSimpleName().contentEquals(name)&&method.getParameters().isEmpty();
    }

    private static void flattenAnd(ExpressionTree expr,List<ExpressionTree> out){
        var e=bare(expr);
        if(e instanceof BinaryTree operation&&operation.getKind()==Tree.Kind.CONDITIONAL_AND){
            flattenAnd(operation.getLeftOperand(),out);flattenAnd(operation.getRightOperand(),out);
        } else out.add(e);
    }

    private static void lifetimeType(HistoricJavaAttribution.Unit u,Tree type,String oldLeaf,Scope scope,List<Span> spans){
        require(oldLeaf.equals(scope.oldOwner+".Load")||oldLeaf.equals(scope.oldOwner+".Unload"),"not an accepted stock lifetime event token");
        var suffix=oldLeaf.substring(oldLeaf.lastIndexOf('.')+1);
        if(type instanceof IdentifierTree)
            sameOrChange(u,type,suffix,suffix,spans);
        else if(type instanceof MemberSelectTree ms&&ms.getExpression() instanceof IdentifierTree)
            sameOrChange(u,type,scope.oldSimple+"."+suffix,scope.targetSimple+"."+suffix,spans);
        else sameOrChange(u,type,oldLeaf,scope.targetOwner+"."+suffix,spans);
    }

    private static boolean tickLevel(Method method,ExpressionTree expr,String event,String world){
        var u=method.u;
        return expr instanceof MemberSelectTree member&&member.getExpression() instanceof IdentifierTree id&&
            method.param.equals(u.trees().getElement(TreePath.getPath(u.tree(),id)))&&
            u.trees().getElement(TreePath.getPath(u.tree(),member)) instanceof VariableElement field&&
            owns(u,field,event)&&field.getSimpleName().contentEquals(world)&&type(u,field.asType(),LEVEL);
    }

    private static Edge edge(Method m,Use usage,String event,Scope scope) {
        var u=usage.u;
        var refPath=usage.path;
        require(refPath.getLeaf() instanceof MemberReferenceTree r&&r.getMode()==MemberReferenceTree.ReferenceMode.INVOKE&&
            (r.getTypeArguments()==null||r.getTypeArguments().isEmpty()),"listener is called or passed through an unproved route");
        var ref=(MemberReferenceTree)refPath.getLeaf();
        require(u.trees().getElement(new TreePath(refPath,ref.getQualifierExpression())) instanceof TypeElement q&&
            q.equals(m.symbol.getEnclosingElement()),"evaluated method reference qualifier");
        var inv=refPath.getParentPath();
        require(inv.getLeaf() instanceof MethodInvocationTree call&&call.getMethodSelect() instanceof MemberSelectTree&&
            call.getArguments().size()==4&&call.getArguments().get(3)==ref,"expected explicit Forge callback class token");
        var call=(MethodInvocationTree)inv.getLeaf();
        if(scope==Scope.LEVEL_TICK||scope==Scope.LEVEL_LIFETIME||scope==Scope.ENTITY_LEAVE||scope==Scope.PLAYER_TRACKING||scope==Scope.CHUNK_LIFETIME||scope==Scope.PLAYER_CLONE||scope==Scope.PLAYER_LOGOUT||scope==Scope.EFFECT_ADDED)
            require(call.getArguments().get(1) instanceof LiteralTree b&&Boolean.TRUE.equals(b.getValue()),
                "target event cancelability differs; only an existing literal receiveCanceled=true keeps delivery");
        var select=(MemberSelectTree)call.getMethodSelect();
        var selectPath=new TreePath(inv,select);
        var receiver=new TreePath(selectPath,select.getExpression());
        var member=u.trees().getElement(receiver);
        require(member instanceof VariableElement field && owns(u,field,FORGE)&&field.getSimpleName().contentEquals("EVENT_BUS")&&
            field.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))&&type(u,field.asType(),BUS)&&
            receiver.getLeaf() instanceof MemberSelectTree f&&u.trees().getElement(new TreePath(receiver,f.getExpression())) instanceof TypeElement q&&
            q.equals(field.getEnclosingElement()),"unproved Forge bus qualifier or stored alias");
        var selected=u.trees().getElement(selectPath);
        require(selected instanceof ExecutableElement x&&owns(u,x,BUS)&&x.getSimpleName().contentEquals("addListener")&&
            x.getParameters().size()==4&&x.getReturnType().getKind()==TypeKind.VOID&&type(u,x.getParameters().get(0).asType(),PRIORITY)&&
            x.getParameters().get(1).asType().getKind()==TypeKind.BOOLEAN&&type(u,x.getParameters().get(2).asType(),"java.lang.Class")&&
            type(u,x.getParameters().get(3).asType(),"java.util.function.Consumer"),"unproved direct native bus registration signature");
        var token=new TreePath(inv,call.getArguments().get(2));
        require(token.getLeaf() instanceof MemberSelectTree c&&c.getIdentifier().contentEquals("class"),"nonconstant event class token");
        var tp=new TreePath(token,((MemberSelectTree)token.getLeaf()).getExpression());
        require(u.trees().getElement(tp) instanceof TypeElement declared&&type(u,declared.asType(),event),"wrong event class token");
        return new Edge(usage,tp);
    }

    static boolean observesPrivateSignature(HistoricJavaAttribution.Unit u,ExecutableElement x){
        String name=x.getSimpleName().toString();
        if(owns(u,x,"java.lang.Class"))return name.equals("getDeclaredMethod")||name.equals("getDeclaredMethods");
        return owns(u,x,"java.lang.invoke.MethodHandles.Lookup")&&
            Set.of("findStatic","findSpecial","unreflect","unreflectSpecial","revealDirect").contains(name);
    }

    private static boolean sameAccessor(HistoricJavaAttribution.Unit u,ExecutableElement x,String owner,
                                        String umbrella,Scope scope,String getter,int argc){
        var name=x.getSimpleName().toString();
        var ret=x.getReturnType();
        if(x.getModifiers().contains(Modifier.STATIC)||x.getParameters().size()!=argc)return false;
        if(scope==Scope.ENTITY_JOIN){
            if(owns(u,x,owner)&&argc==0)
                return name.equals(getter)&&type(u,ret,LEVEL)||name.equals("loadedFromDisk")&&ret.getKind()==TypeKind.BOOLEAN;
            if(owns(u,x,ENTITY_EVENT)&&argc==0)return name.equals("getEntity")&&type(u,ret,ENTITY);
        }else if(scope==Scope.LEVEL_TICK){
            return owns(u,x,owner)&&argc==0&&name.equals("haveTime")&&ret.getKind()==TypeKind.BOOLEAN;
        }else if(scope==Scope.LEVEL_LIFETIME) {
            return owns(u,x,owner)&&argc==0&&name.equals(getter)&&type(u,ret,ACCESSOR);
        }else if(scope==Scope.CHUNK_LIFETIME) {
            var actorOwner=owner.equals(OLD_CHUNK)?WORLD_EVENT:LEVEL_EVENT;
            return argc==0&&(owns(u,x,actorOwner)&&name.equals(getter)&&type(u,ret,ACCESSOR)||
                owns(u,x,owner)&&name.equals("getChunk")&&type(u,ret,CHUNK_ACCESS));
        }else if(scope==Scope.ENTITY_LEAVE) {
            return argc==0&&(owns(u,x,owner)&&name.equals(getter)&&type(u,ret,LEVEL)||
                owns(u,x,ENTITY_EVENT)&&name.equals("getEntity")&&type(u,ret,ENTITY));
        }else if(scope==Scope.PLAYER_TRACKING){
            // Older inherited EntityEvent.getEntity has a different declared type; never
            // silently rebind that occurrence to the target PlayerEvent covariant getter.
            return argc==0&&(owns(u,x,PLAYER_EVENT)&&name.equals(getter)&&type(u,ret,PLAYER)||
                owns(u,x,TRACKING)&&name.equals("getTarget")&&type(u,ret,ENTITY));
        }else if(scope==Scope.EFFECT_ADDED) {
            boolean legacy=owner.equals(OLD_ADDED);
            return argc==0&&(owns(u,x,FORGE_LIVING_EVENT)&&name.equals(getter)&&type(u,ret,LIVING_ENTITY)||
                owns(u,x,owner)&&((name.equals(legacy?"getPotionEffect":"getEffectInstance")||
                    name.equals(legacy?"getOldPotionEffect":"getOldEffectInstance"))&&type(u,ret,MOB_EFFECT_INSTANCE)||
                    name.equals(legacy?"getPotionSource":"getEffectSource")&&type(u,ret,ENTITY)));
        }else if(scope==Scope.PLAYER_LOGOUT) {
            return argc==0&&owns(u,x,PLAYER_EVENT)&&name.equals(getter)&&type(u,ret,PLAYER);
        }else if(scope==Scope.PLAYER_CLONE) {
            return argc==0&&(owns(u,x,PLAYER_EVENT)&&name.equals(getter)&&type(u,ret,PLAYER)||
                owns(u,x,CLONE)&&(name.equals("getOriginal")&&type(u,ret,PLAYER)||
                    name.equals("isWasDeath")&&ret.getKind()==TypeKind.BOOLEAN));
        }else if(argc==0){
            if(owns(u,x,umbrella)) return name.equals(getter)&&type(u,ret,ACCESSOR)||
                name.equals("getState")&&type(u,ret,STATE)||name.equals("getPos")&&type(u,ret,POSITION);
            if(owns(u,x,owner)) return name.equals("getEntity")&&type(u,ret,ENTITY)||
                name.equals("getBlockSnapshot")&&type(u,ret,SNAPSHOT)||
                (name.equals("getPlacedBlock")||name.equals("getPlacedAgainst"))&&type(u,ret,STATE);
        }
        if(!owns(u,x,EVENT))return false;
        return name.equals("isCanceled")&&argc==0&&ret.getKind()==TypeKind.BOOLEAN||
           name.equals("setCanceled")&&argc==1&&ret.getKind()==TypeKind.VOID&&x.getParameters().get(0).asType().getKind()==TypeKind.BOOLEAN;
    }
    private static boolean type(HistoricJavaAttribution.Unit u,TypeMirror t,String n){
        return t instanceof DeclaredType d&&d.asElement() instanceof TypeElement e&&e.getQualifiedName().contentEquals(n)&&u.trees().getPath(e)==null;
    }
    private static boolean owns(HistoricJavaAttribution.Unit u,Element e,String owner){
        return e.getEnclosingElement() instanceof TypeElement p&&p.getQualifiedName().contentEquals(owner)&&u.trees().getPath(p)==null;
    }
    private static void authorizeType(HistoricJavaAttribution.Unit u,TreePath path,String umbrella,Set<Tree> admitted){
        admitted.add(path.getLeaf());
        if(umbrella!=null&&path.getLeaf() instanceof MemberSelectTree s){
            var qualifier=new TreePath(path,s.getExpression());
            if(u.trees().getElement(qualifier) instanceof TypeElement q&&type(u,q.asType(),umbrella))
                admitted.add(qualifier.getLeaf());
        }
    }
    private static void replacementType(HistoricJavaAttribution.Unit u,Tree t,Scope scope,List<Span> out){
        if(t instanceof IdentifierTree){
            sameOrChange(u,t,scope.oldSimple,scope.targetSimple,out);
        } else if (scope==Scope.LEVEL_TICK && t instanceof MemberSelectTree member && member.getExpression() instanceof IdentifierTree) {
            sameOrChange(u,t,"TickEvent."+scope.oldSimple,"TickEvent."+scope.targetSimple,out);
        } else if (scope==Scope.BLOCK_PLACE && t instanceof MemberSelectTree s && s.getExpression() instanceof IdentifierTree) {
            sameOrChange(u,t,"BlockEvent.EntityPlaceEvent","BlockEvent.EntityPlaceEvent",out);
        } else if (scope==Scope.EFFECT_ADDED && t instanceof MemberSelectTree s && s.getExpression() instanceof IdentifierTree) {
            sameOrChange(u,t,"PotionEvent."+scope.oldSimple,"MobEffectEvent."+scope.targetSimple,out);
        } else {
            sameOrChange(u,t,scope.oldOwner,scope.targetOwner,out);
        }
    }
    private static void sameOrChange(HistoricJavaAttribution.Unit u,Tree t,String before,String after,List<Span> out){
        var s=span(u,t,before,after);
        if(!before.equals(after))out.add(s);
    }
    private static Span span(HistoricJavaAttribution.Unit u,Tree tr,String before,String after){
        var pos=u.trees().getSourcePositions();
        return span(u,Math.toIntExact(pos.getStartPosition(u.tree(),tr)),Math.toIntExact(pos.getEndPosition(u.tree(),tr)),before,after);
    }
    private static Span span(HistoricJavaAttribution.Unit u,int a,int b,String before,String after){
        require(a>=0&&a<=b&&b<=u.source().length()&&u.source().substring(a,b).equals(before),"inexact replayable event span");
        return new Span(u.relativePath(),u.sourceSha(),a,b,before,after);
    }
    private static void require(boolean check,String why){if(!check)throw new Hold(why);}
}


