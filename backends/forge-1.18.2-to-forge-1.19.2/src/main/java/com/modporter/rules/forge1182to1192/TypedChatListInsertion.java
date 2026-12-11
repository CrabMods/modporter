package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.Elements;
import java.util.*;

/**
 * The only admitted consumer is an exact unescaped stock ArrayList, with elements read
 * exclusively by the native Component JSON serializer. A List<Component> static type
 * alone says nothing about overridden add() or old concrete-component identity.
 */
final class TypedChatListInsertion {
    private static final String CHAT="net.minecraft.network.chat.";
    private static final Map<String,String> FACTORIES=Map.of(
        CHAT+"TextComponent","literal", CHAT+"TranslatableComponent","translatable");
    private TypedChatListInsertion(){}
    record Edit(int start,int end,String before,String after) {}
    record Hold(int offset,String reason) {}
    record Plan(List<Edit> edits,List<Hold> holds) {
        Plan { edits=List.copyOf(edits); holds=List.copyOf(holds); }
    }

    static Plan inspect(Trees t, Elements elements, CompilationUnitTree unit,String snapshot) {
        var sp=t.getSourcePositions();
        var edits=new ArrayList<Edit>();
        var holds=new ArrayList<Hold>();
        boolean removedOwnerImport=unit.getImports().stream().anyMatch(i->FACTORIES.keySet().stream().anyMatch(
            owner->i.getQualifiedIdentifier().toString().equals(owner)||i.getQualifiedIdentifier().toString().startsWith(owner+".")));
        if (removedOwnerImport) return new Plan(List.of(),List.of());
        new TreePathScanner<Void,Void>(){
            @Override public Void visitNewClass(NewClassTree node,Void ignore) {
                var current=getCurrentPath();
                if(!(t.getElement(current) instanceof ExecutableElement constructor)||
                    !(constructor.getEnclosingElement() instanceof TypeElement owner))return super.visitNewClass(node,ignore);
                var name=owner.getQualifiedName().toString();
                var factory=FACTORIES.get(name);
                if(factory==null||!binary(t,owner,name))return super.visitNewClass(node,ignore);
                var consumer=listComponentConsumer(t,current);
                if(consumer==null)return super.visitNewClass(node,ignore);
                long start=sp.getStartPosition(unit,node),end=sp.getEndPosition(unit,node);
                if(!closedStockList(t,consumer.receiver())||!pureExactConstruction(t,current)||
                    node.getClassBody()!=null||node.getEnclosingExpression()!=null||
                    !node.getTypeArguments().isEmpty()||node.getArguments().size()!=1||
                    constructor.getParameters().size()!=1||
                    !nominal(t,constructor.getParameters().get(0).asType(),"java.lang.String")||
                    TypedRegistrateClassKeyProof.sourceMayShadowPackagePrefix(t,elements,current,"net")||
                    !binary(t,elements.getTypeElement(CHAT+"Component"),CHAT+"Component")){
                    holds.add(new Hold((int)Math.max(0,start),"Native Component-list insertion has no closed stock-list/JSON consumer or exact construction proof"));
                    return super.visitNewClass(node,ignore);
                }
                long arg=sp.getStartPosition(unit,node.getArguments().get(0)),argEnd=sp.getEndPosition(unit,node.getArguments().get(0));
                if(start<0||arg<=start||argEnd<=arg||end<=argEnd||end>snapshot.length()){
                    holds.add(new Hold((int)Math.max(0,start),"Native Component-list insertion has no exact authored span"));
                    return super.visitNewClass(node,ignore);
                }
                var prefix=snapshot.substring((int)start,(int)arg);
                var simple=owner.getSimpleName().toString();
                if(!(prefix.equals("new "+simple+"(")||prefix.equals("new "+name+"("))||
                    !snapshot.substring((int)argEnd,(int)end).equals(")")){
                    holds.add(new Hold((int)start,"Native Component-list insertion retains noncanonical source with possible comments"));
                    return super.visitNewClass(node,ignore);
                }
                edits.add(new Edit((int)start,(int)end,snapshot.substring((int)start,(int)end),
                    CHAT+"Component."+factory+"("+snapshot.substring((int)arg,(int)argEnd)+")"));
                return super.visitNewClass(node,ignore);
            }
        }.scan(unit,null);
        return new Plan(edits,holds);
    }

