package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

final class TypedVendorSoundPlay {
    private static final String MC_LEVEL="net.minecraft.world.level.Level";
    private static final String SOUND="net.minecraft.sounds.SoundEvent";
    private static final List<String> PARAMS=List.of("net.minecraft.world.entity.player.Player","double","double",
        "double",SOUND,"net.minecraft.sounds.SoundSource","float","float");
    record Edit(int start,int end,String before,String after){}
    record Finding(String file,String sha,int line,String field,String reason,Edit edit){}
    record Plan(List<Finding> sites,Map<String,Edit> importEdits){}

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,VerifiedVendorSoundHolder.Holder old,
                        VerifiedVendorSoundHolder.Holder newer,boolean target){
        var out=new ArrayList<Finding>();
        var imports=new HashMap<String,Edit>();
        var scope=target?newer:old;
        var holder=scope.owner().replace('/','.');
        var targetOwner=newer.owner().replace('/','.');
        for(var u:units) {
            var holderType=u.elements().getTypeElement(holder);
            var helperType=u.elements().getTypeElement(scope.namespaceFactoryOwner().replace('/','.'));
            if(holderType==null||helperType==null||u.trees().getPath(holderType)!=null||u.trees().getPath(helperType)!=null)
                throw new IllegalArgumentException("Author or compiler input shadowed vendor sound authority");
        }
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitImport(ImportTree entry,Void v){
                if(!target&&!entry.isStatic()&&entry.getQualifiedIdentifier().toString().equals(holder)){
                    var i=position(u,entry,false);
                    var j=position(u,entry,true);
                    var exact="import "+holder+";";
                    if(i>=0&&j<=u.source().length()&&j>i&&u.source().substring(i,j).equals(exact)){
                        if(imports.putIfAbsent(u.relativePath(),new Edit(i,j,exact,""))!=null)
                            add(entry,"","Repeated explicit old holder import",null);
                    } else add(entry,"","Noncanonical holder import is not edited",null);
                    return null;
                }
                if(!target&&entry.isStatic()&&entry.getQualifiedIdentifier().toString().startsWith(holder+"."))
                    add(entry,"","Static or wildcard vendor holder import was not proved",null);
                return null;
            }

            @Override public Void visitMemberSelect(MemberSelectTree field,Void v){
                var symbol=binding(u,field);
                if(!target&&symbol instanceof TypeElement e&&nativeType(u,e.asType(),holder)) {
                    add(field,"","Alternative fully qualified use of the old holder is not closed",null);
                    return null;
                }
                if(!(symbol instanceof VariableElement member)||!owner(u,member,holder)||
                    !member.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))||
                    !nativeType(u,member.asType(),SOUND))return super.visitMemberSelect(field,v);
                if(!(binding(u,field.getExpression()) instanceof TypeElement te)||!nativeType(u,te.asType(),holder)){
                    add(field,field.getIdentifier().toString(),"Vendor field expression might evaluate a value",null);
                    return null;
                }
                var name=field.getIdentifier().toString();
                VerifiedVendorSoundHolder.Relocation relation;
                try { relation=VerifiedVendorSoundHolder.match(old,newer,name); }
                catch(IllegalArgumentException ex){if(!target)add(field,name,ex.getMessage(),null);return null;}
                var call=getCurrentPath().getParentPath().getLeaf();
                if(!(call instanceof MethodInvocationTree apply)||apply.getArguments().size()!=8||
                    apply.getArguments().get(4)!=field||!levelPlay(u,apply)){
                    if(!target)add(field,name,"Vendor sound escapes the fixed stock Level.playSound slot",null);
                    return null;
                }
                if(!target&&shadowed(u,getCurrentPath(),targetOwner.substring(0,targetOwner.indexOf('.')))){
                    add(field,name,"Qualified target vendor holder is shadowed",null);
                    return null;
                }
                var begin=position(u,field,false);
                var end=position(u,field,true);
                if(begin<0||end<=begin||end>u.source().length())
                    add(field,name,"Vendor sound source range not proved",null);
                else add(field,name,null,target?null:new Edit(begin,end,u.source().substring(begin,end),
                    relation.targetOwner().replace('/','.')+"."+name));
                return null;
            }

            @Override public Void visitLiteral(LiteralTree n,Void v){
                if(!target&&n.getValue() instanceof String text&&
                    (text.equals(holder)||text.startsWith(holder+"$")||text.equals(holder.replace('.','/'))))
                    add(n,"","Reflective reference to the original vendor sound holder is not closed",null);
                return super.visitLiteral(n,v);
            }
            @Override public Void visitIdentifier(IdentifierTree n,Void v){
                if(!target&&binding(u,n) instanceof TypeElement e&&nativeType(u,e.asType(),holder))
                    add(n,"","Alternative use of the old sound holder is not closed",null);
                return super.visitIdentifier(n,v);
            }
            private void add(Tree span,String field,String reason,Edit edit){
                int i=position(u,span,false);
                out.add(new Finding(u.relativePath(),u.sourceSha(),i<0?0:(int)u.tree().getLineMap().getLineNumber(i),
                    field,reason,edit));
            }
        }.scan(u.tree(),null);
        return new Plan(List.copyOf(out),Map.copyOf(imports));
    }

    private static boolean levelPlay(HistoricJavaAttribution.Unit u,MethodInvocationTree c){
        if(!(binding(u,c.getMethodSelect()) instanceof ExecutableElement f)||!owner(u,f,MC_LEVEL)||
            !f.getSimpleName().contentEquals("playSound")||f.getReturnType().getKind()!=TypeKind.VOID||
            f.getParameters().size()!=PARAMS.size())return false;
        for(int i=0;i<PARAMS.size();i++){
            var p=f.getParameters().get(i).asType();
            var expected=PARAMS.get(i);
            if(!nativeType(u,p,expected)&&!(p.getKind().isPrimitive()&&p.toString().equals(expected)))return false;
        }
        return true;
    }
    private static boolean shadowed(HistoricJavaAttribution.Unit u,TreePath p,String root){
        for(var s=u.trees().getScope(p);s!=null;s=s.getEnclosingScope())
            for(var e:s.getLocalElements())if(e.getSimpleName().contentEquals(root))return true;
        var owner=u.trees().getScope(p).getEnclosingClass();
        if(owner!=null)for(var e:u.elements().getAllMembers(owner))if(e.getSimpleName().contentEquals(root))return true;
        return false;
    }
    private static Element binding(HistoricJavaAttribution.Unit u,Tree t){
        var p=TreePath.getPath(u.tree(),t);
        return p==null?null:u.trees().getElement(p);
    }
    private static boolean owner(HistoricJavaAttribution.Unit u,Element e,String fqn){
        return e.getEnclosingElement() instanceof TypeElement t&&nativeType(u,t.asType(),fqn);
    }
    private static boolean nativeType(HistoricJavaAttribution.Unit u,TypeMirror t,String fqn){
        return t instanceof DeclaredType d&&d.asElement() instanceof TypeElement e&&
            e.getQualifiedName().contentEquals(fqn)&&u.trees().getPath(e)==null;
    }
    private static int position(HistoricJavaAttribution.Unit u,Tree t,boolean end){
        var pos=u.trees().getSourcePositions();
        return (int)(end?pos.getEndPosition(u.tree(),t):pos.getStartPosition(u.tree(),t));
    }
}

