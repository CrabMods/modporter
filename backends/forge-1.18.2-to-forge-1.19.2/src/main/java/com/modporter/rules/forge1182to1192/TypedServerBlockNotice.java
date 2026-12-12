package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/**
 * A stock BlockBehaviour.use server notification, not a general chat or UUID conversion.
 * On the admitted server publisher, displayClientMessage(component, false) on the newer
 * Player keeps FakePlayer's silent override, without suppressing a real player's message.
 */
final class TypedServerBlockNotice {
    private static final String GAME="net.minecraft.";
    private static final String WORLD=GAME+"world.";
    private static final String TEXT=GAME+"network.chat.";
    private static final String OLD=TEXT+"TranslatableComponent";
    private static final String COMPONENT=TEXT+"Component";
    private static final String ENTITY=WORLD+"entity.Entity";
    private static final String PLAYER=WORLD+"entity.player.Player";
    private static final String LEVEL=WORLD+"level.Level";
    private static final String BLOCK=WORLD+"level.block.";
    private static final String RESULT=WORLD+"InteractionResult";
    private static final String UTIL=GAME+"Util";
    private static final String STRING="java.lang.String";
    private static final String RECEIVER="modporter$noticePlayer";
    private static final String MESSAGE="modporter$noticeText";
    private static final String SENDER="modporter$noticeSender";
    private static final List<String> PARAMS=List.of(BLOCK+"state.BlockState",LEVEL,GAME+"core.BlockPos",
        PLAYER,WORLD+"InteractionHand",WORLD+"phys.BlockHitResult");

    record Binding(String path,String owner,String actor,String level,String key,String sender,String role) {}
    record Plan(List<TypedNativeDataSchedule.Edit> edits,List<Binding> bindings,Set<String> affected,
                Map<String,String> sources) {}
    private final boolean target;
    private final Set<ExecutableElement> selected=new HashSet<>();
    private final Set<ExecutableElement> invoked=new HashSet<>();
    private final Map<String,String> sources=new TreeMap<>();
    private final List<TypedNativeDataSchedule.Edit> edits=new ArrayList<>();
    private final List<Binding> bindings=new ArrayList<>();
    private final Set<String> affected=new TreeSet<>();

    private TypedServerBlockNotice(boolean target){this.target=target;}
    private static void need(boolean ok,String message){
        if(!ok)throw new IllegalArgumentException(message);
    }
    private static String name(Element e){return e instanceof TypeElement t?t.getQualifiedName().toString():"";}
    private static String type(TypeMirror t){
        return t instanceof DeclaredType d && t.getKind()==TypeKind.DECLARED ? name(d.asElement()) : "";
    }
    private static String member(MethodInvocationTree call){
        var select=call.getMethodSelect();
        return select instanceof MemberSelectTree m ? m.getIdentifier().toString() :
            select instanceof IdentifierTree id ? id.getName().toString() : "";
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target){
        var proof=new TypedServerBlockNotice(target);
        for(var u:units){
            String prefix=u.tree().getPackageName()+".";
            for(var reserved:List.of("java.","javax.","net.minecraft.","net.minecraftforge.","com.mojang.","mezz.jei.",
                    "com.blamejared.","org.openzen."))
                need(!prefix.startsWith(reserved),"Source replaces a platform or vendor declaration");
            proof.sources.put(u.relativePath(),u.source());
            proof.new Reader(u).read();
        }
        need(!proof.bindings.isEmpty(),"No verified stock server notification");
        need(Collections.disjoint(proof.invoked,proof.selected),"Direct or captured caller of the selected block method");
        proof.bindings.sort(Comparator.comparing(Binding::path).thenComparing(Binding::owner));
        proof.edits.sort(Comparator.comparing(TypedNativeDataSchedule.Edit::path)
            .thenComparingInt(TypedNativeDataSchedule.Edit::start));
        return new Plan(List.copyOf(proof.edits), List.copyOf(proof.bindings),Set.copyOf(proof.affected),Map.copyOf(proof.sources));
    }

