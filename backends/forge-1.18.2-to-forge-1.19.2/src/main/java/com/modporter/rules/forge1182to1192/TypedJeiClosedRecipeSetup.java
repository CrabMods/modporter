package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.*;

/**
 * Plan a single closed JEI default-super call. The old default evaluates getAllFocuses once,
 * then forwards to the deprecated List overload, which must be the proven stock no-op.
 */
final class TypedJeiClosedRecipeSetup {
    private static final String CATEGORY="mezz.jei.api.recipe.category.IRecipeCategory";
    private static final String BUILDER="mezz.jei.api.gui.builder.IRecipeLayoutBuilder";
    private static final String FOCUS="mezz.jei.api.recipe.IFocusGroup";
    record Claim(int from,int end,String before,String replacement) {}

    static Optional<Claim> inspect(Trees trees,Elements elements,Types types,ExecutableElement method,String original) {
        if (!(method.getEnclosingElement() instanceof TypeElement handler) ||
            !handler.getModifiers().contains(Modifier.FINAL) || handler.getInterfaces().size()!=1 ||
            !qualified(types,handler.getSuperclass(),"java.lang.Object") ||
            !qualified(types,handler.getInterfaces().get(0),CATEGORY) ||
            !method.getSimpleName().contentEquals("setRecipe") || method.getParameters().size()!=3 ||
            method.getReturnType().getKind()!=TypeKind.VOID) return Optional.empty();
        var cat=elements.getTypeElement(CATEGORY);
        if (cat==null || trees.getPath(cat)!=null) return Optional.empty();
        var listDispatch=elements.getAllMembers(handler).stream().filter(x->x instanceof ExecutableElement e &&
            signature(types,e,"setRecipe",BUILDER,"java.lang.Object","java.util.List")).toList();
        if (listDispatch.size()!=1 || !(listDispatch.get(0) instanceof ExecutableElement list) ||
            !cat.equals(list.getEnclosingElement()) || !list.isDefault()) return Optional.empty();

        var path=trees.getPath(method);
        if (path==null || !(path.getLeaf() instanceof MethodTree node) || node.getBody()==null) return Optional.empty();
        var body=new TreePath(path,node.getBody());
        var stats=node.getBody().getStatements();
        if(stats.size()<2 || !(stats.get(stats.size()-1) instanceof ExpressionStatementTree last) ||
           !(last.getExpression() instanceof MethodInvocationTree call) || call.getArguments().size()!=3 ||
           !(call.getMethodSelect() instanceof MemberSelectTree setter) ||
           !(setter.getExpression() instanceof MemberSelectTree qsuper) || !qsuper.getIdentifier().contentEquals("super"))
            return Optional.empty();
        var cp=new TreePath(new TreePath(body,last),call);
        var member=trees.getElement(cp);
        if(!(member instanceof ExecutableElement selected) || !cat.equals(selected.getEnclosingElement()) ||
           !selected.isDefault() || !signature(types,selected,"setRecipe",BUILDER,"java.lang.Object",FOCUS) ||
           !elements.overrides(method,selected,handler)) return Optional.empty();
        for(int i=0;i<3;i++){
            var a=call.getArguments().get(i);
            if(!(a instanceof IdentifierTree) || !method.getParameters().get(i).equals(trees.getElement(new TreePath(cp,a))))
                return Optional.empty();
        }
        var prior=stats.get(stats.size()-2);
        if(!(prior instanceof ExpressionStatementTree statement) ||
           !(statement.getExpression() instanceof MethodInvocationTree guard) || guard.getArguments().size()!=1 ||
           !(guard.getArguments().get(0) instanceof IdentifierTree focus)) return Optional.empty();
        var gp=new TreePath(new TreePath(body,prior),guard);
        var checked=trees.getElement(gp);
        if(!method.getParameters().get(2).equals(trees.getElement(new TreePath(gp,focus))) ||
            !(checked instanceof ExecutableElement guardMethod) ||
            !signature(types,guardMethod,"requireNonNull","java.lang.Object") ||
            !(guardMethod.getEnclosingElement() instanceof TypeElement objects) ||
            !objects.getQualifiedName().contentEquals("java.util.Objects") ||
            !elements.getModuleOf(objects).getQualifiedName().contentEquals("java.base"))
            return Optional.empty();

        var u=path.getCompilationUnit();
        var positions=trees.getSourcePositions();
        long from=positions.getStartPosition(u,call), end=positions.getEndPosition(u,call);
        long fn=positions.getStartPosition(u,call.getArguments().get(2)), fe=positions.getEndPosition(u,call.getArguments().get(2));
        if(from<0 || end<=from || end>original.length() || fn<from || fe> end || fe<=fn) return Optional.empty();
        String originalCall=original.substring((int)from,(int)end);
        String actualFocus=original.substring((int)fn,(int)fe);
        // Preserve trivia by holding when removing this call would erase comments or unsupported escapes.
        if(originalCall.contains("//") || originalCall.contains("/*") ||
           !actualFocus.equals(focus.getName().toString())) return Optional.empty();
        return Optional.of(new Claim((int)from,(int)end,originalCall,actualFocus+".getAllFocuses()"));
    }

