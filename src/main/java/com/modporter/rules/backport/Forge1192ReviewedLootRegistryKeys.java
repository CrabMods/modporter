package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.tools.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

public final class Forge1192ReviewedLootRegistryKeys {
    private static final String ROOT="src/main/java", REG="net.minecraft.core.Registry", RS="net.minecraft.core.registries.Registries",
        RK="net.minecraft.resources.ResourceKey", DR="net.minecraftforge.registries.DeferredRegister";
    private static final String OLD_IMPORT="import "+RS+";";
    public static final String FUNCTION="net.minecraft.world.level.storage.loot.functions.LootItemFunctionType";
    public static final String CONDITION="net.minecraft.world.level.storage.loot.predicates.LootItemConditionType";
    public enum Kind {
        LOOT(Map.of("LOOT_FUNCTION_TYPE",FUNCTION,"LOOT_CONDITION_TYPE",CONDITION),
            Map.of("LOOT_FUNCTION_TYPE","LOOT_FUNCTION_REGISTRY","LOOT_CONDITION_TYPE","LOOT_ITEM_REGISTRY")),
        EVENT_ATTRIBUTE(
            Map.of("GAME_EVENT","net.minecraft.world.level.gameevent.GameEvent",
                "ATTRIBUTE","net.minecraft.world.entity.ai.attributes.Attribute"),
            Map.of("GAME_EVENT","GAME_EVENT_REGISTRY","ATTRIBUTE","ATTRIBUTE_REGISTRY")),
        STRUCTURE(
            Map.of("STRUCTURE_TYPE","net.minecraft.world.level.levelgen.structure.StructureType",
                "STRUCTURE_PROCESSOR","net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType",
                "STRUCTURE_PIECE","net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType",
                "TRUNK_PLACER_TYPE","net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacerType"),
            Map.of("STRUCTURE_TYPE","STRUCTURE_TYPE_REGISTRY","STRUCTURE_PROCESSOR","STRUCTURE_PROCESSOR_REGISTRY",
                "STRUCTURE_PIECE","STRUCTURE_PIECE_REGISTRY","TRUNK_PLACER_TYPE","TRUNK_PLACER_TYPE_REGISTRY")),
        FEATURE_RESOURCE(
            Map.of("CONFIGURED_FEATURE","net.minecraft.world.level.levelgen.feature.ConfiguredFeature",
                "PLACED_FEATURE","net.minecraft.world.level.levelgen.placement.PlacedFeature"),
            Map.of("CONFIGURED_FEATURE","CONFIGURED_FEATURE_REGISTRY","PLACED_FEATURE","PLACED_FEATURE_REGISTRY")),
        NOISE_RESOURCE(
            Map.of("NOISE","net.minecraft.world.level.levelgen.synth.NormalNoise$NoiseParameters",
                "NOISE_SETTINGS","net.minecraft.world.level.levelgen.NoiseGeneratorSettings",
                "DENSITY_FUNCTION","net.minecraft.world.level.levelgen.DensityFunction"),
            Map.of("NOISE","NOISE_REGISTRY","NOISE_SETTINGS","NOISE_GENERATOR_SETTINGS_REGISTRY",
                "DENSITY_FUNCTION","DENSITY_FUNCTION_REGISTRY")),
        STRUCTURE_RESOURCE(
            Map.of("STRUCTURE","net.minecraft.world.level.levelgen.structure.Structure",
                "STRUCTURE_SET","net.minecraft.world.level.levelgen.structure.StructureSet"),
            Map.of("STRUCTURE","STRUCTURE_REGISTRY","STRUCTURE_SET","STRUCTURE_SET_REGISTRY")),
        DIMENSION_RESOURCE(
            Map.of("DIMENSION_TYPE","net.minecraft.world.level.dimension.DimensionType",
                "DIMENSION","net.minecraft.world.level.Level",
                "LEVEL_STEM","net.minecraft.world.level.dimension.LevelStem"),
            Map.of("DIMENSION_TYPE","DIMENSION_TYPE_REGISTRY","DIMENSION","DIMENSION_REGISTRY",
                "LEVEL_STEM","LEVEL_STEM_REGISTRY"));

