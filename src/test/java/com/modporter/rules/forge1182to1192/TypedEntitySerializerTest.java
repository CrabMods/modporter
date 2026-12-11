package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedEntitySerializerTest {
    @TempDir Path root;

    @Test void privateDirectRegistrationPreservesEntryOrderAndKeepsAuthorCodec() throws Exception {
        var cp=manifest();
        var plan=review(cp,"private","new DataSerializerEntry(new Wire(11))","REG.register(FMLJavaModLoadingContext.get().getModEventBus());");
        assertTrue(plan.holds().isEmpty());
        assertEquals(List.of("zulu","alpha"),plan.identities().get(0).entries());
        assertEquals("typed_serializer_regression",plan.identities().get(0).namespace());
        assertTrue(plan.edits().stream().anyMatch(e->e.after().equals("ENTITY_DATA_SERIALIZERS")));
        assertTrue(plan.edits().stream().noneMatch(e->e.before().contains("writeInt")));
    }

    @Test void publicAndNullableFactoriesAndWrongBusAreNotAuthorized() throws Exception {
        var cp=manifest();
        var actual="REG.register(FMLJavaModLoadingContext.get().getModEventBus());";
        assertTrue(review(cp,"public","new DataSerializerEntry(new Wire(11))",actual).holds().stream()
            .anyMatch(h->h.reason().contains("private static final")));
        assertTrue(review(cp,"private","new DataSerializerEntry(null)",actual).holds().stream()
            .anyMatch(h->h.reason().contains("direct non-null")));
        assertTrue(review(cp,"private","new DataSerializerEntry(new Wire(value()))",actual).holds().stream()
            .anyMatch(h->h.reason().contains("direct non-null")));
        assertTrue(review(cp,"private","new DataSerializerEntry(new Wire(11))","REG.register(MinecraftForge.EVENT_BUS);").holds().stream()
            .anyMatch(h->h.reason().contains("exact native FML mod bus")));
    }

    private List<Path> manifest() throws Exception {
        var configured=System.getProperty("modporter.test.forge1192.entitySerializerLegacySdk");
        assumeTrue(configured!=null,"optional exact Forge 40.2 entity serializer manifest");
        var path=Path.of(configured).toRealPath();
        var sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
        return HistoricRegistryAndTickClasspath.admitEntitySerializer(path,sha,true);
    }

    private TypedEntitySerializerReview.Plan review(List<Path> cp,String visibility,String wrapper,String bus)throws Exception {
        var src=Files.createTempDirectory(root,"typed");
        Files.writeString(src.resolve("Fixture.java"),"""
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.network.syncher.EntityDataSerializer;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.minecraftforge.registries.DataSerializerEntry;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            final class Fixture {
                VISIBILITY static final DeferredRegister<DataSerializerEntry> REG=DeferredRegister.create(
                    ForgeRegistries.Keys.DATA_SERIALIZERS,"typed_serializer_regression");
                static {
                    REG.register("zulu",()->WRAPPER);
                    REG.register("alpha",()->new DataSerializerEntry(new Wire(23)));
                }
                Fixture(){BUS}
                static int value(){return 7;}
                private record Wire(int d) implements EntityDataSerializer<Integer>{
                    public void write(FriendlyByteBuf b,Integer v){b.writeInt(v+d);}
                    public Integer read(FriendlyByteBuf b){return b.readInt()-d;}
                    public Integer copy(Integer n){return n;}
                }
            }
            """.replace("VISIBILITY",visibility).replace("WRAPPER",wrapper).replace("BUS",bus));
        return HistoricJavaAttribution.compile(src,cp,HistoricJavaAttribution.freezeAnchored(src),true,
            "Original native serializer fixture did not attribute",
            units->TypedEntitySerializerReview.inspect(units,false));
    }
}
