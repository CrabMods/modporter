package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.*;

/** Native Registrate ItemBuilder recipe callback leaf, after a verified old and target ABI closure. */
public final class TypedImmutableDyeDelegate {
    private static final String GENERATOR="noobanidus.libs.noobutil.data.generator.RecipeGenerator";
    private static final String BUILDER="com.tterrag.registrate.builders.ItemBuilder";
    private static final String ENTRY="net.minecraftforge.registries.ForgeRegistryEntry";
    private static final String DELEGATE="net.minecraftforge.registries.IRegistryDelegate";
    private static final String ITEMS="net.minecraft.world.item.Items";
    private static final String ITEM="net.minecraft.world.item.Item";
    private static final List<String> DYE_ARGS=List.of("java.util.function.Supplier","java.util.function.Supplier",
        "int","int","java.util.function.Consumer");
    private static final List<String> RECIPE_ARGS=List.of("com.tterrag.registrate.util.nullness.NonNullBiConsumer");
    private static final String TARGET="net.minecraftforge.registries.ForgeRegistries.ITEMS.getDelegateOrThrow(";

    public record Edit(long begin,long end,String before,String after,String sourceSha256) {}
    private static String q(Element element) {
        return element instanceof TypeElement t?t.getQualifiedName().toString():"";
    }
    private static String sha(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }
    private static TreePath child(TreePath parent,Tree tree){return new TreePath(parent,tree);}
    private static boolean binaryOwner(Trees trees,Element member,String owner) {
        if(member==null)return false;
        var t=member.getEnclosingElement();
        return q(t).equals(owner)&&trees.getPath(t)==null;
    }
    private static boolean method(Trees trees,Types types,Element elem,String owner,String name,List<String> parameters) {
        return elem instanceof ExecutableElement x && binaryOwner(trees,x,owner)
            && x.getSimpleName().contentEquals(name)
            && x.getParameters().stream().map(y->types.erasure(y.asType()).toString()).toList().equals(parameters);
    }
    private static final String REGISTRATE="com.tterrag.registrate.Registrate";
    private static final String ABSTRACT_REGISTRATE="com.tterrag.registrate.AbstractRegistrate";
    private static boolean authenticatedBuilder(Trees trees,Types types,TreePath recipePath,MethodInvocationTree recipe){
        if(!(recipe.getMethodSelect() instanceof MemberSelectTree recipeMember) ||
           !(recipeMember.getExpression() instanceof MethodInvocationTree item) ||
           !(item.getMethodSelect() instanceof MemberSelectTree itemMember) ||
           !(itemMember.getExpression() instanceof MethodInvocationTree factory))return false;
        var itemPath=child(child(recipePath,recipeMember),item);
        var itemMethod=child(itemPath,itemMember);
        if(!method(trees,types,trees.getElement(itemMethod),ABSTRACT_REGISTRATE,"item",
                   List.of("java.lang.String","com.tterrag.registrate.util.nullness.NonNullFunction")))return false;
        var factoryPath=child(itemMethod,factory);
        var creator=trees.getElement(child(factoryPath,factory.getMethodSelect()));
        if(!method(trees,types,creator,REGISTRATE,"create",List.of("java.lang.String")) ||
           !creator.getModifiers().contains(Modifier.STATIC))return false;
        // The exactly proven native builder is consumed by its own register(), not lent to an
        // unaudited builder subclass or a callback registered during some other lifecycle.
        var registerMember=recipePath.getParentPath();
        if(registerMember==null||!(registerMember.getLeaf() instanceof MemberSelectTree r)||r.getExpression()!=recipe)return false;
        var register=registerMember.getParentPath();
        return register!=null&&register.getLeaf() instanceof MethodInvocationTree m
            &&m.getMethodSelect()==r&&method(trees,types,trees.getElement(registerMember),BUILDER,"register",List.of());
    }
    private static boolean foreignNetPrefix(Trees trees,Elements elements,TreePath at){
        for(var scope=trees.getScope(at);scope!=null;scope=scope.getEnclosingScope()){
            for(var member:scope.getLocalElements())if(member.getSimpleName().contentEquals("net"))return true;
            var cls=scope.getEnclosingClass();
            if(cls!=null && elements.getAllMembers(cls).stream().anyMatch(m->m.getSimpleName().contentEquals("net")))return true;
        }
        return false;
    }
    private static boolean freshExactGenerator(Trees trees,Types types,TreePath branch){
        if(!(branch.getLeaf() instanceof NewClassTree n)||n.getClassBody()!=null)return false;
        var ctor=trees.getElement(branch);
        var actual=trees.getTypeMirror(branch);
        return actual != null && types.erasure(actual).toString().equals(GENERATOR)
            && binaryOwner(trees,ctor,GENERATOR);
    }
    private static boolean closedReceiver(Trees trees,Types types,TreePath receiver){
        if(freshExactGenerator(trees,types,receiver))return true;
        var member=trees.getElement(receiver);
        if(!(member instanceof VariableElement v) || !v.getModifiers().contains(Modifier.FINAL))return false;
        if(v.getKind().isField()&&!v.getModifiers().contains(Modifier.PRIVATE))return false;
        if(v.getKind()!=ElementKind.LOCAL_VARIABLE&&!v.getKind().isField())return false;
        var path=trees.getPath(member);
        return path!=null && path.getLeaf() instanceof VariableTree tree && tree.getInitializer()!=null
            && freshExactGenerator(trees,types,child(path,tree.getInitializer()));
    }

