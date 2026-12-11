package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import java.util.Optional;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

/** Narrow source emission/target binding for real Java-class-only JEI recipe transfer selection. */
final class TypedJeiTransferInsertion {
    record Edit(String handler, String menu, int offset, String addition) {}
    private static final String API = "mezz.jei.api.recipe.transfer.IRecipeTransferInfo";
    private static final String MENU_TYPE = "net.minecraft.world.inventory.MenuType";

    static Optional<Edit> oldClaim(Trees trees,Elements elements,Types types,TypeElement handler,String exactSource) {
        var admitted=TypedJeiTransferShape.inspect(trees,elements,types,handler);
        if(admitted.isEmpty()) return Optional.empty();
        var m=admitted.orElseThrow();
        String menu=m.menu().getQualifiedName().toString();
        if(menu.isBlank() || !menu.matches("[a-zA-Z_$][\\w$]*(\\.[a-zA-Z_$][\\w$]*)*") ||
           handler.getQualifiedName().toString().isBlank()) return Optional.empty();
        var location=trees.getPath(handler);
        if(location==null || !(location.getLeaf() instanceof ClassTree)) return Optional.empty();
        var unit=location.getCompilationUnit();
        long end=trees.getSourcePositions().getEndPosition(unit,location.getLeaf());
        if(end<1 || end>exactSource.length() || exactSource.charAt((int)end-1)!='}') return Optional.empty();
        // Do not change public/legacy declarations, imports, constructors, or any overridden menu behavior.
        String e="\n    @java.lang.Override\n    public java.util.Optional<"+MENU_TYPE+"<"+menu+
            ">> getMenuType() {\n        return java.util.Optional.empty();\n    }\n";
        return Optional.of(new Edit(handler.getQualifiedName().toString(),menu,(int)end-1,e));
    }

    static boolean verifyTarget(Trees trees,Elements elements,Types types,Edit expected,
                                 CompilationUnitTree unit,String exactTarget) {
        var handler=elements.getTypeElement(expected.handler);
        var menu=elements.getTypeElement(expected.menu);
        var api=elements.getTypeElement(API);
        if(handler==null||menu==null||api==null||trees.getPath(api)!=null||
           !handler.getModifiers().contains(Modifier.FINAL)||!menu.getModifiers().contains(Modifier.FINAL)||
           expected.offset+expected.addition.length()>exactTarget.length()||
           !exactTarget.startsWith(expected.addition,expected.offset)) return false;
        if(!(menu.getSuperclass() instanceof DeclaredType menuSuper) ||
           !(menuSuper.asElement() instanceof TypeElement nativeMenu) ||
           !nativeMenu.getQualifiedName().contentEquals("net.minecraft.world.inventory.AbstractContainerMenu") ||
           trees.getPath(nativeMenu)!=null) return false;
        var menuTypeGetters=elements.getAllMembers(menu).stream().filter(e->e.getKind()==ElementKind.METHOD &&
            e instanceof ExecutableElement x && x.getSimpleName().contentEquals("getType") &&
            x.getParameters().isEmpty()).toList();
        if(menuTypeGetters.size()!=1 || !menuTypeGetters.get(0).getEnclosingElement().equals(nativeMenu)) return false;
        var contract=api.getEnclosedElements().stream().filter(e->e.getKind()==ElementKind.METHOD &&
            e instanceof ExecutableElement x && x.getSimpleName().contentEquals("getMenuType") &&
            x.getParameters().isEmpty() && x.getModifiers().contains(Modifier.ABSTRACT)).toList();
        var offers=handler.getEnclosedElements().stream().filter(e->e.getKind()==ElementKind.METHOD &&
            e instanceof ExecutableElement x && x.getSimpleName().contentEquals("getMenuType") &&
            x.getParameters().isEmpty()).toList();
        if(contract.size()!=1||offers.size()!=1||!(offers.get(0) instanceof ExecutableElement offer)||
           !elements.overrides(offer,(ExecutableElement)contract.get(0),handler) ||
           !offer.getModifiers().contains(Modifier.PUBLIC)) return false;
        if(!(offer.getReturnType() instanceof DeclaredType optional)||
           !((TypeElement)optional.asElement()).getQualifiedName().contentEquals("java.util.Optional")||
           optional.getTypeArguments().size()!=1 ||
           !(optional.getTypeArguments().get(0) instanceof DeclaredType mt) ||
           !((TypeElement)mt.asElement()).getQualifiedName().contentEquals(MENU_TYPE) ||
           mt.getTypeArguments().size()!=1 || !types.isSameType(mt.getTypeArguments().get(0), menu.asType()))
            return false;
        var path=trees.getPath(offer);
        if(path==null||path.getCompilationUnit()!=unit||
           !(path.getLeaf() instanceof MethodTree method)||method.getBody()==null||
           method.getBody().getStatements().size()!=1||
           !(method.getBody().getStatements().get(0) instanceof ReturnTree value)||
           !(value.getExpression() instanceof MethodInvocationTree invocation)||!invocation.getArguments().isEmpty())
            return false;
        long p=trees.getSourcePositions().getStartPosition(unit,method),
             q=trees.getSourcePositions().getEndPosition(unit,method);
        if(p<=expected.offset || q>=expected.offset+expected.addition.length()) return false;
        var call=new TreePath(new TreePath(new TreePath(path,method.getBody()),value),invocation);
        return trees.getElement(call) instanceof ExecutableElement empty &&
            empty.getSimpleName().contentEquals("empty") && empty.getParameters().isEmpty() &&
            empty.getModifiers().contains(Modifier.STATIC) && empty.getEnclosingElement() instanceof TypeElement opt &&
            opt.getQualifiedName().contentEquals("java.util.Optional") &&
            elements.getModuleOf(opt).getQualifiedName().contentEquals("java.base") && trees.getPath(opt)==null;
    }
}
