package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import java.util.*;

/** The old graph admitted only a bare fresh actor allocation independently of world and metadata. */
final class NativeLinkedTileBlockFactory {
    private static final String PROVIDER="net.minecraft.block.ITileEntityProvider";
    private static final String BLOCK="net.minecraft.block.Block";
    private static final String READER="net.minecraft.world.IBlockReader";
    private static final String TILE="net.minecraft.tileentity.TileEntity";
    private static final String FORGE="net.minecraftforge.common.extensions.IForgeBlock";
    record Anchor(String owner,String filename,int afterSuper,int end){}
    record Output(String filename,String relative,String text){}

    static Anchor inspect(JavacTask j,TypeElement block,TypeElement tile,Map<String,String> units,String companion){
        var t=Trees.instance(j);
        var p=t.getPath(block);
        var tree=(ClassTree)p.getLeaf();
        var provider=j.getElements().getTypeElement(PROVIDER);
        var base=j.getElements().getTypeElement(BLOCK);
        check(provider!=null&&base!=null&&t.getPath(provider)==null&&t.getPath(base)==null&&
            j.getTypes().isSameType(block.getSuperclass(),base.asType())&&
            p.getParentPath().getLeaf() instanceof CompilationUnitTree&&tree.getExtendsClause()!=null&&
            !block.getModifiers().contains(Modifier.ABSTRACT),"Target factory requires a top-level concrete direct Block");
        var admitted=companion!=null;
        check(tree.getImplementsClause().size()==(admitted?1:0)&&
            (!admitted||provider.equals(t.getElement(child(p,tree.getImplementsClause().get(0))))),
            "Existing or foreign block interfaces are outside the linked tile factory");
        var method=provider.getEnclosedElements().stream().filter(e->e instanceof ExecutableElement m&&
            signature(m,"createNewTileEntity",READER)&&m.getReturnType().toString().equals(TILE)).map(e->(ExecutableElement)e).findFirst().orElseThrow();
        var candidates=new ArrayList<ExecutableElement>();
        for(var e:j.getElements().getAllMembers(block))if(e instanceof ExecutableElement m){
            if(m.getSimpleName().contentEquals("createNewTileEntity")){
                check(admitted&&j.getElements().overrides(m,method,block)&&m.getEnclosingElement().equals(block),
                    "Existing author tile factory, overload or inherited binding is held");
                candidates.add(m);
            }
            if(signature(m,"getBlock"))
                check(t.getPath(m.getEnclosingElement())==null,"Author getBlock dispatch in the native factory is held");
            if(signature(m,"createTileEntity","net.minecraft.block.BlockState",READER)||
                signature(m,"hasTileEntity","net.minecraft.block.BlockState"))
                check(m.getEnclosingElement().toString().equals(FORGE)&&t.getPath(m.getEnclosingElement())==null,
                    "Existing block tile-state override is held");
        }
        check(candidates.size()==(admitted?1:0),"Expected exact native target factory count");
        if(admitted){
            var mp=t.getPath(candidates.get(0));var body=((MethodTree)mp.getLeaf()).getBody();
            check(body!=null&&body.getStatements().size()==1&&body.getStatements().get(0) instanceof ReturnTree,
                "Factory no longer returns only the linked fresh tile");
            var result=(ReturnTree)body.getStatements().get(0);
            var exp=child(child(child(mp,body),result),result.getExpression());
            check(exp.getLeaf() instanceof NewClassTree n&&n.getArguments().size()==1&&
                t.getElement(exp) instanceof ExecutableElement c&&c.getEnclosingElement().equals(tile),
                "Wrong target factory allocation type");
            var n=(NewClassTree)exp.getLeaf();var rp=child(exp,n.getArguments().get(0));
            check(rp.getLeaf() instanceof MethodInvocationTree call&&call.getArguments().isEmpty()&&
                t.getElement(rp) instanceof ExecutableElement get&&get.getSimpleName().contentEquals("get")&&
                get.getEnclosingElement().toString().equals("net.minecraftforge.fml.RegistryObject")&&t.getPath(get.getEnclosingElement())==null,
                "Factory no longer reads the exact RegistryObject");
            var call=(MethodInvocationTree)rp.getLeaf();var sel=(MemberSelectTree)call.getMethodSelect();
            var ref=t.getElement(child(child(rp,sel),sel.getExpression()));
            check(ref!=null&&ref.getSimpleName().contentEquals("TYPE")&&ref.getEnclosingElement().toString().equals(companion)&&
                 t.getPath(ref.getEnclosingElement())!=null,"Block factory did not read the emitted companion TYPE");
        }
        var pos=t.getSourcePositions();
        int at=(int)pos.getEndPosition(p.getCompilationUnit(),tree.getExtendsClause());
        int end=(int)pos.getEndPosition(p.getCompilationUnit(),tree)-1;
        var file=block.getSimpleName()+".java";
        var text=Objects.requireNonNull(units.get(file));
        check(at>0&&end>at&&text.charAt(end)=='}',"Unstable linked Block insertion points");
        return new Anchor(block.getQualifiedName().toString(),file,at,end);
    }

    static Output rewrite(Anchor a,NativeLegacyTileRegistrationGraph.Legacy old,Map<String,String> units,String companion){
        var out=new StringBuilder(units.get(a.filename));
        check(a.owner.equals(old.block()),"Block owner differs from compiler-issued legacy factory");
        out.insert(a.end,"\n    @Override public "+TILE+" createNewTileEntity("+READER+" level) {\n"
            +"        return new "+old.tile()+"("+companion+".TYPE.get());\n    }\n");
        out.insert(a.afterSuper," implements "+PROVIDER+" ");
        return new Output(a.filename,a.owner.replace('.','/')+".java",out.toString());
    }
    private static boolean signature(ExecutableElement m,String name,String... params){
        return m.getSimpleName().contentEquals(name)&&m.getParameters().stream().map(p->p.asType().toString()).toList().equals(List.of(params));
    }
    private static TreePath child(TreePath p,Tree node){return new TreePath(p,Objects.requireNonNull(node));}
    private static void check(boolean flag,String reason){if(!flag)throw new IllegalArgumentException(reason);}
}
