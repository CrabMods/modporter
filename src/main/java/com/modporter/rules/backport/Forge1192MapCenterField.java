package com.modporter.rules.backport;

import com.github.javaparser.*;
import com.github.javaparser.ast.*;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

public final class Forge1192MapCenterField {
    public static final String OWNER="net.minecraft.world.level.saveddata.maps.MapItemSavedData";
    public static final String TAG="net.minecraft.nbt.CompoundTag";
    private static final Map<String,String> NAMES=Map.of("centerX","x","centerZ","z");
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) {}
    private record Site(int start,int nameStart,int end,String old,String next) {}
    private Forge1192MapCenterField() {}

    private static CompilationUnit parse(String text) {
        demand(!text.contains("\\u")&&text.indexOf('\r')<0,"Map center proof needs plain LF Java");
        var p=new JavaParser(new ParserConfiguration().setTabSize(1)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(text);
        demand(p.isSuccessful(),"Invalid reviewed map center Java");
        return p.getResult().orElseThrow();
    }
    private static Set<String> owners(){return Set.of("MapItemSavedData",OWNER);}
    private static MethodCallExpr nonNullLoad(CompilationUnit u, FieldAccessExpr f) {
        var scope=f.getScope();
        if (scope.isThisExpr()) return null;
        demand(scope.isNameExpr(),"A center field receiver must be this or a single native load local");
        String name=scope.asNameExpr().getNameAsString();
        var vars=u.findAll(VariableDeclarator.class).stream().filter(v->v.getNameAsString().equals(name)).toList();
        demand(vars.size()==1 && u.findAll(Parameter.class).stream().noneMatch(p->p.getNameAsString().equals(name)),
            "Ambiguous map center local receiver");
        var local=vars.get(0);
        Node declaration=local.getParentNode().orElse(null);
        Node statement=declaration==null?null:declaration.getParentNode().orElse(null);
        Node block=statement==null?null:statement.getParentNode().orElse(null);
        Node enclosing=f;
        while(enclosing!=null && !(enclosing instanceof MethodDeclaration)) enclosing=enclosing.getParentNode().orElse(null);
        demand(enclosing instanceof MethodDeclaration,"Expected a lexical map center method");
        MethodDeclaration method=(MethodDeclaration)enclosing;
        demand(declaration instanceof VariableDeclarationExpr && statement instanceof ExpressionStmt &&
            block==method.getBody().orElse(null) && !u.findAll(AssignExpr.class).stream().anyMatch(a->
              a.getTarget().isNameExpr() && a.getTarget().asNameExpr().getNameAsString().equals(name)) &&
            local.getBegin().orElseThrow().isBefore(f.getBegin().orElseThrow()),
            "Map center local receiver must remain a stable method-root binding");
        var node=local.getInitializer().orElseThrow();
        demand(node instanceof MethodCallExpr m && m.getNameAsString().equals("load") &&
            m.getScope().map(Node::toString).filter(owners()::contains).isPresent() && m.getArguments().size()==1,
            "Map center local receiver must come from the exact native load");
        return (MethodCallExpr)node;
    }
    private static List<FieldAccessExpr> fieldUses(CompilationUnit u) {
        return u.findAll(FieldAccessExpr.class).stream().filter(f->NAMES.containsKey(f.getNameAsString())).toList();
    }
    public static void checkOther(String text) {
        demand(fieldUses(parse(text)).isEmpty(),"Unselected center field use");
    }
    public static Plan stage(String path,String before) {
        var u=parse(before);
        var sites=new ArrayList<Site>();
        var sourceProof=new ArrayList<Probe>();
        var loaders=new LinkedHashSet<MethodCallExpr>();
        for(var f:fieldUses(u)){
            var load=nonNullLoad(u,f);
            if(load!=null)loaders.add(load);
            int begin=at(before,f.getBegin().orElseThrow()), nameBegin=at(before,f.getName().getBegin().orElseThrow());
            int end=at(before,f.getEnd().orElseThrow())+1;
            var old=f.getNameAsString();
            demand(before.substring(nameBegin,end).equals(old),"Unreviewed map center lexical field");
            sites.add(new Site(begin,nameBegin,end,old,NAMES.get(old)));
            sourceProof.add(field(path,before,begin,end,old));
        }
        demand(!sites.isEmpty()&&sites.size()<=64,"Expected one to 64 explicit native map center fields");
        for(var l:loaders)sourceProof.add(loader(path,before,l));
        sites.sort(Comparator.comparingInt(Site::start));
        var b=new StringBuilder(); int cursor=0;
        var starts=new ArrayList<Integer>(); var ends=new ArrayList<Integer>();
        for(var s:sites){
            demand(s.start>=cursor,"Overlapping map center fields");
            b.append(before,cursor,s.start); starts.add(b.length());
            b.append(before,s.start,s.nameStart).append(s.next); ends.add(b.length());
            cursor=s.end;
        }
        b.append(before,cursor,before.length());
        String target=b.toString();
        var targetProof=new ArrayList<Probe>();
        for(int i=0;i<sites.size();i++)targetProof.add(field(path,target,starts.get(i),ends.get(i),sites.get(i).next));
        var v=parse(target);
        var parsedLoads=new LinkedHashSet<MethodCallExpr>();
        for(var f:v.findAll(FieldAccessExpr.class)){
            int start=at(target,f.getBegin().orElseThrow()),end=at(target,f.getEnd().orElseThrow())+1;
            int index=starts.indexOf(start);
            if(index<0||ends.get(index)!=end)continue;
            var load=nonNullLoad(v,f);
            if(load!=null)parsedLoads.add(load);
        }
        demand(parsedLoads.size()==loaders.size(),"Target lost a map center native load proof");
        for(var l:parsedLoads)targetProof.add(loader(path,target,l));
        int line=1;for(int i=0;i<sites.get(0).start;i++)if(before.charAt(i)=='\n')line++;
        return new Plan(target,line,List.copyOf(sourceProof),List.copyOf(targetProof));
    }
    private static Probe field(String path,String text,int start,int end,String name){
        return new Probe(path,sha(text),start,end,text.substring(start,end),OWNER,name,false,false,List.of());
    }
    private static Probe loader(String path,String text,MethodCallExpr m){
        int start=at(text,m.getBegin().orElseThrow()), end=at(text,m.getName().getEnd().orElseThrow())+1;
        return Probe.qualifiedStatic(path,sha(text),start,text.substring(start,end),OWNER,"load",List.of(TAG));
    }
    private static int at(String text,Position p){
        int q=0;for(int i=1;i<p.line;i++){q=text.indexOf('\n',q)+1;demand(q>0,"Invalid map center offset");}return q+p.column-1;
    }
    private static String sha(String text){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void demand(boolean condition,String reason){if(!condition)throw new IllegalArgumentException(reason);}
}
