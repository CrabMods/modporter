package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;

/** Plans selected native fields whose registry key, payload category and identity are unchanged. */
final class TypedMenuRegistryField {
    private static final String OWNER="net.minecraftforge.registries.ForgeRegistries";
    private static final String MENU="net.minecraft.world.inventory.MenuType";
    private static final String REGISTRY="net.minecraft.core.Registry";
    private static final String KEY="net.minecraft.resources.ResourceKey";
    private static final String FORGE="net.minecraftforge.registries.IForgeRegistry";
    private static final String PROFESSION="net.minecraft.world.entity.npc.VillagerProfession";
    private static final String ENTITY="net.minecraft.world.entity.EntityType";
    private static final String BLOCK_ENTITY="net.minecraft.world.level.block.entity.BlockEntityType";
    // Separate explicit profiles share the source proof without widening either one's authority.
    enum Scope {
        MENU("menu registry"),
        VILLAGER_PROFESSION("villager profession registry"),
        ENTITY_REGISTRIES("entity registry");
        final String label;
        Scope(String label){this.label=label;}
        boolean matches(String owner,String token){
            return switch(this) {
                case MENU -> owner.equals(OWNER)&&token.equals("CONTAINERS")||
                    owner.equals(OWNER+".Keys")&&token.equals("CONTAINER_TYPES");
                case VILLAGER_PROFESSION -> owner.equals(OWNER)&&token.equals("PROFESSIONS");
                case ENTITY_REGISTRIES -> owner.equals(OWNER)&&(token.equals("ENTITIES")||token.equals("BLOCK_ENTITIES"));
            };
        }
        String replacement(String token){
            return switch(this) {
                case MENU -> "MENU_TYPES";
                case VILLAGER_PROFESSION -> "VILLAGER_PROFESSIONS";
                case ENTITY_REGISTRIES -> token.equals("ENTITIES") ? "ENTITY_TYPES" : "BLOCK_ENTITY_TYPES";
            };
        }
    }
    record Edit(String file,String sha,int start,int end,String before,String after) {}
    record Hold(String file,int line,String reason) {}
    record Plan(List<Edit> edits,List<Hold> holds) {
        Plan{edits=List.copyOf(edits);holds=List.copyOf(holds);}
    }
    private TypedMenuRegistryField() {}
    static Plan inspect(HistoricJavaAttribution.Unit u) { return inspect(u,Scope.MENU); }
    static Plan inspect(HistoricJavaAttribution.Unit u,Scope scope) {
        var edits=new ArrayList<Edit>();var holds=new ArrayList<Hold>();
        new TreePathScanner<Void,Void>(){
            @Override public Void visitImport(ImportTree imp,Void ignored) {
                if(!imp.isStatic()||!(imp.getQualifiedIdentifier() instanceof MemberSelectTree n))return null;
                String from=n.getExpression().toString();
                String token=n.getIdentifier().toString();
                if(!scope.matches(from,token))return null;
                // Javac does not expose a symbol on an unused static import selector. Resolve
                // the exact owner and declared field from the attributed binary type instead.
                var owner=u.elements().getTypeElement(from);
                if(owner==null)return null;
                for(var member:owner.getEnclosedElements())if(member instanceof VariableElement f&&
                    f.getSimpleName().contentEquals(token)&&nativeOldField(u,f,owner,scope)){
                    long a=u.trees().getSourcePositions().getStartPosition(u.tree(),imp);
                    holds.add(new Hold(u.relativePath(),a<0?1:(int)u.tree().getLineMap().getLineNumber(a),
                        "Explicit native "+scope.label+" static import is outside this rule"));
                }
                return null;
            }
            @Override public Void visitIdentifier(IdentifierTree n,Void ignored) {
                var path=getCurrentPath();var symbol=u.trees().getElement(path);
                if(symbol instanceof VariableElement v&&v.getEnclosingElement() instanceof TypeElement owner&&nativeOldField(u,v,owner,scope)){
                    long a=u.trees().getSourcePositions().getStartPosition(u.tree(),n);
                    holds.add(new Hold(u.relativePath(),a<0?1:(int)u.tree().getLineMap().getLineNumber(a),
                        "Unqualified native "+scope.label+" field is outside this rule"));
                }
                return super.visitIdentifier(n,ignored);
            }
            @Override public Void visitMemberSelect(MemberSelectTree n,Void ignored) {
                var path=getCurrentPath();
                var e=u.trees().getElement(path);
                if(!(e instanceof VariableElement v)||!(v.getEnclosingElement() instanceof TypeElement owner)||
                    !nativeOldField(u,v,owner,scope))return super.visitMemberSelect(n,ignored);
                long a=u.trees().getSourcePositions().getStartPosition(u.tree(),n);
                var loc=a<0?1:(int)u.tree().getLineMap().getLineNumber(a);
                if(!(u.trees().getElement(new TreePath(path,n.getExpression())) instanceof TypeElement q)||!owner.equals(q)) {
                    holds.add(new Hold(u.relativePath(),loc,"Native "+scope.label+" field requires the exact class qualifier"));
                    return super.visitMemberSelect(n,ignored);
                }
                for(var p=path.getParentPath();p!=null&&!(p.getLeaf() instanceof CompilationUnitTree);p=p.getParentPath())
                    if(p.getLeaf() instanceof ImportTree){
                        holds.add(new Hold(u.relativePath(),loc,"Unqualified static "+scope.label+" import is outside this rule"));
                        return super.visitMemberSelect(n,ignored);
                    }
                String original=v.getSimpleName().toString();
                long end=u.trees().getSourcePositions().getEndPosition(u.tree(),n);
                if(end<original.length()||end>u.source().length()||
                    !u.source().substring((int)end-original.length(),(int)end).equals(original)){
                    holds.add(new Hold(u.relativePath(),loc,"Exact "+scope.label+" identifier span was not proven"));
                    return super.visitMemberSelect(n,ignored);
                }
                edits.add(new Edit(u.relativePath(),u.sourceSha(),(int)end-original.length(),(int)end,original,scope.replacement(original)));
                return super.visitMemberSelect(n,ignored);
            }
        }.scan(u.tree(),null);
        return new Plan(edits,holds);
    }