        private final Map<String,String> roles;
        private final Map<String,String> legacy;
        private boolean usesResourceFactory(){return this==FEATURE_RESOURCE||this==NOISE_RESOURCE||this==STRUCTURE_RESOURCE||this==DIMENSION_RESOURCE;}
        private String factoryOwner(){return usesResourceFactory()?RK:DR;}
        private String factorySimple(){return usesResourceFactory()?"ResourceKey":"DeferredRegister";}
        private List<String> parameters(){return List.of(RK,usesResourceFactory()?"net.minecraft.resources.ResourceLocation":"java.lang.String");}
        Kind(Map<String,String> roles,Map<String,String> legacy) {
            this.roles=roles;this.legacy=legacy;
        }
    }
    private Forge1192ReviewedLootRegistryKeys(){}
    private record Span(int a,int b){}
    private record Site(String role,Span factory,Span field){}
    private record Edit(Span removed,String replacement){}
    public static final class Draft {
        private final String file, before, after;
        private final List<Site> sites;
        private final Kind kind;
        private final List<Probe> from,to;
        private Draft(String file,String before,String after,List<Site> sites,List<Probe> from,List<Probe> to,Kind kind){
            this.file=file;this.before=before;this.after=after;this.sites=List.copyOf(sites);this.kind=kind;
            this.from=List.copyOf(from);this.to=List.copyOf(to);
        }
        public String forTargetCompilerOnly(){return after;}
        public List<Probe> originalProbes(){return from;}
        public List<Probe> targetProbes(){return to;}
    }
    private static String sha(String s){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public static Optional<Draft> analyze(String path,String before,Kind kind)throws IOException {
        if(!path.matches("src/main/java/(?:[A-Za-z0-9_$]+/)*[A-Za-z0-9_$]+[.]java")||before.length()>256000||before.contains("\\u"))return Optional.empty();
        var compiler=ToolProvider.getSystemJavaCompiler();if(compiler==null)return Optional.empty();
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var file=new SimpleJavaFileObject(URI.create("string:///Probe.java"),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignored){return before;}
        };
        var sites=new ArrayList<Site>();var other=new ArrayList<Span>();var edits=new ArrayList<Edit>();
        try(var manager=compiler.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)){
            var task=(JavacTask)compiler.getTask(null,manager,diagnostics,List.of("--release","17","-proc:none"),null,List.of(file));
            var unit=task.parse().iterator().next();
            if(diagnostics.getDiagnostics().stream().anyMatch(d->d.getKind()==Diagnostic.Kind.ERROR))return Optional.empty();
            var positions=Trees.instance(task).getSourcePositions();
            for(var i:unit.getImports()){
                String q=i.getQualifiedIdentifier().toString();
                if(i.isStatic()&&q.startsWith(RS+"."))return Optional.empty();
                if(i.isStatic()||!q.equals(RS))continue;
                int a=Math.toIntExact(positions.getStartPosition(unit,i)),b=Math.toIntExact(positions.getEndPosition(unit,i));
                if(a<0||b<=a||b>before.length()||!before.substring(a,b).equals(OLD_IMPORT))return Optional.empty();
                if(b<before.length()&&before.charAt(b)=='\r')b++;
                if(b<before.length()&&before.charAt(b)=='\n')b++;
                edits.add(new Edit(new Span(a,b),""));
            }
            if(edits.size()>1)return Optional.empty();
            new TreePathScanner<Void,Void>(){
                Span span(Tree n){int a=Math.toIntExact(positions.getStartPosition(unit,n)),b=Math.toIntExact(positions.getEndPosition(unit,n));
                    if(a<0||b<=a||b>before.length())throw new IllegalArgumentException("unmapped source");return new Span(a,b);}
                String text(Span s){return before.substring(s.a,s.b);}
                @Override public Void visitImport(ImportTree n,Void v){return null;}
                @Override public Void visitIdentifier(IdentifierTree n,Void v){
                    if(n.getName().contentEquals("Registries"))other.add(span(n));return super.visitIdentifier(n,v);}
                @Override public Void visitMemberSelect(MemberSelectTree n,Void v){
                    if(n.getIdentifier().contentEquals("Registries"))other.add(span(n));return super.visitMemberSelect(n,v);}
                @Override public Void visitMethodInvocation(MethodInvocationTree n,Void v){
                    if(n.getMethodSelect() instanceof MemberSelectTree call&&call.getIdentifier().contentEquals("create")&&
                       n.getTypeArguments().isEmpty()&&n.getArguments().size()==2&&n.getArguments().get(0) instanceof MemberSelectTree f){
                        if(kind==Kind.DIMENSION_RESOURCE) {
                            var parent=getCurrentPath().getParentPath().getLeaf();
                            if(!(parent instanceof VariableTree decl && decl.getInitializer()==n) &&
                               !(parent instanceof ReturnTree ret && ret.getExpression()==n))
                                return super.visitMethodInvocation(n,v);
                        }
                        Span m=span(call), a=span(f);String r=f.getIdentifier().toString();
                        if(kind.roles.containsKey(r)&&(text(m).equals(kind.factoryOwner()+".create")||text(m).equals(kind.factorySimple()+".create"))&&
                            (text(a).equals(RS+"."+r)||!edits.isEmpty()&&text(a).equals("Registries."+r)))sites.add(new Site(r,m,a));
                    }
                    return super.visitMethodInvocation(n,v);
                }
            }.scan(unit,null);
        }catch(IllegalArgumentException|ArithmeticException e){return Optional.empty();}
        if(sites.isEmpty()||sites.size()>32||other.stream().anyMatch(r->sites.stream().noneMatch(s->r.a>=s.field.a&&r.b<=s.field.b)))return Optional.empty();
        sites.forEach(s->edits.add(new Edit(s.field,REG+"."+kind.legacy.get(s.role))));
        edits.sort(Comparator.comparingInt(e->e.removed.a));
        var out=new StringBuilder();int cursor=0;
        for(var e:edits){if(e.removed.a<cursor)return Optional.empty();out.append(before,cursor,e.removed.a).append(e.replacement);cursor=e.removed.b;}
        String after=out.append(before,cursor,before.length()).toString();
        List<Probe> from=new ArrayList<>(),to=new ArrayList<>();
        for(var s:sites){
            String factory=before.substring(s.factory.a,s.factory.b),field=before.substring(s.field.a,s.field.b);
            from.add(Probe.qualifiedStatic(path,sha(before),s.factory.a,factory,kind.factoryOwner(),"create",kind.parameters()));
            from.add(Probe.qualifiedStaticField(path,sha(before),s.field.a,field,RS,s.role));
            to.add(Probe.qualifiedStatic(path,sha(after),mapped(s.factory.a,edits),factory,kind.factoryOwner(),"create",kind.parameters()));
            to.add(Probe.qualifiedStaticField(path,sha(after),mapped(s.field.a,edits),REG+"."+kind.legacy.get(s.role),REG,kind.legacy.get(s.role)));
        }
        return Optional.of(new Draft(path,before,after,sites,from,to,kind));
    }
    private static int mapped(int at,List<Edit> edits){
        int out=at;for(var e:edits)if(e.removed.b<=at)out+=e.replacement.length()-(e.removed.b-e.removed.a);return out;
    }
    public static List<Owner> owners(String sdk,String binaryRoles,boolean modern,Kind kind) {
        var from=new ArrayList<Owner>();
        for(var n:List.of(REG,RK))from.add(new Owner(n,sdk));
        from.add(new Owner(kind.usesResourceFactory()?"net.minecraft.resources.ResourceLocation":DR,sdk));
        if(modern)from.add(new Owner(RS,sdk));
        if(kind==Kind.NOISE_RESOURCE)
            from.add(new Owner("net.minecraft.world.level.levelgen.synth.NormalNoise",binaryRoles));
        for(var n:kind.roles.values()){
            boolean existingStructure = kind==Kind.STRUCTURE && n.equals(kind.roles.get("STRUCTURE_TYPE"));
            from.add(new Owner(n,(existingStructure||kind==Kind.FEATURE_RESOURCE||kind==Kind.STRUCTURE_RESOURCE&&n.equals(kind.roles.get("STRUCTURE"))||kind==Kind.DIMENSION_RESOURCE&&n.equals(kind.roles.get("DIMENSION")))?sdk:binaryRoles));
        }
        return List.copyOf(from);
    }
    public static boolean certifies(Draft d,Result proof,boolean modern) {
        return certifiesCohort(List.of(d),proof,modern);
    }
    public static boolean certifiesCohort(List<Draft> drafts,Result proof,boolean modern) {
        if(drafts.isEmpty()||drafts.size()>8||
           drafts.stream().map(d->d.file).distinct().count()!=drafts.size()||
           drafts.stream().anyMatch(d->d.kind!=drafts.get(0).kind)||
           proof.proven().size()!=drafts.stream().mapToInt(d->(modern?d.from:d.to).size()).sum())return false;
        return drafts.stream().allMatch(d->certifiesFile(d,proof,modern));
    }
    private static boolean certifiesFile(Draft d,Result proof,boolean modern) {
        var probes=modern?d.from:d.to;
        var owned=proof.proven().stream().filter(p->p.site().relativeSource().equals(d.file)).toList();
        if(!proof.effectiveJavaRoots().equals(List.of(ROOT))
           ||!sha(modern?d.before:d.after).equals(proof.exactJavaSourceHashes().get(d.file))
           ||owned.size()!=probes.size())return false;
        for(int i=0;i<probes.size();i++){
            final Probe q=probes.get(i);
            var role=d.sites.get(i/2).role;
            var element=d.kind.roles.get(role).replace('$','.');
            if(d.kind==Kind.STRUCTURE&&!role.equals("STRUCTURE_PIECE"))element+="<?>";
            if(d.kind==Kind.FEATURE_RESOURCE&&role.equals("CONFIGURED_FEATURE"))element+="<?,?>";
            final String nominal=RK+"<"+REG+"<"+element+">>";
            if(owned.stream().noneMatch(p->p.site().equals(q)&&
               p.erasedReturnOrFieldType().equals(q.method()?d.kind.factoryOwner():RK)
               &&(q.method()||p.fullyPinnedNominalType().filter(nominal::equals).isPresent())))return false;
        }
        return true;
    }
}
