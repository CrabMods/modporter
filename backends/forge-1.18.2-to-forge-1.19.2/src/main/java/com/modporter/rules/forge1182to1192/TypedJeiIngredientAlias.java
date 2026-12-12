package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** JEI 9 field synonyms have a less specific compile-time type than their JEI 11 replacements. */
final class TypedJeiIngredientAlias {
    private static final String TYPE="mezz.jei.api.ingredients.IIngredientType";
    private static final String SUBTYPE="mezz.jei.api.ingredients.IIngredientTypeWithSubtypes";
    private static final String RECIPE_TYPE="getRecipeType";
    enum Kind {
        ITEM("mezz.jei.api.constants.VanillaTypes","ITEM","ITEM_STACK",
            "net.minecraft.world.item.Item","net.minecraft.world.item.ItemStack"),
        FLUID("mezz.jei.api.forge.ForgeTypes","FLUID","FLUID_STACK",
            "net.minecraft.world.level.material.Fluid","net.minecraftforge.fluids.FluidStack");
        final String owner,oldField,newField,base,payload;
        Kind(String owner,String oldField,String newField,String base,String payload){
            this.owner=owner;this.oldField=oldField;this.newField=newField;this.base=base;this.payload=payload;
        }
        String prefix(){return "(("+TYPE+"<"+payload+">) ";}
    }
    record Alias(String file,String sha,String original,int line,int from,int to,String replacement,Kind kind) {}
    record Position(String file,int end,Kind kind) {}
    record Refusal(String file,int line,String reason) {}
    record Plan(List<Alias> edits,Set<Position> verified,Map<String,List<String>> bindings,List<Refusal> holds) {}

    private static boolean external(HistoricJavaAttribution.Unit u,TypeMirror type,String name){
        return type instanceof DeclaredType d&&d.asElement() instanceof TypeElement owner&&
            owner.getQualifiedName().contentEquals(name)&&u.trees().getPath(owner)==null;
    }
    private static boolean baseType(HistoricJavaAttribution.Unit u,TypeMirror type,Kind k){
        return external(u,type,TYPE)&&type instanceof DeclaredType d&&d.getTypeArguments().size()==1&&
            external(u,d.getTypeArguments().get(0),k.payload);
    }
    private static boolean subType(HistoricJavaAttribution.Unit u,TypeMirror type,Kind k){
        return external(u,type,SUBTYPE)&&type instanceof DeclaredType d&&d.getTypeArguments().size()==2&&
            external(u,d.getTypeArguments().get(0),k.base)&&external(u,d.getTypeArguments().get(1),k.payload);
    }
    private static String qn(Element e){return e instanceof TypeElement t?t.getQualifiedName().toString():"";}
    private static boolean owned(String owner){
        return owner.startsWith("net.minecraft.")||owner.startsWith("net.minecraftforge.")||
            owner.startsWith("mezz.jei.")||owner.startsWith("com.mojang.");
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target,Set<String> bridges){
        return inspect(units,target,bridges,Set.of());
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target,Set<String> bridges,Set<Tree> registrationNodes){
        return inspect(units,target,bridges,registrationNodes,false);
    }

    static Plan inspectFieldBindings(List<HistoricJavaAttribution.Unit> units){
        return inspect(units,true,Set.of(),Set.of(),true);
    }

