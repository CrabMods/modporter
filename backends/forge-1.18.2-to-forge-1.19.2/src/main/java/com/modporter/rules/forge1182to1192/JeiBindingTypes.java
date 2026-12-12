package com.modporter.rules.forge1182to1192;

import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Compare recordable javac types across independent old and new compilation tasks. */
final class JeiBindingTypes {
    private JeiBindingTypes() {}
    private static String qn(Element e){return e instanceof TypeElement t?t.getQualifiedName().toString():"";}
    /** javac's display names for wildcard captures contain process-local numbers.
     * Retain every bound and alias relationship, numbering variables by first occurrence. */
    static String shape(TypeMirror type){
        return shape(type,new IdentityHashMap<>(),0);
    }
    private static String shape(TypeMirror type,IdentityHashMap<TypeMirror,Integer> variables,int depth){
        if(type==null)return "-";
        if(depth>96)throw new IllegalArgumentException("Ingredient binding type is too deep to compare");
        return switch(type.getKind()){
            case ARRAY -> "["+shape(((ArrayType)type).getComponentType(),variables,depth+1)+"]";
            case DECLARED -> {
                var t=(DeclaredType)type;
                String nested=shape(t.getEnclosingType(),variables,depth+1);
                yield nested+"/"+qn(t.asElement())+"<"+t.getTypeArguments().stream()
                    .map(x->shape(x,variables,depth+1)).toList()+">";
            }
            case TYPEVAR -> {
                var t=(TypeVariable)type;
                Integer number=variables.get(t);
                if(number!=null)yield "#"+number;
                int next=variables.size();
                variables.put(t,next);
                var name=t.asElement().getSimpleName();
                String origin=javax.lang.model.SourceVersion.isIdentifier(name)?name.toString():"capture";
                yield origin+"#"+next+"("+shape(t.getLowerBound(),variables,depth+1)+".."+
                    shape(t.getUpperBound(),variables,depth+1)+")";
            }
            case WILDCARD -> {
                var w=(WildcardType)type;
                yield "?("+shape(w.getSuperBound(),variables,depth+1)+".."+
                    shape(w.getExtendsBound(),variables,depth+1)+")";
            }
            case INTERSECTION -> "&"+((IntersectionType)type).getBounds().stream()
                .map(x->shape(x,variables,depth+1)).toList();
            case UNION -> "|"+((UnionType)type).getAlternatives().stream()
                .map(x->shape(x,variables,depth+1)).toList();
            case BOOLEAN,BYTE,CHAR,DOUBLE,FLOAT,INT,LONG,SHORT,NULL,VOID,NONE -> type.getKind().name();
            default -> throw new IllegalArgumentException("Unsupported callable or variable type in ingredient graph");
        };
    }

}
