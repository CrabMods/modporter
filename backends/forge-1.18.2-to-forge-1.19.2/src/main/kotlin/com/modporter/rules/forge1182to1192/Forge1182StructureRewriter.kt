package com.modporter.rules.forge1182to1192

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.modporter.rules.forge1182to1192.Forge1182SemanticRewriters.FileRewriteContext
import com.modporter.rules.forge1182to1192.Forge1182SemanticRewriters.RULE_SDK_MAPPINGS

/**
 * Lowers Forge/Mojang 1.18.2 `StructureFeature<C>` + `ConfiguredStructureFeature<C, S>`
 * + `DeferredRegister<StructureFeature<?>>` cleanly to Forge 1.19.2 `Structure` / `StructureType`
 * / `StructureSettings` / `GenerationStub` (zero reflection, zero mod-specific logic).
 */
internal object Forge1182StructureRewriter {
    data class StructureTypeReg(
        val holderOwnerFqn: String,
        val holderOwnerSimple: String,
        val fieldName: String,
        val viaRegistryObject: Boolean = true,
    ) {
        val accessExpr: String
            get() = if (viaRegistryObject) "$holderOwnerSimple.$fieldName.get()" else "$holderOwnerSimple.$fieldName"
    }

    fun rewriteStructures(ctx: FileRewriteContext) {
        rewriteStructureDeferredRegisters(ctx)
        rewriteStructureSubclasses(ctx)
        rewriteConfiguredStructureSubclasses(ctx)
        rewriteStructureRegistryAndLookupCalls(ctx)
    }