    static boolean verifyTarget(Trees trees,Elements elements,Types types,ExecutableElement method,
                                Claim claim,String exactTarget) {
        var p=trees.getPath(method);
        if(p==null || !(p.getLeaf() instanceof MethodTree target) || target.getBody()==null ||
           target.getBody().getStatements().size()<2 || method.getParameters().size()!=3 ||
           !(method.getEnclosingElement() instanceof TypeElement owner) || !owner.getModifiers().contains(Modifier.FINAL))
            return false;
        var stats=target.getBody().getStatements();
        var last=stats.get(stats.size()-1);
        if(!(last instanceof ExpressionStatementTree e) || !(e.getExpression() instanceof MethodInvocationTree call) ||
           !(call.getMethodSelect() instanceof MemberSelectTree selected) ||
           !(selected.getExpression() instanceof IdentifierTree)) return false;
        var unit=p.getCompilationUnit();
        var source=trees.getSourcePositions();
        long a=source.getStartPosition(unit,call), b=source.getEndPosition(unit,call);
        if(a!=claim.from || b!=a+claim.replacement.length() || b>exactTarget.length() ||
           !exactTarget.startsWith(claim.replacement,(int)a)) return false;
        var cp=new TreePath(new TreePath(new TreePath(p,target.getBody()),last),call);
        var fp=new TreePath(new TreePath(cp,selected),selected.getExpression());
        if(!method.getParameters().get(2).equals(trees.getElement(fp))) return false;
        var binding=trees.getElement(cp);
        if(!(binding instanceof ExecutableElement m) || !signature(types,m,"getAllFocuses") ||
           !qualified(types,types.erasure(m.getReturnType()),"java.util.List") ||
           !(m.getEnclosingElement() instanceof TypeElement legacyFocus) ||
           !legacyFocus.getQualifiedName().contentEquals(FOCUS) || trees.getPath(legacyFocus)!=null) return false;
        var category=elements.getTypeElement(CATEGORY);
        if(category==null||trees.getPath(category)!=null) return false;
        return category.getEnclosedElements().stream().anyMatch(x->x instanceof ExecutableElement y &&
            y.getModifiers().contains(Modifier.ABSTRACT) && signature(types,y,"setRecipe",BUILDER,"java.lang.Object",FOCUS) &&
            elements.overrides(method,y,owner));
    }

    static boolean isStockDefaultCall(Trees trees,Types types,TreePath path) {
        if(!(path.getLeaf() instanceof MethodInvocationTree invocation) ||
           !(invocation.getMethodSelect() instanceof MemberSelectTree select)) return false;
        var receiver=select.getExpression();
        boolean explicitSuper=receiver instanceof IdentifierTree id && id.getName().contentEquals("super") ||
            receiver instanceof MemberSelectTree q && q.getIdentifier().contentEquals("super");
        if(!explicitSuper) return false;
        var symbol=trees.getElement(path);
        return symbol instanceof ExecutableElement e && e.isDefault() &&
            e.getEnclosingElement() instanceof TypeElement owner && owner.getQualifiedName().contentEquals(CATEGORY) &&
            trees.getPath(owner)==null && signature(types,e,"setRecipe",BUILDER,"java.lang.Object",FOCUS);
    }

    private static boolean signature(Types types,ExecutableElement e,String name,String... args){
        if(!e.getSimpleName().contentEquals(name)||e.getParameters().size()!=args.length) return false;
        for(int i=0;i<args.length;i++)
            if(!qualified(types,types.erasure(e.getParameters().get(i).asType()),args[i])) return false;
        return true;
    }
    private static boolean qualified(Types types,TypeMirror mirror,String name){
        return mirror.getKind()==TypeKind.DECLARED&&types.asElement(mirror) instanceof TypeElement t&&
            t.getQualifiedName().contentEquals(name);
    }
}