    private record Consumer(VariableElement receiver) {}
    private static Consumer listComponentConsumer(Trees t,TreePath value) {
        var ref=value.getParentPath();
        if(ref==null)return null;
        if(ref.getLeaf() instanceof MemberSelectTree setStyle){
            if(setStyle.getExpression()!=value.getLeaf())return null;
            var call=ref.getParentPath();
            if(call==null||!(call.getLeaf() instanceof MethodInvocationTree styleCall)||styleCall.getMethodSelect()!=setStyle||
               styleCall.getArguments().size()!=1||!styleCall.getTypeArguments().isEmpty()||
               !(t.getElement(ref) instanceof ExecutableElement method)||
               !method.getSimpleName().contentEquals("setStyle")||
               !binary(t,method.getEnclosingElement(),CHAT+"BaseComponent")||
               method.getParameters().size()!=1||!nominal(t,method.getParameters().get(0).asType(),CHAT+"Style")||
               !nominal(t,method.getReturnType(),CHAT+"MutableComponent"))return null;
            value=call;ref=call.getParentPath();
        }
        if(ref==null||!(ref.getLeaf() instanceof MethodInvocationTree call)||call.getArguments().size()!=1||
           call.getArguments().get(0)!=value.getLeaf()||!call.getTypeArguments().isEmpty()||
           !(call.getMethodSelect() instanceof MemberSelectTree select))return null;
        var selected=new TreePath(ref,select);
        if(!nativeListCall(t,selected,"add",TypeKind.BOOLEAN))return null;
        var objectSide=new TreePath(selected,select.getExpression());
        var receiver=t.getTypeMirror(objectSide);
        if(!(receiver instanceof DeclaredType d)||!nominal(t,d,"java.util.List")||d.getTypeArguments().size()!=1||
            !nominal(t,d.getTypeArguments().get(0),CHAT+"Component"))return null;
        // A known native List signature by itself does NOT authenticate dynamic dispatch.
        var receiverSymbol=t.getElement(objectSide);
        return new Consumer(receiverSymbol instanceof VariableElement v?v:null);
    }

