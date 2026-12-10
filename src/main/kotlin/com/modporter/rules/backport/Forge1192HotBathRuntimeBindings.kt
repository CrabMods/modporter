package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Migrate the verified HotBath runtime seams that produce no Java diagnostics. */
internal object Forge1192HotBathRuntimeBindings : Pass {
    override val name = "Forge 1.19.2 verified HotBath native runtime bindings"
    override val order = 53

    private data class Profile(
        val file: String, val before: String, val after: String, val changes: List<Pair<String, String>>,
    )

    // Exact old candidate evidence: Create 0.5.1.i live linkage, same-ID
    // source/flowing collision, unchanged combined packet bytes with a separate
    // server-custom snapshot, the actual bundled legacy Mixin refmap, and
    // deferral through the native LiquidBlock Supplier overload. Eager get()
    // in the original constructor crashes 43.5.0 during its BLOCK RegisterEvent
    // while the referenced hotbath:hot_water_fluid RegistryObject is absent.
    private val profiles = listOf(
        Profile("src/main/java/com/crabmod/hotbath/fluid_blocks/AbstractHotbathBlock.java",
            "f93a5b934fc6c5283e5a3b69f60d48dbdac9316e2a9ac478cd34d9e380f42863",
            "8b3aa9ac84678c395a2908d9442df901eac9776484c96f788b8533712797b3a9", listOf(
                "super(supplier.get(), properties);" to "super(supplier, properties);",
            )),
        // Keep the exact authored JSON criterion, unlock its native registration.
        Profile("src/main/java/com/crabmod/hotbath/registers/ExtraEventsRegister.java",
            "fb163aafc1e7f718aa00e80e33eaea3a74152500591f8581fa515a18fe748403",
            "3c1b03b8127696ffdacaf45bb3336e938a5629b2a93ec517eedf8670006db71e", listOf(
                """            CriteriaTriggers.register(new AdvancementTrigger("hotbath", "rose_body_fragrance"));""" + "\n" to
                    ("""            CriteriaTriggers.register(new AdvancementTrigger("hotbath", "rose_body_fragrance"));""" + "\n" +
                        """            CriteriaTriggers.register(new AdvancementTrigger("hotbath", "something_smells"));""" + "\n"),
            )),
        Profile("src/main/resources/data/hotbath/advancements/something_smells.json",
            "a86d586f148aee2f6389278e6c0cea7a6e6934432dc4ad961ce6ece1f2c86493",
            "a86d586f148aee2f6389278e6c0cea7a6e6934432dc4ad961ce6ece1f2c86493", emptyList()),
        Profile("src/main/java/com/crabmod/hotbath/HotBath.java",
            "db47744eaa5a412b9e430d25ae82d4cc5ee4b5f15367e8f7b123852ca3ab534b",
            "0db5dd037354dec3c162d596730960eb4d46f4e424f94fa1da6c613bc048b050", listOf(
                listOf(
                    "            CreateCompat::init,\n",
                    "            \"com.simibubi.create.api.effect.OpenPipeEffectHandler\",\n",
                    "            \"com.simibubi.create.content.fluids.spout.FillingBySpout\"\n",
                ).joinToString("") to listOf(
                    "            CreateCompat::init,\n",
                    "            \"com.simibubi.create.content.fluids.OpenEndedPipe\$IEffectHandler\",\n",
                    "            \"com.simibubi.create.content.fluids.spout.FillingBySpout\"\n",
                ).joinToString(""),
            )),
        Profile("src/main/java/com/crabmod/hotbath/mixin/create/OpenEndedPipeMixin.java",
            "37f025ae797dfe203370d7b7e1d13db3ab1384a59b5f056df2f09b9bc8e75aea",
            "78b7472cfc3dc2e69edd92b9f52b8c0d2ff5777937638cb86984cdf2ea1fea3b", listOf(
                listOf(
                    "import net.minecraft.resources.ResourceLocation;\n",
                    "import net.minecraft.world.level.Level;\n",
                    "import net.minecraftforge.fluids.FluidStack;\n",
                    "import org.spongepowered.asm.mixin.Mixin;\n",
                ).joinToString("") to listOf(
                    "import net.minecraft.resources.ResourceLocation;\n",
                    "import net.minecraft.world.level.Level;\n",
                    "import net.minecraft.world.level.material.Fluid;\n",
                    "import net.minecraftforge.fluids.FluidStack;\n",
                    "import org.spongepowered.asm.mixin.Mixin;\n",
                ).joinToString(""),
                listOf(
                    "import org.spongepowered.asm.mixin.injection.At;\n",
                    "import org.spongepowered.asm.mixin.injection.Inject;\n",
                    "import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;\n",
                    "\n",
                ).joinToString("") to listOf(
                    "import org.spongepowered.asm.mixin.injection.At;\n",
                    "import org.spongepowered.asm.mixin.injection.Inject;\n",
                    "import org.spongepowered.asm.mixin.injection.Redirect;\n",
                    "import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;\n",
                    "\n",
                ).joinToString(""),
                "            cir.setReturnValue(false);\n        }\n    }\n\n" to listOf(
                    "            cir.setReturnValue(false);\n",
                    "        }\n",
                    "    }\n",
                    "\n",
                    "    // Create 0.5.1.i compares the existing and incoming Fluid objects by reference at its\n",
                    "    // collision gate. Source and flowing variants are distinct objects even for one bath.\n",
                    "    // Change only the incoming operand of that comparison (not validation, collision or placement).\n",
                    "    @Redirect(method = \"provideFluidToSpace(Lnet/minecraftforge/fluids/FluidStack;Z)Z\",\n",
                    "            at = @At(value = \"INVOKE\",\n",
                    "                    target = \"Lnet/minecraftforge/fluids/FluidStack;getFluid()Lnet/minecraft/world/level/material/Fluid;\",\n",
                    "                    ordinal = 2, remap = false), remap = false, require = 1, allow = 1)\n",
                    "    private Fluid hotbath\$compareEqualCustomBathVariants(FluidStack stack) {\n",
                    "        Fluid incoming = stack.getFluid();\n",
                    "        ResourceLocation id = CustomFluidStackHelper.getFluidId(stack);\n",
                    "        Level level = getWorld();\n",
                    "        BlockPos pos = getOutputPos();\n",
                    "        if (id == null || level == null || pos == null || !level.isLoaded(pos)) {\n",
                    "            return incoming;\n",
                    "        }\n",
                    "        var existing = level.getFluidState(pos);\n",
                    "        Fluid existingType = existing.getType();\n",
                    "        if (!existing.isSource() && existingType != incoming\n",
                    "                && CustomFluidStackHelper.isDynamicCustomFluid(existingType)\n",
                    "                && id.equals(CustomFluidStackHelper.getFluidIdAt(level, pos))) {\n",
                    "            return existingType;\n",
                    "        }\n",
                    "        return incoming;\n",
                    "    }\n",
                    "\n",
                ).joinToString(""),
            )),
        Profile("src/main/java/com/crabmod/hotbath/custom_fluid/CustomFluidNetworking.java",
            "8bc057e3ccd0d55b3c9ede9b9815684e34ac9f9c0624fc84f44f2d7726031bb3",
            "c5e93a5dd034c60c0261578bdde9d28503a13824ca25b9b2d0c29be3a6047efb", listOf(
                "    public static void syncToClient(ServerPlayer player) {\n        List<String> fluidJsons = serializeAllFluids();\n        \n" to "    public static void syncToClient(ServerPlayer player) {\n        List<String> fluidJsons = serializeServerCatalog();\n        \n",
                "    public static void syncToAllClients(Iterable<ServerPlayer> players) {\n        List<String> fluidJsons = serializeAllFluids();\n        \n" to listOf(
                    "    public static void syncToAllClients(Iterable<ServerPlayer> players) {\n",
                    "        List<String> fluidJsons = serializeServerCatalog();\n",
                    "        \n",
                ).joinToString(""),
                listOf(
                    "    /**\n",
                    "     * Serializes all custom fluid definitions to JSON strings.\n",
                    "     * This is a shared method to avoid code duplication.\n",
                    "     */\n",
                    "    private static List<String> serializeAllFluids() {\n",
                ).joinToString("") to listOf(
                    "    /**\n",
                    "     * Server packet catalog for both join and reload. Keep native profiles first, just as\n",
                    "     * the pinned author sends them, while serializing custom definitions independently.\n",
                    "     */\n",
                    "    private static List<String> serializeServerCatalog() {\n",
                    "        List<String> fluidJsons = new ArrayList<>(BuiltinBathDefinitions.serverJsons());\n",
                    "        fluidJsons.addAll(serializeAllFluids());\n",
                    "        return fluidJsons;\n",
                    "    }\n",
                    "\n",
                    "    /** Serializes only the server's custom definitions, never the client cache. */\n",
                    "    private static List<String> serializeAllFluids() {\n",
                ).joinToString(""),
                "        \n        List<String> fluidJsons = new ArrayList<>(BuiltinBathDefinitions.serverJsons());\n        \n" to "        \n        List<String> fluidJsons = new ArrayList<>();\n        \n",
            )),
        Profile("src/main/resources/hotbath.create.mixins.json",
            "167385c3fda1b49fc3112b6d2a854d9b2fb81f3b2bd9c9d926cda1976c8f8c80",
            "cfc87e34da9e8b2b0f80ddab1f9a563f7247fa955d36832cebcc7f45144a8dc2", listOf(
                listOf(
                    "  \"compatibilityLevel\": \"JAVA_17\",\n",
                    "  \"refmap\": \"hotbath.create.refmap.json\",\n",
                    "  \"plugin\": \"com.crabmod.hotbath.mixin.create.CreateMixinPlugin\",\n",
                ).joinToString("") to "  \"compatibilityLevel\": \"JAVA_17\",\n  \"refmap\": \"hotbath.refmap.json\",\n  \"plugin\": \"com.crabmod.hotbath.mixin.create.CreateMixinPlugin\",\n",
            )),
    )

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun hash(text: String) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val targets = profiles.associateBy { projectDir.resolve(it.file) }
        val paths = targets.keys.filter { Files.exists(it, NOFOLLOW_LINKS) }
        if (paths.isEmpty()) return PassResult(name, emptyList())
        fun fail(reason: String) = PassResult(name, emptyList(), errors = listOf(
            "Unproved HotBath native runtime binding cohort: $reason"
        ))
        if (paths.size != profiles.size) return fail("incomplete exact author source/resource set")
        val pending = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        for (path in paths) {
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return fail(path.toString())
            var parent = path.parent
            while (parent != projectDir) {
                if (Files.isSymbolicLink(parent)) return fail(parent.toString())
                parent = parent.parent ?: return fail(path.toString())
            }
            val profile = targets.getValue(path)
            val input = Files.readString(path)
            val digest = hash(input)
            if (digest == profile.after) continue
            if (digest != profile.before) return fail(path.toString())
            var output = input
            for ((before, after) in profile.changes) {
                if (output.indexOf(before) < 0 || output.indexOf(before) != output.lastIndexOf(before)) return fail(path.toString())
                output = output.replace(before, after)
            }
            if (hash(output) != profile.after || (path.toString().endsWith(".java") && !parser.parse(output).isSuccessful)) {
                return fail(path.toString())
            }
            changes += Change(path, 1, "Restore the exact previously native-replayed binding",
                "modern original runtime seam", "verified Forge 1.19.2 runtime seam",
                Confidence.HIGH, "forge1192-hotbath-runtime-bindings")
            pending[path] = output
        }
        if (pending.isNotEmpty() && pending.size != profiles.count { it.before != it.after }) return fail("partly migrated native runtime bindings")
        if (write) pending.forEach { (path, output) -> Files.writeString(path, output) }
        return PassResult(name, changes)
    }
}
