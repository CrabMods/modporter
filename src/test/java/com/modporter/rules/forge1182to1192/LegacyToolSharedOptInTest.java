package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LegacyToolSharedOptInTest {
    @TempDir Path work;

    private static final String ORIGINAL="""
        package scope;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.level.block.RotatedPillarBlock;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraftforge.common.ToolAction;
        public final class Timber extends RotatedPillarBlock {
            public Timber(Properties properties) { super(properties); }
            @Override
            public BlockState getToolModifiedState(BlockState state, Level world, BlockPos pos, Player player, ItemStack stack, ToolAction action) {
                return super.getToolModifiedState(state, world, pos, player, stack, action);
            }
        }
        """;

    @Test void nativeToolOperandsRemainMandatory() throws Exception {
        var empty=Files.write(work.resolve("empty.tsv"),new byte[0]);
        assertThrows(IllegalArgumentException.class,
            ()->HistoricRegistryAndTickClasspath.admitSharedLegacyTool(empty,sha(empty),true));
        assertThrows(IllegalArgumentException.class,
            ()->HistoricRegistryAndTickClasspath.admitSharedLegacyTool(empty,sha(empty),false));
    }

    @Test void trueReadOnlyOriginalAndNativeTargetBindSameOwner() throws Exception {
        String held=System.getProperty("modporter.test.sharedLegacyToolOldManifest");
        String modern=System.getProperty("modporter.test.sharedLegacyToolTargetManifest");
        assumeTrue(held!=null&&modern!=null,"Pinned historical and target/runtime compiler roles are not supplied");
        var oldFile=Path.of(held);var newFile=Path.of(modern);
        var old=HistoricRegistryAndTickClasspath.admitSharedLegacyTool(oldFile,sha(oldFile),true);
        var target=HistoricRegistryAndTickClasspath.admitSharedLegacyTool(newFile,sha(newFile),false);
        assertFalse(old.isEmpty());assertTrue(target.size()>4);
        var src=work.resolve("src/main/java");var f=src.resolve("scope/Timber.java");
        Files.createDirectories(f.getParent());
        var names=Set.of("scope/Timber.java");
        var unsafe=ORIGINAL.replace("return super", "System.out.println(action); return super");
        for(String candidate : new String[]{unsafe,ORIGINAL.replace("public final class","public class")}){
            Files.writeString(f,candidate);
            var graph=HistoricJavaAttribution.freezeAnchored(src);
            assertThrows(IllegalArgumentException.class,()->HistoricJavaAttribution.compile(src,old,graph,true,"old fixture",
                units->LegacyToolSharedBinding.prove(units,names,false)));
            assertEquals(candidate,Files.readString(f));
        }
        Files.writeString(f,ORIGINAL);
        var graph=HistoricJavaAttribution.freezeAnchored(src);
        var a=HistoricJavaAttribution.compile(src,old,graph,true,"old fixture",units->LegacyToolSharedBinding.prove(units,names,false));
        assertEquals(Map.of("scope/Timber.java","scope.Timber"),a);
        String shared=ORIGINAL.replace("    @Override\n","")
            .replace("return super.getToolModifiedState(state, world, pos, player, stack, action);",
                     "return com.modporter.compat.forge1192.toolaction.LegacyToolHooks.defaultAction(state, stack, action);")
            .replace("    public Timber", """
                @java.lang.Override
                public BlockState getToolModifiedState(BlockState state, net.minecraft.world.item.context.UseOnContext context, ToolAction action, boolean simulate) {
                    return com.modporter.compat.forge1192.toolaction.LegacyToolHooks.invoke(state, context, action, simulate, this::getToolModifiedState);
                }
                public Timber""");
        var b=HistoricJavaAttribution.compilePostimage(src,target,graph,Map.of("scope/Timber.java",
            new HistoricJavaAttribution.Postimage(sha(f),shared)),"target fixture",units->LegacyToolSharedBinding.prove(units,names,true));
        assertEquals(a,b);
        assertEquals(ORIGINAL,Files.readString(f));
    }

    private static String sha(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
