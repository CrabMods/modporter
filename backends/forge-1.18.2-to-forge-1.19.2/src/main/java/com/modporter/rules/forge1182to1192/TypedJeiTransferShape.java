package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.*;
import java.util.*;

/** An independently reviewed old-source detector; it issues no permit to write. */
final class TypedJeiTransferShape {
    private static final String TRANSFER = "mezz.jei.api.recipe.transfer.IRecipeTransferInfo";
    private static final String MENU = "net.minecraft.world.inventory.AbstractContainerMenu";
    private static final String MENU_TYPE = "net.minecraft.world.inventory.MenuType";

    record Match(TypeElement handler, TypeElement menu) {}

    static Optional<Match> inspect(Trees trees, Elements elements, Types types, TypeElement handler) {
        if (handler.getKind() != ElementKind.CLASS || !handler.getModifiers().contains(Modifier.FINAL) ||
            trees.getPath(handler)==null || handler.getInterfaces().size()!=1 ||
            !named(types,handler.getSuperclass(),"java.lang.Object") ||
            !(handler.getInterfaces().get(0) instanceof DeclaredType transfer) ||
            !named(types,transfer,TRANSFER) || transfer.getTypeArguments().size()!=2)
            return Optional.empty();
        if (!(types.asElement(transfer) instanceof TypeElement transferApi) || trees.getPath(transferApi)!=null ||
            !transferApi.getEnclosedElements().stream().anyMatch(x->method(x,"getContainerClass",0)))
            return Optional.empty();
        TypeMirror bound=transfer.getTypeArguments().get(0);
        if (!(bound instanceof DeclaredType dt) || !dt.getTypeArguments().isEmpty() ||
            !(dt.asElement() instanceof TypeElement menu) || menu.getKind()!=ElementKind.CLASS ||
            trees.getPath(menu)==null || !menu.getModifiers().contains(Modifier.FINAL) ||
            !named(types,menu.getSuperclass(),MENU) || !menu.getInterfaces().isEmpty())
            return Optional.empty();
        var getter = elements.getAllMembers(menu).stream().filter(x->method(x,"getType",0)).toList();
        if (getter.size()!=1 || !(getter.get(0) instanceof ExecutableElement nativeGetter) ||
            !(nativeGetter.getEnclosingElement() instanceof TypeElement stock) ||
            !stock.getQualifiedName().contentEquals(MENU) || trees.getPath(stock)!=null ||
            !named(types,nativeGetter.getReturnType(),MENU_TYPE)) return Optional.empty();

        var own=handler.getEnclosedElements().stream().filter(x->method(x,"getContainerClass",0)).toList();
        if (own.size()!=1 || !(own.get(0) instanceof ExecutableElement e) ||
            !e.getModifiers().contains(Modifier.PUBLIC) ||
            handler.getEnclosedElements().stream().anyMatch(x->x.getSimpleName().contentEquals("getMenuType")))
            return Optional.empty();
        var method=trees.getPath(e);
        if (method==null || !(method.getLeaf() instanceof MethodTree mt) ||
            mt.getBody()==null || mt.getBody().getStatements().size()!=1 ||
            !(mt.getBody().getStatements().get(0) instanceof ReturnTree ret) ||
            !(ret.getExpression() instanceof MemberSelectTree literal) || !literal.getIdentifier().contentEquals("class"))
            return Optional.empty();
        var body=new TreePath(method,mt.getBody());
        var value=new TreePath(new TreePath(body,ret),literal);
        if (!types.isSameType(bound,trees.getTypeMirror(new TreePath(value,literal.getExpression()))))
            return Optional.empty();

        var constructors=menu.getEnclosedElements().stream().filter(x->x.getKind()==ElementKind.CONSTRUCTOR).toList();
        if (constructors.isEmpty()) return Optional.empty();
        for(var c:constructors) {
            var p=trees.getPath(c);
            if (p==null || !(p.getLeaf() instanceof MethodTree ctor) || ctor.getBody()==null ||
                ctor.getBody().getStatements().isEmpty() || !(ctor.getBody().getStatements().get(0) instanceof ExpressionStatementTree expr) ||
                !(expr.getExpression() instanceof MethodInvocationTree call) || call.getArguments().size()!=2 ||
                !(call.getMethodSelect() instanceof IdentifierTree id) || !id.getName().contentEquals("super"))
                return Optional.empty();
            var cp=new TreePath(new TreePath(new TreePath(p,ctor.getBody()),expr),call);
            var actual=trees.getElement(cp);
            if (!(actual instanceof ExecutableElement constructor) || constructor.getKind()!=ElementKind.CONSTRUCTOR ||
                !constructor.getEnclosingElement().equals(stock) || constructor.getParameters().size()!=2 ||
                !named(types,constructor.getParameters().get(0).asType(),MENU_TYPE) ||
                constructor.getParameters().get(1).asType().getKind()!=TypeKind.INT)
                return Optional.empty();
            // Require the original to supply a known direct native MenuType field. No computed or nullable owner.
            if (!(call.getArguments().get(0) instanceof MemberSelectTree field) ||
                !(field.getExpression() instanceof IdentifierTree || field.getExpression() instanceof MemberSelectTree))
                return Optional.empty();
            var fp=new TreePath(cp,field);
            var binding=trees.getElement(fp);
            var qualifier=trees.getElement(new TreePath(fp,field.getExpression()));
            if (!(binding instanceof VariableElement f) || f.getKind()!=ElementKind.FIELD ||
                !f.getModifiers().containsAll(EnumSet.of(Modifier.STATIC,Modifier.FINAL)) ||
                !(f.getEnclosingElement() instanceof TypeElement holder) || qualifier!=holder ||
                !holder.getQualifiedName().contentEquals(MENU_TYPE) || trees.getPath(holder)!=null ||
                !named(types,f.asType(),MENU_TYPE))
                return Optional.empty();
        }
        return Optional.of(new Match(handler,menu));
    }

    private static boolean method(Element e,String name,int arity) {
        return e.getKind()==ElementKind.METHOD && e instanceof ExecutableElement x &&
            x.getSimpleName().contentEquals(name) && x.getParameters().size()==arity;
    }
    private static boolean named(Types t,TypeMirror x,String name) {
        return x!=null && x.getKind()==TypeKind.DECLARED && t.asElement(x) instanceof TypeElement e &&
            e.getQualifiedName().contentEquals(name);
    }
}