    private static boolean nativeOldField(HistoricJavaAttribution.Unit u,VariableElement f,TypeElement owner,Scope scope) {
        if(f.getKind()!=ElementKind.FIELD||!f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))||
           u.trees().getPath(f)!=null||u.trees().getPath(owner)!=null||
           !scope.matches(owner.getQualifiedName().toString(),f.getSimpleName().toString()))return false;
        if(scope==Scope.VILLAGER_PROFESSION)
            return singleType(u,f.asType(),FORGE) instanceof DeclaredType p&&p.getTypeArguments().isEmpty()&&
                p.asElement() instanceof TypeElement nativeType&&nativeType.getQualifiedName().contentEquals(PROFESSION)&&
                u.trees().getPath(nativeType)==null;
        if(scope==Scope.ENTITY_REGISTRIES) {
            String type=f.getSimpleName().contentEquals("ENTITIES")?ENTITY:BLOCK_ENTITY;
            return singleType(u,f.asType(),FORGE) instanceof DeclaredType handle && isUnboundedWildcardOf(u,handle,type);
        }
        if(owner.getQualifiedName().contentEquals(OWNER)&&f.getSimpleName().contentEquals("CONTAINERS"))
            return singleType(u,f.asType(),FORGE) instanceof DeclaredType menu && isUnboundedWildcardOf(u,menu,MENU);
        if(owner.getQualifiedName().contentEquals(OWNER+".Keys")&&f.getSimpleName().contentEquals("CONTAINER_TYPES"))
            return singleType(u,singleType(u,f.asType(),KEY),REGISTRY) instanceof DeclaredType menu && isUnboundedWildcardOf(u,menu,MENU);
        return false;
    }
    private static javax.lang.model.type.TypeMirror singleType(HistoricJavaAttribution.Unit u,javax.lang.model.type.TypeMirror mirror,String name) {
        if(mirror instanceof DeclaredType t&&t.asElement() instanceof TypeElement e&&e.getQualifiedName().contentEquals(name)&&u.trees().getPath(e)==null&&
          t.getTypeArguments().size()==1)return t.getTypeArguments().get(0);
        return null;
    }
    private static boolean isUnboundedWildcardOf(HistoricJavaAttribution.Unit u,DeclaredType t,String name) {
        return singleType(u,t,name) instanceof javax.lang.model.type.WildcardType w&&
            w.getExtendsBound()==null&&w.getSuperBound()==null;
    }
}
