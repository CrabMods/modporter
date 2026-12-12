package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeRegisteredEntityNameTest {
    @TempDir lateinit var root: Path

    private val input = """
        package example;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraftforge.registries.ForgeRegistries;
        public class Token {
            private EntityType<?> identity = null;
            public Token bind(EntityType<?> key) { this.identity = key; return this; }
            public ResourceLocation location() { return identity.getRegistryName(); } // retained
        }
    """.trimIndent().replace("\n", "\r\n")

    private val call = "ForgeRegistries.ENTITIES.getValue(new ResourceLocation(key))"
    private val constructor = input.replace("public Token bind(EntityType<?> key) { this.identity = key; return this; }",
        "Token(EntityType<?> key) { this.identity = key; }") + "\r\n" +
        "class Decode { Token read(String key) { return new Token($call); } }"

    private fun role(label: String): String {
        val path = System.getProperty("modporter.test." + label + "Manifest")
        assumeTrue(path != null, "Three independently resolved Forge SDKs required")
        val bytes = Files.readAllBytes(Path.of(requireNotNull(path)))
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) + "\t" + path
    }

    private fun verify(text: String, edits: Int = 0, enable: Boolean = true, original: Boolean = true) {
        val dir = Files.createDirectories(root.resolve("src/main/java/example"))
        val src = Files.writeString(dir.resolve("Token.java"), text)
        val pass = ForgeNamedResourceContracts(role("namedResourceOld") + "\t" + role("namedResourceTarget"),
            original = if (original) role("originalNamed") else null, registeredEntityNames = enable)
        val plan = pass.analyze(root)
        assertEquals(text, Files.readString(src))
        val result = pass.apply(root)
        assertEquals(plan.changes, result.changes)
        val out = Files.readString(src)
        if (edits == 0) {
            assertEquals(text, out)
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty(), result.toString())
            assertEquals(if (enable) 1 else 0, result.refusals.size, result.toString())
            return
        }
        assertTrue(result.refusals.isEmpty() && result.skipped.isEmpty(), result.toString())
        assertEquals(List(edits) { "forge-stock-active-entity-name" }, result.acceptedMatches)
        assertFalse("getRegistryName(" in out || ".getKey(" in out || ".ENTITIES" in out)
        assertTrue(".ENTITY_TYPES.getResourceKey(modporter\$entityType)" in out)
        assertTrue(".map(net.minecraft.resources.ResourceKey::location).orElse(null)" in out)
        assertTrue(out.indexOf("java.util.Objects.requireNonNull(") < out.indexOf(".getResourceKey("))
        assertTrue("// retained" in out && !out.replace("\r\n", "").contains('\n'))
        if (edits == 2) assertTrue("ForgeRegistries.ENTITY_TYPES.getValue(new ResourceLocation(key))" in out)
    }

    @Test fun oldSharedSubsetAndIndependentRegistryRoleStayDistinct() {
        val dir = Files.createDirectories(root.resolve("src/main/java/example"))
        val raw = """
            package example;
            import net.minecraftforge.registries.ForgeRegistries;
            class Handles {
                Object a = ForgeRegistries.ENTITIES;
                Object b = ForgeRegistries.BLOCK_ENTITIES;
                Object c = net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
                String text = "ForgeRegistries.BLOCK_ENTITIES";
            }
        """.trimIndent()
        val file = Files.writeString(dir.resolve("Handles.java"), raw)
        val id = "forge-typed-registry-handle-rename"
        val all = ForgeRegistryFieldRenames().analyze(root)
        assertEquals(List(3) { id }, all.acceptedMatches)
        val shared = ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES"))
        assertTrue(shared.registeredRuleIds.isEmpty())
        assertTrue(shared.analyze(root).acceptedMatches.isEmpty())
        assertEquals(1, shared.analyze(root).changes.size)
        val owner = ForgeNamedResourceContracts("", registeredEntityNames = true)
        val rest = ForgeRegistryFieldRenames(owner)
        assertEquals(setOf(id), rest.registeredRuleIds)
        assertEquals(List(2) { id }, rest.analyze(root).acceptedMatches)
        assertEquals(raw, Files.readString(file))
        assertEquals(List(2) { id }, rest.apply(root).acceptedMatches)
        assertEquals(raw.replace("BLOCK_ENTITIES;", "BLOCK_ENTITY_TYPES;"), Files.readString(file))
        assertTrue(rest.analyze(root).changes.isEmpty())
    }

    @Test fun directIdentityProjection() = verify(input, 1)
    @Test fun qualifiedFieldIsCapturedOnce() = verify(input.replace("return identity.", "return this.identity."), 1)
    @Test fun registeredDecoderCallIsStagedAtomically() = verify(constructor, 2)
    @Test fun noImplicitProjection() = verify(input, enable = false)
    @Test fun originalSdkIsMandatory() = verify(input, original = false)
    @Test fun noExposedField() = verify(input.replace("private EntityType", "public EntityType"))
    @Test fun noVolatileStore() = verify(input.replace("private EntityType", "private volatile EntityType"))
    @Test fun noAuthoredCaller() = verify(input + "class Use { Token go(Token t) { return t.bind(null); } }")
    @Test fun noDerivedCaller() = verify(input + "class Derived extends Token {}")
    @Test fun extraEntityRegistryUseIsNotSilentlyDropped() =
        verify(constructor + "class Extra { Object registry = ForgeRegistries.ENTITIES; }")
    @Test fun noCtorEscape() = verify(constructor.replace(call, "null"))
    @Test fun noCtorReference() = verify(constructor + "class Leak { java.util.function.Function<EntityType<?>,Token> f=Token::new; }")
    @Test fun noCtorSupplier() = verify(constructor.replace(call, "EntityType.PIG"))
    @Test fun noDuplicateRead() = verify(input.replace("return identity.", "return this.bind(identity).identity."))
    @Test fun noSilentCommentDrop() = verify(input.replace(".getRegistryName", "./* retain */getRegistryName"))
    @Test fun noUserLocalCollision() = verify(input + "class User { Object modporter\$entityType; }")
    @Test fun noSideEffectStore() = verify(input.replace("= key;", "= java.util.Objects.requireNonNull(key);"))
}
