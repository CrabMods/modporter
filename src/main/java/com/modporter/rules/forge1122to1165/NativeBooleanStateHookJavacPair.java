package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

final class NativeBooleanStateHookJavacPair {
    private static final String BLOCK="net.minecraft.block.Block", MAT="net.minecraft.block.material.Material";
    private static final String PROPS="net.minecraft.block.AbstractBlock.Properties";
    private static final String OLD_PROP="net.minecraft.block.properties.PropertyBool", NEW_PROP="net.minecraft.state.BooleanProperty";
    private static final String OLD_CONTAINER="net.minecraft.block.state.BlockStateContainer", NEW_CONTAINER="net.minecraft.state.StateContainer";
    private static final String OLD_STATE="net.minecraft.block.state.IBlockState", NEW_STATE="net.minecraft.block.BlockState";
    private static final String OLD_GENERIC="net.minecraft.block.properties.IProperty", NEW_GENERIC="net.minecraft.state.Property";
    private static final String BUILDER="net.minecraft.state.StateContainer.Builder";
    private static final String BINDER="modporter$states";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,String name,String property,String defaultValue) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native Boolean state attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);var unit=units.iterator().next();
            var edits=new ArrayList<Edit>();
            var c=new Object(){
                Element sym(TreePath p){return trees.getElement(p);}
                String erased(TreePath p){return task.getTypes().erasure(trees.getTypeMirror(p)).toString();}
                String erased(javax.lang.model.type.TypeMirror m){return task.getTypes().erasure(m).toString();}
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                void edit(Tree t,String value){
                    if(!legacy)return;
                    var before=span(t);
                    check(!before.contains("//")&&!before.contains("/*"));
                    edits.add(new Edit(start(t),end(t),before,value));
                }
                MethodInvocationTree invocation(TreePath p){
                    check(p.getLeaf() instanceof MethodInvocationTree);var t=(MethodInvocationTree)p.getLeaf();
                    check(t.getTypeArguments().isEmpty());return t;
                }
                ExecutableElement call(TreePath p){
                    var e=sym(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;
                }
                void exact(TreePath p,String owner,String method,String ...params){
                    var e=call(p);
                    check(e.getEnclosingElement().toString().equals(owner)&&e.getSimpleName().contentEquals(method)&&
                        e.getParameters().stream().map(a->erased(a.asType())).toList().equals(List.of(params)));
                }
                TreePath receiver(TreePath p){
                    var i=invocation(p);check(i.getMethodSelect() instanceof MemberSelectTree);
                    var v=(MemberSelectTree)i.getMethodSelect();return child(child(p,v),v.getExpression());
                }
                TreePath argument(TreePath p,int i){return child(p,invocation(p).getArguments().get(i));}
                void property(TreePath p,Element field){check(field.equals(sym(p))&&p.getLeaf() instanceof IdentifierTree);}
                TreePath statement(TreePath p,int n){
                    var method=(MethodTree)p.getLeaf();
                    return child(child(p,method.getBody()),method.getBody().getStatements().get(n));
                }
                TreePath expression(TreePath stmt){
                    check(stmt.getLeaf() instanceof ExpressionStatementTree);
                    return child(stmt,((ExpressionStatementTree)stmt.getLeaf()).getExpression());
                }
                boolean isThis(TreePath p){return p.getLeaf() instanceof IdentifierTree&&((IdentifierTree)p.getLeaf()).getName().contentEquals("this");}
            };
            check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree);
            var p=new TreePath(unit);
            var klass=(ClassTree)unit.getTypeDecls().get(0);var kp=child(p,klass);
            check(klass.getKind()==Tree.Kind.CLASS&&klass.getTypeParameters().isEmpty()&&klass.getImplementsClause().isEmpty()&&
                klass.getModifiers().getFlags().equals(Set.of(Modifier.FINAL))&&klass.getModifiers().getAnnotations().isEmpty()&&
                klass.getExtendsClause()!=null&&c.erased(child(kp,klass.getExtendsClause())).equals(BLOCK));
            check(klass.getMembers().size()==3);
            var fields=klass.getMembers().stream().filter(t->t instanceof VariableTree).map(t->(VariableTree)t).toList();
            var funcs=klass.getMembers().stream().filter(t->t instanceof MethodTree).map(t->(MethodTree)t).toList();
            check(fields.size()==1&&funcs.size()==2);
            var field=fields.get(0);var fp=child(kp,field);
            var property=Objects.requireNonNull(c.sym(fp));
            var propertyType=legacy?OLD_PROP:NEW_PROP;
            check(field.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL))&&
                field.getModifiers().getAnnotations().isEmpty()&&c.erased(child(fp,field.getType())).equals(propertyType));
            var factory=child(fp,Objects.requireNonNull(field.getInitializer()));
            c.exact(factory,propertyType,"create","java.lang.String");
            check(c.call(factory).getModifiers().contains(Modifier.STATIC));
            var propertyName=c.argument(factory,0).getLeaf();
            check(propertyName instanceof LiteralTree&&((LiteralTree)propertyName).getValue() instanceof String);
            var name=(String)((LiteralTree)propertyName).getValue();
            check(name.matches("[a-z0-9_]+"));
            c.edit(field.getType(),NEW_PROP);c.edit(c.receiver(factory).getLeaf(),NEW_PROP);

            var constructor=funcs.stream().filter(f->f.getReturnType()==null).findFirst().orElseThrow();
            var ctor=child(kp,constructor);
            check(constructor.getModifiers().getAnnotations().isEmpty()&&constructor.getParameters().isEmpty()&&
                constructor.getTypeParameters().isEmpty()&&constructor.getThrows().isEmpty()&&constructor.getBody()!=null&&
                constructor.getBody().getStatements().size()==2);
            var superCall=c.expression(c.statement(ctor,0));
            c.exact(superCall,BLOCK,"<init>",legacy?MAT:PROPS);
            check(c.invocation(superCall).getMethodSelect().toString().equals("super"));
            var material=c.argument(superCall,0);
            if(!legacy){c.exact(material,PROPS,"create",MAT);material=c.argument(material,0);}
            var rock=c.sym(material);
            check(rock!=null&&rock.getKind()==ElementKind.FIELD&&rock.getEnclosingElement().toString().equals(MAT)&&
                rock.getSimpleName().contentEquals("ROCK")&&rock.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)));
            c.edit(material.getLeaf(),PROPS+".create("+c.span(material.getLeaf())+")");

            var defaultCall=c.expression(c.statement(ctor,1));
            c.exact(defaultCall,BLOCK,"setDefaultState",legacy?OLD_STATE:NEW_STATE);
            var with=c.argument(defaultCall,0);
            c.exact(with,legacy?OLD_STATE:"net.minecraft.state.StateHolder",legacy?"withProperty":"with",
                legacy?OLD_GENERIC:NEW_GENERIC,"java.lang.Comparable");
            check(c.erased(with).equals(legacy?OLD_STATE:NEW_STATE));c.property(c.argument(with,0),property);
            var bool=c.argument(with,1).getLeaf();
            check(bool instanceof LiteralTree&&((LiteralTree)bool).getValue() instanceof Boolean);
            var base=c.receiver(with);c.exact(base,legacy?OLD_CONTAINER:NEW_CONTAINER,"getBaseState");
            var holder=c.receiver(base);
            if(legacy){
                var nativeField=c.sym(holder);
                check(nativeField!=null&&nativeField.getKind()==ElementKind.FIELD&&nativeField.getEnclosingElement().toString().equals(BLOCK)&&
                    nativeField.getSimpleName().contentEquals("blockState")&&c.erased(holder).equals(OLD_CONTAINER));
                check(c.span(holder.getLeaf()).equals("this.blockState")||c.span(holder.getLeaf()).equals("blockState"));
                c.edit(with.getLeaf(),"this.getStateContainer().getBaseState().with("+property.getSimpleName()+", "+c.span(bool)+")");
            }else{
                c.exact(holder,BLOCK,"getStateContainer");check(c.isThis(c.receiver(holder)));
            }

            var hook=funcs.stream().filter(f->f.getReturnType()!=null).findFirst().orElseThrow();
            var hp=child(kp,hook);var override=c.call(hp);
            var baseElement=task.getElements().getTypeElement(BLOCK);
            var baseName=legacy?"createBlockState":"fillStateContainer";
            var nativeHook=baseElement.getEnclosedElements().stream().filter(x->x instanceof ExecutableElement&&x.getSimpleName().contentEquals(baseName))
                .map(x->(ExecutableElement)x).findFirst().orElseThrow();
            check(task.getElements().overrides(override,nativeHook,(TypeElement)c.sym(kp))&&
                hook.getModifiers().getFlags().equals(Set.of(Modifier.PROTECTED))&&hook.getModifiers().getAnnotations().size()==1&&
                c.erased(child(child(hp,hook.getModifiers().getAnnotations().get(0)),hook.getModifiers().getAnnotations().get(0).getAnnotationType())).equals("java.lang.Override")&&
                hook.getTypeParameters().isEmpty()&&hook.getThrows().isEmpty()&&hook.getBody()!=null&&hook.getBody().getStatements().size()==1);
            var line=c.statement(hp,0);
            if(legacy){
                check(hook.getParameters().isEmpty()&&line.getLeaf() instanceof ReturnTree);
                var alloc=child(line,((ReturnTree)line.getLeaf()).getExpression());
                check(alloc.getLeaf() instanceof NewClassTree);
                var n=(NewClassTree)alloc.getLeaf();
                c.exact(alloc,OLD_CONTAINER,"<init>",BLOCK,OLD_GENERIC+"[]");
                check(n.getArguments().size()==2&&n.getTypeArguments().isEmpty()&&n.getEnclosingExpression()==null&&n.getClassBody()==null&&
                    c.isThis(child(alloc,n.getArguments().get(0))));
                var iterable=child(alloc,n.getArguments().get(1));
                if(iterable.getLeaf() instanceof NewArrayTree a){
                    check(a.getDimensions().isEmpty()&&a.getInitializers().size()==1&&c.erased(iterable).equals(OLD_GENERIC+"[]"));
                    iterable=child(iterable,a.getInitializers().get(0));
                }
                c.property(iterable,property);
                c.edit(hook,"@Override protected void fillStateContainer("+BUILDER+"<"+BLOCK+", "+NEW_STATE+"> "+BINDER+
                    ") { "+BINDER+".add("+property.getSimpleName()+"); }");
            }else{
                check(hook.getParameters().size()==1&&hook.getParameters().get(0).getName().contentEquals(BINDER));
                var parameter=c.sym(child(hp,hook.getParameters().get(0)));
                var register=c.expression(line);c.exact(register,BUILDER,"add",NEW_GENERIC+"[]");
                check(parameter.equals(c.sym(c.receiver(register))));c.property(c.argument(register,0),property);
            }
            for(var i:unit.getImports()){
                var path=child(child(p,i),i.getQualifiedIdentifier());var sym=c.sym(path);
                if(legacy&&sym!=null&&Set.of(OLD_PROP,OLD_CONTAINER,OLD_GENERIC).contains(sym.toString())){
                    check(!i.isStatic());c.edit(i,"");
                }
            }
            return new Proof(List.copyOf(edits),name,property.getSimpleName().toString(),c.span(bool));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean b) {if(!b)throw new IllegalArgumentException("Expected one closed stock Boolean state, exact direct Block construction and an explicit default; metadata and open APIs are held");}
}
