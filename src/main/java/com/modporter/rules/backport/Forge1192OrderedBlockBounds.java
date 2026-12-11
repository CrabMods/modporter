package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Stages a native three-field AABB read before the replacement allocation, without moving a user expression across it. */
public final class Forge1192OrderedBlockBounds {
    private static final String BOX="net.minecraft.world.phys.AABB";
    private static final String POS="net.minecraft.core.BlockPos";
    private static final List<String> DU=List.of("double","double","double");
    private static final Set<String> FIELDS=Set.of("minX","minY","minZ","maxX","maxY","maxZ");
    public record Plan(String target, int firstLine, List<Probe> original, List<Probe> legacy) {}
    private record Site(int stmt, int call, int select, int end, int line, List<FieldAccessExpr> fields,
                        String prefix, String ctor, List<Integer> newReads) {}
    private Forge1192OrderedBlockBounds() {}

    private static CompilationUnit parse(String src) {
        require(src.indexOf('\r')<0&&!src.contains("\\u"),"Ordered bounds need LF Java without Unicode escapes");
        var p=new JavaParser(new ParserConfiguration().setTabSize(1)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(src);
        require(p.isSuccessful(),"Invalid Java in ordered bounds graph");
        return p.getResult().orElseThrow();
    }
    private static boolean nativeText(Node scope) { return Set.of("BlockPos", POS).contains(scope.toString()); }
    private static boolean candidate(MethodCallExpr call) {
        if (!call.getNameAsString().equals("containing") || call.getArguments().size()!=3 ||
                call.getScope().filter(Forge1192OrderedBlockBounds::nativeText).isEmpty()) return false;
        return call.getArguments().stream().anyMatch(x->x.isFieldAccessExpr()&&FIELDS.contains(x.asFieldAccessExpr().getNameAsString()));
    }
    public static void checkDecls(String source,boolean selected) {
        var p=parse(source);
        require(p.findAll(MethodReferenceExpr.class).stream().noneMatch(r->r.getIdentifier().equals("containing")&&nativeText(r.getScope())),
            "Deferred BlockPos factory is outside ordered bounds");
        require(selected||p.findAll(MethodCallExpr.class).stream().noneMatch(Forge1192OrderedBlockBounds::candidate),
            "Unselected ordered bounds read");
    }
    public static Plan stage(String file,String source) {
        var u=parse(source);
        var candidates=u.findAll(MethodCallExpr.class).stream().filter(Forge1192OrderedBlockBounds::candidate).toList();
        require(!candidates.isEmpty()&&candidates.size()<=8,"Expected bounded ordered native AABB corners");
        var sites=new ArrayList<Site>();
        int siteNo=0;
        for (var c:candidates) {
            require(c.getTypeArguments().isEmpty()&&c.getArguments().stream().allMatch(Expression::isFieldAccessExpr),
                "Only three direct AABB field reads are reviewed");
            var f=c.getArguments().stream().map(Expression::asFieldAccessExpr).toList();
            var names=f.stream().map(FieldAccessExpr::getNameAsString).toList();
            require(names.equals(List.of("minX","minY","minZ"))||names.equals(List.of("maxX","maxY","maxZ")),
                "Only an ordered native AABB corner is reviewed");
            require(f.stream().allMatch(x -> x.getScope().isNameExpr() && x.getTypeArguments().isEmpty() &&
                x.getScope().toString().equals(f.get(0).getScope().toString())),
                "Bounds must use the same explicit source local read");
            Node nv=c.getParentNode().orElseThrow();
            require(nv instanceof VariableDeclarator v && v.getInitializer().orElse(null)==c &&
                Set.of("BlockPos",POS).contains(v.getType().toString()),
                "Ordered bounds require a direct BlockPos local initializer");
            Node nd=nv.getParentNode().orElseThrow();
            require(nd instanceof VariableDeclarationExpr d && d.getVariables().size()==1,
                "Ordered bounds require one local declaration");
            Node ne=nd.getParentNode().orElseThrow();
            require(ne instanceof ExpressionStmt && ne.getParentNode().orElse(null) instanceof BlockStmt,
                "Ordered bounds require an ordinary block-local declaration");
            for(Node n=ne; n!=null; n=n.getParentNode().orElse(null)) {
                require(!(n instanceof LambdaExpr)&&!(n instanceof ObjectCreationExpr o&&o.getAnonymousClassBody().isPresent()),
                    "Ordered bounds do not move a deferred or anonymous-body argument");
            }
            require(ownedLocal(ne,f.get(0).getScope().toString()),"Bounds must originate in a preceding local or method parameter");
            int stmt=start(source,ne), start=start(source,c), sel=end(source,c.getName()), stop=end(source,c);
            int lineStart=source.lastIndexOf('\n',stmt-1)+1;
            String indent=source.substring(lineStart,stmt);
            require(indent.matches("[ \t]*"),"Ordered bounds requires a standalone statement line");
            String argsText=source.substring(sel,stop);
            var re=new StringJoiner("\\s*,\\s*","\\s*[(]\\s*","\\s*[)]");
            for(var v:f) re.add(java.util.regex.Pattern.quote(v.toString()));
            require(source.substring(start,sel).equals(c.getScope().orElseThrow().toString()+".containing") &&
                argsText.matches(re.toString()),"Opaque/commented source corner spelling");
            var pre=new StringBuilder(); var temps=new ArrayList<String>(); var newReads=new ArrayList<Integer>();
            for(int i=0;i<3;i++){
                String v="modporterBoundsCoordinate"+siteNo+"_"+i;
                require(!source.contains(v),"Generated local would overlap an existing source spelling");
                temps.add(v);pre.append("double ").append(v).append(" = ");newReads.add(pre.length());
                pre.append(f.get(i)).append(";\n").append(indent);
            }
            sites.add(new Site(stmt,start,sel,stop,c.getBegin().orElseThrow().line,f,pre.toString(),
                "new "+POS+"("+String.join(", ",temps)+")", List.copyOf(newReads)));
            siteNo++;
        }
        sites.sort(Comparator.comparingInt(Site::stmt)); StringBuilder target=new StringBuilder();
        int cur=0;
        var old=new ArrayList<Probe>();
        var draftFields=new ArrayList<Integer>();
        var draftCtor=new ArrayList<Integer>();
        for(var s:sites){
            require(cur<=s.stmt && s.stmt<=s.call,"Overlapping ordered bounds statements");
            target.append(source,cur,s.stmt);
            for(int i=0;i<3;i++) draftFields.add(target.length()+s.newReads.get(i));
            target.append(s.prefix).append(source,s.stmt,s.call);
            draftCtor.add(target.length());target.append(s.ctor);
            cur=s.end;
            for(var field:s.fields) old.add(fieldProbe(file,sha(source),start(source,field),field));
            old.add(Probe.qualifiedStatic(file,sha(source),s.call,source.substring(s.call,s.select),POS,"containing",DU));
        }
        target.append(source.substring(cur));
        String after=target.toString(), hash=sha(after); var legacy=new ArrayList<Probe>();
        for(int i=0;i<sites.size();i++){
            for(int j=0;j<3;j++) legacy.add(fieldProbe(file,hash,draftFields.get(i*3+j),sites.get(i).fields.get(j)));
            legacy.add(Probe.constructor(file,hash,draftCtor.get(i),sites.get(i).ctor,POS,DU));
        }
        return new Plan(after, sites.get(0).line, List.copyOf(old), List.copyOf(legacy));
    }
    private static boolean ownedLocal(Node expression, String name) {
        Node current=expression;
        while(current!=null) {
            Node parent=current.getParentNode().orElse(null);
            if (parent instanceof BlockStmt block) {
                for (Statement statement:block.getStatements()) {
                    if (statement==current) break;
                    if (statement instanceof ExpressionStmt e && e.getExpression() instanceof VariableDeclarationExpr vars) {
                        for (var declarator:vars.getVariables()) {
                            if (declarator.getNameAsString().equals(name)) return boxType(declarator.getTypeAsString());
                        }
                    }
                }
            }
            if (parent instanceof MethodDeclaration method) return method.getParameters().stream().anyMatch(
                p -> !p.isVarArgs() && p.getNameAsString().equals(name) && boxType(p.getTypeAsString()));
            if (parent instanceof ForStmt || parent instanceof ForEachStmt || parent instanceof CatchClause ||
                    parent instanceof TryStmt || parent instanceof SwitchEntry) return false;
            current=parent;
        }
        return false;
    }
    private static boolean boxType(String t){return t.equals("AABB") || t.equals(BOX);}
    private static Probe fieldProbe(String file,String sha,int at,FieldAccessExpr expr){
        String text=expr.toString();
        return new Probe(file,sha,at,at+text.length(),text,BOX,expr.getNameAsString(),false,false,List.of());
    }
    private static int at(String text,Position p){
        int q=0;for(int i=1;i<p.line;i++){q=text.indexOf('\n',q)+1;require(q>0,"Invalid ordered bounds offsets");}
        return q+p.column-1;
    }
    private static int start(String t,Node n){return at(t,n.getBegin().orElseThrow());}
    private static int end(String t,Node n){return at(t,n.getEnd().orElseThrow())+1;}
    private static String sha(String text){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void require(boolean test,String why){if(!test)throw new IllegalArgumentException(why);}
}
