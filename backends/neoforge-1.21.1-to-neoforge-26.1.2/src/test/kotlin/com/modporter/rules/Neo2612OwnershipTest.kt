package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612Ownership
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*

class Neo2612OwnershipTest {
    @TempDir lateinit var temp: Path

    private data class Bound(
        val root: Path,
        val paths: LinkedHashMap<String, Path>,
        val units: List<CompilationUnit>,
        val solver: CombinedTypeSolver,
        val parser: JavaParser
    )

    private fun put(root: Path, name: String, value: String): Path = root.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(value.trimIndent())
    }

    private fun bind(name: String, sources: Map<String, String>, target: Boolean = false): Bound {
        val root = temp.resolve(name)
        put(root, "settings.gradle.kts", "rootProject.name = \"ownership_fixture\"")
        val api = root.resolve("api")
        val src = root.resolve("src")
        api(target).forEach { (path, text) -> put(api, path, text) }
        val paths = linkedMapOf<String, Path>()
        sources.forEach { (path, text) -> paths[path] = put(src, path, text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(src, config))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        return Bound(root, paths, paths.values.map { LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow()) }, solver, parser)
    }

    private fun transform(bound: Bound, family: Neo2612Ownership): Map<String, String> {
        bound.units.forEach { unit -> family.plan(unit).forEach { it() } }
        bound.units.forEach { unit -> family.lateActions(unit).forEach { it() } }
        return bound.paths.keys.zip(bound.units).associate { (path, unit) ->
            var printed = family.printed(unit, LexicalPreservingPrinter.print(unit))
            printed = Neo2612PrintedSource.restoreLostComments(unit, printed, bound.parser).first
            Neo2612PrintedSource.verify(unit, printed, bound.parser)
            path to printed
        }
    }

    private val pet = """
        package example;
        import java.util.Optional;
        import java.util.UUID;
        import net.minecraft.network.syncher.*;
        import net.minecraft.world.entity.*;
        import net.minecraft.world.level.Level;
        import org.jetbrains.annotations.Nullable;
        public class Pet extends TamableAnimal {
            /** legacy owner slot comment */
            protected static final EntityDataAccessor<Optional<UUID>> arbitrarySlot =
                SynchedEntityData.defineId(Pet.class, EntityDataSerializers.OPTIONAL_UUID);
            private static final EntityDataAccessor<Boolean> FROM_BUCKET =
                SynchedEntityData.defineId(Pet.class, EntityDataSerializers.BOOLEAN);
            private final int marker;
            public Pet(Level level, int marker) { super(level); this.marker = marker; }
            @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {
                super.defineSynchedData(builder);
                // legacy owner definition comment
                builder.define(arbitrarySlot, Optional.empty());
                builder.define(FROM_BUCKET, false);
            }
            @Nullable @Override public UUID getOwnerUUID() {
                // legacy getter comment
                Optional<UUID> selected = this.getEntityData().get(arbitrarySlot);
                return selected.orElse(null);
            }
            @Override public void setOwnerUUID(@Nullable UUID chosen) {
                // legacy setter comment
                this.entityData.set(arbitrarySlot, Optional.ofNullable(chosen));
            }
            public int marker() { return marker; }
        }
    """

    @Test fun `exact custom slot becomes one native store with stable printed comments constructors fields and idempotence`() {
        val bound = bind("exact", mapOf("example/Pet.java" to pet))
        val original = bound.paths.getValue("example/Pet.java").readText()
        val family = Neo2612Ownership(bound.root, bound.units, bound.solver)
        assertEquals(original.trim(), LexicalPreservingPrinter.print(bound.units.single()).trim(), "planning must not mutate source")
        val printed = transform(bound, family).getValue("example/Pet.java")

        assertFalse(printed.contains("arbitrarySlot"))
        assertTrue(printed.contains("FROM_BUCKET"))
        assertTrue(printed.contains("builder.define(FROM_BUCKET, false)"))
        assertTrue(printed.contains("public Pet(Level level, int marker)"))
        assertTrue(printed.contains("private final int marker"))
        assertTrue(printed.contains("public UUID getOwnerUUID()"))
        assertTrue(printed.contains("this.getOwnerReference()"))
        assertTrue(printed.contains("this.setOwnerReference(chosen == null ? null"))
        assertTrue(printed.contains("public net.minecraft.world.entity.@org.jspecify.annotations.Nullable LivingEntity getOwner()"))
        assertTrue(printed.contains("this.level().getPlayerByUUID(owner)"))
        listOf("legacy owner slot comment", "legacy owner definition comment", "legacy getter comment", "legacy setter comment")
            .forEach { assertEquals(1, Regex(Regex.escape(it)).findAll(printed).count(), it) }
        assertTrue(family.generated().isEmpty())
        assertEquals(2, family.notes().size)

        val rebound = bind("idempotent", mapOf("example/Pet.java" to printed), target = true)
        val second = Neo2612Ownership(rebound.root, rebound.units, rebound.solver)
        assertTrue(rebound.units.all { second.plan(it).isEmpty() && second.lateActions(it).isEmpty() })
        assertTrue(second.generated().isEmpty())
        assertTrue(second.notes().isEmpty())
    }

    @Test fun `vanilla uuid reads use nonresolving helper while source adapters and unrelated methods stay bound`() {
        val caller = """
            package example;
            public class AttackEvents {
                public static java.util.UUID vanilla(net.minecraft.world.entity.animal.Wolf wolf) {
                    return wolf.getOwnerUUID();
                }
                public static java.util.UUID custom(Pet pet) { return pet.getOwnerUUID(); }
                public static java.util.UUID unrelated(Other other) { return other.getOwnerUUID(); }
            }
            class Other { java.util.UUID getOwnerUUID() { return null; } }
        """
        val bound = bind("calls", linkedMapOf("example/Pet.java" to pet, "example/AttackEvents.java" to caller))
        val family = Neo2612Ownership(bound.root, bound.units, bound.solver)
        val output = transform(bound, family).getValue("example/AttackEvents.java")
        assertTrue(output.contains("LegacyOwnerUuid.get(wolf)"))
        assertTrue(output.contains("pet.getOwnerUUID()"))
        assertTrue(output.contains("other.getOwnerUUID()"))
        val helper = family.generated().values.single()
        assertTrue(helper.contains("ownable.getOwnerReference()"))
        assertTrue(helper.contains("reference.getUUID()"))
        assertFalse(helper.contains("getOwner()"))
    }

    @Test fun `unsafe stores aliases reflection subclasses overrides and native method references fail before edits`() {
        val cases = linkedMapOf(
            "public-field" to pet.replace("protected static final EntityDataAccessor<Optional<UUID>> arbitrarySlot", "public static final EntityDataAccessor<Optional<UUID>> arbitrarySlot"),
            "side-effect" to pet.replace("this.entityData.set(arbitrarySlot, Optional.ofNullable(chosen));", "this.setTame(true, false); this.entityData.set(arbitrarySlot, Optional.ofNullable(chosen));"),
            "alias" to pet.replace("public int marker()", "public UUID leaked() { return this.entityData.get(arbitrarySlot).orElse(null); } public int marker()"),
            "reflection" to pet.replace("private final int marker;", "private final int marker; private static final String REFLECTED = \"arbitrarySlot\";"),
            "subclass" to pet + "\nclass ChildPet extends Pet { ChildPet(Level l) { super(l, 1); } }",
            "owner-override" to pet.replace("public int marker()", "public LivingEntity getOwner() { return null; } public int marker()"),
            "multiple-slots" to pet.replace("private static final EntityDataAccessor<Boolean> FROM_BUCKET", "private static final EntityDataAccessor<Optional<UUID>> SECOND = SynchedEntityData.defineId(Pet.class, EntityDataSerializers.OPTIONAL_UUID); private static final EntityDataAccessor<Boolean> FROM_BUCKET"),
            "protected-getter" to pet.replace("@Nullable @Override public UUID getOwnerUUID()", "@Nullable @Override protected UUID getOwnerUUID()")
        )
        for ((name, source) in cases) {
            val bound = bind("refuse-$name", mapOf("example/Pet.java" to source))
            val before = LexicalPreservingPrinter.print(bound.units.single())
            assertFailsWith<IllegalArgumentException>(name) { Neo2612Ownership(bound.root, bound.units, bound.solver) }
            assertEquals(before, LexicalPreservingPrinter.print(bound.units.single()), "$name must not mutate while binding")
        }

        val reference = """
            package example;
            public class References {
                public java.util.function.Function<net.minecraft.world.entity.animal.Wolf, java.util.UUID> get() {
                    return net.minecraft.world.entity.animal.Wolf::getOwnerUUID;
                }
            }
        """
        val bound = bind("refuse-reference", mapOf("example/References.java" to reference))
        assertFailsWith<IllegalArgumentException> { Neo2612Ownership(bound.root, bound.units, bound.solver) }

        val nonOwnerPartner = """
            package example;
            import java.util.Optional;
            import java.util.UUID;
            import net.minecraft.network.syncher.EntityDataAccessor;
            import net.minecraft.network.syncher.EntityDataSerializers;
            import net.minecraft.network.syncher.SynchedEntityData;
            import net.minecraft.world.entity.TamableAnimal;
            import net.minecraft.world.level.Level;
            public class PartnerPet extends TamableAnimal {
                private static final EntityDataAccessor<Optional<UUID>> PARTNER_UUID =
                    SynchedEntityData.defineId(PartnerPet.class, EntityDataSerializers.OPTIONAL_UUID);
                public PartnerPet(Level level) { super(level); }
                @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {
                    super.defineSynchedData(builder);
                    builder.define(PARTNER_UUID, Optional.empty());
                }
                public UUID getPartnerUUID() { return this.entityData.get(PARTNER_UUID).orElse(null); }
            }
        """
        val partnerBound = bind("non-owner-uuid", mapOf("example/PartnerPet.java" to nonOwnerPartner))
        Neo2612Ownership(partnerBound.root, partnerBound.units, partnerBound.solver)

        val unboundOwner = nonOwnerPartner.replace("PARTNER_UUID", "OWNER_UUID").replace("PartnerPet", "UnboundOwnerPet")
        val unboundBound = bind("unbound-owner-uuid", mapOf("example/UnboundOwnerPet.java" to unboundOwner))
        assertFailsWith<IllegalArgumentException> { Neo2612Ownership(unboundBound.root, unboundBound.units, unboundBound.solver) }
    }

    @Test fun `compiled model keeps receiver null mutation visibility and player only same level behavior`() {
        val bound = bind("model-source", mapOf("example/Pet.java" to pet))
        val family = Neo2612Ownership(bound.root, bound.units, bound.solver)
        val transformed = transform(bound, family).getValue("example/Pet.java")
        val helperBound = bind("model-helper", mapOf("probe/VanillaRead.java" to """
            package probe;
            public class VanillaRead {
                public static java.util.UUID read(net.minecraft.world.entity.animal.Wolf wolf) { return wolf.getOwnerUUID(); }
            }
        """))
        val helperFamily = Neo2612Ownership(helperBound.root, helperBound.units, helperBound.solver)
        transform(helperBound, helperFamily)
        val helper = helperFamily.generated().values.single()
        val generatedPackage = Regex("package ([^;]+);").find(helper)!!.groupValues[1]

        val result = compileAndRun(buildMap {
            putAll(api(true))
            put("example/Pet.java", transformed)
            put("${generatedPackage.replace('.', '/')}/LegacyOwnerUuid.java", helper)
            put("probe/Driver.java", """
                package probe;
                public final class Driver {
                    private static int receivers;
                    private static net.minecraft.world.entity.OwnableEntity receiver(net.minecraft.world.entity.OwnableEntity value) { receivers++; return value; }
                    public static String run() {
                        java.util.UUID id = java.util.UUID.randomUUID();
                        net.minecraft.world.level.Level ownLevel = new net.minecraft.world.level.Level();
                        net.minecraft.world.level.Level otherLevel = new net.minecraft.world.level.Level();
                        net.minecraft.world.entity.player.Player local = new net.minecraft.world.entity.player.Player(ownLevel, id);
                        net.minecraft.world.entity.player.Player remote = new net.minecraft.world.entity.player.Player(otherLevel, id);
                        ownLevel.add(local); otherLevel.add(remote);
                        example.Pet pet = new example.Pet(ownLevel, 7);
                        pet.setOwnerUUID(id);
                        if (pet.isTame() || !id.equals(pet.getOwnerUUID()) || pet.getOwner() != local) return "uuid-adapter";
                        if (!$generatedPackage.LegacyOwnerUuid.get(receiver(pet)).equals(id) || receivers != 1 || net.minecraft.world.entity.EntityReference.resolutions != 0) return "helper";
                        pet.setOwner(remote);
                        if (pet.getOwner() != local || !id.equals(pet.getOwnerUUID())) return "same-level";
                        java.util.UUID absent = java.util.UUID.randomUUID();
                        pet.setOwner(new net.minecraft.world.entity.LivingEntity(otherLevel, absent));
                        if (!absent.equals(pet.getOwnerUUID()) || pet.getOwner() != null) return "player-only";
                        pet.setOwnerUUID(null);
                        if (pet.getOwnerReference() != null || pet.isTame()) return "clear-mutated-tame";
                        pet.tame(local);
                        if (!pet.isTame() || pet.getOwner() != local) return "native-tame";
                        pet.setOwnerUUID(null);
                        if (!pet.isTame()) return "uuid-clear-mutated-tame";
                        try { $generatedPackage.LegacyOwnerUuid.get(null); return "null-did-not-throw"; }
                        catch (NullPointerException expected) {}
                        return "ok";
                    }
                }
            """)
        })
        assertEquals("ok", result)
    }

    private fun compileAndRun(inputs: Map<String, String>): String {
        val root = temp.resolve("compiled-model")
        val files = inputs.map { (path, text) -> put(root, path, text).toString() }
        val classes = root.resolve("classes").createDirectories()
        val errors = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, errors, errors,
            *(listOf("-proc:none", "-d", classes.toString()) + files).toTypedArray()), errors.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use {
            it.loadClass("probe.Driver").getMethod("run").invoke(null) as String
        }
    }

    private fun api(target: Boolean): Map<String, String> = buildMap {
        put("org/jetbrains/annotations/Nullable.java", "package org.jetbrains.annotations; @java.lang.annotation.Target({java.lang.annotation.ElementType.TYPE_USE,java.lang.annotation.ElementType.METHOD,java.lang.annotation.ElementType.PARAMETER,java.lang.annotation.ElementType.FIELD}) public @interface Nullable {}")
        put("org/jspecify/annotations/Nullable.java", "package org.jspecify.annotations; @java.lang.annotation.Target(java.lang.annotation.ElementType.TYPE_USE) public @interface Nullable {}")
        put("net/minecraft/network/syncher/EntityDataAccessor.java", "package net.minecraft.network.syncher; public final class EntityDataAccessor<T> {}")
        put("net/minecraft/network/syncher/EntityDataSerializer.java", "package net.minecraft.network.syncher; public final class EntityDataSerializer<T> {}")
        put("net/minecraft/network/syncher/EntityDataSerializers.java", """
            package net.minecraft.network.syncher;
            public final class EntityDataSerializers {
                ${if (target) "" else "public static final EntityDataSerializer<java.util.Optional<java.util.UUID>> OPTIONAL_UUID = new EntityDataSerializer<>();"}
                public static final EntityDataSerializer<java.util.Optional<java.util.UUID>> OTHER_UUID = new EntityDataSerializer<>();
                public static final EntityDataSerializer<Boolean> BOOLEAN = new EntityDataSerializer<>();
            }
        """)
        put("net/minecraft/network/syncher/SynchedEntityData.java", """
            package net.minecraft.network.syncher;
            public final class SynchedEntityData {
                private final java.util.Map<EntityDataAccessor<?>,Object> values = new java.util.HashMap<>();
                public static <T> EntityDataAccessor<T> defineId(Class<? extends net.minecraft.world.entity.Entity> owner, EntityDataSerializer<T> serializer) { return new EntityDataAccessor<>(); }
                @SuppressWarnings("unchecked") public <T> T get(EntityDataAccessor<T> key) { return (T)values.get(key); }
                public <T> void set(EntityDataAccessor<T> key, T value) { values.put(key,value); }
                public static final class Builder { public <T> void define(EntityDataAccessor<T> key,T value) {} }
            }
        """)
        put("net/minecraft/world/level/Level.java", """
            package net.minecraft.world.level;
            public class Level {
                private final java.util.Map<java.util.UUID,net.minecraft.world.entity.player.Player> players = new java.util.HashMap<>();
                public void add(net.minecraft.world.entity.player.Player player) { players.put(player.getUUID(),player); }
                public net.minecraft.world.entity.player.Player getPlayerByUUID(java.util.UUID id) { return players.get(id); }
            }
        """)
        put("net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            public class Entity {
                protected final net.minecraft.network.syncher.SynchedEntityData entityData = new net.minecraft.network.syncher.SynchedEntityData();
                private final net.minecraft.world.level.Level level; private final java.util.UUID uuid;
                public Entity(net.minecraft.world.level.Level level) { this(level,java.util.UUID.randomUUID()); }
                public Entity(net.minecraft.world.level.Level level,java.util.UUID uuid) { this.level=level;this.uuid=uuid; }
                public net.minecraft.network.syncher.SynchedEntityData getEntityData(){return entityData;}
                public net.minecraft.world.level.Level level(){return level;}
                public java.util.UUID getUUID(){return uuid;}
                protected void defineSynchedData(net.minecraft.network.syncher.SynchedEntityData.Builder builder){}
            }
        """)
        put("net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public class LivingEntity extends Entity {
                public LivingEntity(net.minecraft.world.level.Level level){super(level);}
                public LivingEntity(net.minecraft.world.level.Level level,java.util.UUID id){super(level,id);}
            }
        """)
        put("net/minecraft/world/entity/player/Player.java", """
            package net.minecraft.world.entity.player;
            public class Player extends net.minecraft.world.entity.LivingEntity {
                public Player(net.minecraft.world.level.Level level,java.util.UUID id){super(level,id);}
            }
        """)
        if (target) {
            put("net/minecraft/world/entity/EntityReference.java", """
                package net.minecraft.world.entity;
                public final class EntityReference<T extends LivingEntity> {
                    public static int resolutions;
                    private final java.util.UUID uuid;
                    private EntityReference(java.util.UUID uuid){this.uuid=uuid;}
                    public static <T extends LivingEntity> EntityReference<T> of(java.util.UUID uuid){return new EntityReference<>(uuid);}
                    public java.util.UUID getUUID(){return uuid;}
                    public T get(net.minecraft.world.level.Level level){resolutions++;return null;}
                }
            """)
            put("net/minecraft/world/entity/OwnableEntity.java", """
                package net.minecraft.world.entity;
                public interface OwnableEntity {
                    EntityReference<LivingEntity> getOwnerReference();
                    default LivingEntity getOwner(){EntityReference<LivingEntity> r=getOwnerReference();return r==null?null:r.get(null);}
                }
            """)
            put("net/minecraft/world/entity/TamableAnimal.java", """
                package net.minecraft.world.entity;
                public class TamableAnimal extends LivingEntity implements OwnableEntity {
                    private EntityReference<LivingEntity> owner; private boolean tame;
                    public TamableAnimal(net.minecraft.world.level.Level level){super(level);}
                    public EntityReference<LivingEntity> getOwnerReference(){return owner;}
                    public void setOwnerReference(EntityReference<LivingEntity> owner){this.owner=owner;}
                    public void setOwner(LivingEntity owner){setOwnerReference(owner==null?null:EntityReference.<LivingEntity>of(owner.getUUID()));}
                    public void setTame(boolean value,boolean effects){tame=value;}
                    public boolean isTame(){return tame;}
                    public void tame(net.minecraft.world.entity.player.Player player){setTame(true,true);setOwner(player);}
                    @Override protected void defineSynchedData(net.minecraft.network.syncher.SynchedEntityData.Builder builder){super.defineSynchedData(builder);}
                }
            """)
        } else {
            put("net/minecraft/world/entity/OwnableEntity.java", """
                package net.minecraft.world.entity;
                public interface OwnableEntity {
                    java.util.UUID getOwnerUUID();
                    default LivingEntity getOwner(){java.util.UUID id=getOwnerUUID();return id==null?null:null;}
                }
            """)
            put("net/minecraft/world/entity/TamableAnimal.java", """
                package net.minecraft.world.entity;
                public class TamableAnimal extends LivingEntity implements OwnableEntity {
                    protected static final net.minecraft.network.syncher.EntityDataAccessor<java.util.Optional<java.util.UUID>> DATA_OWNERUUID_ID =
                        net.minecraft.network.syncher.SynchedEntityData.defineId(TamableAnimal.class,net.minecraft.network.syncher.EntityDataSerializers.OPTIONAL_UUID);
                    private boolean tame;
                    public TamableAnimal(net.minecraft.world.level.Level level){super(level);}
                    @Override protected void defineSynchedData(net.minecraft.network.syncher.SynchedEntityData.Builder builder){super.defineSynchedData(builder);builder.define(DATA_OWNERUUID_ID,java.util.Optional.empty());}
                    public java.util.UUID getOwnerUUID(){return entityData.get(DATA_OWNERUUID_ID).orElse(null);}
                    public void setOwnerUUID(java.util.UUID value){entityData.set(DATA_OWNERUUID_ID,java.util.Optional.ofNullable(value));}
                    public void setTame(boolean value,boolean effects){tame=value;}
                    public boolean isTame(){return tame;}
                }
            """)
        }
        put("net/minecraft/world/entity/animal/Wolf.java", "package net.minecraft.world.entity.animal; public class Wolf extends net.minecraft.world.entity.TamableAnimal {public Wolf(net.minecraft.world.level.Level level){super(level);}}")
    }
}