    private static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target,Set<String> bridges,
                                Set<Tree> registrationNodes,boolean fieldsOnly){
        var changes=new ArrayList<Alias>();
        var verified=new HashSet<Position>();
        var bindings=new TreeMap<String,List<String>>();
        var holds=new ArrayList<Refusal>();
        for(var u:units){
            String path=u.relativePath();
            if(u.tree().getPackageName()!=null&&owned(u.tree().getPackageName()+".")){
                holds.add(new Refusal(path,1,"Authored JEI or platform namespace"));continue;
            }
            var calls=new ArrayList<String>();
            new TreePathScanner<Void,Void>(){
                int start(Tree tree){return (int)u.trees().getSourcePositions().getStartPosition(u.tree(),tree);}
                int end(Tree tree){return (int)u.trees().getSourcePositions().getEndPosition(u.tree(),tree);}
                int line(Tree tree){return (int)u.tree().getLineMap().getLineNumber(Math.max(0,start(tree)));}
                void hold(Tree tree,String reason){holds.add(new Refusal(path,line(tree),reason));}
                @Override public Void visitImport(ImportTree t,Void v){
                    if(!target&&t.isStatic()){
                        String name=t.getQualifiedIdentifier().toString();
                        for(var k:Kind.values())if(name.equals(k.owner+"."+k.oldField))
                            hold(t,"An explicit static JEI ingredient import needs independent ownership proof");
                        if(name.equals(Kind.ITEM.owner+".FLUID"))hold(t,"The legacy cross-holder fluid alias is not transferred");
                    }
                    return null;
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    if(target&&t.getName().contentEquals(RECIPE_TYPE)&&t.getParameters().isEmpty()&&
                        u.trees().getElement(getCurrentPath()) instanceof ExecutableElement m&&
                        bridges.contains(qn(m.getEnclosingElement())))return null;
                    return super.visitMethod(t,v);
                }
                void call(Tree tree){
                    if(fieldsOnly)return;
                    if(u.trees().getElement(getCurrentPath()) instanceof ExecutableElement m){
                        calls.add(qn(m.getEnclosingElement())+"#"+m.getSimpleName()+":"+m.asType()+":"+
                            JeiBindingTypes.shape(u.trees().getTypeMirror(getCurrentPath())));
                    }else hold(tree,"Unresolved executable in the JEI alias graph");
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    if(!registrationNodes.contains(t))call(t);
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    if(!registrationNodes.contains(t))call(t);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    call(t);return super.visitMemberReference(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    if(!fieldsOnly&&!registrationNodes.contains(t)&&u.trees().getElement(getCurrentPath()) instanceof VariableElement variable)
                        calls.add(variable.getKind()+"#"+variable.getSimpleName()+":"+JeiBindingTypes.shape(variable.asType()));
                    return super.visitVariable(t,v);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){
                    if(!target)field(t,null);
                    return super.visitIdentifier(t,v);
                }
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                    field(t,t.getExpression());return super.visitMemberSelect(t,v);
                }
                void field(ExpressionTree t,ExpressionTree qualifier){
                    var ref=getCurrentPath();
                    if(!(u.trees().getElement(ref) instanceof VariableElement f)||f.getKind()!=ElementKind.FIELD)return;
                    String owner=qn(f.getEnclosingElement()),field=f.getSimpleName().toString();
                    if(!target&&Kind.ITEM.owner.equals(owner)&&field.equals("FLUID")){
                        hold(t,"Cross-holder FLUID would change initialization ownership");return;
                    }
                    for(var k:Kind.values()){
                        if(!k.owner.equals(owner)||!(target?k.newField:k.oldField).equals(field))continue;
                        if(qualifier==null||!f.getEnclosingElement().equals(u.trees().getElement(new TreePath(ref,qualifier)))||
                            !external(u,f.getEnclosingElement().asType(),owner)||u.trees().getPath(f)!=null||
                            !f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))){
                            if(!target)hold(t,"A directly qualified external ingredient type is required");
                            return;
                        }
                        int a=start(t),b=end(t);
                        if(target){
                            var parent=ref.getParentPath();
                            if(parent.getLeaf() instanceof TypeCastTree cast&&cast.getExpression()==t&&
                                parent.getParentPath().getLeaf() instanceof ParenthesizedTree group&&group.getExpression()==cast&&
                                subType(u,f.asType(),k)&&baseType(u,u.trees().getTypeMirror(parent),k)&&
                                u.types().isAssignable(f.asType(),u.trees().getTypeMirror(parent))){
                                verified.add(new Position(path,b,k));
                            }
                            return;
                        }
                        if(!baseType(u,f.asType(),k)||a<0||b-a<=field.length()||b>u.source().length()||
                            !u.source().substring(b-field.length(),b).equals(field)){
                            hold(t,"Unexpected alias descriptor or escaped field token");return;
                        }
                        String after=k.prefix()+u.source().substring(a,b-field.length())+k.newField+")";
                        changes.add(new Alias(path,u.sourceSha(),u.source(),line(t),a,b,after,k));
                        return;
                    }
                }
            }.scan(u.tree(),null);
            bindings.put(path,List.copyOf(calls));
        }
        return new Plan(List.copyOf(changes),Set.copyOf(verified),Map.copyOf(bindings),List.copyOf(holds));
    }
}

