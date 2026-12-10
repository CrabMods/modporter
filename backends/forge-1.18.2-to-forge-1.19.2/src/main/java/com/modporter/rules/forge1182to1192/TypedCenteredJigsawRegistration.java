package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

/**
 * A true Forge DeferredRegister producer witness for the historical FEATURE registry.
 * This is not the project-closure authority and does not rewrite or remove Java declarations.
 */
public final class TypedCenteredJigsawRegistration {
    private static final String DEFERRED="net.minecraftforge.registries.DeferredRegister";
    private static final String FORGE="net.minecraftforge.registries.ForgeRegistries";
    private static final String ENTRY="net.minecraftforge.registries.RegistryObject";
    private static final String REGISTRY="net.minecraftforge.registries.IForgeRegistry";
    private static final String FEATURE="net.minecraft.world.level.levelgen.feature.StructureFeature";

    private TypedCenteredJigsawRegistration() {}

    public record Alias(String originalRegistryId,String declaringFeatureClass,
                        VariableElement deferred, VariableElement entry) {}

    public static Optional<Alias> inspect(Trees trees, TreePath entryPath, TreePath deferredPath,
        TypedCenteredJigsawProof.Match feature) {
        if(feature==null||feature.exportsPublicType()||
           !(entryPath.getLeaf() instanceof VariableTree entry)||
           !(deferredPath.getLeaf() instanceof VariableTree deferred)||
           !(trees.getElement(entryPath) instanceof VariableElement e)||
           !(trees.getElement(deferredPath) instanceof VariableElement d)||e.equals(d)||
           !e.getEnclosingElement().equals(d.getEnclosingElement())||
           !privateStaticFinal(e)||!privateStaticFinal(d)||
           !generic(trees,d.asType(),DEFERRED)||!generic(trees,e.asType(),ENTRY)||
           entry.getInitializer()==null||deferred.getInitializer()==null) return Optional.empty();
        var createPath=new TreePath(deferredPath,deferred.getInitializer());
        var create=method(trees,createPath,DEFERRED,"create",2);
        if(create==null)return Optional.empty();
        var createSymbol=(ExecutableElement)trees.getElement(createPath);
        if(!namedBinary(trees,createSymbol.getParameters().get(0).asType(),REGISTRY))return Optional.empty();
        var nativeConst=trees.getElement(new TreePath(createPath,create.getArguments().get(0)));
        if(!(nativeConst instanceof VariableElement f) || !f.getSimpleName().contentEquals("STRUCTURE_FEATURES")
           || !binaryOwner(trees,f,FORGE) || !generic(trees,f.asType(),REGISTRY))return Optional.empty();
        var namespace=literal(create.getArguments().get(1));
        if(namespace==null||!namespace.matches("[a-z0-9_.-]+")||dot(namespace))return Optional.empty();

        var regPath=new TreePath(entryPath,entry.getInitializer());
        var register=method(trees,regPath,DEFERRED,"register",2);
        if(register==null||!(register.getMethodSelect() instanceof MemberSelectTree select))return Optional.empty();
        var receiver=new TreePath(new TreePath(regPath,select),select.getExpression());
        if(!(receiver.getLeaf() instanceof IdentifierTree)||!d.equals(trees.getElement(receiver)))return Optional.empty();
        var key=literal(register.getArguments().get(0));
        if(key==null||!key.matches("[a-z0-9_/.-]+")||Arrays.stream(key.split("/",-1)).anyMatch(x->x.isEmpty()||dot(x)))
            return Optional.empty();
        if(!(register.getArguments().get(1) instanceof MemberReferenceTree ctor)||
           ctor.getMode()!=MemberReferenceTree.ReferenceMode.NEW)return Optional.empty();
        var ctorElement=trees.getElement(new TreePath(regPath,ctor));
        if(!(ctorElement instanceof ExecutableElement constructor)||constructor.getKind()!=ElementKind.CONSTRUCTOR||
           !constructor.getParameters().isEmpty()||!(constructor.getEnclosingElement() instanceof TypeElement origin)||
           !origin.getQualifiedName().contentEquals(feature.exactAuthorClass())||
           trees.getPath(origin)==null)return Optional.empty();
        return Optional.of(new Alias(namespace+":"+key,feature.exactAuthorClass(),d,e));
    }

    private static boolean dot(String s){return s.equals(".")||s.equals("..");}
    private static boolean privateStaticFinal(VariableElement element){
        return element.getKind()==ElementKind.FIELD&&element.getAnnotationMirrors().isEmpty()&&
            element.getModifiers().equals(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL));
    }
    private static String literal(Tree t){
        return t instanceof LiteralTree x && x.getValue() instanceof String s ? s : null;
    }
    private static boolean binaryOwner(Trees t,Element e,String name){
        return e.getEnclosingElement() instanceof TypeElement o && o.getQualifiedName().contentEquals(name) && t.getPath(o)==null;
    }
    private static boolean namedBinary(Trees t,TypeMirror m,String name){
        return m instanceof DeclaredType d && d.asElement() instanceof TypeElement o
            && o.getQualifiedName().contentEquals(name) && t.getPath(o)==null;
    }
    private static boolean generic(Trees t,TypeMirror m,String owner){
        if(!namedBinary(t,m,owner))return false;
        var x=((DeclaredType)m).getTypeArguments();
        if(x.size()!=1||!namedBinary(t,x.get(0),FEATURE))return false;
        var one=((DeclaredType)x.get(0)).getTypeArguments();
        return one.size()==1&&one.get(0) instanceof WildcardType w&&w.getExtendsBound()==null&&w.getSuperBound()==null;
    }
    private static MethodInvocationTree method(Trees t, TreePath path,String owner,String name,int args){
        return path.getLeaf() instanceof MethodInvocationTree x&&x.getTypeArguments().isEmpty()&&x.getArguments().size()==args&&
            t.getElement(path) instanceof ExecutableElement e&&e.getParameters().size()==args&&e.getSimpleName().contentEquals(name)&&
            binaryOwner(t,e,owner)?x:null;
    }
}
