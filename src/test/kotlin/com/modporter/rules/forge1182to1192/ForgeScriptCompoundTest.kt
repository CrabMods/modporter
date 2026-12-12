package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeScriptCompoundTest {
    @TempDir lateinit var root: Path
    private val source = """
        package api;
        import com.blamejared.crafttweaker.api.annotation.ZenRegister;
        import com.blamejared.crafttweaker.api.data.base.IData;
        import org.openzen.zencode.java.ZenCodeType;
        import net.minecraft.nbt.CompoundTag;
        @ZenCodeType.Name("scripts.mod.Value")
        @ZenRegister
        public class Value {
            private CompoundTag state = new CompoundTag();
            public CompoundTag current() { return this.state; }
            @ZenCodeType.Method
            public Value put(IData input) {
                this.state = (CompoundTag) input.getInternal(); // keep the borrowed object
                return this;
            }
        }
    """.trimIndent().replace("\n","\r\n")
    private val oldImport = "com.blamejared.crafttweaker.api.data.base.IData"
    private val newImport = "com.blamejared.crafttweaker.api.data.IData"

    private fun rule(): ForgeNamedResourceContracts {
        fun role(name: String): String {
            val value = System.getProperty("modporter.test." + name + "Manifest")
            assumeTrue(value != null, "Original and paired named CraftTweaker classpaths required")
            val path = Path.of(requireNotNull(value))
            val hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
            return HexFormat.of().formatHex(hash) + "\t" + path
        }
        val pair = role("namedJeiCategoryOld") + "\t" + role("namedJeiCategoryTarget")
        return ForgeNamedResourceContracts(pair, original = role("originalNamedJei"), scriptData = true)
    }
    private fun verify(input: String, allowed: Boolean = false) {
        val folder = Files.createDirectories(root.resolve("src/main/java/api"))
        val file = Files.writeString(folder.resolve("Value.java"), input)
        val entry = rule()
        val preview = entry.analyze(root)
        assertEquals(input, Files.readString(file))
        val applied = entry.apply(root)
        assertEquals(preview.changes,applied.changes)
        if (allowed) {
            assertTrue(applied.refusals.isEmpty(),applied.toString())
            assertEquals(1,applied.acceptedMatches.count { it == "forge-stock-script-compound-projection" })
            assertEquals(input.replace(oldImport,newImport),Files.readString(file))
        } else {
            assertTrue(applied.changes.isEmpty() && applied.acceptedMatches.isEmpty(),applied.toString())
            assertEquals(1,applied.refusals.size)
            assertEquals(input,Files.readString(file))
        }
    }
    @Test fun stockAliasKeepsCastAndReference() = verify(source,true)
    @Test fun finalHostWithOtherNames() = verify(source.replace("public class","public final class")
        .replace("input","node").replace("put(","accept(").replace("state","stored"),true)
    @Test fun javaCallersNeedAnIndependentAbiCheck() =
        verify(source + "\nclass User { Value call(Value v){ return v.put(null); } }")
    @Test fun capturedCallersCannotInheritADescriptorChange() =
        verify(source + "\nclass User { java.util.function.Function<com.blamejared.crafttweaker.api.data.base.IData, Value> call(Value v){ return v::put; } }")
    @Test fun inheritedExportsAreNotDirect() = verify(source + "\nclass Derived extends Value {}")
    @Test fun competingZenNamesAreNotAuthority() =
        verify(source + "\n@ZenRegister @ZenCodeType.Name(\"scripts.mod.Value\") class Shadow {}")
    @Test fun unexportedSetterIsJava() = verify(source.replace("@ZenCodeType.Method",""))
    @Test fun parameterReuseChangesTheContract() = verify(source.replace("return this;", "input.getInternal(); return this;"))
    @Test fun ambiguousOverloadRemainsUnchanged() =
        verify(source.replace("private CompoundTag", "public void put(int n){} private CompoundTag"))
    @Test fun noDefensiveCopyInAnAliasRule() =
        verify(source.replace("(CompoundTag) input.getInternal()", "((CompoundTag) input.getInternal()).copy()"))
    @Test fun noUnrelatedIDataConsumer() = verify(source.replace("private CompoundTag","private IData raw; private CompoundTag"))
    @Test fun exportedDestinationIsNotPrivate() = verify(source.replace("private CompoundTag", "public CompoundTag"))
    @Test fun noNullableDeclaration() = verify(source.replace("IData input", "@javax.annotation.Nullable IData input"))
    @Test fun explicitScriptAliasIsADifferentEntryPoint() = verify(source.replace("@ZenCodeType.Method","@ZenCodeType.Method(\"store\")"))
}
