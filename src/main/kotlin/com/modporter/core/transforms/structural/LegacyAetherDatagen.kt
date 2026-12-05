package com.modporter.core.transforms.structural

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Source-specific 1.21.1 datagen contracts of The Aether's providers and serializers. */
internal object LegacyAetherDatagen {
    private const val RULE = "legacy-aether-datagen"
    private const val MIXIN = "ModPorterLegacyAetherLootContextsMixin"

    fun migrate(project: Path, dryRun: Boolean): List<Change> {
        val root = project.resolve("src/main/java/com/aetherteam/aether")
        val config = project.resolve("src/main/resources/aether.mixins.json")
        val data = root.resolve("data/AetherData.java")
        if (!data.isRegularFile() || !config.isRegularFile()) return emptyList()
        val edits = linkedMapOf<Path, Pair<String, String>>()
        fun edit(file: Path, update: (String) -> String) {
            if (!file.isRegularFile()) return
            val before = file.readText()
            val normalized = before.replace("\r\n", "\n")
            val after = update(normalized)
            if (after != normalized) edits[file] = before to if ("\r\n" in before) after.replace("\n", "\r\n") else after
        }

        val accessor = root.resolve("mixin/mixins/common/accessor/BlockLootAccessor.java")
        val provider = root.resolve("data/providers/AetherBlockLootSubProvider.java")
        if (accessor.isRegularFile() && provider.isRegularFile() &&
            "extends NitrogenBlockLootSubProvider" in provider.readText()) {
            // Nitrogen 1.21.1-1.1.25 extends BlockLootSubProvider (JAR SHA-256
            // 00cf0e032076f1220c4a8c760a392e12aacb52e4d8e779b9aaf63cd561b40341).
            val replacements = listOf(
                Triple("HAS_SILK_TOUCH", "hasSilkTouch", "aether${'$'}hasSilkTouch"),
                Triple("HAS_SHEARS_OR_SILK_TOUCH", "hasShearsOrSilkTouch", "aether${'$'}hasShearsOrSilkTouch")
            )
            var callers = provider.readText().replace("\r\n", "\n")
            var declarations = accessor.readText().replace("\r\n", "\n")
            for ((field, method, call) in replacements) {
                val original = Regex("""@Accessor\("$field"\)\s*static LootItemCondition\.Builder ${Regex.escape(call)}\(\)\s*\{\s*throw new AssertionError\(\);\s*\}""")
                val reference = "BlockLootAccessor.$call()"
                if (original.findAll(declarations).count() != 1 || reference !in callers) continue
                val elsewhere = Files.walk(root).use { paths ->
                    paths.filter { it.isRegularFile() && it.extension == "java" && it != accessor && it != provider }
                        .anyMatch { reference in it.readText() }
                }
                require(!elsewhere) { "Aether loot tool accessor needs a provider for every call: $call" }
                declarations = original.replace(declarations, Regex.escapeReplacement(
                    "@org.spongepowered.asm.mixin.gen.Invoker(\"$method\")\n    LootItemCondition.Builder $call();"
                ))
                callers = callers.replace(reference, "((BlockLootAccessor) (Object) this).$call()")
            }
            edit(accessor) { declarations }
            edit(provider) { callers }
        }

        val registry = root.resolve("data/generators/AetherRegistrySets.java")
        if (registry.isRegularFile() && "extends DatapackBuiltinEntriesProvider" in registry.readText()) {
            val registration = "generator.addProvider(event.includeServer(), new AetherRegistrySets(packOutput, lookupProvider));"
            edit(data) { source ->
                if ("lookupProvider = $registration" in source || source.countMatches(registration) != 1) source
                else source.replace(registration, "lookupProvider = ${registration.removeSuffix(";")}.getRegistryProvider();")
            }
        }

        val registryClass = root.resolve("recipe/AetherRecipeSerializers.java")
        val recipeBuilder = root.resolve("data/providers/AetherRecipeProvider.java")
        if (registryClass.isRegularFile() && recipeBuilder.isRegularFile() &&
            "register(\"repairing\", AltarRepairRecipe.Serializer::new)" in registryClass.readText() &&
            "AetherRecipeSerializers.REPAIRING.get()" in recipeBuilder.readText()) {
            // The Forge FinishedRecipe emitted repairTime through REPAIRING. RecipeOutput instead
            // encodes the constructed recipe using its getSerializer() result.
            edit(root.resolve("recipe/recipes/item/AltarRepairRecipe.java")) {
                it.replace("return AetherRecipeSerializers.ENCHANTING.get();", "return AetherRecipeSerializers.REPAIRING.get();")
            }
        }

        val contexts = root.resolve("loot/AetherLootContexts.java")
        if (contexts.isRegularFile() && "LootContextParamSetsAccessor.callRegister(\"aether:stripping\"," in contexts.readText()) {
            val definition = Json.parseToJsonElement(config.readText()).jsonObject
            val pkg = definition.getValue("package").jsonPrimitive.content
            require(pkg.matches(Regex("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*"))) { "Invalid Aether mixin package" }
            val mixins = definition.getValue("mixins").jsonArray
            val path = project.resolve("src/main/java/${pkg.replace('.', '/')}/$MIXIN.java")
            if (JsonPrimitive(MIXIN) !in mixins) {
                require(!path.exists()) { "Aether loot context mixin conflicts with $path" }
                edits[path] = "" to contextMixin(pkg)
                edit(config) {
                    val json = Json { prettyPrint = true }
                    json.encodeToString(JsonObject.serializer(), JsonObject(definition + ("mixins" to JsonArray(mixins + JsonPrimitive(MIXIN))))) + "\n"
                }
            }
        }
        if (!dryRun) edits.forEach { (file, content) -> file.parent.createDirectories(); file.writeText(content.second) }
        return edits.map { (file, content) ->
            Change(file, 1, "Use native 1.21.1 Aether datagen contracts", content.first.take(120), content.second.take(120), Confidence.HIGH, RULE)
        }
    }

    private fun String.countMatches(fragment: String): Int = Regex(Regex.escape(fragment)).findAll(this).count()

    private fun contextMixin(pkg: String): String = """
        // SPDX-License-Identifier: Apache-2.0
        package $pkg;

        import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
        import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.At;

        @Mixin(LootContextParamSets.class)
        abstract class $MIXIN {
            @WrapOperation(method = "register(Ljava/lang/String;Ljava/util/function/Consumer;)Lnet/minecraft/world/level/storage/loot/parameters/LootContextParamSet;",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/resources/ResourceLocation;withDefaultNamespace(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;"), require = 1)
            private static ResourceLocation modporterParseStrippingId(String name, Operation<ResourceLocation> original) {
                return name.equals("aether:stripping") ? ResourceLocation.parse(name) : original.call(name);
            }
        }
    """.trimIndent() + "\n"
}
