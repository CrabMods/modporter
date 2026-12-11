package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedPreparedSoundBindingTest {
    @TempDir Path temp;

    private static final String ORIGINAL="""
        import net.minecraft.sounds.SoundEvent;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod(SoundOwner.ID)
        @Mod.EventBusSubscriber(modid=SoundOwner.ID,bus=Mod.EventBusSubscriber.Bus.MOD)
        public final class SoundOwner {
          static final String ID="sound_proof";
          private static final SoundEvent FIRST=sound("first");
          private static final SoundEvent LAST=sound("last");
          private static SoundEvent sound(String name) {
            final ResourceLocation key=new ResourceLocation(ID,name);
            return new SoundEvent(key).setRegistryName(key);
          }
          @SubscribeEvent public static void allocate(RegistryEvent.Register<SoundEvent> event) {
            event.getRegistry().register(LAST);
            event.getRegistry().register(FIRST);
          }
        }
        """;

    @Test void oldFactoryAndOrderedRegistrationMustBindToSameNativeValueInTarget() throws Exception {
        var old=classpath("modporter.test.forge1182.preparedSound.oldManifest",TypedMissingMappingsClasspath.Side.OLD);
        var target=classpath("modporter.test.forge1182.preparedSound.targetManifest",TypedMissingMappingsClasspath.Side.TARGET);
        var root=Files.createDirectory(temp.resolve("preparedSound")).toRealPath();
        assumeTrue(HistoricJavaAttribution.supportsAnchoredSources(root));
        var file=root.resolve("SoundOwner.java");
        Files.writeString(file,ORIGINAL);

        var fingerprint=HistoricJavaAttribution.freezeAnchored(root);
        var plan=original(root,old);
        assertEquals(1,plan.size());
        var sound=plan.get(0);
        assertEquals(List.of("LAST","FIRST"),sound.registrationOrder());
        var prepared=new StringBuilder(ORIGINAL);
        for(var edit:sound.spans().stream().sorted(Comparator.comparingInt(TypedPreparedSoundRegistration.Span::start).reversed()).toList()) {
            assertEquals(edit.before(),ORIGINAL.substring(edit.start(),edit.end()));
            prepared.replace(edit.start(),edit.end(),edit.after());
        }
        var after=prepared.toString();
        assertDoesNotThrow(() -> verify(root,target,fingerprint,plan,after));
        var wrong=assertThrows(IllegalArgumentException.class,() ->
            verify(root,target,fingerprint,plan,after.replace("LAST.getLocation().toString()), LAST","FIRST.getLocation().toString()), LAST")));
        assertTrue(wrong.getMessage().contains("ordered value identity"),wrong.getMessage());
        var alias=assertThrows(IllegalArgumentException.class,() -> verify(root,target,fingerprint,plan,
            after.replace("new net.minecraft.resources.ResourceLocation(LAST.getLocation().toString())","LAST.getLocation()")));
        assertTrue(alias.getMessage().contains("ordered value identity"),alias.getMessage());
        assertEquals(ORIGINAL,Files.readString(file));

        Files.writeString(file,ORIGINAL.replace("Bus.MOD","Bus.FORGE"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->original(root,old)).getMessage().contains("not on Forge MOD bus"));
        Files.writeString(file,ORIGINAL.replace("new ResourceLocation(ID,name)","new ResourceLocation(\"foreign\",name)"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->original(root,old)).getMessage().contains("factory not closed"));
        Files.writeString(file,ORIGINAL.replace("  @SubscribeEvent", "  static SoundEvent observed() {return sound(\"external\");}\n  @SubscribeEvent"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->original(root,old)).getMessage().contains("factory called outside"));
        Files.writeString(file,ORIGINAL.replace("private static final SoundEvent FIRST","public static final SoundEvent FIRST"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->original(root,old)).getMessage().contains("observed externally"));
        Files.writeString(file,ORIGINAL.replace("  @SubscribeEvent", "  static SoundEvent observed() {return FIRST;}\n  @SubscribeEvent"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->original(root,old)).getMessage().contains("outside its exact stock registration"));
    }

    private static List<TypedPreparedSoundRegistration.Plan> original(Path root,List<Path> cp)throws Exception {
        return HistoricJavaAttribution.compile(root,cp,HistoricJavaAttribution.freezeAnchored(root),true,
            "Actual old prepared sound source did not compile",TypedPreparedSoundRegistration::inspect);
    }
    private static void verify(Path root,List<Path> cp,String graph,List<TypedPreparedSoundRegistration.Plan> plan,String post)throws Exception {
        var sound=plan.get(0);
        HistoricJavaAttribution.compilePostimage(root,cp,graph,Map.of(sound.file(),new HistoricJavaAttribution.Postimage(
            sound.sourceSha(),post)),"Actual target prepared sound postimage did not compile",units -> {
                TypedPreparedSoundTargetBinding.verify(units,plan);return null;
            });
    }
    private static List<Path> classpath(String property,TypedMissingMappingsClasspath.Side side)throws Exception {
        var value=System.getProperty(property);
        assumeTrue(value!=null,"Publisher classpath witness not selected: "+property);
        var file=Path.of(value);
        var digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        return TypedMissingMappingsClasspath.admit(file,digest,side,TypedMissingMappingsClasspath.Scope.PREPARED_SOUND_REGISTRATION);
    }
}
