package com.modporter.rules.forge189to1122

import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class Forge189HookContractsTest {
    @Test
    fun `binds the old vanilla model constructor and preserves the supplied animation path`() {
        val root = createTempDirectory("model-wrapper")
        try {
            val source = Files.createDirectories(root.resolve("src/main/java/sample")).resolve("Wrapper.java")
            Files.createDirectories(root.resolve("src/main/resources"))
            Files.writeString(root.resolve("build.gradle"), "minecraft {\n}\n")
            val text = """
                package sample;
                import net.minecraftforge.client.model.ModelLoader;
                import java.lang.reflect.Constructor;
                class Wrapper {
                    private ModelLoader loader;
                    ModelBlock get(IModel input) {
                        for (java.lang.reflect.Field f : input.getClass().getDeclaredFields())
                            if (f.getType() == ModelBlock.class) return (ModelBlock) f.get(input);
                        return null;
                    }
                    IBakedModel prepare(ModelBlock front, ResourceLocation key) {
                        Constructor c = Class.forName("net.minecraftforge.client.model.ModelLoader${'$'}VanillaModelWrapper")
                            .getDeclaredConstructor(ModelLoader.class, ResourceLocation.class, ModelBlock.class, ModelBlockAnimation.class);
                        return (IBakedModel)c.newInstance(loader, null, front, animation);
                    }
                }
            """.trimIndent()
            Files.writeString(source, text)
            val pass = Forge189HookContracts()
            assertEquals(1, pass.analyze(root).changes.size)
            assertEquals(text, Files.readString(source))
            assertTrue(pass.apply(root).errors.isEmpty())
            val out = Files.readString(source)
            assertTrue("loader.new VanillaModelWrapper(key, front, false," in out, out)
            assertTrue("key.getResourceDomain()" in out && "armatures/" in out)
            assertTrue("((ModelLoader.VanillaModelWrapper) input).model" in out)
            assertFalse("getDeclared" in out || "java.lang.reflect" in out)
            val at = Files.readString(root.resolve("src/main/resources/META-INF/modporter_at.cfg"))
            assertTrue("ModelLoader\$VanillaModelWrapper model" in at)
            assertTrue(pass.apply(root).changes.isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `unrelated string constants do not select a hook and unresolved callbacks are reported`() {
        val root = createTempDirectory("selector-contract")
        try {
            val src = Files.createDirectories(root.resolve("src/main/java/sample"))
            val text = """
                package sample;
                import org.objectweb.asm.tree.MethodNode;
                class Tick extends Parent {
                    Tick() { super("net.minecraft.entity.player.EntityPlayer"); }
                    void selectors() { a = select("func_71036_o"); b = select("func_70998_m"); c = select("func_70062_b"); }
                }
            """.trimIndent()
            val file = src.resolve("Tick.java")
            Files.writeString(file, text.replace("EntityPlayer", "OtherType"))
            val pass = Forge189HookContracts()
            assertEquals(0, pass.apply(root).errorCount)
            Files.writeString(file, text)
            assertEquals(1, pass.apply(root).errorCount)
            assertEquals(text, Files.readString(file))
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