    /** Only an exact stock ArrayList allocation with no alias and all value reads flowing into native toJson qualifies. */
    private static boolean closedStockList(Trees t,VariableElement var) {
        if(var==null||var.getKind()!=ElementKind.LOCAL_VARIABLE||!var.getModifiers().contains(Modifier.FINAL))return false;
        var decl=t.getPath(var);
        if(decl==null||!(decl.getLeaf() instanceof VariableTree v)||!(v.getInitializer() instanceof NewClassTree create)||
           create.getClassBody()!=null||create.getEnclosingExpression()!=null||!create.getArguments().isEmpty())return false;
        var init=new TreePath(decl,create);
        if(!(t.getElement(init) instanceof ExecutableElement c)||!c.getParameters().isEmpty()||
            !binary(t,c.getEnclosingElement(),"java.util.ArrayList")||!nominal(t,t.getTypeMirror(init),"java.util.ArrayList"))
            return false;
        var method=decl.getParentPath();
        while(method!=null&&!(method.getLeaf() instanceof MethodTree)){
            if(boundary(method.getLeaf()))return false;
            method=method.getParentPath();
        }
        if(method==null)return false;
        var exactMethod=method.getLeaf();
        int[] counts={0,0};
        boolean[] closed={true};
        new TreePathScanner<Void,Void>() {
            @Override public Void visitIdentifier(IdentifierTree n,Void none) {
                var use=getCurrentPath();
                if(!var.equals(t.getElement(use)))return super.visitIdentifier(n,none);
                for(var p=use.getParentPath();p!=null&&p.getLeaf()!=exactMethod;p=p.getParentPath()){
                    if(boundary(p.getLeaf()))closed[0]=false;
                }
                var select=use.getParentPath();
                var call=select==null?null:select.getParentPath();
                if(select==null||!(select.getLeaf() instanceof MemberSelectTree s)||s.getExpression()!=n||
                   call==null||!(call.getLeaf() instanceof MethodInvocationTree m)||m.getMethodSelect()!=s||
                   !m.getTypeArguments().isEmpty()||m.getArguments().size()!=1){
                    closed[0]=false;return super.visitIdentifier(n,none);
                }
                if(nativeListCall(t,select,"add",TypeKind.BOOLEAN)){
                    var arg=new TreePath(call,m.getArguments().get(0));
                    if(arg.getLeaf() instanceof MethodInvocationTree style&&style.getMethodSelect() instanceof MemberSelectTree k&&
                       style.getArguments().size()==1&&k.getExpression() instanceof NewClassTree){
                        arg=new TreePath(new TreePath(arg,k),k.getExpression());
                    }
                    var addConsumer=listComponentConsumer(t,arg);
                    if(addConsumer==null||!var.equals(addConsumer.receiver())||!pureExactConstruction(t,arg))closed[0]=false;
                    else counts[0]++;
                }else if(nativeListCall(t,select,"get",TypeKind.TYPEVAR)&&nativeJsonOnly(t,call))counts[1]++;
                else closed[0]=false;
                return super.visitIdentifier(n,none);
            }
        }.scan(method,null);
        return closed[0]&&counts[0]>0&&counts[1]>0;
    }
    private static boolean boundary(Tree x) {
        return x instanceof LambdaExpressionTree||x instanceof ClassTree||x instanceof MethodTree;
    }
    private static boolean nativeListCall(Trees t,TreePath method,String name,TypeKind returns) {
        return t.getElement(method) instanceof ExecutableElement e&&e.getSimpleName().contentEquals(name)&&
            binary(t,e.getEnclosingElement(),"java.util.List")&&e.getParameters().size()==1&&
            e.getReturnType().getKind()==returns;
    }
    private static boolean nativeJsonOnly(Trees t,TreePath value) {
        var caller=value.getParentPath();
        if(caller==null||!(caller.getLeaf() instanceof MethodInvocationTree call)||call.getArguments().size()!=1||
           call.getArguments().get(0)!=value.getLeaf()||!(call.getMethodSelect() instanceof MemberSelectTree s))return false;
        var selected=new TreePath(caller,s);
        return t.getElement(selected) instanceof ExecutableElement e&&e.getSimpleName().contentEquals("toJson")&&
            binary(t,e.getEnclosingElement(),CHAT+"Component.Serializer")&&e.getModifiers().contains(Modifier.STATIC)&&
            e.getParameters().size()==1&&nominal(t,e.getParameters().get(0).asType(),CHAT+"Component")&&
            nominal(t,e.getReturnType(),"java.lang.String")&&
            binary(t,t.getElement(new TreePath(selected,s.getExpression())),CHAT+"Component.Serializer");
    }
    private static boolean pureExactConstruction(Trees t,TreePath path) {
        if(!(path.getLeaf() instanceof NewClassTree n)||n.getClassBody()!=null||n.getEnclosingExpression()!=null||
           !n.getTypeArguments().isEmpty()||n.getArguments().size()!=1||
           !(t.getElement(path) instanceof ExecutableElement e)||e.getParameters().size()!=1||
           !nominal(t,e.getParameters().get(0).asType(),"java.lang.String")||
           !(e.getEnclosingElement() instanceof TypeElement owner)||
           !FACTORIES.containsKey(owner.getQualifiedName().toString())||t.getPath(owner)!=null||
           !inertStringOperand(t,new TreePath(path,n.getArguments().get(0))))return false;
        var parent=path.getParentPath();
        if(parent==null||!(parent.getLeaf() instanceof MemberSelectTree))return true;
        var style=parent.getParentPath();
        if(style==null||!(style.getLeaf() instanceof MethodInvocationTree call)||call.getArguments().size()!=1)return false;
        var operand=new TreePath(style,call.getArguments().get(0));
        if(exactStyleEmpty(t,operand))return true;
        if(!(operand.getLeaf() instanceof MethodInvocationTree op)||op.getArguments().size()!=1||
           !(op.getArguments().get(0) instanceof LiteralTree lit)||!(lit.getValue() instanceof Boolean)||
           !(op.getMethodSelect() instanceof MemberSelectTree m))return false;
        var method=new TreePath(operand,m);
        return t.getElement(method) instanceof ExecutableElement bold&&bold.getSimpleName().contentEquals("withBold")&&
            binary(t,bold.getEnclosingElement(),CHAT+"Style")&&exactStyleEmpty(t,new TreePath(method,m.getExpression()));
    }
    /** Preserve authored argument evaluation even if class/link initialization order differs for new vs invokestatic. */
    private static boolean inertStringOperand(Trees t,TreePath arg) {
        if(arg.getLeaf() instanceof LiteralTree lit)return lit.getValue()==null||lit.getValue() instanceof String;
        if(!(arg.getLeaf() instanceof IdentifierTree)||!(t.getElement(arg) instanceof VariableElement v))return false;
        return (v.getKind()==ElementKind.PARAMETER||v.getKind()==ElementKind.LOCAL_VARIABLE)&&
            nominal(t,v.asType(),"java.lang.String");
    }
    private static boolean exactStyleEmpty(Trees t,TreePath field){
        return field.getLeaf() instanceof MemberSelectTree s&&t.getElement(field) instanceof VariableElement v&&
            v.getSimpleName().contentEquals("EMPTY")&&binary(t,v.getEnclosingElement(),CHAT+"Style")&&
            v.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))&&
            binary(t,t.getElement(new TreePath(field,s.getExpression())),CHAT+"Style");
    }
    private static boolean nominal(Trees t,TypeMirror ty,String name) {
        return ty instanceof DeclaredType d&&binary(t,d.asElement(),name);
    }
    private static boolean binary(Trees t,Element e,String name) {
        return e instanceof TypeElement ty&&ty.getQualifiedName().contentEquals(name)&&t.getPath(e)==null;
    }
}