    /**
     * caller supplies production's authenticated original compiler result and the static Item
     * old-field/target-field bijection certified from genuine native registries. Never pass a
     * guessed symbol name. This method cannot authorize arbitrary old source paths.
     */
    public static List<Edit> scan(CompilationUnitTree unit,Trees trees,Types types,Elements elements,
                                  String compilerSnapshot,Map<String,String> pairedDyes) {
        var edits=new ArrayList<Edit>();var spans=trees.getSourcePositions();var sourceSha=sha(compilerSnapshot);
        new TreePathScanner<Void,Void>() {
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored) {
                tryPlan(call);
                return super.visitMethodInvocation(call,ignored);
            }
            private void tryPlan(MethodInvocationTree call) {
                if(!(call.getMethodSelect() instanceof MemberSelectTree select)||call.getArguments().size()!=5)return;
                var at=getCurrentPath();var meth=child(at,select);
                if(!method(trees,types,trees.getElement(meth),GENERATOR,"dye",DYE_ARGS) ||
                    !closedReceiver(trees,types,child(meth,select.getExpression())))return;
                var lam=at.getParentPath();
                if(lam==null || !(lam.getLeaf() instanceof LambdaExpressionTree l) || l.getBody()!=call ||
                    l.getParameters().size()!=2)return;
                var cap=lam.getParentPath();
                if(cap==null || !(cap.getLeaf() instanceof MethodInvocationTree recipe) ||
                    recipe.getArguments().size()!=1 || recipe.getArguments().get(0)!=l ||
                    !method(trees,types,trees.getElement(child(cap,recipe.getMethodSelect())),BUILDER,"recipe",RECIPE_ARGS) ||
                    !authenticatedBuilder(trees,types,cap,recipe))return;
                if(!(call.getArguments().get(1) instanceof MemberSelectTree delegate) ||
                    !(delegate.getExpression() instanceof MemberSelectTree constant))return;
                var d=child(at,delegate);
                var member=trees.getElement(d);
                if(!binaryOwner(trees,member,ENTRY) || member.getKind()!=ElementKind.FIELD ||
                    !member.getSimpleName().contentEquals("delegate") ||
                    !types.erasure(member.asType()).toString().equals(DELEGATE))return;
                var field=trees.getElement(child(d,constant));
                if(!binaryOwner(trees,field,ITEMS) || field.getKind()!=ElementKind.FIELD ||
                    !field.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL,Modifier.PUBLIC)) ||
                    !types.erasure(field.asType()).toString().equals(ITEM))return;
                var targetField=pairedDyes.get(field.getSimpleName().toString());
                if(targetField==null||!targetField.matches("[A-Z][A-Z0-9_]*_DYE")||foreignNetPrefix(trees,elements,at))return;
                long from=spans.getStartPosition(unit,delegate),to=spans.getEndPosition(unit,delegate);
                if(from<0||to<=from||to>compilerSnapshot.length())return;
                var before=compilerSnapshot.substring((int)from,(int)to);
                if(!before.equals("Items."+field.getSimpleName()+".delegate") &&
                    !before.equals(ITEMS+"."+field.getSimpleName()+".delegate"))return;
                edits.add(new Edit(from,to,before,TARGET+ITEMS+"."+targetField+")::value",sourceSha));
            }
        }.scan(unit,null);
        return List.copyOf(edits);
    }
}
