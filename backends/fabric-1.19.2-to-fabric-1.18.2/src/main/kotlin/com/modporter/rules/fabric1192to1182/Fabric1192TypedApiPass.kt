package com.modporter.rules.fabric1192to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Type-safe JavaParser AST + paired-SDK bytecode backport pass for Yarn Fabric 1.19.2 -> Fabric 1.18.2.
 * Rewrites provably lossless 1.19.2 APIs to 1.18.2 equivalents and emits explicit categorized refusals
 * whenever a 1.19.2-only feature has no lossless 1.18.2 counterpart.
 */
internal class Fabric1192TypedApiPass(
    private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.18.2 Typed Java API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "fabric.1192.text.factory-to-ctor",
        "fabric.1192.text.empty",
        "fabric.1192.text.copy-content-only",
        "fabric.1192.random.mc-to-java",
        "fabric.1192.random.mixin-target",
        "fabric.1192.dimension.record-accessors",
        "fabric.1192.player.public-key-ctor",
        "fabric.1192.world.mixin-super-ctor",
        "fabric.1192.chat.send-message",
        "fabric.1192.chat.player-manager-broadcast",
        "fabric.1192.codec.string-identifiable",
        "fabric.1192.resource.manager-api",
        "fabric.1192.block.on-stacks-dropped",
        "fabric.1192.fapi.command-v2-to-v1",
        "fabric.1192.command.registry-access-arg",
        "fabric.1192.api.class-rename",
        "fabric.1192.api.method-rename",
        "fabric.1192.refusal.non-lossless",
    )

    companion object {
        private const val MC_RANDOM = "net.minecraft.util.math.random.Random"
        private const val JAVA_RANDOM = "java.util.Random"
        private const val MC_RANDOM_DESC = "Lnet/minecraft/util/math/random/Random;"
        private const val JAVA_RANDOM_DESC = "Ljava/util/Random;"
        private val MIXIN_TARGET_RX = Regex("""^L([A-Za-z0-9_$/]+);([A-Za-z0-9_<>]+)(\([^)]*\).*)$""")

        private const val FAPI_CMD_V2 = "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback"
        private const val FAPI_CMD_V1 = "net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback"

        private val TEXT_FACTORY_TO_CTOR = mapOf(
            "literal" to "net.minecraft.text.LiteralText",
            "translatable" to "net.minecraft.text.TranslatableText",
            "keybind" to "net.minecraft.text.KeybindText",
            "selector" to "net.minecraft.text.SelectorText",
            "score" to "net.minecraft.text.ScoreText",
        )

        private val NBT_DATA_SOURCE_TO_TEXT = mapOf(
            "net.minecraft.text.BlockNbtDataSource" to "net.minecraft.text.NbtText.BlockNbtText",
            "net.minecraft.text.EntityNbtDataSource" to "net.minecraft.text.NbtText.EntityNbtText",
            "net.minecraft.text.StorageNbtDataSource" to "net.minecraft.text.NbtText.StorageNbtText",
        )

        private val DIMENSION_RECORD_TO_GETTER = mapOf(
            "coordinateScale" to "getCoordinateScale",
            "effects" to "getEffects",
            "height" to "getHeight",
            "infiniburn" to "getInfiniburnBlocks",
            "logicalHeight" to "getLogicalHeight",
            "minY" to "getMinimumY",
            "bedWorks" to "isBedWorking",
            "natural" to "isNatural",
            "piglinSafe" to "isPiglinSafe",
            "respawnAnchorWorks" to "isRespawnAnchorWorking",
            "ultrawarm" to "isUltrawarm",
        )

        private val COMMAND_REGISTRY_ACCESS_FACTORIES = mapOf(
            "net.minecraft.command.argument.BlockStateArgumentType" to "blockState",
            "net.minecraft.command.argument.BlockPredicateArgumentType" to "blockPredicate",
            "net.minecraft.command.argument.ItemStackArgumentType" to "itemStack",
            "net.minecraft.command.argument.ItemPredicateArgumentType" to "itemPredicate",
        )

        private data class MethodRenameSpec(
            val ownerFqn: String,
            val oldName: String,
            val arity: Int,
            val newName: String,
            val isStatic: Boolean = false,
        )

        private val METHOD_RENAMES = listOf(
            MethodRenameSpec("net.minecraft.entity.Entity", "canHit", 0, "collides"),
            MethodRenameSpec("net.minecraft.entity.Entity", "getHandItems", 0, "getItemsHand"),
            MethodRenameSpec("net.minecraft.entity.Entity", "hasPassenger", 1, "hasPassengerType"),
            MethodRenameSpec("net.minecraft.entity.Entity", "getDefaultPortalCooldown", 0, "getDefaultNetherPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.Entity", "hasPortalCooldown", 0, "hasNetherPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.Entity", "resetPortalCooldown", 0, "resetNetherPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.Entity", "tickPortal", 0, "tickNetherPortal"),
            MethodRenameSpec("net.minecraft.entity.Entity", "tickPortalCooldown", 0, "tickNetherPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.LivingEntity", "modifyAppliedDamage", 2, "applyEnchantmentsToDamage"),
            MethodRenameSpec("net.minecraft.server.world.ServerWorld", "getStructureTemplateManager", 0, "getStructureManager"),
            MethodRenameSpec("net.minecraft.server.network.ServerPlayerEntity", "sendChunkPacket", 2, "sendInitialChunkPackets"),
            MethodRenameSpec("net.minecraft.server.command.CommandManager", "executeWithPrefix", 2, "execute"),
            MethodRenameSpec("net.minecraft.command.argument.ItemPredicateArgumentType", "getItemStackPredicate", 2, "getItemPredicate", isStatic = true),
            MethodRenameSpec("net.minecraft.tag.TagKey", "codec", 1, "identifierCodec", isStatic = true),
            MethodRenameSpec("net.minecraft.tag.TagKey", "unprefixedCodec", 1, "stringCodec", isStatic = true),
        )

        /** 1.19.2-only Minecraft & Fabric API types with no lossless 1.18.2 counterpart. */
        private val NON_LOSSLESS_1192_ONLY_TYPES = mapOf(
            "net.minecraft.entity.mob.WardenEntity" to "WardenEntity was introduced in 1.19 (Wild Update) and does not exist in 1.18.2.",
            "net.minecraft.entity.passive.AllayEntity" to "AllayEntity was introduced in 1.19 (Wild Update) and does not exist in 1.18.2.",
            "net.minecraft.entity.passive.FrogEntity" to "FrogEntity was introduced in 1.19 (Wild Update) and does not exist in 1.18.2.",
            "net.minecraft.entity.passive.TadpoleEntity" to "TadpoleEntity was introduced in 1.19 (Wild Update) and does not exist in 1.18.2.",
            "net.minecraft.block.SculkShriekerBlock" to "SculkShriekerBlock was introduced in 1.19 and does not exist in 1.18.2.",
            "net.minecraft.block.SculkCatalystBlock" to "SculkCatalystBlock was introduced in 1.19 and does not exist in 1.18.2.",
            "net.minecraft.block.entity.SculkSpreadManager" to "SculkSpreadManager was introduced in 1.19 and does not exist in 1.18.2.",
            "net.minecraft.item.GoatHornItem" to "GoatHornItem was introduced in 1.19 and does not exist in 1.18.2.",
            "net.minecraft.network.message.SignedMessage" to "1.19.2 cryptographic signed chat (SignedMessage) does not exist in 1.18.2.",
            "net.minecraft.network.encryption.PlayerPublicKey" to "1.19.2 PlayerPublicKey cryptographic signing does not exist in 1.18.2.",
            "net.minecraft.network.message.MessageSignatureData" to "1.19.2 MessageSignatureData does not exist in 1.18.2.",
            "net.minecraft.network.message.MessageMetadata" to "1.19.2 MessageMetadata does not exist in 1.18.2.",
            "net.minecraft.client.option.SimpleOption" to "1.19.2 SimpleOption codec/widget API has no drop-in 1.18.2 Option equivalent.",
            "net.minecraft.world.gen.structure.Structure" to "1.19.2 Structure codec hierarchy does not map losslessly to 1.18.2 StructureFeature.",
            "net.minecraft.world.gen.structure.StructureType" to "1.19.2 StructureType does not map losslessly to 1.18.2 StructureFeature.",
            "net.minecraft.structure.StructureSet" to "1.19.2 StructureSet API changed incompatibly from 1.18.2.",
            "net.fabricmc.fabric.api.loot.v2.LootTableEvents" to "Fabric LootTableEvents v2 does not exist in Fabric API 1.18.2; migrate manually to LootTableLoadingCallback v1.",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.18.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode != Fabric1192ProjectLayout.MappingMode.YARN) {
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        val sourceSolver = sdk.createSourceSolver(info)
        val hasSymbolSolver = sourceSolver != null
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val res = parser.parse(file)
            if (!res.isSuccessful || res.result.isEmpty) {
                val msg = res.problems.joinToString("; ") { it.message }
                refusals.add(RuleRefusal("fabric.1192.refusal.non-lossless", file, 1, "Failed to parse Java source: $msg"))
                continue
            }
            parsed[file] = res.result.get()
        }
        val allTypes = Fabric1192AstResolver.collectProjectTypes(parsed)
        val sdkIdx = sdk.sourceIndex
        val targetIdx = sdk.targetIndex

        val activeClassRenames: Map<String, String> = Fabric1192Mappings.classRenames.filter { (_, target) ->
            targetIdx == null || targetIdx.hasClass(target) || target.startsWith("net.fabricmc.")
        }

        for ((file, cu) in parsed) {
            var modified = false
            val resolver = Fabric1192AstResolver(
                cu = cu,
                allTypes = allTypes,
                typeSolver = sourceSolver,
                symbolSolverActive = hasSymbolSolver,
            )

            fun mark(ruleId: String, line: Int, desc: String, before: String, after: String) {
                modified = true
                accepted.add(ruleId)
                changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
            }

            val emittedRefusalKeys = hashSetOf<String>()
            fun addUniqueRefusal(ruleId: String, line: Int, reason: String) {
                if (emittedRefusalKeys.add("$ruleId:$line:$reason")) {
                    refusals.add(RuleRefusal(ruleId, file, line.coerceAtLeast(1), reason))
                }
            }

            fun typeScopeExpr(anchor: Node, targetFqn: String, wasQualified: Boolean): Expression {
                val simple = targetFqn.substringAfterLast('.')
                val pkg = targetFqn.substringBeforeLast('.')
                val hasImport = cu.imports.any { !it.isStatic && (it.nameAsString == targetFqn || (it.isAsterisk && it.nameAsString == pkg)) }
                val canShorten = !wasQualified && resolver.isSimpleNameSafeAt(anchor, simple, targetFqn, willImportTarget = true, allowVarCollision = false)
                return if (canShorten) {
                    if (!hasImport) ensureImport(cu, targetFqn)
                    NameExpr(simple)
                } else {
                    resolver.buildQualifiedExpr(targetFqn)
                }
            }

            fun classTypeNode(anchor: Node, targetFqn: String, wasQualified: Boolean): ClassOrInterfaceType {
                val simple = targetFqn.substringAfterLast('.')
                val canShorten = !wasQualified && resolver.isSimpleNameSafeAt(anchor, simple, targetFqn, willImportTarget = true, allowVarCollision = true)
                return if (canShorten) {
                    ensureImport(cu, targetFqn)
                    ClassOrInterfaceType(null, simple)
                } else {
                    resolver.buildQualifiedType(targetFqn)
                }
            }

            // -----------------------------------------------------------------
            // 1. Fail-closed refusals for 1.19.2-only types & custom TextContent implementations
            // -----------------------------------------------------------------
            for (imp in cu.imports) {
                if (imp.isStatic || imp.isAsterisk) continue
                NON_LOSSLESS_1192_ONLY_TYPES[imp.nameAsString]?.let { msg ->
                    addUniqueRefusal("fabric.1192.refusal.non-lossless", imp.begin.map { it.line }.orElse(1), "[NON_LOSSLESS_FEATURE] ${imp.nameAsString}: $msg")
                }
            }
            for (cit in cu.findAll(ClassOrInterfaceType::class.java)) {
                val p = cit.parentNode.orElse(null)
                if (p is ClassOrInterfaceType && p.scope.orElse(null) === cit) continue
                val fqn = resolver.resolveTypeFqn(cit)?.replace('$', '.') ?: continue
                NON_LOSSLESS_1192_ONLY_TYPES[fqn]?.let { msg ->
                    addUniqueRefusal("fabric.1192.refusal.non-lossless", cit.begin.map { it.line }.orElse(1), "[NON_LOSSLESS_FEATURE] $fqn: $msg")
                }
            }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                for (impl in cls.implementedTypes) {
                    val fqn = resolver.resolveTypeFqn(impl)?.replace('$', '.') ?: continue
                    if (fqn == "net.minecraft.text.TextContent") {
                        addUniqueRefusal(
                            "fabric.1192.refusal.non-lossless",
                            impl.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Custom TextContent implementation '${cls.nameAsString}' has no 1.18.2 TextContent interface equivalent."
                        )
                    }
                }
            }

            // -----------------------------------------------------------------
            // 2. Text 1.19.2 static factories -> 1.18.2 constructors (Text.literal/translatable/empty/keybind/selector/score/nbt)
            // -----------------------------------------------------------------
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val sc = mc.scope.orElse(null) ?: continue
                val line = mc.begin.map { it.line }.orElse(1)
                val staticScope = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.')
                if (staticScope == "net.minecraft.text.Text") {
                    if (mc.nameAsString == "empty" && mc.arguments.isEmpty()) {
                        val before = mc.toString()
                        val litType = classTypeNode(mc, "net.minecraft.text.LiteralText", sc is FieldAccessExpr)
                        val ctor = ObjectCreationExpr(null, litType, NodeList(StringLiteralExpr("")))
                        mc.replace(ctor)
                        mark("fabric.1192.text.empty", line, "Backport Text.empty() to fresh mutable new LiteralText(\"\")", before, ctor.toString())
                        continue
                    }
                    val ctorFqn = TEXT_FACTORY_TO_CTOR[mc.nameAsString]
                    if (ctorFqn != null) {
                        val before = mc.toString()
                        val ctorType = classTypeNode(mc, ctorFqn, sc is FieldAccessExpr)
                        val ctor = ObjectCreationExpr(null, ctorType, NodeList(mc.arguments.map { it.clone() }))
                        mc.replace(ctor)
                        mark("fabric.1192.text.factory-to-ctor", line, "Backport Text.${mc.nameAsString}(...) to new ${ctorFqn.substringAfterLast('.')}(...)", before, ctor.toString())
                        continue
                    }
                    if (mc.nameAsString == "nbt" && mc.arguments.size == 4) {
                        val dsArg = mc.arguments[3] as? ObjectCreationExpr
                        val dsFqn = dsArg?.let { resolver.resolveTypeFqn(it.type)?.replace('$', '.') }
                        val targetNbtFqn = dsFqn?.let { NBT_DATA_SOURCE_TO_TEXT[it] }
                        if (targetNbtFqn != null && dsArg.arguments.size == 1 && dsArg.anonymousClassBody.isEmpty) {
                            val before = mc.toString()
                            val nbtScope = classTypeNode(mc, "net.minecraft.text.NbtText", false)
                            val subType = ClassOrInterfaceType(nbtScope, targetNbtFqn.substringAfterLast('.'))
                            val ctor = ObjectCreationExpr(
                                null,
                                subType,
                                NodeList(
                                    mc.arguments[0].clone(),
                                    mc.arguments[1].clone(),
                                    dsArg.arguments[0].clone(),
                                    mc.arguments[2].clone(),
                                )
                            )
                            mc.replace(ctor)
                            mark("fabric.1192.text.factory-to-ctor", line, "Backport Text.nbt(...) to new NbtText.${targetNbtFqn.substringAfterLast('.')}(...)", before, ctor.toString())
                            // Clean up unused 1.19.2 NbtDataSource import if no longer referenced
                            if (dsFqn != null && cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == dsFqn.substringAfterLast('.') }) {
                                cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == dsFqn }
                                    .toList().forEach { it.remove() }
                            }
                        } else {
                            addUniqueRefusal("fabric.1192.text.factory-to-ctor", line, "[NON_LOSSLESS_FEATURE] Text.nbt(...) with non-literal NbtDataSource '$mc' cannot be statically mapped to a 1.18.2 NbtText subclass.")
                        }
                        continue
                    }
                }
                // Text#copyContentOnly() -> Text#shallowCopy()
                if (mc.nameAsString == "copyContentOnly" && mc.arguments.isEmpty()) {
                    val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    if (resolver.isSubtypeOf(scType, "net.minecraft.text.Text", sdkIdx)) {
                        val before = mc.toString()
                        mc.setName("shallowCopy")
                        mark("fabric.1192.text.copy-content-only", line, "Backport Text#copyContentOnly() to Text#shallowCopy()", before, mc.toString())
                    }
                }
            }

            // -----------------------------------------------------------------
            // 3. net.minecraft.util.math.random.Random -> java.util.Random (factories, imports, types, Mixin @At)
            // -----------------------------------------------------------------
            if (targetIdx != null) {
                for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
                    val annName = ann.nameAsString
                    if (annName != "At" && annName != "org.spongepowered.asm.mixin.injection.At") continue
                    for (pair in ann.pairs) {
                        if (pair.nameAsString != "target") continue
                        val strLit = pair.value as? StringLiteralExpr ?: continue
                        val raw = strLit.value
                        if (MC_RANDOM_DESC !in raw) continue
                        val m = MIXIN_TARGET_RX.matchEntire(raw) ?: continue
                        val ownerBin = m.groupValues[1].replace('/', '.')
                        val methodName = m.groupValues[2]
                        val desc = m.groupValues[3]
                        if (targetIdx.hasMethod(ownerBin, methodName, desc)) continue
                        val newDesc = desc.replace(MC_RANDOM_DESC, JAVA_RANDOM_DESC)
                        if (!targetIdx.hasMethod(ownerBin, methodName, newDesc)) continue
                        val updated = "L${m.groupValues[1]};$methodName$newDesc"
                        strLit.setString(updated)
                        mark("fabric.1192.random.mixin-target", strLit.begin.map { it.line }.orElse(1), "Backport Mixin @At target descriptor MC Random -> java.util.Random", raw, updated)
                    }
                }
            }

            val hadMcRandomImport = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == MC_RANDOM }
            val hadJavaRandomImport = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == JAVA_RANDOM }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val sc = mc.scope.orElse(null) ?: continue
                if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != MC_RANDOM) continue
                val line = mc.begin.map { it.line }.orElse(1)
                when {
                    mc.nameAsString in setOf("create", "createLocal", "createThreadSafe") && mc.arguments.size <= 1 -> {
                        val before = mc.toString()
                        val randType = if (hadMcRandomImport || hadJavaRandomImport) {
                            ClassOrInterfaceType(null, "Random")
                        } else {
                            resolver.buildQualifiedType(JAVA_RANDOM)
                        }
                        val ctor = ObjectCreationExpr(null, randType, NodeList(mc.arguments.map { it.clone() }))
                        mc.replace(ctor)
                        mark("fabric.1192.random.mc-to-java", line, "Backport $MC_RANDOM.${mc.nameAsString}(...) to new java.util.Random(...)", before, ctor.toString())
                    }
                    else -> {
                        addUniqueRefusal("fabric.1192.random.mc-to-java", line, "[NON_LOSSLESS_FEATURE] Unsupported 1.19.2 $MC_RANDOM static factory '$mc' has no 1.18.2 java.util.Random equivalent.")
                    }
                }
            }
            if (hadMcRandomImport) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == MC_RANDOM) {
                        val line = imp.begin.map { it.line }.orElse(1)
                        if (hadJavaRandomImport) {
                            imp.remove()
                        } else {
                            imp.setName(JAVA_RANDOM)
                        }
                        mark("fabric.1192.random.mc-to-java", line, "Backport import $MC_RANDOM -> $JAVA_RANDOM", MC_RANDOM, JAVA_RANDOM)
                    }
                }
            }
            // Explicitly qualified net.minecraft.util.math.random.Random type references -> java.util.Random
            for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (cit.scope.isEmpty) continue
                val fqn = resolver.resolveTypeFqn(cit)?.replace('$', '.') ?: continue
                if (fqn != MC_RANDOM) continue
                val replacement = resolver.buildQualifiedType(JAVA_RANDOM)
                cit.typeArguments.ifPresent { replacement.setTypeArguments(it) }
                cit.replace(replacement)
                mark("fabric.1192.random.mc-to-java", cit.begin.map { it.line }.orElse(1), "Backport qualified type $MC_RANDOM -> $JAVA_RANDOM", MC_RANDOM, JAVA_RANDOM)
            }

            // -----------------------------------------------------------------
            // 4. PlayerEntity/World constructors (drop trailing null PlayerPublicKey; Mixin World 8->7 super)
            // -----------------------------------------------------------------
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val directSupers = cls.extendedTypes.mapNotNull { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                val playerExpectedArity = when {
                    "net.minecraft.entity.player.PlayerEntity" in directSupers -> 5
                    "net.minecraft.client.network.AbstractClientPlayerEntity" in directSupers -> 3
                    "net.minecraft.server.network.ServerPlayerEntity" in directSupers -> 4
                    else -> null
                }
                if (playerExpectedArity != null) {
                    for (ctor in cls.constructors) {
                        val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                        if (superCall.isThis || superCall.arguments.size != playerExpectedArity) continue
                        val lastArg = superCall.arguments.last()
                        val line = superCall.begin.map { it.line }.orElse(1)
                        if (lastArg is NullLiteralExpr) {
                            val before = superCall.toString()
                            superCall.arguments.removeLast()
                            mark("fabric.1192.player.public-key-ctor", line, "Drop trailing null PlayerPublicKey argument from super constructor", before, superCall.toString())
                        } else {
                            addUniqueRefusal("fabric.1192.player.public-key-ctor", line, "[NON_LOSSLESS_FEATURE] Non-null PlayerPublicKey argument '$lastArg' cannot be backported to 1.18.2.")
                        }
                    }
                }
                if ("net.minecraft.world.World" in directSupers) {
                    val isMixin = cls.annotations.any { ann ->
                        resolver.resolveUnqualifiedType(ann.nameAsString, ann)?.replace('$', '.') == "org.spongepowered.asm.mixin.Mixin" ||
                            ann.nameAsString == "Mixin" || ann.nameAsString == "org.spongepowered.asm.mixin.Mixin"
                    }
                    for (ctor in cls.constructors) {
                        val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                        if (superCall.isThis || superCall.arguments.size != 8) continue
                        val line = superCall.begin.map { it.line }.orElse(1)
                        val arg8 = superCall.arguments[7]
                        if (isMixin && ctor.parameters.size == 8 && arg8 is NameExpr && arg8.nameAsString == ctor.parameters[7].nameAsString) {
                            val before = superCall.toString()
                            ctor.parameters.removeAt(7)
                            superCall.arguments.removeAt(7)
                            mark("fabric.1192.world.mixin-super-ctor", line, "Drop trailing maxChainedNeighborUpdates parameter from @Mixin World constructor for 1.18.2", before, superCall.toString())
                        } else if (!isMixin) {
                            addUniqueRefusal("fabric.1192.world.mixin-super-ctor", line, "[NON_LOSSLESS_FEATURE] Custom non-Mixin World subclass '${cls.nameAsString}' passes 8th arg maxChainedNeighborUpdates absent in 1.18.2.")
                        }
                    }
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                val expectedArity = when (fqn) {
                    "net.minecraft.server.network.ServerPlayerEntity" -> 4
                    "net.minecraft.client.network.AbstractClientPlayerEntity" -> 3
                    "net.minecraft.entity.player.PlayerEntity" -> 5
                    else -> null
                } ?: continue
                if (oce.arguments.size == expectedArity) {
                    val lastArg = oce.arguments.last()
                    val line = oce.begin.map { it.line }.orElse(1)
                    if (lastArg is NullLiteralExpr) {
                        val before = oce.toString()
                        oce.arguments.removeLast()
                        mark("fabric.1192.player.public-key-ctor", line, "Drop trailing null PlayerPublicKey from $fqn constructor", before, oce.toString())
                    } else {
                        addUniqueRefusal("fabric.1192.player.public-key-ctor", line, "[NON_LOSSLESS_FEATURE] Non-null PlayerPublicKey '$lastArg' in $fqn constructor has no 1.18.2 equivalent.")
                    }
                }
            }

            // -----------------------------------------------------------------
            // 5. Fabric Command API v2 -> v1 + CommandRegistryAccess argument backport
            // -----------------------------------------------------------------
            var hasCmdV2 = false
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "register" || mc.arguments.size != 1) continue
                val fa = mc.scope.orElse(null) as? FieldAccessExpr ?: continue
                if (fa.nameAsString != "EVENT") continue
                if (resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') != FAPI_CMD_V2) continue
                hasCmdV2 = true
                val line = mc.begin.map { it.line }.orElse(1)
                val arg0 = mc.arguments[0]
                if (arg0 is LambdaExpr && arg0.parameters.size == 3) {
                    val accessParam = arg0.parameters[1].nameAsString
                    val envParam = arg0.parameters[2].nameAsString
                    // Backport 1-arg BlockStateArgumentType.blockState(accessParam) etc. inside lambda first
                    for (innerMc in arg0.body.findAll(MethodCallExpr::class.java).toList()) {
                        if (innerMc.arguments.size != 1) continue
                        val isc = innerMc.scope.orElse(null) ?: continue
                        val owner = resolver.resolveStaticTypeExpr(isc)?.replace('$', '.') ?: continue
                        if (COMMAND_REGISTRY_ACCESS_FACTORIES[owner] != innerMc.nameAsString) continue
                        val a0 = innerMc.arguments[0]
                        if (a0 is NameExpr && a0.nameAsString == accessParam) {
                            val beforeArg = innerMc.toString()
                            innerMc.setArguments(NodeList())
                            mark("fabric.1192.command.registry-access-arg", innerMc.begin.map { it.line }.orElse(1), "Drop CommandRegistryAccess argument in ${innerMc.nameAsString}() for 1.18.2", beforeArg, innerMc.toString())
                        }
                    }
                    // Check if registryAccess is still referenced in body
                    val accessStillUsed = arg0.body.findAll(NameExpr::class.java).any { it.nameAsString == accessParam }
                    if (accessStillUsed) {
                        addUniqueRefusal("fabric.1192.fapi.command-v2-to-v1", line, "[NON_LOSSLESS_FEATURE] CommandRegistrationCallback v2 lambda uses CommandRegistryAccess '$accessParam' which has no 1.18.2 equivalent.")
                        continue
                    }
                    // Check environment usages: only `envParam.dedicated` is losslessly equivalent to v1 `boolean dedicated`
                    val envRefs = arg0.body.findAll(NameExpr::class.java).filter { it.nameAsString == envParam }
                    val unsupportedEnv = envRefs.any { nr ->
                        val p = nr.parentNode.orElse(null) as? FieldAccessExpr
                        p == null || p.scope !== nr || p.nameAsString != "dedicated"
                    }
                    if (unsupportedEnv) {
                        addUniqueRefusal("fabric.1192.fapi.command-v2-to-v1", line, "[NON_LOSSLESS_FEATURE] CommandRegistrationCallback v2 RegistrationEnvironment '$envParam' uses non-dedicated field/method unavailable in v1.")
                        continue
                    }
                    val before = arg0.toString()
                    val dedName = "dedicated"
                    for (nr in envRefs) {
                        val p = nr.parentNode.orElse(null) as? FieldAccessExpr ?: continue
                        p.replace(NameExpr(dedName))
                    }
                    val p0 = arg0.parameters[0].clone()
                    val dedParam = if (p0.type is UnknownType) {
                        Parameter(UnknownType(), dedName)
                    } else {
                        Parameter(PrimitiveType.booleanType(), dedName)
                    }
                    val newParams = NodeList(p0, dedParam)
                    arg0.setParameters(newParams)
                    if (fa.scope is FieldAccessExpr) {
                        fa.setScope(typeScopeExpr(fa, FAPI_CMD_V1, true))
                    }
                    mark("fabric.1192.fapi.command-v2-to-v1", line, "Backport Fabric CommandRegistrationCallback v2 lambda to v1 (dispatcher, dedicated)", before, arg0.toString())
                } else {
                    addUniqueRefusal("fabric.1192.fapi.command-v2-to-v1", line, "[NON_LOSSLESS_FEATURE] Non-lambda CommandRegistrationCallback v2 registration '$arg0' requires manual v1 adaptation.")
                }
            }
            if (hasCmdV2 && refusals.none { it.file == file && it.ruleId == "fabric.1192.fapi.command-v2-to-v1" }) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == FAPI_CMD_V2) {
                        imp.setName(FAPI_CMD_V1)
                        mark("fabric.1192.fapi.command-v2-to-v1", imp.begin.map { it.line }.orElse(1), "Backport import CommandRegistrationCallback v2 -> v1", FAPI_CMD_V2, FAPI_CMD_V1)
                    }
                }
                // Remove unused CommandRegistryAccess import if no longer referenced
                val stillUsesCra = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "CommandRegistryAccess" }
                if (!stillUsesCra) {
                    cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.command.CommandRegistryAccess" }
                        .toList().forEach { it.remove() }
                }
            }

            // -----------------------------------------------------------------
            // 6. Method calls: DimensionType, Chat, ResourceManager, StringIdentifiable, Method Renames
            // -----------------------------------------------------------------
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val line = mc.begin.map { it.line }.orElse(1)
                val sc = mc.scope.orElse(null)
                val scType = sc?.let { resolver.resolveExprType(it, sdkIdx)?.replace('$', '.') }
                    ?: mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                        resolver.collectHierarchyFqns(cls, sdkIdx).firstOrNull { it.startsWith("net.minecraft.") }
                    }

                // DimensionType record accessors -> 1.18.2 getters
                if (scType == "net.minecraft.world.dimension.DimensionType" && mc.arguments.isEmpty()) {
                    if (mc.nameAsString in setOf("monsterSpawnLightTest", "monsterSpawnBlockLightLimit")) {
                        addUniqueRefusal("fabric.1192.dimension.record-accessors", line, "[NON_LOSSLESS_FEATURE] DimensionType#${mc.nameAsString}() was added in 1.19 and does not exist in 1.18.2.")
                        continue
                    }
                    val getter = DIMENSION_RECORD_TO_GETTER[mc.nameAsString]
                    if (getter != null) {
                        val before = mc.toString()
                        mc.setName(getter)
                        mark("fabric.1192.dimension.record-accessors", line, "Backport DimensionType#${mc.nameAsString}() to $getter()", before, mc.toString())
                        continue
                    }
                }

                // Entity#sendMessage(Text) -> Entity#sendSystemMessage(Text, Util.NIL_UUID)
                if (mc.nameAsString == "sendMessage" && mc.arguments.size == 1 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.entity.Entity", sdkIdx)
                ) {
                    val before = mc.toString()
                    val utilScope = typeScopeExpr(mc, "net.minecraft.util.Util", false)
                    mc.setName("sendSystemMessage")
                    mc.addArgument(FieldAccessExpr(utilScope, "NIL_UUID"))
                    mark("fabric.1192.chat.send-message", line, "Backport Entity#sendMessage(Text) to sendSystemMessage(Text, Util.NIL_UUID)", before, mc.toString())
                    continue
                }

                // ServerPlayerEntity#sendMessage(Text, boolean overlay) -> sendMessage(Text, MessageType, Util.NIL_UUID)
                if (mc.nameAsString == "sendMessage" && mc.arguments.size == 2 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.server.network.ServerPlayerEntity", sdkIdx)
                ) {
                    val boolArg = mc.arguments[1] as? BooleanLiteralExpr
                    if (boolArg == null) {
                        addUniqueRefusal("fabric.1192.chat.send-message", line, "[NON_LOSSLESS_FEATURE] ServerPlayerEntity#sendMessage(Text, boolean) with dynamic boolean '${mc.arguments[1]}' requires explicit MessageType mapping.")
                    } else {
                        val before = mc.toString()
                        val msgTypeConst = if (boolArg.value) "GAME_INFO" else "SYSTEM"
                        val mtScope = typeScopeExpr(mc, "net.minecraft.network.MessageType", false)
                        val utilScope = typeScopeExpr(mc, "net.minecraft.util.Util", false)
                        mc.setArguments(NodeList(mc.arguments[0].clone(), FieldAccessExpr(mtScope, msgTypeConst), FieldAccessExpr(utilScope, "NIL_UUID")))
                        mark("fabric.1192.chat.send-message", line, "Backport ServerPlayerEntity#sendMessage(Text, ${boolArg.value}) to sendMessage(Text, MessageType.$msgTypeConst, Util.NIL_UUID)", before, mc.toString())
                    }
                    continue
                }

                // PlayerManager#broadcast(Text, boolean overlay) -> broadcast(Text, MessageType, Util.NIL_UUID)
                if (mc.nameAsString == "broadcast" && (mc.arguments.size == 2 || mc.arguments.size == 3) &&
                    resolver.isSubtypeOf(scType, "net.minecraft.server.PlayerManager", sdkIdx)
                ) {
                    val boolArg = mc.arguments.last() as? BooleanLiteralExpr
                    if (boolArg == null) {
                        addUniqueRefusal("fabric.1192.chat.player-manager-broadcast", line, "[NON_LOSSLESS_FEATURE] PlayerManager#broadcast with dynamic overlay boolean '${mc.arguments.last()}' requires explicit MessageType mapping.")
                    } else {
                        val before = mc.toString()
                        val msgTypeConst = if (boolArg.value) "GAME_INFO" else "SYSTEM"
                        val mtScope = typeScopeExpr(mc, "net.minecraft.network.MessageType", false)
                        val utilScope = typeScopeExpr(mc, "net.minecraft.util.Util", false)
                        val newArgs = NodeList<Expression>()
                        for (i in 0 until mc.arguments.size - 1) newArgs.add(mc.arguments[i].clone())
                        newArgs.add(FieldAccessExpr(mtScope, msgTypeConst))
                        newArgs.add(FieldAccessExpr(utilScope, "NIL_UUID"))
                        mc.setArguments(newArgs)
                        mark("fabric.1192.chat.player-manager-broadcast", line, "Backport PlayerManager#broadcast(..., ${boolArg.value}) to broadcast(..., MessageType.$msgTypeConst, Util.NIL_UUID)", before, mc.toString())
                    }
                    continue
                }

                // ResourceFactory/ResourceManager#getResourceOrThrow(id) -> getResource(id)
                if (mc.nameAsString == "getResourceOrThrow" && mc.arguments.size == 1 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.resource.ResourceFactory", sdkIdx)
                ) {
                    val before = mc.toString()
                    mc.setName("getResource")
                    mark("fabric.1192.resource.manager-api", line, "Backport ResourceFactory#getResourceOrThrow(id) to getResource(id)", before, mc.toString())
                    continue
                }

                // StringIdentifiable.createCodec(Enum::values) -> 2-arg createCodec(Enum::values, name -> Arrays.stream(Enum.values())...)
                if (mc.nameAsString == "createCodec" && mc.arguments.size == 1 && sc != null &&
                    resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == "net.minecraft.util.StringIdentifiable"
                ) {
                    val mref = mc.arguments[0] as? MethodReferenceExpr
                    if (mref != null && mref.identifier == "values" && mref.scope is TypeExpr) {
                        val enumExpr = mref.scope.toString()
                        val before = mc.toString()
                        val lookup = StaticJavaParser.parseExpression<Expression>(
                            "name -> java.util.Arrays.stream($enumExpr.values()).filter(v -> v.asString().equals(name)).findFirst().orElse(null)"
                        )
                        mc.addArgument(lookup)
                        mark("fabric.1192.codec.string-identifiable", line, "Backport 1-arg StringIdentifiable.createCodec($enumExpr::values) to 1.18.2 2-arg createCodec", before, mc.toString())
                    } else {
                        addUniqueRefusal("fabric.1192.codec.string-identifiable", line, "[NON_LOSSLESS_FEATURE] 1-arg StringIdentifiable.createCodec(${mc.arguments[0]}) without Enum::values requires explicit 1.18.2 lookup function.")
                    }
                    continue
                }

                // Exact 1-to-1 inverse method renames
                for (spec in METHOD_RENAMES) {
                    if (mc.nameAsString != spec.oldName || mc.arguments.size != spec.arity) continue
                    val matched = if (spec.isStatic) {
                        sc != null && resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == spec.ownerFqn
                    } else {
                        resolver.isSubtypeOf(scType, spec.ownerFqn, sdkIdx)
                    }
                    if (matched) {
                        val before = mc.toString()
                        mc.setName(spec.newName)
                        mark("fabric.1192.api.method-rename", line, "Backport ${spec.ownerFqn.substringAfterLast('.')}#${spec.oldName} to ${spec.newName}", before, mc.toString())
                        break
                    }
                }
            }

            // -----------------------------------------------------------------
            // 7. Override backport: AbstractBlock#onStacksDropped 5-arg -> 4-arg
            // -----------------------------------------------------------------
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val parents = resolver.collectHierarchyFqns(cls, sdkIdx)
                if ("net.minecraft.block.AbstractBlock" in parents || "net.minecraft.block.Block" in parents) {
                    for (md in cls.methods) {
                        if (md.nameAsString == "onStacksDropped" && md.parameters.size == 5) {
                            val dropExpName = md.parameters[4].nameAsString
                            val body = md.body.orElse(null)
                            val line = md.begin.map { it.line }.orElse(1)
                            val superCalls = body?.findAll(MethodCallExpr::class.java)?.filter {
                                it.nameAsString == "onStacksDropped" && it.arguments.size == 5 && it.scope.map { s -> s is SuperExpr }.orElse(false)
                            }.orEmpty()
                            val nonSuperRefs = body?.findAll(NameExpr::class.java)?.filter { nr ->
                                nr.nameAsString == dropExpName && superCalls.none { scCall -> nr.parentNode.orElse(null) === scCall }
                            }.orEmpty()
                            if (nonSuperRefs.isNotEmpty()) {
                                addUniqueRefusal("fabric.1192.block.on-stacks-dropped", line, "[NON_LOSSLESS_FEATURE] AbstractBlock#onStacksDropped uses 1.19.2 parameter '$dropExpName' in custom logic.")
                            } else {
                                val before = md.declarationAsString
                                md.parameters.removeAt(4)
                                superCalls.forEach { it.arguments.removeAt(4) }
                                mark("fabric.1192.block.on-stacks-dropped", line, "Backport 5-arg AbstractBlock#onStacksDropped override to 1.18.2 4-arg signature", before, md.declarationAsString)
                            }
                        }
                    }
                }
            }

            // -----------------------------------------------------------------
            // 8. Declarative 1-to-1 reverse class-renames table
            // -----------------------------------------------------------------
            val importedTargetFqns = linkedSetOf<String>()
            for (imp in cu.imports) {
                if (imp.isStatic || imp.isAsterisk) continue
                activeClassRenames[imp.nameAsString]?.let { importedTargetFqns.add(it) }
            }
            if (activeClassRenames.isNotEmpty()) {
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    val scopeFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                    val newFqn = activeClassRenames[scopeFqn] ?: continue
                    if (fa.scope is FieldAccessExpr || scopeFqn.substringAfterLast('.') != newFqn.substringAfterLast('.')) {
                        val before = fa.toString()
                        fa.setScope(typeScopeExpr(fa, newFqn, fa.scope is FieldAccessExpr))
                        mark("fabric.1192.api.class-rename", fa.begin.map { it.line }.orElse(1), "Backport static class reference $scopeFqn -> $newFqn", before, fa.toString())
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val scopeFqn = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') ?: continue
                    val newFqn = activeClassRenames[scopeFqn] ?: continue
                    if (sc is FieldAccessExpr || scopeFqn.substringAfterLast('.') != newFqn.substringAfterLast('.')) {
                        val before = mc.toString()
                        mc.setScope(typeScopeExpr(mc, newFqn, sc is FieldAccessExpr))
                        mark("fabric.1192.api.class-rename", mc.begin.map { it.line }.orElse(1), "Backport static class call $scopeFqn -> $newFqn", before, mc.toString())
                    }
                }
                resolver.rewriteTypeReferences(activeClassRenames, importedTargetFqns) { fromFqn, toFqn, line ->
                    mark("fabric.1192.api.class-rename", line, "Backport class type $fromFqn -> $toFqn", fromFqn, toFqn)
                }
                for (imp in cu.imports.toList()) {
                    if (imp.isStatic || imp.isAsterisk) continue
                    val oldFqn = imp.nameAsString
                    val newFqn = activeClassRenames[oldFqn] ?: continue
                    val line = imp.begin.map { it.line }.orElse(1)
                    if (newFqn in importedTargetFqns && cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == newFqn }) {
                        imp.setName(newFqn)
                        mark("fabric.1192.api.class-rename", line, "Update import $oldFqn -> $newFqn", oldFqn, newFqn)
                    } else {
                        imp.remove()
                        mark("fabric.1192.api.class-rename", line, "Remove backported import $oldFqn", oldFqn, "(removed)")
                    }
                }
            }

            if (modified && write) file.writeText(cu.toString())
        }

        return PassResult(name, changes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }

    private fun ensureImport(cu: CompilationUnit, fqn: String) {
        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }) {
            cu.addImport(fqn)
        }
    }
}
