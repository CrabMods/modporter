package com.modporter.rules.backport;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** Old native scalar setter on a newly copied Properties carrier. No inferred Material at a new bare factory. */
public final class Forge1192MapColorCopy {
    private static final String BEHAVIOR="net.minecraft.world.level.block.state.BlockBehaviour";
    private static final String PROPERTIES=BEHAVIOR+"$Properties";
    private static final String MODERN="net.minecraft.world.level.material.MapColor";
    private static final String LEGACY="net.minecraft.world.level.material.MaterialColor";
    private record Site(int from,int to,int colorFrom,int colorTo,int copyStart,int copyEnd,String key){}
    private record Parsed(List<Site> sites,int importStart,int importEnd){}
    private record Offset(int selectFrom,int selectTo,int colorFrom,int colorTo,int copyStart,int copyEnd,String key){}
    public record Draft(String target,List<Probe> original,List<Probe> legacy,int firstLine){}
    private Forge1192MapColorCopy(){}
    public static List<Owner> owners(List<Artifact> path,boolean legacy){
        return List.of(BEHAVIOR,PROPERTIES,legacy?LEGACY:MODERN).stream().map(x->new Owner(x,path.get(0).sha256())).toList();
    }
    public static Draft stage(String file,String source)throws Exception{
        var parsed=parse(file,source);
        var sites=parsed.sites;
        require(!sites.isEmpty()&&sites.size()<=16,"No bounded copy-owned scalar map color");
        sites.sort(Comparator.comparingInt(Site::from));
        String a=sha(source);
        var src=new ArrayList<Probe>();var positions=new ArrayList<Offset>();
        var output=new StringBuilder();int cursor=0;
        if(parsed.importStart>=0){
            output.append(source,0,parsed.importStart);cursor=parsed.importEnd;
        }
        for(var s:sites){
            require(s.from>=cursor,"Overlapping Properties color scopes");
            String oldSelect=source.substring(s.from,s.to);
            src.add(Probe.qualifiedStatic(file,a,s.copyStart,source.substring(s.copyStart,s.copyEnd),PROPERTIES,"copy",List.of(BEHAVIOR)));
            src.add(new Probe(file,a,s.from,s.to,oldSelect,PROPERTIES,"mapColor",true,false,List.of(MODERN)));
            src.add(Probe.qualifiedStaticField(file,a,s.colorFrom,source.substring(s.colorFrom,s.colorTo),MODERN,s.key));
            output.append(source,cursor,s.from);
            int start=output.length(), shift=start-s.from;
            String select=oldSelect.substring(0,oldSelect.length()-"mapColor".length())+"color";
            output.append(select).append(source,s.to,s.colorFrom);
            int colorStart=output.length();
            output.append(LEGACY).append('.').append(s.key);
            positions.add(new Offset(start,start+select.length(),colorStart,output.length(),s.copyStart+shift,s.copyEnd+shift,s.key));
            cursor=s.colorTo;
        }
        String next=output.append(source,cursor,source.length()).toString(),b=sha(next);
        var legacy=new ArrayList<Probe>();
        for(var x:positions){
            legacy.add(Probe.qualifiedStatic(file,b,x.copyStart,next.substring(x.copyStart,x.copyEnd),PROPERTIES,"copy",List.of(BEHAVIOR)));
            legacy.add(new Probe(file,b,x.selectFrom,x.selectTo,next.substring(x.selectFrom,x.selectTo),PROPERTIES,
                "color",true,false,List.of(LEGACY)));
            legacy.add(Probe.qualifiedStaticField(file,b,x.colorFrom,next.substring(x.colorFrom,x.colorTo),LEGACY,x.key));
        }
        return new Draft(next,List.copyOf(src),List.copyOf(legacy),
            1+(int)source.substring(0,sites.get(0).from).chars().filter(c->c=='\n').count());
    }
    private static Parsed parse(String file,String input)throws Exception{
        require(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&input.length()<1_000_000,"Invalid reviewed color sources");
        var compiler=ToolProvider.getSystemJavaCompiler();require(compiler!=null,"Full JDK required");
        var source=new SimpleJavaFileObject(URI.create("string:///"+file),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignored){return input;}
        };
        var diag=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diag,null,StandardCharsets.UTF_8)){
            var task=(JavacTask)compiler.getTask(null,fm,diag,List.of("-proc:none","--release","17"),null,List.of(source));
            var unit=task.parse().iterator().next();
            require(diag.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),"Unparsed color source");
            var pos=Trees.instance(task).getSourcePositions();var cases=new ArrayList<Site>();
            int i=-1,j=-1;
            for(var imp:unit.getImports()){
                String q=imp.getQualifiedIdentifier().toString();
                require(!q.startsWith(MODERN+".")&&!q.equals("net.minecraft.world.level.material.*"),"Unproved wildcard/static map color import");
                if(q.equals(MODERN)){
                    require(!imp.isStatic()&&i<0,"Unproved map color import");
                    i=Math.toIntExact(pos.getStartPosition(unit,imp));j=Math.toIntExact(pos.getEndPosition(unit,imp));
                    require(input.substring(i,j).matches("import[ \\t]+"+java.util.regex.Pattern.quote(MODERN)+"[ \\t]*;"),
                        "Noncanonical map color import");
                }
            }
            var consumed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            new TreePathScanner<Void,Void>(){
                int start(Tree t){return Math.toIntExact(pos.getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(pos.getEndPosition(unit,t));}
                String text(Tree t){return input.substring(start(t),end(t));}
                @Override public Void visitImport(ImportTree t,Void ignored){return null;}
                @Override public Void visitIdentifier(IdentifierTree t,Void ignored){
                    require(!t.getName().contentEquals("MapColor")||consumed.contains(t),"Unconsumed native map color type");
                    return super.visitIdentifier(t,ignored);
                }
                @Override public Void visitMemberSelect(MemberSelectTree t,Void ignored){
                    require(!t.getIdentifier().contentEquals("MapColor")||!text(t).equals(MODERN)||consumed.contains(t),
                        "Unconsumed native map color type");
                    return super.visitMemberSelect(t,ignored);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored){
                    if(!(call.getMethodSelect() instanceof MemberSelectTree sel)||!sel.getIdentifier().contentEquals("mapColor"))
                        return super.visitMethodInvocation(call,ignored);
                    require(sel.getExpression() instanceof MethodInvocationTree&&call.getTypeArguments().isEmpty()&&
                        call.getArguments().size()==1&&call.getArguments().get(0) instanceof MemberSelectTree,
                        "Map color function or open receiver is not the copied scalar role");
                    var recv=(MethodInvocationTree)sel.getExpression();
                    require(recv.getMethodSelect() instanceof MemberSelectTree&&recv.getArguments().size()==1&&recv.getTypeArguments().isEmpty(),
                        "Open Properties carrier");
                    var copier=(MemberSelectTree)recv.getMethodSelect();
                    require(copier.getIdentifier().contentEquals("copy")&&
                        Set.of("Properties","BlockBehaviour.Properties",BEHAVIOR+".Properties").contains(copier.getExpression().toString())&&
                        input.substring(end(recv),end(sel)).equals(".mapColor"),
                        "Expected exact ordinary native Properties.copy");
                    var c=(MemberSelectTree)call.getArguments().get(0);
                    String qualifier=c.getExpression().toString(),key=c.getIdentifier().toString();
                    require(Set.of("MapColor",MODERN).contains(qualifier)&&key.matches("[A-Z][A-Z0-9_]+")&&
                        text(c).equals(qualifier+"."+key),"Unproved direct native scalar color constant");
                    consumed.add(c.getExpression());
                    cases.add(new Site(start(sel),end(sel),start(c),end(c),start(copier),end(copier),key));
                    return super.visitMethodInvocation(call,ignored);
                }
            }.scan(unit,null);
            return new Parsed(cases,i,j);
        }
    }
    private static String sha(String s)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }
    private static void require(boolean b,String reason){if(!b)throw new IllegalArgumentException(reason);}
}