    private final class Reader {
        final HistoricJavaAttribution.Unit u;
        Reader(HistoricJavaAttribution.Unit u){this.u=u;}
        TreePath path(Tree t){return Objects.requireNonNull(TreePath.getPath(u.tree(),t),"Unknown notice source");}
        Element symbol(Tree t){return u.trees().getElement(path(t));}
        String role(Tree t){return type(u.trees().getTypeMirror(path(t)));}
        int start(Tree t){return Math.toIntExact(u.trees().getSourcePositions().getStartPosition(u.tree(),t));}
        int end(Tree t){return Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),t));}
        String raw(Tree t){
            int a=start(t),b=end(t);
            need(a>=0 && a<b && b<=u.source().length(),"No reliable notice coordinates");
            return u.source().substring(a,b);
        }
        void edit(Tree t,String text){
            int a=start(t),b=end(t);
            raw(t);
            edits.add(new TypedNativeDataSchedule.Edit(u.relativePath(),u.sourceSha(),u.source(),
                (int)u.tree().getLineMap().getLineNumber(a),a,b,text));
        }
        boolean stock(Element e,String key){
            return name(e).equals(key) && u.trees().getPath(e)==null;
        }
        ExecutableElement invoke(Tree t,String owner,String slot,int count,boolean isStatic){
            var e=symbol(t);
            need(e instanceof ExecutableElement method && stock(method.getEnclosingElement(),owner) &&
                method.getSimpleName().contentEquals(slot) && method.getParameters().size()==count &&
                !method.isVarArgs() && method.getModifiers().contains(Modifier.STATIC)==isStatic &&
                u.trees().getPath(method)==null,"Unverified notification method "+owner+"."+slot);
            return (ExecutableElement)e;
        }
        void field(ExpressionTree t,String owner,String field,String result){
            need(t instanceof MemberSelectTree s && stock(symbol(s.getExpression()),owner) &&
                symbol(t) instanceof VariableElement f && stock(f.getEnclosingElement(),owner) &&
                f.getSimpleName().contentEquals(field) && type(f.asType()).equals(result) &&
                f.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL,Modifier.PUBLIC)),
                "Noncanonical qualifier or field "+field);
        }
        void read(){
            var player=u.elements().getTypeElement(PLAYER);
            need(stock(player,PLAYER),"Player owner unavailable");
            new TreePathScanner<Void,Void>(){
                @Override public Void visitClass(ClassTree t,Void x){
                    var owner=u.trees().getElement(getCurrentPath());
                    if(owner instanceof TypeElement c)
                        need(!u.types().isSubtype(c.asType(),player.asType()),"A source Player subclass changes virtual dispatch");
                    return super.visitClass(t,x);
                }
                @Override public Void visitMethod(MethodTree t,Void x){
                    if(t.getName().contentEquals("use") && t.getBody()!=null &&
                        symbol(t) instanceof ExecutableElement e &&
                        e.getParameters().stream().map(p->type(p.asType())).toList().equals(PARAMS))
                        callback(e,t);
                    return super.visitMethod(t,x);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void x){
                    if(member(t).equals("use") && u.trees().getElement(getCurrentPath()) instanceof ExecutableElement e)
                        invoked.add(e);
                    return super.visitMethodInvocation(t,x);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void x){
                    if(t.getName().contentEquals("use") && u.trees().getElement(getCurrentPath()) instanceof ExecutableElement e)
                        invoked.add(e);
                    return super.visitMemberReference(t,x);
                }
            }.scan(u.tree(),null);
            if(affected.contains(u.relativePath())){
                var imports=u.tree().getImports().stream().filter(i->i.getQualifiedIdentifier().toString().equals(OLD)).toList();
                if(target)need(imports.isEmpty(),"Old notice import remained");
                else {
                    need(imports.size()==1 && raw(imports.get(0)).equals("import "+OLD+";"),"Require one exact notice import");
                    edit(imports.get(0),"");
                }
            }
        }
        void callback(ExecutableElement e,MethodTree method){
            var host=(TypeElement)e.getEnclosingElement();
            var player=e.getParameters().get(3);var level=e.getParameters().get(1);
            var sends=new ArrayList<MethodInvocationTree>();
            var changes=new ArrayList<Tree>();
            new TreePathScanner<Void,Void>(){
                @Override public Void visitAssignment(AssignmentTree t,Void x){
                    if(Set.of(player,level).contains(symbol(t.getVariable())))changes.add(t);
                    return super.visitAssignment(t,x);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void x){
                    if(Set.of("sendMessage","sendSystemMessage","displayClientMessage").contains(member(t)))sends.add(t);
                    return super.visitMethodInvocation(t,x);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void x){
                    if(Set.of("sendMessage","sendSystemMessage","displayClientMessage").contains(t.getName().toString()))changes.add(t);
                    return super.visitMemberReference(t,x);
                }
            }.scan(path(method),null);
            if(sends.isEmpty())return;
            var base=u.elements().getTypeElement(BLOCK+"state.BlockBehaviour");
            need(host.getNestingKind()==NestingKind.TOP_LEVEL && host.getKind()==ElementKind.CLASS &&
                Set.of(BLOCK+"BaseEntityBlock",BLOCK+"Block").contains(type(host.getSuperclass())) &&
                e.getModifiers().equals(Set.of(Modifier.PUBLIC)) && type(e.getReturnType()).equals(RESULT) &&
                stock(base,BLOCK+"state.BlockBehaviour") && base.getEnclosedElements().stream()
                    .anyMatch(k->k instanceof ExecutableElement p && u.elements().overrides(e,p,host)) &&
                changes.isEmpty(),"Not a closed stock block use callback");
            var body=method.getBody().getStatements();
            need(!body.isEmpty() && body.get(0) instanceof IfTree,"Missing first-statement client guard");
            var guard=(IfTree)body.get(0);
            ExpressionTree gate=guard.getCondition();
            while(gate instanceof ParenthesizedTree p)gate=p.getExpression();
            need(gate instanceof MemberSelectTree test && test.getExpression() instanceof IdentifierTree id &&
                level.equals(symbol(id)) && symbol(gate) instanceof VariableElement v &&
                stock(v.getEnclosingElement(),LEVEL) && v.getSimpleName().contentEquals("isClientSide") &&
                v.asType().getKind()==TypeKind.BOOLEAN && !v.getModifiers().contains(Modifier.STATIC) &&
                guard.getElseStatement()==null,"Expected the actual server level guard");
            StatementTree exit=guard.getThenStatement();
            if(exit instanceof BlockTree block && block.getStatements().size()==1)exit=block.getStatements().get(0);
            need(exit instanceof ReturnTree ret && ret.getExpression()!=null,"Client must return directly");
            field(((ReturnTree)exit).getExpression(),RESULT,"CONSUME",RESULT);
            if(!target)for(String reserved:List.of(RECEIVER,MESSAGE,SENDER))
                need(!raw(method).contains(reserved),"Conflicting notice local");
            selected.add(e);
            for(var send:sends)selection(send,method,player,level,name(host));
            affected.add(u.relativePath());
        }
        String key(ExpressionTree expr){
            need(role(expr).equals(STRING),"A translation key must resolve to String");
            if(expr instanceof LiteralTree token && token.getValue() instanceof String s)return "literal:"+s;
            need(expr instanceof MethodInvocationTree get && get.getTypeArguments().isEmpty() &&
                get.getArguments().isEmpty() && get.getMethodSelect() instanceof MemberSelectTree access &&
                access.getExpression() instanceof IdentifierTree id && symbol(id) instanceof VariableElement ref &&
                ref.getKind()==ElementKind.LOCAL_VARIABLE && symbol(get) instanceof ExecutableElement slot &&
                slot.getParameters().isEmpty() && type(slot.getReturnType()).equals(STRING) &&
                slot.getModifiers().equals(Set.of(Modifier.PUBLIC)) && u.trees().getPath(slot)!=null &&
                slot.getEnclosingElement().equals(u.types().asElement(ref.asType())),
                "Unsupported translation key producer");
            var call=(ExecutableElement)symbol(expr);
            return name(call.getEnclosingElement())+"."+call.getSimpleName();
        }
        void selection(MethodInvocationTree send,MethodTree use,VariableElement player,VariableElement level,String owner){
            need(send.getMethodSelect() instanceof MemberSelectTree && send.getArguments().size()==2 &&
                send.getTypeArguments().isEmpty() && path(send).getParentPath().getLeaf() instanceof ExpressionStatementTree,
                "Direct two-argument notification statement required");
            ExpressionTree receiver=((MemberSelectTree)send.getMethodSelect()).getExpression();
            ExpressionTree text=send.getArguments().get(0),identity=send.getArguments().get(1);
            need(receiver instanceof IdentifierTree && role(receiver).equals(PLAYER),"Non-local notice receiver");
            var statement=path(send).getParentPath();
            var location=statement.getParentPath();
            need(location.getLeaf() instanceof BlockTree,"Notification must be a direct block statement");
            var method=invoke(send,target?PLAYER:ENTITY,target?"displayClientMessage":"sendMessage",2,false);
            need(method.getReturnType().getKind()==TypeKind.VOID && type(method.getParameters().get(0).asType()).equals(COMPONENT),
                "Unverified notification return or payload");
            ExpressionTree argument,sender;
            if(!target){
                need(player.equals(symbol(receiver)) && type(method.getParameters().get(1).asType()).equals("java.util.UUID") &&
                    text instanceof NewClassTree create && create.getEnclosingExpression()==null && create.getClassBody()==null &&
                    create.getTypeArguments().isEmpty() && create.getArguments().size()==1 && role(text).equals(OLD) &&
                    type(invoke(text,OLD,"<init>",1,false).getParameters().get(0).asType()).equals(STRING),
                    "Need a direct stock single-key translation and exact Player parameter");
                argument=((NewClassTree)text).getArguments().get(0);
                sender=identity;
                var stmt=statement.getLeaf();
                // No comments in erased punctuation. The complete dynamic key and sender expressions
                // remain verbatim, and the original Player reference is read before either argument.
                String plain=raw(stmt).replace(raw(argument),"_").replace(raw(sender),"_");
                need(!plain.contains("//") && !plain.contains("/*") && !plain.contains("\\u"),
                    "Ambiguous or commented notification punctuation");
                String code="{ final var "+RECEIVER+" = "+raw(receiver)+"; final var "+MESSAGE+" = "+
                    COMPONENT+".translatable("+raw(argument)+"); final var "+SENDER+" = "+raw(sender)+"; "+
                    RECEIVER+".displayClientMessage("+MESSAGE+", false); }";
                edit(stmt,code);
            } else {
                need(method.getParameters().get(1).asType().getKind()==TypeKind.BOOLEAN &&
                    identity instanceof LiteralTree flag && Boolean.FALSE.equals(flag.getValue()),
                    "Unexpected action bar or display mode");
                var statements=((BlockTree)location.getLeaf()).getStatements();
                need(statements.size()==4 && statements.get(3)==statement.getLeaf(),
                    "Notice locals changed order or escaped their scope");
                var capture=local(statements.get(0),RECEIVER,PLAYER);
                var payload=local(statements.get(1),MESSAGE,TEXT+"MutableComponent");
                var uuid=local(statements.get(2),SENDER,"java.util.UUID");
                need(capture.getInitializer() instanceof IdentifierTree p && player.equals(symbol(p)) &&
                    symbol(capture).equals(symbol(receiver)) && text instanceof IdentifierTree &&
                    symbol(payload).equals(symbol(text)) && payload.getInitializer() instanceof MethodInvocationTree factory &&
                    factory.getArguments().size()==1 && factory.getTypeArguments().isEmpty() &&
                    factory.getMethodSelect() instanceof MemberSelectTree select && stock(symbol(select.getExpression()),COMPONENT) &&
                    type(invoke(factory,COMPONENT,"translatable",1,true).getParameters().get(0).asType()).equals(STRING),
                    "Unknown player, payload, or translated factory");
                argument=((MethodInvocationTree)payload.getInitializer()).getArguments().get(0);
                sender=uuid.getInitializer();
                location=location.getParentPath();
            }
            while(location!=null && location.getLeaf()!=use){
                need(location.getLeaf() instanceof BlockTree || location.getLeaf() instanceof IfTree,
                    "Nested or deferred notification context");
                location=location.getParentPath();
            }
            need(location!=null,"Notification escapes its original callback");
            field(sender,UTIL,"NIL_UUID","java.util.UUID");
            bindings.add(new Binding(u.relativePath(),owner,player.getSimpleName().toString(),level.getSimpleName().toString(),
                raw(argument),raw(sender),key(argument)));
        }
        VariableTree local(StatementTree s,String expected,String kind){
            need(s instanceof VariableTree variable && variable.getName().contentEquals(expected) &&
                variable.getModifiers().getFlags().equals(Set.of(Modifier.FINAL)) && variable.getInitializer()!=null &&
                symbol(s) instanceof VariableElement value && value.getKind()==ElementKind.LOCAL_VARIABLE &&
                type(value.asType()).equals(kind) && role(variable.getInitializer()).equals(kind),
                "Missing or retyped notification capture "+expected);
            return (VariableTree)s;
        }
    }
}

