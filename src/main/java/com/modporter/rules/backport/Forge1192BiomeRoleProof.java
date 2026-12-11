package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Result;
import java.util.List;


/** Native nominal roles needed by the biome holder adapter, not a global Registries alias. */
public final class Forge1192BiomeRoleProof {
    private static final String MODERN="net.minecraft.core.registries.Registries";
    private static final String TARGET="net.minecraft.core.Registry";
    private static final String KEY="net.minecraft.resources.ResourceKey";
    private static final List<String> CREATE=List.of(KEY,"net.minecraft.resources.ResourceLocation");
    public enum Role {
        BIOME("net.minecraft.world.level.biome.Biome"),
        PLACED_FEATURE("net.minecraft.world.level.levelgen.placement.PlacedFeature"),
        CONFIGURED_CARVER("net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver<?>");
        private final String element;
        Role(String element){this.element=element;}
        public String targetMember(){return name()+"_REGISTRY";}
        String nominalKey(){return KEY+"<"+TARGET+"<"+element+">>";}
    }

    public record TypeBindings(Probe originalRegistry,Probe originalFactory,Probe targetRegistry,Probe targetFactory,Role role) {}

    private Forge1192BiomeRoleProof() {}

    /**
     * Certify the two separate exact qualified symbols used by a closed ResourceKey.create call.
     * The plan selecting begin offsets owns the syntax/atomic output constraint. This method
     * is not a selector or validator for BootstapContext/lookups, overload rewrites or Holder ABI.
     */
    public static TypeBindings bindings(Role role,String file,String originalSha,int fromField,String originalField,
            int fromFactory,String originalFactory,String targetSha,int toField,String targetField,
            int toFactory,String targetFactory){
        if(role==null
           || !originalField.endsWith("."+role.name())
           || !targetField.endsWith("."+role.targetMember())
           || !originalFactory.endsWith(".create")||!targetFactory.endsWith(".create"))
            throw new IllegalArgumentException("Unsupported explicit biome resource-key carrier");
        return new TypeBindings(
            Probe.qualifiedStaticField(file,originalSha,fromField,originalField,MODERN,role.name()),
            Probe.qualifiedStatic(file,originalSha,fromFactory,originalFactory,KEY,"create",CREATE),
            Probe.qualifiedStaticField(file,targetSha,toField,targetField,TARGET,role.targetMember()),
            Probe.qualifiedStatic(file,targetSha,toFactory,targetFactory,KEY,"create",CREATE),role);
    }

    /** Only actual independently attributed original and target source accepts each role. */
    public static boolean accepted(TypeBindings binding,Result original,Result target) {
        if(binding==null||original==null||target==null)return false;
        return verifies(original,binding.originalRegistry,binding.role.nominalKey(),binding.originalFactory)&&
            verifies(target,binding.targetRegistry,binding.role.nominalKey(),binding.targetFactory);
    }

    private static boolean verifies(Result result,Probe field,String type,Probe factory) {
        return result.proven().stream().anyMatch(p->p.site().equals(field) &&
               p.fullyPinnedNominalType().filter(type::equals).isPresent())
            && result.proven().stream().anyMatch(p->p.site().equals(factory) &&
               p.erasedReturnOrFieldType().equals(KEY));
    }
}