    private fun rewriteStructureDeferredRegisters(ctx: FileRewriteContext) {
        val cu = ctx.cu
        // Rewrite `DeferredRegister.create(ForgeRegistries.STRUCTURE_FEATURES, ...)` -> `DeferredRegister.create(Registry.STRUCTURE_TYPE_REGISTRY, ...)`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "create" && mc.arguments.size == 2 &&
                mc.scope.map { it.toString() == "DeferredRegister" }.orElse(false)
            ) {
                val arg0 = mc.arguments[0].toString()
                if (arg0 == "ForgeRegistries.STRUCTURE_FEATURES" || arg0 == "net.minecraftforge.registries.ForgeRegistries.STRUCTURE_FEATURES") {
                    val before = mc.toString()
                    mc.setArgument(0, StaticJavaParser.parseExpression<Expression>("Registry.STRUCTURE_TYPE_REGISTRY"))
                    ctx.addImport("net.minecraft.core.Registry")
                    ctx.record(ctx.lineOf(mc), "Switch DeferredRegister<StructureFeature> to Registry.STRUCTURE_TYPE_REGISTRY", before, mc.toString(), RULE_SDK_MAPPINGS)
                }
            }
        }

        // Collect DeferredRegister field names for structure types in this CompilationUnit first
        val structureDeferredRegisterNames = linkedSetOf<String>()
        for (fd in cu.findAll(FieldDeclaration::class.java)) {
            for (v in fd.variables) {
                val typeCit = v.type as? ClassOrInterfaceType ?: continue
                if (typeCit.nameAsString != "DeferredRegister") continue
                val args = typeCit.typeArguments.orElse(null)
                val firstArg = args?.firstOrNull()?.asString() ?: ""
                val init = v.initializer.orElse(null) as? MethodCallExpr
                val regArg = init?.arguments?.firstOrNull()?.toString() ?: ""
                if (firstArg.startsWith("StructureFeature") ||
                    firstArg.startsWith("JigsawFeature") ||
                    firstArg.startsWith("StructureType") ||
                    regArg.endsWith("STRUCTURE_FEATURES") ||
                    regArg.endsWith("STRUCTURE_FEATURE_REGISTRY") ||
                    regArg.endsWith("STRUCTURE_TYPE_REGISTRY")
                ) {
                    structureDeferredRegisterNames += v.nameAsString
                }
            }
        }

        // Rewrite `DeferredRegister<StructureFeature<?>>` -> `DeferredRegister<StructureType<?>>`
        // and `RegistryObject<FooStructure>` -> `RegistryObject<StructureType<FooStructure>>`
        // Also lower Registrate `simple(name, StructureFeature.class, Sub::new)` to native RegisterEvent(STRUCTURE_TYPE_REGISTRY)
        // because Registrate-MC1.19-1.1.5 calls event.getForgeRegistry().register(...) which is null for vanilla registries.
        val registrateStructTypes = linkedMapOf<String, Pair<ClassOrInterfaceDeclaration, MutableList<Triple<String, String, String>>>>()
        for (fd in cu.findAll(FieldDeclaration::class.java).toList()) {
            for (v in fd.variables) {
                val typeCit = v.type as? ClassOrInterfaceType ?: continue
                val typeSimple = typeCit.nameAsString
                val args = typeCit.typeArguments.orElse(null)
                if (typeSimple == "DeferredRegister" && args != null && args.size == 1 &&
                    (args[0].asString().startsWith("StructureFeature") || args[0].asString().startsWith("JigsawFeature"))
                ) {
                    val before = fd.toString()
                    args[0] = StaticJavaParser.parseClassOrInterfaceType("StructureType<?>")
                    ctx.addImport("net.minecraft.world.level.levelgen.structure.StructureType")
                    ctx.record(ctx.lineOf(fd), "Update DeferredRegister<StructureFeature<?>> to DeferredRegister<StructureType<?>>", before, fd.toString(), RULE_SDK_MAPPINGS)
                } else if (typeSimple == "RegistryObject" && args != null && args.size == 1) {
                    val initCall = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                    val innerName = args[0].asString().substringBefore('<').substringAfterLast('.')
                    val regStructSimple = extractRegisteredStructureClass(initCall)
                    val scopeField = initCall.scope.map { it.toString().substringAfterLast('.') }.orElse("")
                    val isStructReg = innerName == "StructureFeature" ||
                        innerName == "JigsawFeature" ||
                        (regStructSimple != null && regStructSimple in ctx.structureClassNames) ||
                        scopeField in structureDeferredRegisterNames
                    if (!isStructReg) continue

                    val before = fd.toString()
                    val structClassName = regStructSimple ?: innerName
                    if (innerName == "StructureFeature") {
                        args[0] = StaticJavaParser.parseClassOrInterfaceType("StructureType<?>")
                    } else {
                        args[0] = StaticJavaParser.parseClassOrInterfaceType("StructureType<$structClassName>")
                    }
                    if (initCall.nameAsString == "register" && initCall.arguments.size == 2 && structClassName != "StructureFeature") {
                        initCall.setArgument(1, StaticJavaParser.parseExpression<Expression>("() -> (StructureType<$structClassName>) () -> $structClassName.CODEC"))
                    }
                    ctx.addImport("net.minecraft.world.level.levelgen.structure.StructureType")
                    ctx.record(ctx.lineOf(fd), "Migrate StructureFeature RegistryObject '$structClassName' to StructureType", before, fd.toString(), RULE_SDK_MAPPINGS)
                } else if (typeSimple == "RegistryEntry" && args != null && args.size == 1) {
                    val initCall = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                    if (initCall.nameAsString == "simple" && initCall.arguments.size == 3) {
                        val clsArg = initCall.arguments[1] as? com.github.javaparser.ast.expr.ClassExpr ?: continue
                        val clsArgName = clsArg.type.asString().substringBefore('<').substringAfterLast('.')
                        if (clsArgName == "StructureFeature" || clsArgName == "JigsawFeature" || clsArgName == "Structure") {
                            val factory = initCall.arguments[2]
                            val structClassName = when (factory) {
                                is com.github.javaparser.ast.expr.MethodReferenceExpr ->
                                    if (factory.identifier == "new") factory.scope.toString().substringAfterLast('.') else null
                                is LambdaExpr -> factory.findAll(ObjectCreationExpr::class.java).firstOrNull()?.type?.nameAsString
                                else -> null
                            }
                            if (structClassName != null && structClassName in ctx.structureClassNames) {
                                val encCls = fd.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                                if (encCls != null) {
                                    val before = fd.toString()
                                    val nameArgStr = initCall.arguments[0].toString()
                                    val singletonName = "_MODPORTER_ST_${v.nameAsString}"
                                    val ownerKey = encCls.nameAsString
                                    v.setType(StaticJavaParser.parseClassOrInterfaceType("java.util.function.Supplier<StructureType<$structClassName>>"))
                                    v.setInitializer(StaticJavaParser.parseExpression<Expression>("() -> $ownerKey.$singletonName"))
                                    registrateStructTypes.getOrPut(ownerKey) { encCls to mutableListOf() }.second +=
                                        Triple(nameArgStr, singletonName, structClassName)
                                    ctx.addImport("net.minecraft.core.Registry")
                                    ctx.addImport("net.minecraft.world.level.levelgen.structure.StructureType")
                                    ctx.record(ctx.lineOf(fd), "Lower Registrate simple() StructureFeature '$structClassName' to RegisterEvent(STRUCTURE_TYPE_REGISTRY) Supplier", before, fd.toString(), RULE_SDK_MAPPINGS)
                                }
                            }
                        }
                    }
                } else if (typeSimple == "StructureFeature" && v.initializer.orElse(null) is ObjectCreationExpr) {
                    val oce = v.initializer.get() as ObjectCreationExpr
                    val structClassName = oce.type.nameAsString
                    if (structClassName in ctx.structureClassNames) {
                        val before = fd.toString()
                        fd.setAllTypes(StaticJavaParser.parseClassOrInterfaceType("StructureType<$structClassName>"))
                        v.setInitializer(StaticJavaParser.parseExpression<Expression>("() -> $structClassName.CODEC"))
                        ctx.addImport("net.minecraft.world.level.levelgen.structure.StructureType")
                        ctx.record(ctx.lineOf(fd), "Convert standalone StructureFeature field '${v.nameAsString}' to StructureType<$structClassName>", before, fd.toString(), RULE_SDK_MAPPINGS)
                    }
                }
            }
        }

        val stModId = ctx.defaultModId ?: "modporter"
        for ((_, pair) in registrateStructTypes) {
            val (encCls, entries) = pair
            for ((_, singletonName, structClassName) in entries) {
                encCls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        "private static final StructureType<$structClassName> $singletonName = () -> $structClassName.CODEC;"
                    )
                )
            }
            val regLines = entries.joinToString("\n") { (nameArgStr, singletonName, _) ->
                "_reg.register(new ResourceLocation(\"$stModId\", $nameArgStr), $singletonName);"
            }
            val helperCls = StaticJavaParser.parseBodyDeclaration(
                """
                @Mod.EventBusSubscriber(modid = "$stModId", bus = Mod.EventBusSubscriber.Bus.MOD)
                public static final class ModporterStructureTypes_${encCls.nameAsString} {
                    @SubscribeEvent
                    public static void registerStructureTypes(RegisterEvent event) {
                        event.register(Registry.STRUCTURE_TYPE_REGISTRY, _reg -> {
                            $regLines
                        });
                    }
                }
                """.trimIndent()
            )
            encCls.addMember(helperCls)
            ctx.addImport("net.minecraft.resources.ResourceLocation")
            ctx.addImport("net.minecraftforge.eventbus.api.SubscribeEvent")
            ctx.addImport("net.minecraftforge.fml.common.Mod")
            ctx.addImport("net.minecraftforge.registries.RegisterEvent")
        }

        // Convert `RegistryEvent.Register<StructureFeature<?>>` handlers registering StructureType fields
        for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
            val regParam = method.parameters.firstOrNull { p ->
                val raw = p.typeAsString
                (raw.startsWith("RegistryEvent.Register<") || raw.startsWith("net.minecraftforge.event.RegistryEvent.Register<")) &&
                    "StructureFeature" in raw
            } ?: continue
            val body = method.body.orElse(null) ?: continue
            val evName = regParam.nameAsString
            val calls = body.findAll(MethodCallExpr::class.java).filter { mc ->
                (mc.nameAsString == "register" || mc.nameAsString == "registerAll") &&
                    mc.scope.map { sc -> sc is MethodCallExpr && sc.nameAsString == "getRegistry" && sc.scope.map { it.toString() == evName }.orElse(false) }.orElse(false)
            }
            if (calls.isEmpty()) continue
            for (call in calls) {
                val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
                val before = stmt.toString()
                val lines = mutableListOf<String>()
                for (arg in call.arguments) {
                    if (arg is MethodCallExpr && arg.nameAsString == "setRegistryName" && arg.scope.isPresent) {
                        val item = arg.scope.get().toString()
                        val keyExpr = when (arg.arguments.size) {
                            0 -> "new ResourceLocation(\"${ctx.defaultModId ?: "minecraft"}\", \"${item.lowercase()}\")"
                            1 -> {
                                val a0 = arg.arguments[0].toString()
                                if (a0.startsWith("new ResourceLocation")) a0 else "new ResourceLocation($a0)"
                            }
                            else -> "new ResourceLocation(${arg.arguments[0]}, ${arg.arguments[1]})"
                        }
                        lines += "_regHelper.register($keyExpr, $item);"
                    }
                }
                if (lines.isNotEmpty()) {
                    stmt.replace(StaticJavaParser.parseStatement("$evName.register(Registry.STRUCTURE_TYPE_REGISTRY, _regHelper -> { ${lines.joinToString(" ")} });"))
                    ctx.addImport("net.minecraft.core.Registry")
                    ctx.addImport("net.minecraft.resources.ResourceLocation")
                    ctx.addImport("net.minecraftforge.registries.RegisterEvent")
                    ctx.record(ctx.lineOf(method), "Migrate RegistryEvent.Register<StructureFeature<?>> to RegisterEvent(Registry.STRUCTURE_TYPE_REGISTRY)", before, method.nameAsString, RULE_SDK_MAPPINGS)
                }
            }
            regParam.setType("RegisterEvent")
            ctx.addImport("net.minecraftforge.registries.RegisterEvent")
            ctx.removeImport("net.minecraftforge.event.RegistryEvent")
        }
    }

    private fun extractRegisteredStructureClass(registerCall: MethodCallExpr): String? {
        if (registerCall.nameAsString != "register" || registerCall.arguments.size < 2) return null
        val factory = registerCall.arguments[1]
        return when (factory) {
            is com.github.javaparser.ast.expr.MethodReferenceExpr ->
                if (factory.identifier == "new") factory.scope.toString().substringAfterLast('.') else null
            is LambdaExpr -> {
                val oce = factory.findAll(ObjectCreationExpr::class.java).firstOrNull()
                oce?.type?.nameAsString
            }
            else -> null
        }
    }

    private fun rewriteStructureSubclasses(ctx: FileRewriteContext) {
        val cu = ctx.cu
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            val ext = cls.extendedTypes.firstOrNull {
                val n = it.nameWithScope.substringBefore('<')
                n == "StructureFeature" || n.endsWith(".StructureFeature") ||
                    n == "JigsawFeature" || n.endsWith(".JigsawFeature")
            } ?: continue
            val extBase = ext.nameWithScope.substringBefore('<').substringAfterLast('.')
            val configType = if (extBase == "JigsawFeature") {
                "JigsawConfiguration"
            } else {
                ext.typeArguments.orElse(null)?.firstOrNull()?.asString()?.substringBefore('<')?.substringAfterLast('.')
            }
            if (configType == "JigsawConfiguration") {
                convertJigsawStructureClass(cls, ext, ctx)
            } else {
                convertCustomStructureClass(cls, ext, ctx)
            }
        }
        ctx.removeImport("net.minecraft.world.level.levelgen.feature.StructureFeature")
        ctx.removeImport("net.minecraft.world.level.levelgen.feature.JigsawFeature")
        ctx.removeImport("net.minecraft.world.level.levelgen.feature.configurations.JigsawConfiguration")
        ctx.removeImport("net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration")
        ctx.removeImport("net.minecraft.world.level.levelgen.structure.PostPlacementProcessor")
        ctx.removeImport("net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece")
        ctx.removeImport("net.minecraft.world.level.levelgen.structure.pieces.PieceGenerator")
        ctx.removeImport("net.minecraft.world.level.levelgen.structure.pieces.PieceGeneratorSupplier")
    }

    private fun convertJigsawStructureClass(
        cls: ClassOrInterfaceDeclaration,
        ext: ClassOrInterfaceType,
        ctx: FileRewriteContext,
    ) {
        val clsName = cls.nameAsString
        val beforeCls = cls.nameAsString

        // Extends `Structure`
        ext.removeScope()
        ext.removeTypeArguments()
        ext.setName("Structure")

        // Detect upper size bound from existing `Codec.intRange(0, X)` if present, defaulting to 30
        val sizeRangeExpr = cls.findAll(MethodCallExpr::class.java)
            .firstOrNull { it.nameAsString == "intRange" && it.scope.map { s -> s.toString() == "Codec" }.orElse(false) }
            ?.let { mc ->
                val args = mc.arguments
                if (args.size == 2) {
                    val hi = args[1].toString().toIntOrNull() ?: 30
                    "Codec.intRange(0, ${maxOf(hi, 30)})"
                } else null
            } ?: "Codec.intRange(0, 30)"

        // Remove old `public static final Codec<JigsawConfiguration> CODEC`
        cls.fields.filter { f ->
            f.variables.any { it.nameAsString == "CODEC" }
        }.forEach { it.remove() }

        // Add `startPool`, `size`, and 1.19.2 `CODEC`
        cls.addField("Holder<StructureTemplatePool>", "startPool", Modifier.Keyword.PRIVATE, Modifier.Keyword.FINAL)
        cls.addField("int", "size", Modifier.Keyword.PRIVATE, Modifier.Keyword.FINAL)
        val codecField = StaticJavaParser.parseBodyDeclaration(
            """
            public static final Codec<$clsName> CODEC = RecordCodecBuilder.<$clsName>mapCodec(instance ->
                instance.group(
                    $clsName.settingsCodec(instance),
                    StructureTemplatePool.CODEC.fieldOf("start_pool").forGetter(structure -> structure.startPool),
                    $sizeRangeExpr.fieldOf("size").forGetter(structure -> structure.size)
                ).apply(instance, $clsName::new)
            ).codec();
            """.trimIndent()
        )
        cls.members.addFirst(codecField)

        // Replace no-arg constructor calling `super(CODEC, ..., PostPlacementProcessor.NONE)`
        cls.constructors.toList().forEach { ctor ->
            ctor.setParameters(NodeList(
                StaticJavaParser.parseParameter("Structure.StructureSettings config"),
                StaticJavaParser.parseParameter("Holder<StructureTemplatePool> startPool"),
                StaticJavaParser.parseParameter("int size"),
            ))
            ctor.setBody(parseCtorBody(clsName, "super(config); this.startPool = startPool; this.size = size;"))
        }

        // Convert `isFeatureChunk(PieceGeneratorSupplier.Context<JigsawConfiguration> context)` if present
        for (m in cls.methods) {
            if (m.nameAsString == "isFeatureChunk") {
                m.parameters.forEach { p ->
                    if ("PieceGeneratorSupplier.Context" in p.typeAsString) {
                        p.setType("Structure.GenerationContext")
                    }
                }
            }
        }

        // Convert `createPiecesGenerator(...)` -> `@Override public Optional<Structure.GenerationStub> findGenerationPoint(Structure.GenerationContext context)`
        val createGen = cls.methods.firstOrNull { it.nameAsString == "createPiecesGenerator" }
        if (createGen != null) {
            createGen.setModifiers(NodeList(Modifier.publicModifier()))
            if (createGen.annotations.none { it.nameAsString == "Override" }) {
                createGen.addAnnotation("Override")
            }
            createGen.setName("findGenerationPoint")
            createGen.setType("Optional<Structure.GenerationStub>")
            createGen.parameters.forEach { p ->
                if ("PieceGeneratorSupplier.Context" in p.typeAsString) {
                    p.setType("Structure.GenerationContext")
                }
            }
            val body = createGen.body.orElse(null)
            if (body != null) {
                for (vd in body.findAll(VariableDeclarator::class.java)) {
                    if ("PieceGenerator<" in vd.typeAsString) {
                        vd.setType("Optional<Structure.GenerationStub>")
                    }
                }
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "addPieces" &&
                        mc.scope.map { it.toString() == "JigsawPlacement" }.orElse(false) &&
                        mc.arguments.size == 5
                    ) {
                        val ctxArg = mc.arguments[0].clone()
                        val posArg = mc.arguments[2].clone()
                        val useExpansion = mc.arguments[3].clone()
                        val projectHeightmap = mc.arguments[4].toString() == "true"
                        val heightmapOpt = if (projectHeightmap) {
                            "Optional.of(Heightmap.Types.WORLD_SURFACE_WG)"
                        } else {
                            "Optional.empty()"
                        }
                        val replacement = StaticJavaParser.parseExpression<Expression>(
                            "JigsawPlacement.addPieces($ctxArg, this.startPool, Optional.empty(), this.size, $posArg, $useExpansion, $heightmapOpt, 80)"
                        )
                        mc.replace(replacement)
                        ctx.addImport("net.minecraft.world.level.levelgen.Heightmap")
                    }
                }
            }
        }

        ensureTypeMethod(cls, ctx)
        ctx.addImport("com.mojang.serialization.Codec")
        ctx.addImport("com.mojang.serialization.codecs.RecordCodecBuilder")
        ctx.addImport("net.minecraft.core.Holder")
        ctx.addImport("net.minecraft.world.level.levelgen.structure.Structure")
        ctx.addImport("net.minecraft.world.level.levelgen.structure.StructureType")
        ctx.addImport("net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool")
        ctx.record(ctx.lineOf(cls), "Migrate Jigsaw StructureFeature '$beforeCls' to 1.19.2 Structure", "extends StructureFeature<JigsawConfiguration>", "extends Structure", RULE_SDK_MAPPINGS)
    }

    private fun convertCustomStructureClass(
        cls: ClassOrInterfaceDeclaration,
        ext: ClassOrInterfaceType,
        ctx: FileRewriteContext,
    ) {
        val clsName = cls.nameAsString
        ext.removeScope()
        ext.removeTypeArguments()
        ext.setName("Structure")

        if (cls.fields.none { f -> f.variables.any { it.nameAsString == "CODEC" } }) {
            cls.members.addFirst(
                StaticJavaParser.parseBodyDeclaration(
                    "public static final Codec<$clsName> CODEC = simpleCodec($clsName::new);"
                )
            )
        }

        // Update constructor `public Foo()` or `public Foo(Codec<...>)` calling `super(...)` -> `public Foo(Structure.StructureSettings settings) { super(settings); }`
        var simpleCheckFn: String? = null
        var simpleGenFn: String? = null
        for (ctor in cls.constructors) {
            val superCall = ctor.findAll(ExplicitConstructorInvocationStmt::class.java).firstOrNull { !it.isThis }
            val supArg1 = superCall?.arguments?.getOrNull(1)
            if (supArg1 is MethodCallExpr && supArg1.nameAsString == "simple" && supArg1.arguments.size == 2 &&
                supArg1.scope.map { it.toString().substringAfterLast('.') == "PieceGeneratorSupplier" }.orElse(false)
            ) {
                val a0 = supArg1.arguments[0]
                val a1 = supArg1.arguments[1]
                if (a0 is com.github.javaparser.ast.expr.MethodReferenceExpr) simpleCheckFn = a0.identifier
                if (a1 is com.github.javaparser.ast.expr.MethodReferenceExpr) simpleGenFn = a1.identifier
            }
            val firstParamType = ctor.parameters.firstOrNull()?.typeAsString ?: ""
            if (ctor.parameters.isEmpty() || (ctor.parameters.size == 1 && firstParamType.startsWith("Codec"))) {
                ctor.setParameters(NodeList(StaticJavaParser.parseParameter("Structure.StructureSettings settings")))
                ctor.setBody(parseCtorBody(clsName, "super(settings);"))
            }
        }

        // Convert `canGenerate(...)` override into static helper `canGenerate(Structure.GenerationContext context)`
        val canGenMethod = cls.methods.firstOrNull { m ->
            m.nameAsString == "canGenerate" && m.parameters.size >= 8
        }
        var hasCanGenGuard = false
        if (canGenMethod != null) {
            hasCanGenGuard = true
            canGenMethod.annotations.removeIf { it.nameAsString == "Override" }
            canGenMethod.setModifiers(NodeList(Modifier.privateModifier(), Modifier.staticModifier()))
            val pNames = canGenMethod.parameters.map { it.nameAsString }
            // Params: (RegistryAccess, ChunkGenerator, BiomeSource, StructureManager, long seed, ChunkPos, Config, LevelHeightAccessor, Predicate<Holder<Biome>>)
            val regP = pNames.getOrNull(0)
            val genP = pNames.getOrNull(1)
            val bsP = pNames.getOrNull(2)
            val seedP = pNames.getOrNull(4)
            val chunkP = pNames.getOrNull(5)
            val heightP = pNames.getOrNull(7)
            val predP = pNames.getOrNull(8)
            canGenMethod.setParameters(NodeList(StaticJavaParser.parseParameter("Structure.GenerationContext context")))
            canGenMethod.body.ifPresent { body ->
                // Rewrite parameter references inside canGenerate body
                val paramMap = buildMap<String, String> {
                    if (regP != null) put(regP, "context.registryAccess()")
                    if (genP != null) put(genP, "context.chunkGenerator()")
                    if (bsP != null) put(bsP, "context.biomeSource()")
                    if (seedP != null) put(seedP, "context.seed()")
                    if (chunkP != null) put(chunkP, "context.chunkPos()")
                    if (heightP != null) put(heightP, "context.heightAccessor()")
                    if (predP != null) put(predP, "context.validBiome()")
                }
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "canGenerate" && mc.scope.map { it is SuperExpr }.orElse(false)) {
                        mc.replace(BooleanLiteralExpr(true))
                    } else if (mc.nameAsString == "getNoiseBiome" && mc.arguments.size == 3) {
                        val sc = mc.scope.orElse(null)
                        val x = mc.arguments[0].toString()
                        val y = mc.arguments[1].toString()
                        val z = mc.arguments[2].toString()
                        val isBiomeSourceScope = sc is NameExpr && sc.nameAsString == bsP
                        val replacedSc = if (sc is NameExpr && sc.nameAsString in paramMap) paramMap.getValue(sc.nameAsString) else sc?.toString() ?: "context.chunkGenerator()"
                        val exprText = if (isBiomeSourceScope) {
                            "$replacedSc.getNoiseBiome($x, $y, $z, context.randomState().sampler())"
                        } else {
                            "$replacedSc.getBiomeSource().getNoiseBiome($x, $y, $z, context.randomState().sampler())"
                        }
                        mc.replace(StaticJavaParser.parseExpression<Expression>(exprText))
                    }
                }
                for (ne in body.findAll(NameExpr::class.java).toList()) {
                    val sub = paramMap[ne.nameAsString] ?: continue
                    ne.replace(StaticJavaParser.parseExpression<Expression>(sub))
                }
            }
        }

        // Remove obsolete 1.18.2 `GenerationStep.Decoration step()` method (step is defined in StructureSettings / JSON)
        cls.methods.filter { m ->
            m.nameAsString == "step" && m.parameters.isEmpty() && m.typeAsString.endsWith("Decoration")
        }.forEach { it.remove() }

        // Rewrite `PieceGeneratorSupplier.Context<...>` / `PieceGenerator.Context<...>` parameters -> `Structure.GenerationContext`
        for (m in cls.methods) {
            for (p in m.parameters) {
                if ("PieceGeneratorSupplier.Context" in p.typeAsString || "PieceGenerator.Context" in p.typeAsString) {
                    p.setType("Structure.GenerationContext")
                }
            }
            m.body.ifPresent { b ->
                for (mc in b.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null)
                    val isGenCtxScope = sc is NameExpr &&
                        m.parameters.any { p -> p.nameAsString == sc.nameAsString && p.typeAsString.endsWith("GenerationContext") }
                    if (!isGenCtxScope) continue
                    val scName = (sc as NameExpr).nameAsString
                    if (mc.nameAsString == "structureManager" && mc.arguments.isEmpty()) {
                        mc.setName("structureTemplateManager")
                    } else if (mc.nameAsString == "validBiomeOnTop" && mc.arguments.size == 1) {
                        val hmArg = mc.arguments[0]
                        val replacement = StaticJavaParser.parseExpression<Expression>(
                            "$scName.validBiome().test($scName.chunkGenerator().getBiomeSource().getNoiseBiome(" +
                                "QuartPos.fromBlock($scName.chunkPos().getMiddleBlockX()), " +
                                "QuartPos.fromBlock($scName.chunkGenerator().getBaseHeight($scName.chunkPos().getMiddleBlockX(), $scName.chunkPos().getMiddleBlockZ(), $hmArg, $scName.heightAccessor(), $scName.randomState())), " +
                                "QuartPos.fromBlock($scName.chunkPos().getMiddleBlockZ()), " +
                                "$scName.randomState().sampler()))"
                        )
                        mc.replace(replacement)
                        ctx.addImport("net.minecraft.core.QuartPos")
                        ctx.record(ctx.lineOf(replacement), "Replace Context#validBiomeOnTop with Structure.GenerationContext biome height sample check", mc.toString(), replacement.toString(), RULE_SDK_MAPPINGS)
                    }
                }
            }
        }

        // Convert `createPiecesGenerator(...)` -> `@Override public Optional<Structure.GenerationStub> findGenerationPoint(Structure.GenerationContext context)`
        val createGen = cls.methods.firstOrNull { it.nameAsString == "createPiecesGenerator" }
        if (createGen != null) {
            createGen.setModifiers(NodeList(Modifier.publicModifier()))
            if (createGen.annotations.none { it.nameAsString == "Override" }) {
                createGen.addAnnotation("Override")
            }
            createGen.setName("findGenerationPoint")
            createGen.setType("Optional<Structure.GenerationStub>")
            val ctxParamName = createGen.parameters.firstOrNull()?.nameAsString ?: "context"
            createGen.parameters.forEach { p ->
                if ("PieceGeneratorSupplier.Context" in p.typeAsString) {
                    p.setType("Structure.GenerationContext")
                }
            }
            val body = createGen.body.orElse(null)
            if (body != null) {
                if (hasCanGenGuard) {
                    body.statements.addFirst(StaticJavaParser.parseStatement("if (!canGenerate($ctxParamName)) return Optional.empty();"))
                }
                // Find the declared BlockPos expression name if any (fallback to chunk pos world origin)
                val declaredPosName = body.findAll(VariableDeclarator::class.java)
                    .lastOrNull { it.typeAsString.substringAfterLast('.') == "BlockPos" }
                    ?.nameAsString ?: "$ctxParamName.chunkPos().getWorldPosition()"

                // Rewrite `Optional.of((builder, cfgCtx) -> { ... })` -> `Optional.of(new Structure.GenerationStub(pos, builder -> { ... }))`
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "of" &&
                        mc.scope.map { it.toString() == "Optional" }.orElse(false) &&
                        mc.arguments.size == 1 &&
                        mc.arguments[0] is LambdaExpr
                    ) {
                        val lambda = mc.arguments[0] as LambdaExpr
                        if (lambda.parameters.size == 2) {
                            val bName = lambda.parameters[0].nameAsString
                            val cName = lambda.parameters[1].nameAsString
                            for (innerMc in lambda.body.findAll(MethodCallExpr::class.java).toList()) {
                                if (innerMc.nameAsString == "structureManager" &&
                                    innerMc.scope.map { it.toString() == cName }.orElse(false)
                                ) {
                                    innerMc.replace(StaticJavaParser.parseExpression<Expression>("$ctxParamName.structureTemplateManager()"))
                                }
                            }
                            val newLambda = LambdaExpr(
                                NodeList(Parameter(UnknownType(), bName)),
                                lambda.body.clone(),
                                false,
                            )
                            val stubExpr = ObjectCreationExpr(
                                null,
                                StaticJavaParser.parseClassOrInterfaceType("Structure.GenerationStub"),
                                NodeList(
                                    StaticJavaParser.parseExpression<Expression>(declaredPosName),
                                    newLambda,
                                ),
                            )
                            mc.setArgument(0, stubExpr)
                        }
                    }
                }
            }
        } else if (simpleGenFn != null && cls.methods.none { it.nameAsString == "findGenerationPoint" }) {
            val fg = cls.addMethod("findGenerationPoint", Modifier.Keyword.PUBLIC)
            fg.addAnnotation("Override")
            fg.setType("Optional<Structure.GenerationStub>")
            fg.addParameter("Structure.GenerationContext", "context")
            val guardStmt = if (simpleCheckFn != null) "if (!$simpleCheckFn(context)) return Optional.empty(); " else ""
            fg.setBody(
                StaticJavaParser.parseBlock(
                    "{ ${guardStmt}return Optional.of(new Structure.GenerationStub(context.chunkPos().getWorldPosition(), builder -> $simpleGenFn(builder, context))); }"
                )
            )
            ctx.addImport("java.util.Optional")
        }

        ensureTypeMethod(cls, ctx)
        ctx.addImport("com.mojang.serialization.Codec")
        ctx.addImport("net.minecraft.world.level.levelgen.structure.Structure")
        ctx.addImport("net.minecraft.world.level.levelgen.structure.StructureType")
        ctx.record(ctx.lineOf(cls), "Migrate custom StructureFeature '$clsName' to 1.19.2 Structure", "extends StructureFeature", "extends Structure", RULE_SDK_MAPPINGS)
    }

    private fun ensureTypeMethod(cls: ClassOrInterfaceDeclaration, ctx: FileRewriteContext) {
        if (cls.methods.any { it.nameAsString == "type" && it.parameters.isEmpty() }) return
        val reg = ctx.structureTypeRegistrations[cls.nameAsString] ?: return
        ctx.addImport(reg.holderOwnerFqn)
        val m = cls.addMethod("type", Modifier.Keyword.PUBLIC)
        m.addAnnotation("Override")
        m.setType("StructureType<?>")
        m.setBody(StaticJavaParser.parseBlock("{ return ${reg.accessExpr}; }"))
    }

    private fun rewriteConfiguredStructureSubclasses(ctx: FileRewriteContext) {
        val cu = ctx.cu
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            val ext = cls.extendedTypes.firstOrNull {
                val n = it.nameWithScope.substringBefore('<')
                n == "ConfiguredStructureFeature" || n.endsWith(".ConfiguredStructureFeature")
            } ?: continue
            val tArgs = ext.typeArguments.orElse(null)
            val targetStructType = tArgs?.lastOrNull()?.asString()?.substringBefore('<')?.substringAfterLast('.') ?: "Structure"
            val before = cls.nameAsString
            ext.removeScope()
            ext.removeTypeArguments()
            ext.setName(targetStructType)

            for (ctor in cls.constructors) {
                val superStmt = ctor.findAll(ExplicitConstructorInvocationStmt::class.java).firstOrNull { !it.isThis }
                val biomesArg = superStmt?.arguments?.getOrNull(2)?.toString() ?: "BuiltinRegistries.BIOME.getOrCreateTag(BiomeTags.IS_OVERWORLD)"
                val adaptBool = superStmt?.arguments?.getOrNull(3)?.toString() == "true"
                val adaptExpr = if (adaptBool) "TerrainAdjustment.BEARD_THIN" else "TerrainAdjustment.NONE"
                val spawnsArg = superStmt?.arguments?.getOrNull(4)?.toString() ?: "new HashMap<>()"
                val stepExpr = "GenerationStep.Decoration.SURFACE_STRUCTURES"
                ctor.parameters.clear()
                ctor.setBody(
                    parseCtorBody(
                        cls.nameAsString,
                        "super(new Structure.StructureSettings($biomesArg, $spawnsArg, $stepExpr, $adaptExpr));",
                    )
                )
            }
            // Add convenience delegating ctor `(StructureType<?> unused)` if callers pass `ModStructures.X.get()`
            val delegating = cls.addConstructor(Modifier.Keyword.PUBLIC)
            delegating.addParameter("StructureType<?>", "unused")
            delegating.setBody(parseCtorBody(cls.nameAsString, "this();"))

            ctx.addImport("net.minecraft.world.level.levelgen.GenerationStep")
            ctx.addImport("net.minecraft.world.level.levelgen.structure.Structure")
            ctx.addImport("net.minecraft.world.level.levelgen.structure.StructureType")
            ctx.addImport("net.minecraft.world.level.levelgen.structure.TerrainAdjustment")
            ctx.record(ctx.lineOf(cls), "Lower ConfiguredStructureFeature subclass '$before' to Structure extension", "extends ConfiguredStructureFeature", "extends $targetStructType", RULE_SDK_MAPPINGS)
        }
        ctx.removeImport("net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature")
        ctx.removeImport("net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration")
    }

    private fun parseCtorBody(clsName: String, bodyStatements: String): BlockStmt =
        StaticJavaParser.parseBodyDeclaration("public $clsName() { $bodyStatements }")
            .asConstructorDeclaration()
            .body

    private fun rewriteStructureRegistryAndLookupCalls(ctx: FileRewriteContext) {
        val cu = ctx.cu

        // `Registry.CONFIGURED_STRUCTURE_FEATURE_REGISTRY` -> `Registry.STRUCTURE_REGISTRY`
        // `BuiltinRegistries.CONFIGURED_STRUCTURE_FEATURE` -> `BuiltinRegistries.STRUCTURES`
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val scStr = fa.scope.toString()
            if (fa.nameAsString == "CONFIGURED_STRUCTURE_FEATURE_REGISTRY" &&
                (scStr == "Registry" || scStr == "net.minecraft.core.Registry")
            ) {
                val before = fa.toString()
                fa.setName("STRUCTURE_REGISTRY")
                ctx.record(ctx.lineOf(fa), "Rename Registry.CONFIGURED_STRUCTURE_FEATURE_REGISTRY to STRUCTURE_REGISTRY", before, fa.toString(), RULE_SDK_MAPPINGS)
            } else if (fa.nameAsString == "CONFIGURED_STRUCTURE_FEATURE" &&
                (scStr == "BuiltinRegistries" || scStr == "net.minecraft.data.BuiltinRegistries")
            ) {
                val before = fa.toString()
                fa.setName("STRUCTURES")
                ctx.record(ctx.lineOf(fa), "Rename BuiltinRegistries.CONFIGURED_STRUCTURE_FEATURE to STRUCTURES", before, fa.toString(), RULE_SDK_MAPPINGS)
            }
        }

        // `holder.value().feature.getRegistryName()` -> `holder.unwrapKey().orElseThrow().location()`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "getRegistryName" && mc.arguments.isEmpty()) {
                val sc = mc.scope.orElse(null)
                if (sc is FieldAccessExpr && sc.nameAsString == "feature") {
                    val inner = sc.scope
                    if (inner is MethodCallExpr && inner.nameAsString == "value" && inner.scope.isPresent) {
                        val holderExpr = inner.scope.get()
                        val before = mc.toString()
                        val replacement = StaticJavaParser.parseExpression<Expression>("$holderExpr.unwrapKey().orElseThrow().location()")
                        mc.replace(replacement)
                        ctx.record(ctx.lineOf(replacement), "Replace holder.value().feature.getRegistryName() with holder.unwrapKey().orElseThrow().location()", before, replacement.toString(), RULE_SDK_MAPPINGS)
                    }
                }
            } else if (mc.nameAsString == "structureManager" && mc.arguments.isEmpty()) {
                val scFqn = mc.scope.orElse(null)?.let { Forge1182SemanticRewriters.resolveExprType(it, ctx) }
                if (scFqn == "net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext") {
                    val before = mc.toString()
                    mc.setName("structureTemplateManager")
                    ctx.record(ctx.lineOf(mc), "Rename StructurePieceSerializationContext#structureManager() to structureTemplateManager()", before, mc.toString(), RULE_SDK_MAPPINGS)
                }
            }
        }

        // `<StructureOrConfiguredStructureExpr>.feature` -> `<expr>` (1.19.2 unified ConfiguredStructureFeature into Structure)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "feature") continue
            val scFqn = Forge1182SemanticRewriters.resolveExprType(fa.scope, ctx)
            if (scFqn == "net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature" ||
                scFqn == "net.minecraft.world.level.levelgen.structure.Structure"
            ) {
                val before = fa.toString()
                val unwrapped = fa.scope.clone()
                fa.replace(unwrapped)
                ctx.record(ctx.lineOf(unwrapped), "Unwrap removed ConfiguredStructureFeature.feature access to Structure directly", before, unwrapped.toString(), RULE_SDK_MAPPINGS)
            }
        }
    }
}
