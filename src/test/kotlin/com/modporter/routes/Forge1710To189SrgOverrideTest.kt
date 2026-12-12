package com.modporter.routes

import com.github.javaparser.JavaParser
import com.modporter.rules.legacy.LegacyApiRules
import com.modporter.rules.legacy.LegacyRenames
import com.modporter.rules.legacy.LegacySdkIndex
import com.modporter.rules.legacy.LegacyTypedEngine
import com.modporter.rules.legacy.LegacyVarShort
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1710To189SrgOverrideTest {
    @TempDir lateinit var directory: Path

    @Test fun readsOnlyAProvenInitialStackFlag() {
        val source = """
            private void ensure(ItemStack held) {
                if (held.stackTagCompound == null) held.stackTagCompound = new NBTTagCompound();
                if (!held.stackTagCompound.hasKey("sample")) held.stackTagCompound.setBoolean("sample", true);
            }
        """.trimIndent()
        fun initial(body: String) = com.modporter.rules.legacy.initialStackBoolean(
            com.github.javaparser.StaticJavaParser.parseMethodDeclaration(body),
            com.github.javaparser.ast.expr.StringLiteralExpr("sample"))
        assertEquals(true, initial(source))
        assertEquals(false, initial(source.replace("true", "false")))
        assertEquals(null, initial(source.replace("true", "dynamicValue")))
        assertEquals(null, initial(source.replace("!held", "held")))
        assertEquals(null, initial(source.replace("sample", "unrelated")))
        assertEquals(null, initial(source.replace("== null", "!= null")))
    }

    @Test fun bridgesRegistryDomainsOnlyWhenTheMapTracksItemOwners() {
        val text = """
            import net.minecraftforge.fml.common.ModContainer;
            import net.minecraftforge.fml.common.FMLCommonHandler;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            class Groups {
                void build() {
                    HashMap<String, List<Item>> groups = new HashMap<>();
                    for (Item item : (Iterable<Item>) Item.itemRegistry) {
                        String id = GameRegistry.findUniqueIdentifierFor(item).modId;
                        groups.put(id, new ArrayList<>());
                    }
                    for (Entry<String, List<Item>> pair : groups.entrySet()) {
                        ModContainer found = FMLCommonHandler.instance().findContainerFor(pair.getKey());
                    }
                }
            }
        """.trimIndent()
        val repair = com.modporter.rules.legacy.LegacyRegistryOwners::rewrite
        val fixed = repair(text)
        assertTrue("modporterRegistryOwner(pair.getKey())" in fixed)
        assertTrue("if (result != null)" in fixed)
        assertEquals(fixed, repair(fixed))
        for (unrelated in listOf(text.replace("groups.put(id,", "groups.put(other,"),
            text.replace("Item.itemRegistry", "customRegistry"),
            text.replace("pair.getKey()", "customKey"),
            text.replace("groups.put(id,", "groups.clear(); groups.put(id,"),
            text.replace("net.minecraftforge.fml.common.ModContainer", "example.ModContainer"))) {
            assertEquals(unrelated, repair(unrelated))
        }
    }

    @Test fun detectsOnlyAnOverwideUnsignedVarShortExtension() {
        val source = """
            int readVarShort() {
                int payload = readUShort();
                int extension = 0;
                if ((payload & 32768) != 0) {
                    payload &= 32767;
                    extension = this.readUShort();
                }
                return (extension & 255) << 15 | payload;
            }
        """.trimIndent()
        fun wideRead(input: String) = LegacyVarShort.wideExtension(
            JavaParser().parseMethodDeclaration(input).result.orElseThrow()
        )?.toString()
        assertEquals("this.readUShort()", wideRead(source))
        assertEquals(null, wideRead(source.replace("this.readUShort()", "readUByte()")))
        assertEquals(null, wideRead(source.replace("this.readUShort()", "other.readUShort()")))
        assertEquals(null, wideRead(source.replace("255", "65535")))
        assertEquals(null, wideRead(source.replace("32768", "16384")))
        assertEquals(null, wideRead(source.replace("<< 15", "<< 14")))
    }

    @Test fun carriesTheOverrideAndItsUsesWithoutEmittingASecondRuntimeSignature() {
        val migrated = migrate(
            """
            package example;
            import api.Container;
            import java.util.function.IntPredicate;
            @interface Mod {}
            @Mod class Root extends Container
            {
                @Override public boolean func_94530_a(int slot) { return slot > 0; }
                IntPredicate predicate() { return this::func_94530_a; }
                boolean accepts(int slot) { return func_94530_a(slot); }
            }
            class Child extends Root {
                @Override public boolean func_94530_a(int slot) { return super.func_94530_a(slot); }
                int func_94530_a(String label) { return label.length(); }
            }
            class Unrelated {
                boolean func_94530_a(int slot) { return false; }
            }
            """.trimIndent(),
            "== inherit-implements api.Container always\njava.io.Serializable"
        )
        assertTrue(migrated.errors.isEmpty(), migrated.errors.joinToString("\n"))
        val output = migrated.sources.values.single()
        assertEquals(2, Regex("public boolean canMergeSlot\\(int slot\\)").findAll(output).count())
        assertTrue("return super.canMergeSlot(slot);" in output)
        assertTrue("return canMergeSlot(slot);" in output)
        assertTrue("this::canMergeSlot" in output)
        assertTrue("int func_94530_a(String label)" in output)
        assertFalse("return func_94530_a(slot);" in output)
        assertTrue("extends Container implements java.io.Serializable" in output)
        val parsed = JavaParser().parse(output)
        assertTrue(parsed.isSuccessful)
        val unrelated = parsed.result.orElseThrow().getClassByName("Unrelated").orElseThrow()
        val unchanged = unrelated.methods.single()
        assertEquals("func_94530_a", unchanged.nameAsString)
        assertEquals("return false;", unchanged.body.orElseThrow().statements.single().toString())
    }

    @Test fun reportsAnExistingTargetSignatureInsteadOfOverwritingIt() {
        val migrated = migrate(
            """
            package example;
            import api.Container;
            @interface Mod {}
            @Mod class Root extends Container {
                @Override public boolean func_94530_a(int slot) { return slot > 0; }
                public boolean canMergeSlot(int slot) { return slot < 0; }
            }
            """.trimIndent()
        )
        assertTrue(migrated.errors.any { "a mod declaration already uses that signature" in it })
    }

    @Test fun relocatesTheOwnerOfANestedTypeWildcard() {
        val migrated = migrate(
            """
            package example;
            import api.Container.*;
            @interface Mod {}
            @Mod class Root {
                Nested member;
            }
            """.trimIndent(),
            "== type api.Container\nmoved.Box",
            "moved.Box"
        )
        assertTrue(migrated.errors.isEmpty(), migrated.errors.joinToString("\n"))
        val output = migrated.sources.values.single()
        val parsed = JavaParser().parse(output)
        assertTrue(parsed.isSuccessful)
        val imports = parsed.result.orElseThrow().imports
        assertEquals("moved.Box", imports.single().nameAsString)
        assertTrue(imports.single().isAsterisk)
        val file = Files.writeString(directory.resolve("Root.java"), output)
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(
            null, null, null, "-classpath", directory.resolve("target/sdk.jar").toString(),
            "-d", directory.toString(), file.toString()
        ))
    }

    @Test fun replacesOnlyTheSuperclassWhenAnAdapterExtendsTheTargetType() {
        val migrated = migrate(
            """
            package example;
            import api.Container;
            @interface Mod {}
            @Mod class Root extends Container {
                Root() { super(); }
                Container widen() { return this; }
            }
            """.trimIndent(),
            "== superclass api.Container\n\$C.CompatibleContainer",
            compatibleBase = "package \$C; public class CompatibleContainer extends api.Container {}"
        )
        assertTrue(migrated.errors.isEmpty(), migrated.errors.joinToString("\n"))
        val output = migrated.sources.values.single()
        assertTrue("extends example.modporterlegacy.CompatibleContainer" in output)
        assertTrue("Container widen()" in output)
        val root = Files.writeString(directory.resolve("Root.java"), output)
        val adapter = Files.writeString(directory.resolve("CompatibleContainer.java"), migrated.generated.values.single())
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(
            null, null, null, "-classpath", directory.resolve("target/sdk.jar").toString(),
            "-d", directory.toString(), root.toString(), adapter.toString()
        ))
    }

    @Test fun rewritesPrintedTypeArgumentsAndArrayComponents() {
        val migrated = migrate(
            """
            package example;
            import api.Container;
            import java.util.List;
            @interface Mod {}
            @Mod class Root {
                List<Container> elements;
                Container[] prefix;
                Container suffix[];
                Container first, second[];
            }
            """.trimIndent(),
            "== type api.Container\nmoved.Box",
            "moved.Box"
        )
        assertTrue(migrated.errors.isEmpty(), migrated.errors.joinToString("\n"))
        val output = migrated.sources.values.single()
        assertTrue("List<Box> elements" in output)
        assertTrue("Box[] prefix" in output)
        assertTrue("Box suffix[]" in output)
        assertTrue("Box first, second[]" in output)
        val root = Files.writeString(directory.resolve("Root.java"), output)
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(
            null, null, null, "-classpath", directory.resolve("target/sdk.jar").toString(),
            "-d", directory.toString(), root.toString()
        ))
    }

    @Test fun keepsTheFieldReceiverWhenTheTargetNameIsAlreadyALocal() {
        val migrated = migrate(
            """
            package example;
            import api.Container;
            @interface Mod {}
            @Mod class Root extends Container {
                int read() {
                    int value = field_12345_a;
                    return value;
                }
                class Child {
                    void write(int value) { field_12345_a = value; }
                }
            }
            """.trimIndent()
        )
        assertTrue(migrated.errors.isEmpty(), migrated.errors.joinToString("\n"))
        val output = migrated.sources.values.single()
        assertTrue("int value = this.value;" in output, output)
        assertTrue("Root.this.value = value;" in output, output)
        val root = Files.writeString(directory.resolve("Root.java"), output)
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(
            null, null, null, "-classpath", directory.resolve("target/sdk.jar").toString(),
            "-d", directory.toString(), root.toString()
        ))
    }

    @Test fun keepsUnrelatedTransformerReflectionOutOfTheGameClassLoader() {
        val result = migrate(
            """
            package example;
            import java.lang.reflect.Field;
            @interface Mod {}
            @Mod class Root {
                Object nativeRead(Class<?> type, Object receiver) throws Exception {
                    Field f = type.getDeclaredField("methods");
                    return f.get(receiver);
                }
                Object dynamic(Class<?> type, Object receiver, String key) throws Exception {
                    Field f = type.getDeclaredField(key);
                    return f.get(receiver);
                }
            }
            """.trimIndent(),
            """
            == call java.lang.Class#getDeclaredField(java.lang.String) library reflective-field=example
            example.Adapter.lookup(${'$'}r, ${'$'}0)
            == call java.lang.reflect.Field#get(java.lang.Object) library reflective-field=example
            example.Adapter.read(${'$'}r, ${'$'}0)
            """.trimIndent()
        )
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = result.sources.values.single()
        assertTrue("type.getDeclaredField(\"methods\")" in output && "return f.get(receiver);" in output, output)
        assertTrue("example.Adapter.lookup(type, key)" in output && "example.Adapter.read(f, receiver)" in output, output)
    }

    @Test fun transformsBothOperandsOfRightShiftsWithoutChangingTheirSignedness() {
        val result = migrate(
            """
            package example;
            import api.Container;
            @interface Mod {}
            @Mod class Root extends Container {
                int bits(Container other, int value) {
                    return (field_12345_a >> 4) + (other.field_12345_a >>> field_12345_a);
                }
            }
            """.trimIndent(),
            "== get api.Container#field_12345_a\n\$r.value"
        )
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = result.sources.values.single()
        assertTrue("this.value >> 4" in output && "other.value >>> this.value" in output, output)
        assertTrue("field_12345_a" !in output, output)
    }

    @Test fun preservesRawWritesOnlyForProvenPacketLocals() {
        val source = """
            import codechicken.lib.packet.PacketCustom
            def send(bytes: Array[Byte]) = {
                val stream = new PacketCustom(channel, 1).compress()
                    .writeInt(2)
                stream.writeByteArray(bytes)
                // stream.writeByteArray(bytes)
                other.writeByteArray(bytes)
            }
            def opaque(stream: Buffer) = {
                stream.writeByteArray(bytes)
            }
        """.trimIndent()
        val result = com.modporter.rules.legacy.LegacyScalaPackets.rewrite(source)
        assertEquals(source.replaceFirst("stream.writeByteArray", "stream.writeArray"), result)
        assertEquals(result, com.modporter.rules.legacy.LegacyScalaPackets.rewrite(result))
        val alternate = source.replace("codechicken.lib.packet", "local")
        assertEquals(alternate, com.modporter.rules.legacy.LegacyScalaPackets.rewrite(alternate))
    }

    @Test fun pairsCompressionWithTheActualDecoderAndLeavesOtherCodecsAlone() {
        val source = """
            import net.minecraft.network.PacketBuffer;
            import java.util.zip.Inflater;
            import java.util.zip.Deflater;
            class Wire extends PacketBuffer {
                private void encode() {
                    Deflater zip = new Deflater();
                    try {
                        readerIndex(1);
                        int size = readableBytes();
                        zip.setInput(array(),readerIndex(),size);
                        zip.finish();
                        byte[] bytes = new byte[size];
                        int count = zip.deflate(bytes);
                        if (count >= size - 5 || !zip.finished()) { return; }
                        clear();
                        writeByte(kind | 128);
                        writeVarInt(size);
                        writeByteArray(bytes);
                    } finally { zip.end(); }
                }
                private void decode() {
                    Inflater reader = new Inflater();
                    try {
                        int size = readInt();
                        byte[] data = new byte[size];
                        reader.setInput(array(),readerIndex(),readableBytes());
                        reader.inflate(data);
                        clear();
                        writeByteArray(data);
                    } finally {reader.end();}
                }
            }
        """.trimIndent()
        val rule = com.modporter.rules.legacy.LegacyCompressedFrames
        val result = rule.rewrite(source)
        assertTrue("writeInt(size)" in result && "writeBytes(bytes, 0, count)" in result,result)
        assertTrue("modporterFrame.size() != size" in result && "writeByteArray" !in result,result)
        assertEquals(result,rule.rewrite(result))
        for (other in listOf(source.replace("readInt()","readVarInt()"),
                source.replace("extends PacketBuffer","extends Wrapper"),
                source.replace("reader.inflate(data);","reader.inflate(data); trace();"))) {
            assertEquals(other,rule.rewrite(other))
        }
    }

    private fun migrate(
        text: String,
        rules: String = "",
        targetOwner: String = "api.Container",
        compatibleBase: String? = null
    ): LegacyTypedEngine.Result {
        val source = sdk("source", "func_94530_a", "api.Container")
        val target = sdk("target", "canMergeSlot", targetOwner)
        val project = Files.createDirectory(directory.resolve("project"))
        val root = Files.createDirectory(project.resolve("example"))
        val file = Files.writeString(root.resolve("Root.java"), text)
        val api = Files.createDirectory(project.resolve("api"))
        Files.copy(source.resolveSibling("Container.java"), api.resolve("Container.java"))
        val renames = LegacyRenames.load(
            "M\tapi.Container\tfunc_94530_a\t(I)\tcanMergeSlot\nF\tapi.Container\tfield_12345_a\tvalue"
        )
        return LegacyTypedEngine(
            project, listOf(file), LegacySdkIndex.of(source), LegacySdkIndex.of(target),
            emptyList(), LegacyApiRules.load(rules), renames, { compatibleBase },
            if (compatibleBase == null) emptySet() else setOf("CompatibleContainer")
        ).run()
    }

    private fun sdk(label: String, method: String, owner: String): Path {
        val root = Files.createDirectory(directory.resolve(label))
        val pkg = owner.substringBeforeLast('.')
        val simple = owner.substringAfterLast('.')
        val field = if (label == "source") "field_12345_a" else "value"
        val file = Files.writeString(
            root.resolve("$simple.java"),
            "package $pkg; public class $simple { public int $field; public static class Nested {} public boolean $method(int slot) { return true; } }"
        )
        val compiler = ToolProvider.getSystemJavaCompiler()
        assertEquals(0, compiler.run(null, null, null, "-d", root.toString(), file.toString()))
        return root.resolve("sdk.jar").also { jar ->
            JarOutputStream(Files.newOutputStream(jar)).use { output ->
                for (entry in listOf("$simple.class", "$simple\$Nested.class")) {
                    val path = pkg.replace('.', '/') + "/" + entry
                    output.putNextEntry(JarEntry(path))
                    Files.copy(root.resolve(path), output)
                    output.closeEntry()
                }
            }
        }
    }
}
