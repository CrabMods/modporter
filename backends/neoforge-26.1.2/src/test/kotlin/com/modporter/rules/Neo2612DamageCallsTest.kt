package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612DamageCalls
import com.modporter.rules.neoforge1211to2612.Neo2612DamageOverrides
import com.modporter.rules.neoforge1211to2612.Neo2612EntityHurtDefaults
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.net.URLClassLoader
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612DamageCallsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }
    private data class Bound(val units: List<CompilationUnit>, val solver: CombinedTypeSolver)
    private fun bind(name: String, sources: Map<String, String>): Bound {
        val root = temp.resolve(name); val api = root.resolve("api"); val src = root.resolve("src")
        files(false).forEach { (p, text) -> put(api, p, text) }
        val paths = sources.map { (p, text) -> put(src, p, text) }
        val solver = CombinedTypeSolver(); val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(src, config)); solver.add(ReflectionTypeSolver())
        return Bound(paths.map { LexicalPreservingPrinter.setup(JavaParser(config).parse(it).result.orElseThrow()) }, solver)
    }
    private val source = """
        package example;
        import net.minecraft.world.entity.*;
        import net.minecraft.world.damagesource.DamageSource;
        import net.minecraft.world.level.Level;
        public class Attacker extends Mob {
            public Attacker(Level level){super(level);}
            static Entity receiver(Entity target){probe.Trace.add("receiver");return target;}
            static DamageSource source(){probe.Trace.add("source");return new DamageSource();}
            static float amount(){probe.Trace.add("amount");return 3.0F;}
            @Override public boolean doHurtTarget(Entity target) {
                probe.Trace.add("oldHook");
                boolean hit=receiver(target).hurt(source(),amount());
                if(hit)probe.Trace.add("hit");return hit;
            }
            public static boolean direct(Entity target){return receiver(target).hurt(source(),amount());}
            public static java.util.function.BiPredicate<DamageSource,Float> callback(Entity target){return target::hurt;}
            public static boolean unrelated(Other other){return other.hurt(source(),amount());}
        }
        class Other {boolean hurt(DamageSource source,float amount){return false;}}
    """.trimIndent()
    private val child = """
        package example;
        public class Child extends Attacker {
            public Child(net.minecraft.world.level.Level level){super(level);}
            @Override public boolean doHurtTarget(net.minecraft.world.entity.Entity target){probe.Trace.add("child");return super.doHurtTarget(target);}
        }
    """.trimIndent()
    private val plain = """
        package example;
        public class Plain extends net.minecraft.world.entity.Entity {
            public Plain(net.minecraft.world.level.Level level){super(level);}
        }
    """.trimIndent()
    private val serverCaller = """
        package example;
        public class ServerCaller extends net.minecraft.world.entity.Mob {
            public ServerCaller(net.minecraft.world.level.Level l){super(l);}
            public void tick(net.minecraft.world.entity.Entity target){if(!this.level().isClientSide){middle(target);}}
            private void middle(net.minecraft.world.entity.Entity target){attack(target);}
            private boolean attack(net.minecraft.world.entity.Entity target){return this.doHurtTarget(target);}
        }
    """.trimIndent()

    @Test fun `native mob entry and old virtual calls preserve source damage results and expression order on both sides`() {
        val originals = mapOf("example/Attacker.java" to source, "example/Child.java" to child, "example/Plain.java" to plain,
            "example/ServerCaller.java" to serverCaller)
        val bound = bind("positive", originals)
        val defaults = Neo2612EntityHurtDefaults(bound.units)
        val overrides = Neo2612DamageOverrides(bound.units, bound.solver)
        val calls = Neo2612DamageCalls(bound.units, bound.solver, overrides)
        for (unit in bound.units) (defaults.plan(unit) + overrides.plan(unit) + calls.plan(unit)).forEach { it() }
        val printed = bound.units.associate { unit ->
            val name = unit.storage.orElseThrow().path.fileName.toString()
            val text = LexicalPreservingPrinter.print(unit)
            assertEquals(JavaParser().parse(unit.toString()).result.orElseThrow(), JavaParser().parse(text).result.orElseThrow(), text)
            "example/$name" to text
        }
        val after = printed.getValue("example/Attacker.java")
        assertTrue(after.contains("receiver(target).hurtOrSimulate(source(),amount())") || after.contains("receiver(target).hurtOrSimulate(source(), amount())"), after)
        assertTrue(after.contains("return target::hurtOrSimulate;"), after)
        assertTrue(after.contains("return other.hurt(source(),amount());") || after.contains("return other.hurt(source(), amount());"), after)
        assertTrue(after.contains("doHurtTarget(net.minecraft.server.level.ServerLevel modporterLevel, net.minecraft.world.entity.Entity modporterTarget)"), after)
        assertFalse(printed.getValue("example/Child.java").contains("ServerLevel"), printed.getValue("example/Child.java"))
        assertTrue(printed.getValue("example/ServerCaller.java").contains("this.doHurtTarget((net.minecraft.server.level.ServerLevel)"), printed.getValue("example/ServerCaller.java"))
        val oldTrace = execute(false, originals)
        val newTrace = execute(true, printed)
        assertEquals(oldTrace, newTrace)
        assertTrue(newTrace.contains("child,oldHook,receiver,source,amount,living:3.0,hit"), newTrace)
        assertTrue(newTrace.contains("receiver,source,amount"), newTrace)
        assertTrue(newTrace.contains("mark:client"), newTrace)
    }

    @Test fun `unproven native mob calls and super base bypasses fail before source mutation`() {
        val cases = listOf(
            "super" to """
                package example;
                class A extends net.minecraft.world.entity.Entity {
                    A(net.minecraft.world.level.Level l){super(l);}
                    boolean base(net.minecraft.world.damagesource.DamageSource s,float n){return super.hurt(s,n);}
                }
            """,
            "nativeMob" to """
                package example;
                class A {boolean attack(net.minecraft.world.entity.Mob mob,net.minecraft.world.entity.Entity target){return mob.doHurtTarget(target);}}
            """,
            "unprotectedHelper" to serverCaller.replace("if(!this.level().isClientSide){middle(target);}", "middle(target);")
        )
        for ((name, text) in cases) {
            val bound = bind(name, mapOf("example/${if (name == "unprotectedHelper") "ServerCaller" else "A"}.java" to text))
            val before = bound.units.single().toString()
            val overrides = Neo2612DamageOverrides(bound.units, bound.solver)
            assertFailsWith<IllegalArgumentException> { Neo2612DamageCalls(bound.units, bound.solver, overrides) }
            assertEquals(before, bound.units.single().toString())
        }
    }

    @Test fun `goal subclasses, super doHurtTarget, and delegating receivers preserve server level routing`() {
        val goalSource = """
            package example;
            import net.minecraft.world.entity.*;
            class AttackGoal extends net.minecraft.world.entity.ai.goal.Goal {
                Mob mob;
                public void tick(Entity target) {
                    if (mob.level() instanceof net.minecraft.server.level.ServerLevel && target != null) {
                        mob.doHurtTarget(target);
                    }
                }
            }
        """
        val subSource = """
            package example;
            import net.minecraft.world.entity.*;
            class SubMob extends Mob {
                Mob delegate;
                SubMob(net.minecraft.world.level.Level l) { super(l); }
                @Override public boolean doHurtTarget(Entity target) {
                    return delegate != null ? delegate.doHurtTarget(target) : super.doHurtTarget(target);
                }
            }
        """
        val bound = bind("goal-super", mapOf("example/AttackGoal.java" to goalSource, "example/SubMob.java" to subSource))
        val defaults = Neo2612EntityHurtDefaults(bound.units)
        val overrides = Neo2612DamageOverrides(bound.units, bound.solver)
        val calls = Neo2612DamageCalls(bound.units, bound.solver, overrides)
        for (unit in bound.units) (defaults.plan(unit) + overrides.plan(unit) + calls.plan(unit)).forEach { it() }
        val printed = bound.units.associate { it.storage.orElseThrow().path.fileName.toString() to LexicalPreservingPrinter.print(it) }
        val goalText = printed.getValue("AttackGoal.java")
        val subText = printed.getValue("SubMob.java")
        assertTrue(goalText.contains("doHurtTarget((net.minecraft.server.level.ServerLevel) mob.level(), target)"), goalText)
        assertTrue(subText.contains("doHurtTarget(net.minecraft.server.level.ServerLevel modporterLevel, net.minecraft.world.entity.Entity modporterTarget)"), subText)
        assertTrue(subText.contains("super.doHurtTarget(modporterSl, target)"), subText)
        assertTrue(subText.contains("delegate.doHurtTarget(modporterSl, target)"), subText)
    }

    @Test fun `living entity helper super hurt bridges to hurtServer and hurtClient and preserves evaluation order`() {
        val partBossSource = """
            package example;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.damagesource.DamageSource;
            public class PartBoss extends Mob {
                public PartBoss(net.minecraft.world.level.Level l) { super(l); }
                @Override public boolean hurt(DamageSource s, float n) { probe.Trace.add("override"); return false; }
                public boolean hurtFromPart(DamageSource s, float n) { return super.hurt(s, n); }
            }
        """
        val bound = bind("super-hurt-living", mapOf("example/PartBoss.java" to partBossSource))
        val defaults = Neo2612EntityHurtDefaults(bound.units)
        val overrides = Neo2612DamageOverrides(bound.units, bound.solver)
        val calls = Neo2612DamageCalls(bound.units, bound.solver, overrides)
        for (unit in bound.units) (defaults.plan(unit) + overrides.plan(unit) + calls.plan(unit)).forEach { it() }
        val printed = LexicalPreservingPrinter.print(bound.units.single())
        assertTrue(printed.contains("this.modporterSuperHurt(s, n)") || printed.contains("this.modporterSuperHurt(s,n)"), printed)
        assertTrue(printed.contains("private boolean modporterSuperHurt("), printed)
        val root = temp.resolve("super-hurt-living-run").createDirectories()
        val inputs = files(true).filterKeys { it != "probe/Driver.java" } + mapOf(
            "example/PartBoss.java" to printed,
            "probe/Driver.java" to """
                package probe;
                import net.minecraft.server.level.ServerLevel;
                import net.minecraft.world.level.Level;
                import net.minecraft.world.damagesource.DamageSource;
                public class Driver {
                    public static String run() {
                        Trace.entries.clear();
                        var serverBoss = new example.PartBoss(new ServerLevel());
                        var clientBoss = new example.PartBoss(new Level(true));
                        Trace.add("direct:" + serverBoss.hurtOrSimulate(new DamageSource(), 5.0F));
                        Trace.add("serverPart:" + serverBoss.hurtFromPart(new DamageSource(), 7.0F));
                        Trace.add("clientPart:" + clientBoss.hurtFromPart(new DamageSource(), 9.0F));
                        return String.join(",", Trace.entries);
                    }
                }
            """
        )
        val paths = inputs.map { (p, text) -> put(root, p, text).toString() }
        val classes = root.resolve("classes").createDirectories()
        val errors = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, errors, errors,
            *(listOf("-proc:none", "-d", classes.toString()) + paths).toTypedArray()), errors.toString())
        val trace = URLClassLoader(arrayOf(classes.toUri().toURL()), null).use {
            it.loadClass("probe.Driver").getMethod("run").invoke(null) as String
        }
        assertEquals("override,direct:false,living:7.0,serverPart:true,clientPart:false", trace)
    }

    private fun execute(target: Boolean, sources: Map<String, String>): String {
        val root = temp.resolve(if (target) "target-run" else "source-run").createDirectories()
        val inputs = files(target) + sources
        val paths = inputs.map { (p, text) -> put(root, p, text).toString() }
        val classes = root.resolve("classes").createDirectories(); val errors = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, errors, errors,
            *(listOf("-proc:none", "-d", classes.toString()) + paths).toTypedArray()), errors.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { it.loadClass("probe.Driver").getMethod("run").invoke(null) as String }
    }
    private fun files(target: Boolean): Map<String, String> = buildMap {
        put("net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level {public final boolean isClientSide;public Level(boolean client){isClientSide=client;}}")
        put("net/minecraft/server/level/ServerLevel.java", "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {public ServerLevel(){super(false);}}")
        put("net/minecraft/world/damagesource/DamageSource.java", "package net.minecraft.world.damagesource; public class DamageSource {}")
        put("net/minecraft/world/entity/ai/goal/Goal.java", "package net.minecraft.world.entity.ai.goal; public class Goal {}")
        val entity = if (target) """
            public final void hurt(DamageSource s,float n){if(level instanceof net.minecraft.server.level.ServerLevel server)hurtServer(server,s,n);}
            public final boolean hurtOrSimulate(DamageSource s,float n){return level instanceof net.minecraft.server.level.ServerLevel server?hurtServer(server,s,n):hurtClient(s);}
            public boolean hurtServer(net.minecraft.server.level.ServerLevel l,DamageSource s,float n){markHurt();return false;}
            public boolean hurtClient(DamageSource s){return false;}
            public final boolean isInvulnerableToBase(DamageSource s){return false;}
        """ else """
            public boolean hurt(DamageSource s,float n){if(isInvulnerableTo(s))return false;markHurt();return false;}
            public boolean isInvulnerableTo(DamageSource s){return false;}
        """
        put("net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            import net.minecraft.world.level.Level;import net.minecraft.world.damagesource.DamageSource;
            public class Entity {
                protected final Level level;public Entity(Level level){this.level=level;}public Level level(){return level;}
                protected void markHurt(){probe.Trace.add("mark:"+(level.isClientSide?"client":"server"));}
                $entity
            }
        """)
        val living = if (target) "@Override public boolean hurtServer(net.minecraft.server.level.ServerLevel l,net.minecraft.world.damagesource.DamageSource s,float n){probe.Trace.add(\"living:\"+n);return true;}"
            else "@Override public boolean hurt(net.minecraft.world.damagesource.DamageSource s,float n){if(level().isClientSide)return false;probe.Trace.add(\"living:\"+n);return true;}"
        put("net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity extends Entity {public LivingEntity(net.minecraft.world.level.Level l){super(l);} $living}")
        val attack = if (target) "public boolean doHurtTarget(net.minecraft.server.level.ServerLevel l,Entity target){return target.hurtOrSimulate(new net.minecraft.world.damagesource.DamageSource(),1);}" else "public boolean doHurtTarget(Entity target){return target.hurt(new net.minecraft.world.damagesource.DamageSource(),1);}"
        put("net/minecraft/world/entity/Mob.java", "package net.minecraft.world.entity; public class Mob extends LivingEntity {public Mob(net.minecraft.world.level.Level l){super(l);} $attack}")
        val vehicle = if (target) "@Override public boolean hurtClient(net.minecraft.world.damagesource.DamageSource s){probe.Trace.add(\"vehicle\");return true;} @Override public boolean hurtServer(net.minecraft.server.level.ServerLevel l,net.minecraft.world.damagesource.DamageSource s,float n){probe.Trace.add(\"vehicle\");return true;}" else "@Override public boolean hurt(net.minecraft.world.damagesource.DamageSource s,float n){probe.Trace.add(\"vehicle\");return true;}"
        put("net/minecraft/world/entity/Vehicle.java", "package net.minecraft.world.entity; public class Vehicle extends Entity {public Vehicle(net.minecraft.world.level.Level l){super(l);} $vehicle}")
        put("probe/Trace.java", "package probe; public class Trace {public static final java.util.List<String> entries=new java.util.ArrayList<>();public static void add(String s){entries.add(s);}}")
        val nativeAttack = if (target) "mob.doHurtTarget(server,target)" else "mob.doHurtTarget(target)"
        put("probe/Driver.java", """
            package probe;
            import net.minecraft.world.entity.*;import net.minecraft.world.level.Level;import net.minecraft.server.level.ServerLevel;import net.minecraft.world.damagesource.DamageSource;
            public class Driver {
                public static String run(){
                    Trace.entries.clear();var server=new ServerLevel();var client=new Level(true);
                    for(Level side:new Level[]{server,client})for(Entity target:new Entity[]{new LivingEntity(side),new Vehicle(side),new example.Plain(side)}){
                        example.Attacker attacker=new example.Child(side);
                        Trace.add("direct:"+example.Attacker.direct(target));
                        Trace.add("oldCall:"+attacker.doHurtTarget(target));
                        Trace.add("ref:"+example.Attacker.callback(target).test(new DamageSource(),2F));
                    }
                    Mob mob=new example.Child(server);Entity target=new LivingEntity(server);Trace.add("native:"+$nativeAttack);
                    new example.ServerCaller(server).tick(new LivingEntity(server));
                    new example.ServerCaller(client).tick(new LivingEntity(client));
                    try{example.Attacker.direct(null);throw new AssertionError("null");}catch(NullPointerException expected){Trace.add("null");}
                    return String.join(",",Trace.entries);
                }
            }
        """)
    }
}
