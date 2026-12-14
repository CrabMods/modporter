package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportManualBreakTest {
    @TempDir lateinit var temp: Path
    private val old = "net.neoforged.neoforge.event.level.block.BreakBlockEvent"
    private val target = "net.neoforged.neoforge.event.level.BlockEvent.BreakEvent"
    private val base = """
        package sample;
        import net.neoforged.neoforge.common.NeoForge;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.level.block.state.BlockState;
        public class Remove {
            public static boolean erase(Player avatar, BlockPos where, Level map) {
                BlockState current = map.getBlockState(where);
                if (!map.mayInteract(avatar, where)) return false;
                // Keep preconditions, the original false flag, and ignored result.
                $old gate = new $old(map, where, current, avatar);
                NeoForge.EVENT_BUS.post(gate);
                if (gate.isCanceled()) return false;
                map.removeBlock(where, false);
                return true;
            }
        }
    """.trimIndent()
    private fun input(text: String, other: String = ""): Pair<Path,Path> {
        val root=Files.createTempDirectory(temp,"manual")
        val dir=Files.createDirectories(root.resolve("src/main/java/sample"))
        if (other.isNotEmpty()) Files.writeString(dir.resolve("Peer.java"),other)
        return root to Files.writeString(dir.resolve("Remove.java"),text)
    }
    private fun reject(text: String, error: String, other:String="") {
        val (root, file)=input(text,other)
        val bad=BackportIdentifierPass().apply(root)
        assertTrue(bad.errors.isNotEmpty(),error)
        assertEquals(text,Files.readString(file))
        assertTrue(bad.changes.isEmpty(),error)
        assertTrue(bad.notes.isEmpty(),error)
    }

    @Test fun cancelBeforeRemovalPreservesAllOtherTokens() {
        val multi=base.replace("gate","prior")
            .replace("where","point").replace("avatar","user").replace("map","level")
            .replace("current","observed").replace("if (prior.isCanceled()) return false;",
                "if(prior.isCanceled()) { return false; }")
        val count=base.substringAfter("public class Remove {").substringBeforeLast("}")
        for(text in listOf(base,base.replace("\n","\r\n"),multi,
            base.replace("public class Remove {","public class Remove {"+count.replace("erase","restore")),
            base.replace("$old gate", "final $old gate"),
            base.replace("public class Remove", "import net.neoforged.neoforge.event.level.BlockEvent;\npublic class Remove")
                .replace("public static boolean","BlockEvent.EntityPlaceEvent other;\n    public static boolean"))) {
            val (root,file)=input(text)
            val planner=BackportIdentifierPass()
            val result=planner.analyze(root)
            assertTrue(result.errors.isEmpty(),result.errors.toString())
            val edit=result.changes.single()
            assertEquals("backport-identifier",edit.ruleId)
            assertEquals(text,Files.readString(file))
            assertEquals(text.replace(old,target),edit.after)
            val note=result.notes.single()
            assertEquals("backport-manual-break",note.section)
            assertTrue("No CommonHooks" in note.text && "unverified" in note.text)
            val applied=planner.apply(root)
            assertEquals(edit.after,Files.readString(file))
            assertEquals(result.notes,applied.notes)
            val again=planner.analyze(root)
            assertTrue(again.changes.isEmpty() && again.errors.isEmpty() && again.notes.isEmpty())
        }
    }

    @Test fun rejectsReorderedEffectsOwnershipFlagsAndBindings() {
        val post="NeoForge.EVENT_BUS.post(gate);"
        for((last,next) in listOf(
            "class Remove" to "class Remove extends Foreign",
            "class Remove" to "class Remove<NeoForge>",
            "import net.neoforged.neoforge.common.NeoForge;" to "import other.NeoForge;",
            "import net.minecraft.world.level.Level;" to "import other.Level;",
            "import net.minecraft.core.BlockPos;" to "import other.BlockPos;",
            "import net.minecraft.world.level.block.state.BlockState;" to "import other.BlockState;",
            "import net.minecraft.world.entity.player.Player;" to "import other.Player;",
            "BlockPos where" to "Object where",
            "Player avatar" to "Peer avatar",
            "Level map" to "Object map",
            "BlockState current" to "var current",
            "map.getBlockState(where)" to "map.getBlockState(other)",
            "return false;\n        // Keep" to "return false;\n        current = next();\n        // Keep",
            "$old gate" to "Object gate",
            "current, avatar);" to "current, avatar) {};",
            "current, avatar);" to "current, getPlayer());",
            "map, where, current, avatar" to "map, current, where, avatar",
            post to "if (!(x instanceof Peer NeoForge)) return false; $post",
            "BlockState current = map.getBlockState(where);" to
                "BlockState current = map.getBlockState(where); if (!(x instanceof Peer NeoForge)) return false;",
            post to "foreign.post(gate);",
            post to "gate.setNotifyClient(true); $post",
            post to "$post $post",
            post to "$post save(gate);",
            post to "$post gate = other;",
            post to "$post if(gate.shouldNotifyClient()) return false;",
            "if (gate.isCanceled())" to "if (!gate.isCanceled())",
            "if (gate.isCanceled()) return false;" to "if(gate.isCanceled()){ consume(); return false; }",
            "if (gate.isCanceled()) return false;" to "if(gate.isCanceled()) return true;",
            "map.removeBlock(where, false);" to "map.removeBlock(where,true);",
            "map.removeBlock(where, false);" to "map.removeBlock(next(),false);",
            "map.removeBlock(where, false);" to "other.removeBlock(where,false);",
            "return true;" to "return !gate.isCanceled();",
            "return true;" to "return false;",
            "public static boolean" to "boolean",
            "$old gate" to old.replace("event.level","event./*keep*/level")+" gate"
        )) {
            assertTrue(last in base,last)
            reject(base.replace(last,next),next)
        }
    }

    @Test fun rejectsSeparateObserversAndUnknownProjectTypes() {
        for (peer in listOf(
            "package sample; class NeoForge {}",
            "package sample; interface BlockState {}",
            "package sample; class net {}",
            "package sample; class Peer { $old stored; }",
            "package sample; class Peer { void watch(net.neoforged.neoforge.event.level.BlockEvent ev){} }",
            "package third; class Peer { void watch(net.neoforged.bus.api.Event e){} }",
            "package third; class Peer { void watch(net.neoforged.bus.api.ICancellableEvent e){} }",
            "package third; class Peer { void listen($target event){} }",
            "package third; class Peer { String id = \"$old\"; }",
            "package third; class Peer { Object mirror = obj.getDeclaredMethod(name); }",
            "package third; class Peer { Object mirror = Class::getDeclaredMethod; }",
            "package third; class Peer { Object mirror = other::setNotifyClient; }",
            "package third; class Peer { Object mirror = obj.findSpecial(a,b,c,d); }",
            "package third; class Peer { String d = \"Lnet/neoforged/neoforge/event/level/BlockEvent;\"; }",
            "package third; class Peer { boolean sync = data.shouldNotifyClient(); }",
            "package net.neoforged.neoforge.event.level; class Some {}",
            "package net.minecraft.core; class BlockPos {}"
        )) reject(base,peer,peer)
    }

    @Test fun unrelatedNamesAndLiteralsDoNotMove() {
        val unrelated=listOf("package sample; class Remove { Object e=new BreakBlockEvent(); }",
            "package sample; class Remove { Object e=new other.BreakBlockEvent(); }",
            "package sample; class Remove { String s=\"new $old(a,b,c,d)\"; }",
            "package sample; class Remove { /* new $old(a,b,c,d); */ }")
        for (text in unrelated) {
            val (root,file)=input(text)
            val plan=BackportIdentifierPass().apply(root)
            assertTrue(plan.errors.isEmpty() && plan.notes.isEmpty() && plan.changes.isEmpty())
            assertEquals(text,Files.readString(file))
        }
    }
}
