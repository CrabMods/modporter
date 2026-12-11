package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

public final class Forge1192OwnedLanguageKey {
    static final String RL="net.minecraft.resources.ResourceLocation";
    static final String STRING="java.lang.String";
    private static final String METHOD="toLanguageKey";
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) {}
    private record Site(int start,int memberEnd,int end,int line,int create,int createEnd,
                        List<String> parameters,String legacyCall,String replacement) {}
    private Forge1192OwnedLanguageKey() {}

    private static CompilationUnit parsed(String source) {
        require(source.indexOf('\r')<0&&!source.contains("\\u"),"Owned language key requires LF Java without Unicode escapes");
        var p=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1)).parse(source);
        require(p.isSuccessful(),"Invalid reviewed language-key Java");
        return p.getResult().orElseThrow();
    }
    private static boolean selected(MethodCallExpr m) {
        return m.getNameAsString().equals(METHOD)&&m.getArguments().size()==2;
    }
    public static void checkDecls(String source,boolean selectedFile) {
        var unit=parsed(source);
        if(unit.findAll(MethodReferenceExpr.class).stream().anyMatch(m->m.getIdentifier().equals(METHOD)))
            throw new IllegalArgumentException("Language-key method reference stays outside the owned scope");
        if(!selectedFile&&unit.findAll(MethodCallExpr.class).stream().anyMatch(Forge1192OwnedLanguageKey::selected))
            throw new IllegalArgumentException("Unselected two-argument language-key call");
    }
    public static Plan stage(String file,String source) {
        var calls=parsed(source).findAll(MethodCallExpr.class).stream().filter(Forge1192OwnedLanguageKey::selected).toList();
        require(!calls.isEmpty()&&calls.size()<=16,"Expected bounded native owned language-key reads");
        var sites=new ArrayList<Site>();
        for(var m:calls) {
            require(m.getScope().isPresent()&&m.getScope().orElseThrow().isNameExpr()&&m.getTypeArguments().isEmpty()&&
                m.getArguments().stream().allMatch(Expression::isStringLiteralExpr),
                "Language-key read requires a local receiver and two string literals");
            String name=m.getScope().orElseThrow().asNameExpr().getNameAsString();
            ObjectCreationExpr creation=owned(m,name);
            int x=at(source,m.getBegin().orElseThrow()),mend=at(source,m.getName().getEnd().orElseThrow())+1;
            int y=at(source,m.getEnd().orElseThrow())+1;
            require(source.substring(x,mend).equals(name+"."+METHOD),"Opaque native language-key selector spelling");
            Expression left=m.getArgument(0),right=m.getArgument(1);
            String first=text(source,left),second=text(source,right);
            int l=at(source,left.getBegin().orElseThrow()),r=at(source,right.getBegin().orElseThrow());
            require(source.substring(mend,l).matches("\\s*[(]\\s*") &&
                source.substring(l+first.length(),r).matches("\\s*,\\s*") &&
                source.substring(r+second.length(),y).matches("\\s*[)]"),"Opaque native language-key arguments");
            String call=name+"."+METHOD+"("+first+")";
            int start=at(source,creation.getBegin().orElseThrow()),end=at(source,creation.getEnd().orElseThrow())+1;
            require(end<=x,"Owned ResourceLocation is not created before language-key use");
            sites.add(new Site(x,mend,y,m.getBegin().orElseThrow().line,start,end,
                Collections.nCopies(creation.getArguments().size(),STRING),call,"("+call+" + \".\" + "+second+")"));
        }
        sites.sort(Comparator.comparingInt(Site::start));
        var output=new StringBuilder(source);
        for(int i=sites.size()-1;i>=0;i--){
            Site s=sites.get(i);require(i==0||sites.get(i-1).end<=s.start,"Overlapping language-key calls");
            output.replace(s.start,s.end,s.replacement);
        }
        String result=output.toString(), a=sha(source), b=sha(result);
        var old=new ArrayList<Probe>();var target=new ArrayList<Probe>();
        var coveredCreations=new HashSet<Integer>();int shift=0;
        for(Site s:sites) {
            if(coveredCreations.add(s.create)) {
                int creationShift=sites.stream().filter(q->q.end<=s.create)
                    .mapToInt(q->q.replacement.length()-(q.end-q.start)).sum();
                require(sites.stream().noneMatch(q->q.start<s.createEnd&&q.end>s.create),
                    "Nested language-key rewrite inside ResourceLocation construction");
                String originalCtor=source.substring(s.create,s.createEnd);
                old.add(Probe.constructor(file,a,s.create,originalCtor,RL,s.parameters));
                target.add(Probe.constructor(file,b,s.create+creationShift,originalCtor,RL,s.parameters));
            }
            old.add(new Probe(file,a,s.start,s.memberEnd,source.substring(s.start,s.memberEnd),RL,METHOD,true,false,List.of(STRING,STRING)));
            int index=s.start+shift+1,len=s.legacyCall.indexOf('(');
            target.add(new Probe(file,b,index,index+len,result.substring(index,index+len),RL,METHOD,true,false,List.of(STRING)));
            shift+=s.replacement.length()-(s.end-s.start);
        }
        return new Plan(result,sites.get(0).line,List.copyOf(old),List.copyOf(target));
    }
    private static ObjectCreationExpr owned(Node use,String name) {
        Node cursor=use;Node execution=null;ObjectCreationExpr created=null;
        while(cursor.getParentNode().isPresent()){
            var parent=cursor.getParentNode().orElseThrow();
            if(parent instanceof MethodDeclaration||parent instanceof LambdaExpr) {execution=parent;break;}
            require(!(parent instanceof TypeDeclaration<?>)&&
                !(parent instanceof ObjectCreationExpr o&&o.getAnonymousClassBody().isPresent()),
                "Language-key receiver escapes its local creation");
            if(created==null&&parent instanceof BlockStmt block){
                for(Statement stmt:block.getStatements()){
                    if(stmt==cursor)break;
                    if(stmt instanceof ExpressionStmt e && e.getExpression() instanceof VariableDeclarationExpr v)
                        for(var variable:v.getVariables()){
                            if(!variable.getNameAsString().equals(name))continue;
                            require(variable.getInitializer().orElse(null) instanceof ObjectCreationExpr,
                                "Language-key receiver is not a fresh native ResourceLocation");
                            created=(ObjectCreationExpr)variable.getInitializer().orElseThrow();
                        }
                }
            }
            cursor=parent;
        }
        require(execution!=null&&created!=null,"Language-key receiver must be created locally in the same execution scope");
        require(execution.findAll(AssignExpr.class).stream().noneMatch(a->a.getTarget().isNameExpr()&&
            a.getTarget().asNameExpr().getNameAsString().equals(name)),"Owned language-key receiver is reassigned");
        require(created.getAnonymousClassBody().isEmpty()&&created.getScope().isEmpty()&&created.getTypeArguments().isEmpty()&&
            Set.of("ResourceLocation",RL).contains(created.getType().toString())&&
            created.getArguments().size()>=1&&created.getArguments().size()<=2,
            "Language-key needs an exact native ResourceLocation string constructor");
        return created;
    }
    private static String text(String source,Node node) {
        return source.substring(at(source,node.getBegin().orElseThrow()),at(source,node.getEnd().orElseThrow())+1);
    }
    private static int at(String s,Position p) {
        int start=0;
        for(int i=1;i<p.line;i++){int x=s.indexOf('\n',start);require(x>=0,"Invalid language-key source offset");start=x+1;}
        return start+p.column-1;
    }
    private static String sha(String s) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}
