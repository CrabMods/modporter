package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/**
 * General 1.21.1 -> 26.1.2 client model/UI/atlas contracts and optional mod compat (Curios, Jade, JEI, TOP).
 */
class Neo2612BatchA26ClientAndCompatContracts {
    private data class DiscoveredAtlas(
        val ownerType: ClassOrInterfaceDeclaration,
        val ownerFqn: String,
        val textureArg: Expression,
        val infoArg: Expression
    )

    private var atlasHolderProject: Path? = null
    private val discoveredAtlases = mutableListOf<DiscoveredAtlas>()
    private var uiHelperUsed = false
    private var reiHelperUsed = false
    private var curiosHelperUsed = false
    private var jeiHelperUsed = false

    private fun pkgPrefix(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612"
    private fun atlasHolderFqn(project: Path) = "${pkgPrefix(project)}.client.LegacyTextureAtlasHolder"
    private fun uiCompatFqn(project: Path) = "${pkgPrefix(project)}.client.LegacyClientUiCompat"
    private fun reiCompatFqn(project: Path) = "${pkgPrefix(project)}.compat.LegacyReiCompat"
    private fun curiosCompatFqn(project: Path) = "${pkgPrefix(project)}.compat.LegacyCuriosCompat"
    private fun jeiCompatFqn(project: Path) = "${pkgPrefix(project)}.compat.LegacyJeiCompat"

    private fun loadTemplate(name: String, pkg: String): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg)

    fun generated(project: Path): Map<Path, String> {
        val out = linkedMapOf<Path, String>()
        if (atlasHolderProject == project) {
            val fqn = atlasHolderFqn(project)
            val entries = discoveredAtlases.mapNotNull { atlas ->
                val tex = qualifyStaticRefs(atlas.textureArg.clone(), atlas.ownerType, atlas.ownerFqn)
                val info = qualifyStaticRefs(atlas.infoArg.clone(), atlas.ownerType, atlas.ownerFqn)
                "        new AtlasManager.AtlasConfig($tex, $info, false)"
            }.distinct().joinToString(",\n")
            val text = loadTemplate("LegacyTextureAtlasHolder", fqn.substringBeforeLast('.'))
                .replace("@MODID@", Neo2612Datagen().modId(project))
                .replace("@DISCOVERED_ATLASES@", entries)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] = text
        }
        if (uiHelperUsed) {
            val fqn = uiCompatFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyClientUiCompat", fqn.substringBeforeLast('.'))
        }
        if (reiHelperUsed) {
            val fqn = reiCompatFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyReiCompat", fqn.substringBeforeLast('.'))
        }
        if (curiosHelperUsed) {
            val fqn = curiosCompatFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyCuriosCompat", fqn.substringBeforeLast('.'))
        }
        if (jeiHelperUsed) {
            val fqn = jeiCompatFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyJeiCompat", fqn.substringBeforeLast('.'))
        }
        return out
    }

    private fun qualifyStaticRefs(expr: Expression, owner: ClassOrInterfaceDeclaration, ownerFqn: String): String {
        val fieldNames = owner.fields.filter { it.isStatic }.flatMap { it.variables.map { v -> v.nameAsString } }.toSet()
        for (name in expr.findAll(NameExpr::class.java).toList()) {
            val parent = name.parentNode.orElse(null)
            if (parent is FieldAccessExpr && parent.name === name.name) continue
            if (parent is MethodCallExpr && parent.name === name.name) continue
            if (name.nameAsString in fieldNames) {
                val fa = FieldAccessExpr(StaticJavaParser.parseExpression(ownerFqn), name.nameAsString)
                if (name === expr) return fa.toString()
                name.replace(fa)
            }
        }
        return expr.toString()
    }

    fun plan(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        reprints: MutableList<Expression>,
        inventoryRenderCall: (MethodCallExpr) -> Boolean
    ): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()

        fun isSubtype(decl: ResolvedReferenceTypeDeclaration, targetFqn: String): Boolean =
            decl.qualifiedName == targetFqn ||
                runCatching { decl.allAncestors.any { it.qualifiedName == targetFqn } }.getOrDefault(false)

        fun resolveMethodDeclaringFqn(call: MethodCallExpr): String? =
            runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()

        fun resolveExprTypeFqn(expr: Expression): String? = runCatching {
            val r = expr.calculateResolvedType()
            if (r.isReferenceType) r.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun resolveTypeFqn(type: ClassOrInterfaceType): String? = runCatching {
            val r = type.resolve()
            if (r.isReferenceType) r.asReferenceType().qualifiedName else null
        }.getOrNull()

        // 1. TextureAtlasHolder -> LegacyTextureAtlasHolder & 2. Class-hierarchy contracts (HumanoidModel, TOP, JEI)
        val holderSubclasses = mutableListOf<ClassOrInterfaceDeclaration>()
        for (cls in unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
            val hasParents = when (cls) {
                is ClassOrInterfaceDeclaration -> cls.extendedTypes.isNotEmpty() || cls.implementedTypes.isNotEmpty()
                is com.github.javaparser.ast.body.EnumDeclaration -> cls.implementedTypes.isNotEmpty()
                else -> false
            }
            if (!hasParents) continue
            val decl = runCatching { cls.resolve() }.getOrNull() ?: continue
            val ancestors = runCatching { decl.allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet()) + decl.qualifiedName
            if (cls is ClassOrInterfaceDeclaration && TEXTURE_ATLAS_HOLDER in ancestors && decl.qualifiedName != TEXTURE_ATLAS_HOLDER) {
                holderSubclasses += cls
                atlasHolderProject = project
                for (ctor in cls.constructors) {
                    val superCall = ctor.findAll(ExplicitConstructorInvocationStmt::class.java).firstOrNull { !it.isThis } ?: continue
                    if (superCall.arguments.size == 3) {
                        val atlasArg = superCall.getArgument(1)
                        val infoArg = superCall.getArgument(2)
                        discoveredAtlases += DiscoveredAtlas(cls, decl.qualifiedName, atlasArg, infoArg)
                        val usedFieldNames = (atlasArg.findAll(NameExpr::class.java) + infoArg.findAll(NameExpr::class.java))
                            .map { it.nameAsString }.toSet()
                        for (field in cls.fields) {
                            if (field.isStatic && field.variables.any { it.nameAsString in usedFieldNames } && !field.isPublic) {
                                actions += field to {
                                    field.removeModifier(Modifier.Keyword.PRIVATE)
                                    field.removeModifier(Modifier.Keyword.PROTECTED)
                                    field.addModifier(Modifier.Keyword.PUBLIC)
                                }
                            }
                        }
                    }
                }
            }
            if (HUMANOID_MODEL in ancestors || ancestors.any { it.endsWith(".LegacyHumanoidModel") }) {
                for (fa in cls.findAll(FieldAccessExpr::class.java)) {
                    val scopeName = fa.scope as? NameExpr ?: continue
                    if (scopeName.nameAsString == "ArmPose") {
                        actions += scopeName to {
                            scopeName.replace(StaticJavaParser.parseExpression("net.minecraft.client.model.HumanoidModel.ArmPose"))
                        }
                    }
                }
                for (t in cls.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.nameAsString == "ArmPose" && t.scope.isEmpty) {
                        actions += t to {
                            t.setScope(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.model.HumanoidModel"))
                        }
                    }
                }
            }
            if (TOP_ELEMENT in ancestors) {
                for (m in cls.getMethodsByName("toBytes")) {
                    if (m.parameters.size == 1 && m.getParameter(0).type.asString().endsWith("FriendlyByteBuf")) {
                        val param = m.getParameter(0)
                        actions += param to { param.setType(StaticJavaParser.parseClassOrInterfaceType(REGISTRY_FRIENDLY_BYTE_BUF)) }
                    }
                }
            }
            if (TOP_ELEMENT_FACTORY in ancestors) {
                for (m in cls.getMethodsByName("createElement")) {
                    if (m.parameters.size == 1 && m.getParameter(0).type.asString().endsWith("FriendlyByteBuf")) {
                        val param = m.getParameter(0)
                        actions += param to { param.setType(StaticJavaParser.parseClassOrInterfaceType(REGISTRY_FRIENDLY_BYTE_BUF)) }
                    }
                }
            }
            if (JEI_INGREDIENT_HELPER in ancestors) {
                for (m in cls.methods) {
                    if (m.nameAsString == "getUniqueId" && m.parameters.size == 2) {
                        actions += m to { m.setName("getUid") }
                    } else if (m.nameAsString == "getResourceLocation" && m.parameters.size == 1) {
                        actions += m to { m.setName("getIdentifier") }
                    }
                }
            }
            if (cls is ClassOrInterfaceDeclaration && !cls.isInterface) {
                val hasBlockStateJeiAncestor = NITROGEN_JEI_BLOCK_CATEGORY in ancestors
                if (hasBlockStateJeiAncestor) {
                    val directParent = cls.extendedTypes.any {
                        val fqn = resolveTypeFqn(it)
                        fqn == NITROGEN_JEI_BLOCK_CATEGORY || (fqn == null && it.nameAsString == "AbstractBlockStateRecipeCategory")
                    }
                    if (directParent) {
                        val getTitleMethod = cls.methods.firstOrNull { it.nameAsString == "getTitle" && it.parameters.isEmpty() }
                        val titleReturnExpr = getTitleMethod?.body?.orElse(null)
                            ?.findAll(ReturnStmt::class.java)?.firstOrNull()?.expression?.orElse(null)
                        if (getTitleMethod != null) {
                            actions += getTitleMethod to { getTitleMethod.remove() }
                        }
                        for (ctor in cls.constructors) {
                            val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                            if (superCall.isThis || superCall.arguments.size != 6) continue
                            val idArg = superCall.getArgument(0).clone()
                            val iconArg = superCall.getArgument(3).clone()
                            val recipeTypeArg = superCall.getArgument(4).clone()
                            val fluidHelperArg = superCall.getArgument(5).clone()
                            val titleExpr: Expression = if (titleReturnExpr != null) {
                                val expr = titleReturnExpr.clone()
                                for (fa in expr.findAll(FieldAccessExpr::class.java).toList()) {
                                    if (fa.nameAsString == "id" && fa.scope is ThisExpr) {
                                        fa.replace(idArg.clone())
                                    }
                                }
                                for (ne in expr.findAll(NameExpr::class.java).toList()) {
                                    if (ne.nameAsString == "id") {
                                        val p = ne.parentNode.orElse(null)
                                        if (!(p is FieldAccessExpr && p.name === ne.name) && !(p is MethodCallExpr && p.name === ne.name)) {
                                            ne.replace(idArg.clone())
                                        }
                                    }
                                }
                                expr
                            } else {
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression("net.minecraft.network.chat.Component"),
                                    "literal",
                                    NodeList<Expression>(StaticJavaParser.parseExpression<Expression>("java.lang.String.valueOf($idArg)"))
                                )
                            }
                            actions += superCall to {
                                superCall.setArguments(NodeList(recipeTypeArg, titleExpr, iconArg, fluidHelperArg))
                            }
                        }
                    }
                    for (m in cls.methods) {
                        if (m.nameAsString == "populateAdditionalInformation" && m.parameters.size == 2 &&
                            "ITooltipBuilder" !in m.getParameter(1).typeAsString
                        ) {
                            val ov = m.annotations.firstOrNull { it.nameAsString in setOf("Override", "java.lang.Override") }
                            if (ov != null) actions += ov to { ov.remove() }
                            val alreadyBridged = cls.methods.any { other ->
                                other.nameAsString == "populateAdditionalInformation" && other.parameters.size == 2 &&
                                    "ITooltipBuilder" in other.getParameter(1).typeAsString
                            }
                            if (!alreadyBridged) {
                                val p0Type = m.getParameter(0).typeAsString
                                actions += cls to {
                                    cls.addMember(
                                        StaticJavaParser.parseMethodDeclaration(
                                            "@Override protected void populateAdditionalInformation($p0Type modporterRecipe, mezz.jei.api.gui.builder.ITooltipBuilder modporterTooltip) { " +
                                                "java.util.List<net.minecraft.network.chat.Component> modporterLines = new java.util.ArrayList<>(); " +
                                                "this.populateAdditionalInformation(modporterRecipe, modporterLines); " +
                                                "modporterTooltip.addAll(modporterLines); }"
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                val isReiDisplay = REI_DISPLAY in ancestors || REI_BASIC_DISPLAY in ancestors ||
                    cls.extendedTypes.any { ext -> ext.nameAsString == "BasicDisplay" && (resolveTypeFqn(ext) == REI_BASIC_DISPLAY || unit.imports.any { it.nameAsString == REI_BASIC_DISPLAY }) } ||
                    cls.implementedTypes.any { impl -> impl.nameAsString == "Display" && (resolveTypeFqn(impl) == REI_DISPLAY || unit.imports.any { it.nameAsString == REI_DISPLAY }) }
                if (isReiDisplay && !cls.isAbstract && cls.methods.none { it.nameAsString == "getSerializer" && it.parameters.isEmpty() }) {
                    val serializerFactory = cls.methods.firstOrNull { m ->
                        m.isStatic && m.nameAsString == "serializer" && m.parameters.size == 1 &&
                            "CategoryIdentifier" in m.getParameter(0).typeAsString
                    }
                    actions += cls to {
                        val member = if (serializerFactory != null) {
                            StaticJavaParser.parseMethodDeclaration(
                                "@SuppressWarnings({\"unchecked\", \"rawtypes\"}) @Override " +
                                    "public me.shedaniel.rei.api.common.display.DisplaySerializer<? extends me.shedaniel.rei.api.common.display.Display> getSerializer() { " +
                                    "return serializer((me.shedaniel.rei.api.common.category.CategoryIdentifier) this.getCategoryIdentifier()); }"
                            )
                        } else {
                            StaticJavaParser.parseMethodDeclaration(
                                "@Override public me.shedaniel.rei.api.common.display.DisplaySerializer<? extends me.shedaniel.rei.api.common.display.Display> getSerializer() { return null; }"
                            )
                        }
                        cls.addMember(member)
                    }
                }
            }
        }
        val legacyHolderFqn = atlasHolderFqn(project)
        if (holderSubclasses.isNotEmpty() || unit.imports.any { it.nameAsString == TEXTURE_ATLAS_HOLDER }) {
            for (imp in unit.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == TEXTURE_ATLAS_HOLDER) {
                    atlasHolderProject = project
                    actions += imp to { imp.setName(legacyHolderFqn) }
                }
            }
            for (typeRef in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (typeRef.nameAsString == "TextureAtlasHolder" && resolveTypeFqn(typeRef) == TEXTURE_ATLAS_HOLDER) {
                    atlasHolderProject = project
                    actions += typeRef to {
                        if (typeRef.scope.isPresent) {
                            typeRef.setScope(StaticJavaParser.parseClassOrInterfaceType(legacyHolderFqn.substringBeforeLast('.')))
                        }
                        typeRef.setName("LegacyTextureAtlasHolder")
                    }
                }
            }
        }

        // 4. Curios ICurio.DropRule -> top.theillusivec4.curios.api.common.DropRule
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa.nameAsString == "DropRule" && (fa.scope as? NameExpr)?.nameAsString == "ICurio") {
                actions += fa to {
                    fa.replace(StaticJavaParser.parseExpression(CURIOS_DROP_RULE))
                }
            }
        }
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (t.nameAsString == "DropRule" && t.scope.orElse(null)?.nameAsString == "ICurio") {
                actions += t to {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType(CURIOS_DROP_RULE))
                }
            }
        }

        // The old Jade icon type was an interface, the new one an abstract
        // class. Only transfer the provider signature, never an implementation
        // of IElement or a different overlay API's type with the same spelling.
        val iconType = "snownee.jade.api.ui.IElement"
        val oldImport = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == iconType }
        if (oldImport != null || unit.imports.any { it.isAsterisk && it.nameAsString == "snownee.jade.api.ui" } ||
            unit.toString().contains(iconType)) {
            val icons = unit.findAll(ClassOrInterfaceType::class.java).filter {
                it.nameAsString == "IElement" && resolveTypeFqn(it) == iconType
            }
            val mapped = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceType, Boolean>())
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (method.nameAsString != "getIcon" || method.isStatic || method.parameters.size != 3) continue
                val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                val receiver = runCatching { owner.resolve() }.getOrNull() ?: continue
                if (!isSubtype(receiver, "snownee.jade.api.IComponentProvider")) continue
                val result = method.type as? ClassOrInterfaceType ?: continue
                val current = method.getParameter(2).type as? ClassOrInterfaceType ?: continue
                if (resolveTypeFqn(result) != iconType || resolveTypeFqn(current) != iconType ||
                    runCatching { method.getParameter(1).type.resolve().describe() }.getOrNull() != "snownee.jade.api.config.IPluginConfig") continue
                mapped += result
                mapped += current
            }
            for (type in mapped) actions += type to {
                type.setScope(StaticJavaParser.parseClassOrInterfaceType(JADE_ELEMENT.substringBeforeLast('.')))
                type.setName("Element")
            }
            if (oldImport != null && icons.all { it in mapped } &&
                unit.findAll(NameExpr::class.java).none { it.nameAsString == "IElement" } &&
                unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "IElement" && resolveTypeFqn(it) == null }) {
                actions += oldImport to { oldImport.remove() }
            }
        }
        // 5. Jade IElementHelper import cleanup + unused Vec2 cleanup tracking
        val hasJadeHelper = unit.imports.any { !it.isStatic && it.nameAsString == JADE_ELEMENT_HELPER }
        for (imp in unit.imports.toList()) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == JADE_ELEMENT_HELPER) {
                actions += imp to { imp.remove() }
            }
        }

        // 6. Lighting / WolfModel import cleanups tracked per unit
        var strippedLighting = false
        var replacedWolfMesh = false
        var touchedJadeVec2 = false
        val hasJeiReg = unit.imports.any { it.nameAsString == JEI_INGREDIENT_REG } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "IModIngredientRegistration" }
        val hasRenderType = unit.imports.any { it.nameAsString in setOf(OLD_RENDER_TYPE, NEW_RENDER_TYPE) } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == "RenderType" }
        val hasLighting = unit.imports.any { it.nameAsString == LIGHTING } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == "Lighting" }
        val hasRenderSystem = unit.imports.any { it.nameAsString == RENDER_SYSTEM } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == "RenderSystem" }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            val argCount = call.arguments.size
            val isCandidate = when (name) {
                "createMeshDefinition", "getInsecureSkin", "handleComponentClicked",
                "overrideCameraOrientation", "setRenderShadow" -> argCount == 1
                "shouldRenderHitBoxes", "getModelSet", "getFont", "gameProfile", "getAction" -> argCount == 0
                "applyModelViewMatrix" -> hasRenderSystem && argCount == 0
                "setupAnim", "renderCentered" -> argCount == 3
                "componentStyleAtWidth" -> argCount == 2
                "register" -> hasJeiReg && argCount == 4
                "hasCraftingRemainingItem" -> argCount <= 1
                "size", "offset" -> argCount == 1 && call.getArgument(0) is ObjectCreationExpr
                "get" -> argCount == 0 && (hasJadeHelper || call.scope.orElse(null)?.toString()?.endsWith("IElementHelper") == true)
                in RENDER_TYPES_METHODS -> hasRenderType || call.scope.orElse(null)?.toString()?.contains("RenderType") == true
                in LIGHTING_STRIP -> hasLighting && argCount == 0
                else -> false
            }
            if (!isCandidate || inventoryRenderCall(call)) continue
            val owner = resolveMethodDeclaringFqn(call)
            when {
                call.nameAsString == "createMeshDefinition" && call.arguments.size == 1 &&
                    (owner == WOLF_MODEL_OLD || owner == WOLF_MODEL_NEW || (call.scope.orElse(null) as? NameExpr)?.nameAsString == "WolfModel") -> {
                    replacedWolfMesh = true
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(ADULT_WOLF_MODEL),
                                "createBodyLayer",
                                NodeList(call.getArgument(0).clone())
                            )
                        )
                    }
                }
                call.nameAsString == "shouldRenderHitBoxes" && call.arguments.isEmpty() && owner == ENTITY_RENDER_DISPATCHER -> {
                    actions += call to {
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "net.minecraft.client.Minecraft.getInstance().debugEntries.isCurrentlyEnabled(" +
                                    "net.minecraft.client.gui.components.debug.DebugScreenEntries.ENTITY_HITBOXES)"
                            )
                        )
                    }
                }
                call.nameAsString == "getModelSet" && call.arguments.isEmpty() && owner == BER_CONTEXT -> {
                    actions += call to { call.setName("entityModelSet") }
                }
                call.nameAsString == "getFont" && call.arguments.isEmpty() && owner == BER_CONTEXT -> {
                    actions += call to { call.setName("font") }
                }
                call.nameAsString == "setupAnim" && call.arguments.size == 3 &&
                    (owner == SKULL_MODEL_BASE_NEW || owner == SKULL_MODEL_BASE_OLD) -> {
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    val scopeExpr = call.scope.orElse(null) ?: ThisExpr()
                    actions += stmt to {
                        stmt.replace(
                            StaticJavaParser.parseBlock(
                                "{ net.minecraft.client.model.object.skull.SkullModelBase.State modporterSkullState = " +
                                    "new net.minecraft.client.model.object.skull.SkullModelBase.State(); " +
                                    "modporterSkullState.animationPos = ${call.getArgument(0)}; " +
                                    "modporterSkullState.yRot = ${call.getArgument(1)}; " +
                                    "modporterSkullState.xRot = ${call.getArgument(2)}; " +
                                    "$scopeExpr.setupAnim(modporterSkullState); }"
                            )
                        )
                    }
                }
                call.nameAsString == "gameProfile" && call.arguments.isEmpty() && owner == RESOLVABLE_PROFILE -> {
                    actions += call to { call.setName("partialProfile") }
                }
                call.nameAsString == "getInsecureSkin" && call.arguments.size == 1 && owner == SKIN_MANAGER -> {
                    val scopeExpr = call.scope.orElse(null) ?: continue
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                MethodCallExpr(scopeExpr.clone(), "createLookup", NodeList(call.getArgument(0).clone(), StaticJavaParser.parseExpression("false"))),
                                "get"
                            )
                        )
                    }
                }
                call.nameAsString in RENDER_TYPES_METHODS &&
                    (owner == OLD_RENDER_TYPE || owner == NEW_RENDER_TYPE || (call.scope.orElse(null) as? NameExpr)?.nameAsString == "RenderType") -> {
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression(NEW_RENDER_TYPES))
                        reprints += call
                    }
                }
                call.nameAsString == "renderCentered" && call.arguments.size == 3 && owner == MULTI_LINE_LABEL -> {
                    val scopeExpr = call.scope.orElse(null) ?: continue
                    val gfx = call.getArgument(0)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                scopeExpr.clone(),
                                "visitLines",
                                NodeList(
                                    StaticJavaParser.parseExpression("net.minecraft.client.gui.TextAlignment.CENTER"),
                                    call.getArgument(1).clone(),
                                    call.getArgument(2).clone(),
                                    StaticJavaParser.parseExpression("9"),
                                    MethodCallExpr(gfx.clone(), "textRenderer")
                                )
                            )
                        )
                    }
                }
                call.nameAsString == "getAction" && call.arguments.isEmpty() && owner == CLICK_EVENT -> {
                    actions += call to { call.setName("action") }
                }
                call.nameAsString == "handleComponentClicked" && call.arguments.size == 1 &&
                    (owner == SCREEN || owner != null && runCatching { isSubtype(types.solveType(owner), SCREEN) }.getOrDefault(false)) -> {
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    val screenExpr = call.scope.orElse(ThisExpr())
                    val styleExpr = call.getArgument(0)
                    actions += stmt to {
                        val s = styleExpr.clone()
                        stmt.replace(
                            StaticJavaParser.parseBlock(
                                "{ if ($s != null && $s.getClickEvent() != null) { " +
                                    "net.minecraft.client.gui.screens.Screen.defaultHandleClickEvent($s.getClickEvent(), " +
                                    "net.minecraft.client.Minecraft.getInstance(), $screenExpr); } }"
                            )
                        )
                    }
                }
                call.nameAsString == "componentStyleAtWidth" && call.arguments.size == 2 && owner == STRING_SPLITTER -> {
                    val scopeExpr = call.scope.orElse(null) ?: continue
                    uiHelperUsed = true
                    val helper = uiCompatFqn(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(helper),
                                "componentStyleAtWidth",
                                NodeList(scopeExpr.clone(), call.getArgument(0).clone(), call.getArgument(1).clone())
                            )
                        )
                    }
                }
                call.nameAsString in LIGHTING_STRIP && call.arguments.isEmpty() && owner == LIGHTING -> {
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    strippedLighting = true
                    actions += stmt to { if (stmt.parentNode.isPresent) stmt.remove() }
                }
                call.nameAsString == "applyModelViewMatrix" && call.arguments.isEmpty() && owner == RENDER_SYSTEM -> {
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    actions += stmt to { if (stmt.parentNode.isPresent) stmt.remove() }
                }
                call.nameAsString in setOf("overrideCameraOrientation", "setRenderShadow") &&
                    call.arguments.size == 1 && owner == ENTITY_RENDER_DISPATCHER -> {
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    actions += stmt to { if (stmt.parentNode.isPresent) stmt.remove() }
                }
                isIElementHelperGet(call, owner, hasJadeHelper) -> {
                    actions += call to { call.replace(StaticJavaParser.parseExpression(JADE_UI)) }
                }
                call.nameAsString in setOf("size", "offset") && call.arguments.size == 1 &&
                    isJadeElementCall(call, owner, resolveExprTypeFqn(call.scope.orElse(null) ?: call), hasJadeHelper) -> {
                    val vecArg = call.getArgument(0) as? ObjectCreationExpr ?: continue
                    if (vecArg.arguments.size == 2 && (vecArg.type.nameAsString == "Vec2" || resolveTypeFqn(vecArg.type) == VEC2)) {
                        touchedJadeVec2 = true
                        actions += call to {
                            val w = vecArg.getArgument(0).clone()
                            val h = vecArg.getArgument(1).clone()
                            call.setArgument(0, CastExpr(StaticJavaParser.parseType("int"), EnclosedExpr(w)))
                            call.addArgument(CastExpr(StaticJavaParser.parseType("int"), EnclosedExpr(h)))
                        }
                    }
                }
                call.nameAsString == "register" && call.arguments.size == 4 && owner == JEI_INGREDIENT_REG -> {
                    actions += call to {
                        call.addArgument(
                            StaticJavaParser.parseExpression(
                                "com.mojang.serialization.Codec.of(" +
                                    "com.mojang.serialization.Encoder.error(\"unregistered ingredient codec\"), " +
                                    "com.mojang.serialization.Decoder.error(\"unregistered ingredient codec\"))"
                            )
                        )
                    }
                }
                call.nameAsString == "hasCraftingRemainingItem" && call.arguments.isEmpty() &&
                    (owner == ITEM || owner == ITEM_EXT || owner == ITEM_INSTANCE || owner == ITEM_INSTANCE_EXT) -> {
                    val scopeExpr = call.scope.orElse(ThisExpr())
                    actions += call to {
                        call.replace(
                            StaticJavaParser.parseExpression("($scopeExpr.getCraftingRemainder() != null)")
                        )
                    }
                }
            }
        }

        if (strippedLighting) {
            actions += unit to {
                if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "Lighting" } &&
                    unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "Lighting" }
                ) {
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == LIGHTING }.toList().forEach { it.remove() }
                }
            }
        }
        if (replacedWolfMesh) {
            actions += unit to {
                if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "WolfModel" } &&
                    unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "WolfModel" }
                ) {
                    unit.imports.filter {
                        !it.isStatic && !it.isAsterisk && it.nameAsString in setOf(WOLF_MODEL_OLD, WOLF_MODEL_NEW)
                    }.toList().forEach { it.remove() }
                }
            }
        }
        if (touchedJadeVec2) {
            actions += unit to {
                if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "Vec2" } &&
                    unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "Vec2" }
                ) {
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == VEC2 }.toList().forEach { it.remove() }
                }
            }
        }
        val trackedFluidCreations = planNitrogenJeiAndThirdPartyModCompat(project, unit, types, actions)
        val hasKeyMappingImport = unit.imports.any {
            !it.isStatic && (it.nameAsString == KEY_MAPPING || (it.isAsterisk && it.nameAsString == "net.minecraft.client"))
        }
        for (oce in unit.findAll(ObjectCreationExpr::class.java)) {
            if (oce.anonymousClassBody.isPresent || oce.arguments.size < 3 || oce.type.nameAsString != "KeyMapping") continue
            val createdFqn = resolveTypeFqn(oce.type) ?: if (hasKeyMappingImport || oce.type.toString() == KEY_MAPPING) KEY_MAPPING else null
            if (createdFqn != KEY_MAPPING) continue
            val lastArg = oce.arguments.last() ?: continue
            val isCategoryConstant = when (lastArg) {
                is FieldAccessExpr -> lastArg.nameAsString.startsWith("CATEGORY_") &&
                    runCatching { lastArg.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName == KEY_MAPPING }.getOrDefault(false)
                is NameExpr -> lastArg.nameAsString.startsWith("CATEGORY_") &&
                    runCatching { lastArg.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName == KEY_MAPPING }.getOrDefault(false)
                else -> false
            }
            if (isCategoryConstant) continue
            val argDesc = runCatching { lastArg.calculateResolvedType().describe() }.getOrNull()
            if (lastArg is StringLiteralExpr || argDesc == "java.lang.String") {
                uiHelperUsed = true
                val compatFqn = uiCompatFqn(project)
                val modNs = Neo2612Datagen().modId(project)
                val idx = oce.arguments.size - 1
                actions += oce to {
                    val orig = oce.getArgument(idx).clone()
                    oce.setArgument(idx, StaticJavaParser.parseExpression("$compatFqn.keyCategory(\"$modNs\", $orig)"))
                }
            }
        }
        // KeyMapping subclass super(..., String category) -> super(..., keyCategory(modId, category))
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface || cls.extendedTypes.isEmpty()) continue
            val decl = runCatching { cls.resolve() }.getOrNull() ?: continue
            if (!cls.extendedTypes.any { resolveTypeFqn(it) == KEY_MAPPING }) continue
            for (ctor in cls.constructors) {
                val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                if (superCall.isThis || superCall.arguments.size < 3) continue
                val lastArg = superCall.arguments.last() ?: continue
                val isCategoryConstant = when (lastArg) {
                    is FieldAccessExpr -> lastArg.nameAsString.startsWith("CATEGORY_") &&
                        runCatching { lastArg.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName == KEY_MAPPING }.getOrDefault(false)
                    is NameExpr -> lastArg.nameAsString.startsWith("CATEGORY_") &&
                        runCatching { lastArg.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName == KEY_MAPPING }.getOrDefault(false)
                    else -> false
                }
                if (isCategoryConstant) continue
                val argDesc = runCatching { lastArg.calculateResolvedType().describe() }.getOrNull()
                if (lastArg is StringLiteralExpr || argDesc == "java.lang.String") {
                    uiHelperUsed = true
                    val compatFqn = uiCompatFqn(project)
                    val modNs = Neo2612Datagen().modId(project)
                    val idx = superCall.arguments.size - 1
                    actions += superCall to {
                        val orig = superCall.getArgument(idx).clone()
                        superCall.setArgument(idx, StaticJavaParser.parseExpression("$compatFqn.keyCategory(\"$modNs\", $orig)"))
                    }
                }
            }
        }
        // Remove obsolete RenderSystem.setShader(GameRenderer::getPositionTexShader); (GuiGraphicsExtractor.blit selects RenderPipelines explicitly)
        var removedPositionTexShader = false
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "setShader" || call.arguments.size != 1) continue
            val scopeStr = call.scope.orElse(null)?.toString() ?: continue
            if (scopeStr !in setOf("RenderSystem", RENDER_SYSTEM)) continue
            val arg = call.getArgument(0) as? MethodReferenceExpr ?: continue
            if (arg.identifier != "getPositionTexShader") continue
            val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
            if (stmt.parentNode.orElse(null) !is BlockStmt) continue
            removedPositionTexShader = true
            actions += stmt to { stmt.remove() }
        }
        if (removedPositionTexShader) {
            actions += unit to {
                for (impName in listOf(RENDER_SYSTEM, "net.minecraft.client.renderer.GameRenderer")) {
                    val simple = impName.substringAfterLast('.')
                    val stillUsed = unit.findAll(NameExpr::class.java).any { it.nameAsString == simple } ||
                        unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple }
                    if (!stillUsed) {
                        unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == impName }
                    }
                }
            }
        }
        // 2-arg new GuiGraphics(minecraft, bufferSource) -> new GuiGraphicsExtractor(minecraft, new GuiRenderState(), 0, 0)
        for (oce in unit.findAll(ObjectCreationExpr::class.java)) {
            if (oce.anonymousClassBody.isPresent || oce.arguments.size != 2 || oce.type.nameAsString != "GuiGraphics") continue
            val fqn = resolveTypeFqn(oce.type)
            if (fqn != "net.minecraft.client.gui.GuiGraphics") continue
            val arg0 = oce.getArgument(0)
            actions += oce to {
                oce.setArguments(NodeList(
                    arg0.clone(),
                    StaticJavaParser.parseExpression("new net.minecraft.client.renderer.state.gui.GuiRenderState()"),
                    IntegerLiteralExpr("0"),
                    IntegerLiteralExpr("0")
                ))
            }
        }
        // ScreenEvent.CharacterTyped#getCodePoint() (char -> int) and #getModifiers() (removed in 26.1.2 CharacterEvent)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.isNotEmpty()) continue
            if (call.nameAsString !in setOf("getCodePoint", "getModifiers")) continue
            val owner = resolveMethodDeclaringFqn(call) ?: continue
            if (owner != "net.neoforged.neoforge.client.event.ScreenEvent.CharacterTyped" &&
                !owner.startsWith("net.neoforged.neoforge.client.event.ScreenEvent.CharacterTyped.")) continue
            if (call.nameAsString == "getModifiers") {
                actions += call to { call.replace(IntegerLiteralExpr("0")) }
            } else {
                val parent = call.parentNode.orElse(null)
                val needsCharCast = when (parent) {
                    is ReturnStmt -> {
                        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        enclosing?.typeAsString == "char"
                    }
                    is VariableDeclarator -> parent.typeAsString == "char"
                    else -> false
                }
                if (needsCharCast) {
                    actions += call to {
                        call.replace(CastExpr(PrimitiveType.charType(), EnclosedExpr(call.clone())))
                    }
                }
            }
        }
        // 7. Batch A27.4B Client UI, Models, JEI/Cumulus Compat, & Client Mixins
        planBatchA27ClientAndMixinContracts(project, unit, types, actions, reprints, trackedFluidCreations)
        // 8. General 1.21.1 -> 26.1.2 ClientInput impulses, NeoForgeServerConfig, GUI redundant setShaderTexture,
        //    ParticleEngine#destroy, BlockParticleOption#setPos, Potion(name, ...), and ShoulderSurfing adapter.
        planGeneral2612ApiUpdates(unit, types, actions)
        return actions
    }

    private fun planGeneral2612ApiUpdates(
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        // 8a. ClientInput.leftImpulse / forwardImpulse reads -> getMoveVector().x / getMoveVector().y
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString !in setOf("leftImpulse", "forwardImpulse")) continue
            val parent = access.parentNode.orElse(null)
            if (parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === access) continue
            if (parent is com.github.javaparser.ast.expr.UnaryExpr &&
                parent.operator in setOf(
                    com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_INCREMENT,
                    com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_DECREMENT,
                    com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_INCREMENT,
                    com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_DECREMENT
                )
            ) continue
            val scopeType = runCatching { Neo2612Resolution.type(access.scope, types).erasure().describe() }.getOrNull()
            if (scopeType != CLIENT_INPUT_OLD && scopeType != CLIENT_INPUT_NEW) continue
            val coord = if (access.nameAsString == "leftImpulse") "x" else "y"
            actions += access to {
                val recv = access.scope.clone()
                access.replace(FieldAccessExpr(MethodCallExpr(recv, "getMoveVector"), coord))
            }
        }

        // 8b. NeoForgeConfig.SERVER -> NeoForgeServerConfig.INSTANCE (and clean unused NeoForgeConfig import)
        val replacedConfigAccesses = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<FieldAccessExpr, Boolean>())
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString != "SERVER") continue
            val resolved = runCatching { access.resolve() }.getOrNull()
            val owner = if (resolved?.isField == true) resolved.asField().declaringType().qualifiedName else null
            val matched = owner == "net.neoforged.neoforge.common.NeoForgeConfig" ||
                (owner == null && access.scope.toString() == "NeoForgeConfig" &&
                    unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.neoforged.neoforge.common.NeoForgeConfig" })
            if (!matched) continue
            replacedConfigAccesses.add(access)
            actions += access to {
                access.replace(StaticJavaParser.parseExpression("net.neoforged.neoforge.common.config.NeoForgeServerConfig.INSTANCE"))
            }
        }
        if (replacedConfigAccesses.isNotEmpty()) {
            val remaining = unit.findAll(NameExpr::class.java).any { n ->
                n.nameAsString == "NeoForgeConfig" && (n.parentNode.orElse(null) as? FieldAccessExpr !in replacedConfigAccesses)
            } || unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "NeoForgeConfig" }
            if (!remaining) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.neoforged.neoforge.common.NeoForgeConfig" }
                    .forEach { imp -> actions += imp to { imp.remove() } }
            }
        }

        // 8c. Redundant RenderSystem.setShaderTexture(0, pureExpr) in GuiGraphics blit-only methods
        val removedRenderSystemStmts = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val body = method.body.orElse(null) ?: continue
            val hasGuiParam = method.parameters.any { p ->
                val fqn = runCatching { p.type.resolve().erasure().describe() }.getOrNull()
                fqn in setOf("net.minecraft.client.gui.GuiGraphics", "net.minecraft.client.gui.GuiGraphicsExtractor") ||
                    p.typeAsString in setOf("GuiGraphics", "GuiGraphicsExtractor")
            }
            if (!hasGuiParam) continue
            val calls = body.findAll(MethodCallExpr::class.java)
            val usesRawGl = calls.any { c ->
                c.nameAsString in setOf("begin", "drawWithShader", "setShader", "getShaderTexture", "innerBlit")
            } || body.findAll(NameExpr::class.java).any { it.nameAsString in setOf("Tesselator", "BufferUploader") }
            if (usesRawGl) continue
            val usesGuiBlit = calls.any { c -> c.nameAsString in setOf("blit", "blitSprite") }
            if (!usesGuiBlit) continue
            for (stmt in body.findAll(ExpressionStmt::class.java)) {
                val call = stmt.expression as? MethodCallExpr ?: continue
                if (call.nameAsString != "setShaderTexture" || call.arguments.size != 2) continue
                val scopeOk = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == RENDER_SYSTEM ||
                    call.scope.orElse(null)?.toString() == "RenderSystem"
                if (!scopeOk) continue
                if (call.getArgument(0).toString() != "0") continue
                val arg1 = call.getArgument(1)
                val pureTex = generateSequence(arg1) { (it as? FieldAccessExpr)?.scope }
                    .all { it is NameExpr || it is FieldAccessExpr || it is ThisExpr }
                if (!pureTex) continue
                removedRenderSystemStmts.add(stmt)
                actions += stmt to { stmt.remove() }
            }
        }
        if (removedRenderSystemStmts.isNotEmpty()) {
            val stillUsesRenderSystem = unit.findAll(NameExpr::class.java).any { n ->
                n.nameAsString == "RenderSystem" && removedRenderSystemStmts.none { s -> s.isAncestorOf(n) }
            } || unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "RenderSystem" }
            if (!stillUsesRenderSystem) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == RENDER_SYSTEM }
                    .forEach { imp -> actions += imp to { imp.remove() } }
            }
        }

        // 8d. ParticleEngine#destroy(BlockPos, BlockState) -> Minecraft.getInstance().level.addDestroyBlockEffect(pos, state)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "destroy" || call.arguments.size != 2 || call.scope.isEmpty) continue
            val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
            if (owner != "net.minecraft.client.particle.ParticleEngine") continue
            val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
            if (stmt.expression !== call) continue
            val wrapped = stmt.parentNode.orElse(null) !is BlockStmt
            actions += stmt to {
                val pos = call.getArgument(0).clone()
                val state = call.getArgument(1).clone()
                val bodyCode = "if (net.minecraft.client.Minecraft.getInstance().level != null) { " +
                    "net.minecraft.client.Minecraft.getInstance().level.addDestroyBlockEffect($pos, $state); }"
                stmt.replace(StaticJavaParser.parseStatement(if (wrapped) "{ $bodyCode }" else bodyCode))
            }
        }

        // 8e. new Potion(effects...) inside DeferredRegister#register(name, () -> new Potion(effects...)) -> new Potion(name, effects...)
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent) continue
            val typeFqn = runCatching { creation.type.resolve().erasure().describe() }.getOrNull()
            if (typeFqn != "net.minecraft.world.item.alchemy.Potion") continue
            val firstArgType = creation.arguments.firstOrNull()?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
            if (firstArgType == "java.lang.String" || creation.arguments.firstOrNull() is StringLiteralExpr) continue
            val lambda = creation.findAncestor(LambdaExpr::class.java).orElse(null) ?: continue
            val lambdaReturnsCreation = when (val lb = lambda.body) {
                is ExpressionStmt -> lb.expression === creation
                is BlockStmt -> (lb.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) === creation
                else -> false
            }
            if (!lambdaReturnsCreation) continue
            val regCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (regCall.nameAsString != "register" || regCall.arguments.size != 2 || regCall.getArgument(1) !== lambda) continue
            val regOwner = runCatching { Neo2612Resolution.method(regCall, types).declaringType().qualifiedName }.getOrNull()
            if (regOwner != "net.neoforged.neoforge.registries.DeferredRegister") continue
            val nameArg = regCall.getArgument(0)
            val nameType = runCatching { nameArg.calculateResolvedType().describe() }.getOrNull()
            val pureName = nameArg is StringLiteralExpr ||
                generateSequence(nameArg) { (it as? FieldAccessExpr)?.scope }
                    .all { it is NameExpr || it is FieldAccessExpr || it is ThisExpr }
            if (!pureName || (nameArg !is StringLiteralExpr && nameType != "java.lang.String")) continue
            actions += creation to {
                creation.arguments.addFirst(nameArg.clone())
            }
        }

        // 8g. IShoulderSurfingPlugin#register(IShoulderSurfingRegistrar) -> delegate from 26.1.2 register(IEventBus) via official ShoulderSurfingRegistrarAdapter
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface || cls.isAbstract) continue
            val implementsPlugin = cls.implementedTypes.any { t ->
                val fqn = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                fqn == "com.github.exopandora.shouldersurfing.api.plugin.IShoulderSurfingPlugin" ||
                    (fqn == null && t.nameAsString == "IShoulderSurfingPlugin")
            }
            if (!implementsPlugin) continue
            val legacyReg = cls.methods.firstOrNull { m ->
                m.nameAsString == "register" && m.parameters.size == 1 && !m.isStatic &&
                    (runCatching { m.getParameter(0).type.resolve().asReferenceType().qualifiedName }.getOrNull() ==
                        "com.github.exopandora.shouldersurfing.api.plugin.IShoulderSurfingRegistrar" ||
                        m.getParameter(0).typeAsString == "IShoulderSurfingRegistrar")
            } ?: continue
            val alreadyHasEventBus = cls.methods.any { m ->
                m.nameAsString == "register" && m.parameters.size == 1 &&
                    m.getParameter(0).typeAsString.endsWith("IEventBus")
            }
            if (alreadyHasEventBus) continue
            actions += cls to {
                legacyReg.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                cls.addMember(
                    StaticJavaParser.parseMethodDeclaration(
                        "@Override public void register(com.github.exopandora.shouldersurfing.api.event.IEventBus modporterEventBus) { " +
                            "this.register(new com.github.exopandora.shouldersurfing.legacy.adapter.ShoulderSurfingRegistrarAdapter(modporterEventBus)); }"
                    )
                )
            }
        }
    }

    private fun planBatchA27ClientAndMixinContracts(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>,
        reprints: MutableList<Expression>,
        trackedFluidCreations: Set<ObjectCreationExpr>
    ) {
        val hasInputImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == CLIENT_INPUT_OLD }
        val hasReceivingImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == RECEIVING_LEVEL_SCREEN }
        val hasPanoramaImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == PANORAMA_RENDERER }
        val hasElytraLayerImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == ELYTRA_LAYER }
        val hasCumulusImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.startsWith("com.aetherteam.cumulus.") }
        val hasArmorTrimImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString in setOf(ARMOR_TRIM_OLD, ARMOR_TRIM_NEW) }

        fun resolveTypeFqn(type: ClassOrInterfaceType): String? = runCatching {
            val r = type.resolve()
            if (r.isReferenceType) r.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun resolveExprFqn(expr: Expression): String? = runCatching {
            val r = Neo2612Resolution.type(expr, types)
            if (r.isReferenceType) r.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun resolveMethodOwner(call: MethodCallExpr): String? =
            runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()

        fun isSubtype(decl: ResolvedReferenceTypeDeclaration, targetFqn: String): Boolean =
            decl.qualifiedName == targetFqn ||
                runCatching { decl.allAncestors.any { it.qualifiedName == targetFqn } }.getOrDefault(false)

        // Imports: Input -> ClientInput, ReceivingLevelScreen -> LevelLoadingScreen, PanoramaRenderer -> Panorama, ElytraLayer -> WingsLayer
        val hasLevelLoadingImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == LEVEL_LOADING_SCREEN }
        var handledReceivingImport = false
        for (imp in unit.imports.toList()) {
            if (imp.isStatic || imp.isAsterisk) continue
            when (imp.nameAsString) {
                CLIENT_INPUT_OLD -> {
                    val usedInCode = unit.types.any { td ->
                        td.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "Input" } ||
                            td.findAll(NameExpr::class.java).any { it.nameAsString == "Input" }
                    }
                    if (usedInCode) {
                        actions += imp to { imp.setName(CLIENT_INPUT_NEW) }
                    } else {
                        actions += imp to { imp.remove() }
                    }
                }
                RECEIVING_LEVEL_SCREEN -> {
                    if (hasLevelLoadingImport || handledReceivingImport) {
                        actions += imp to { imp.remove() }
                    } else {
                        handledReceivingImport = true
                        actions += imp to { imp.setName(LEVEL_LOADING_SCREEN) }
                    }
                }
                PANORAMA_RENDERER -> {
                    actions += imp to { imp.setName(PANORAMA_NEW) }
                }
                ELYTRA_LAYER -> {
                    actions += imp to { imp.setName(WINGS_LAYER) }
                }
            }
        }

        // Type references: Input -> ClientInput, ReceivingLevelScreen -> LevelLoadingScreen, PanoramaRenderer -> Panorama, ElytraLayer -> WingsLayer
        var addedLevelLoadingImport = hasLevelLoadingImport || hasReceivingImport
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            val qn = resolveTypeFqn(t)
            when {
                t.nameAsString == "Input" && (qn == CLIENT_INPUT_OLD || (qn == null && hasInputImport)) -> {
                    actions += t to {
                        if (t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType(CLIENT_INPUT_NEW.substringBeforeLast('.')))
                        t.setName("ClientInput")
                    }
                }
                t.nameAsString == "ReceivingLevelScreen" && (qn == RECEIVING_LEVEL_SCREEN || (qn == null && hasReceivingImport)) -> {
                    actions += t to {
                        if (t.scope.isPresent) {
                            t.setScope(StaticJavaParser.parseClassOrInterfaceType(LEVEL_LOADING_SCREEN.substringBeforeLast('.')))
                        } else if (!addedLevelLoadingImport) {
                            addedLevelLoadingImport = true
                            unit.addImport(LEVEL_LOADING_SCREEN)
                        }
                        t.setName("LevelLoadingScreen")
                    }
                }
                t.nameAsString == "PanoramaRenderer" && (qn == PANORAMA_RENDERER || (qn == null && hasPanoramaImport)) -> {
                    actions += t to {
                        if (t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType(PANORAMA_NEW.substringBeforeLast('.')))
                        t.setName("Panorama")
                    }
                }
                t.nameAsString == "ElytraLayer" && (qn == ELYTRA_LAYER || (qn == null && hasElytraLayerImport)) -> {
                    actions += t to {
                        if (t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType(WINGS_LAYER.substringBeforeLast('.')))
                        t.setName("WingsLayer")
                    }
                }
            }
        }

        // JEI wildcard setCustomRenderer(getFluidHelper().getFluidIngredientType(), new FluidStateRenderer<>(...))
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "setCustomRenderer" && call.arguments.size == 2 && call.scope.isPresent) {
                val arg1 = call.getArgument(1)
                val isFluidRenderer = (arg1 is ObjectCreationExpr && arg1 in trackedFluidCreations) ||
                    arg1.toString().let { it.contains("FluidStateRenderer") || it.contains("FluidStateIngredientRenderer") }
                if (isFluidRenderer) {
                    val scope = call.scope.get()
                    jeiHelperUsed = true
                    val helper = jeiCompatFqn(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(helper),
                                "setCustomRendererUnsafe",
                                NodeList<Expression>(scope.clone(), call.getArgument(0).clone(), arg1.clone())
                            )
                        )
                    }
                    continue
                }
            }
        }

        // SplashRenderer constructors (String -> Component) & render(GuiGraphics, int, Font, int) -> extractRenderState bridge
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val decl = runCatching { cls.resolve() }.getOrNull()
            val isSplashSubclass = decl != null && isSubtype(decl, SPLASH_RENDERER) && decl.qualifiedName != SPLASH_RENDERER ||
                cls.extendedTypes.any { it.nameAsString == "SplashRenderer" }
            if (!isSplashSubclass) continue
            for (ctor in cls.constructors) {
                val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                if (superCall.isThis || superCall.arguments.size != 1) continue
                val arg0 = superCall.getArgument(0)
                val argType = runCatching { arg0.calculateResolvedType().describe() }.getOrNull()
                if (arg0 is StringLiteralExpr || argType == "java.lang.String") {
                    actions += arg0 to {
                        val orig = arg0.clone()
                        arg0.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression("net.minecraft.network.chat.Component"),
                                "literal",
                                NodeList<Expression>(orig)
                            )
                        )
                    }
                }
            }
            val legacyRender = cls.methods.firstOrNull { m ->
                m.nameAsString == "render" && m.parameters.size == 4 && m.type.isVoidType &&
                    m.getParameter(1).typeAsString == "int" && m.getParameter(3).typeAsString == "int"
            }
            if (legacyRender != null && cls.methods.none { it.nameAsString == "extractRenderState" && it.parameters.size == 4 }) {
                actions += cls to {
                    cls.addMember(
                        StaticJavaParser.parseMethodDeclaration(
                            "@Override public void extractRenderState(net.minecraft.client.gui.GuiGraphicsExtractor modporterGfx, " +
                                "int modporterWidth, net.minecraft.client.gui.Font modporterFont, float modporterAlpha) { " +
                                "this.render(modporterGfx, modporterWidth, modporterFont, net.minecraft.util.Mth.ceil(modporterAlpha * 255.0F) << 24); }"
                        )
                    )
                }
            }
        }

        // MethodReferenceExpr: ChestRenderer::createSingleBodyLayer / createDoubleBodyLeftLayer / createDoubleBodyRightLayer
        var replacedChestModelRef = false
        for (mref in unit.findAll(MethodReferenceExpr::class.java)) {
            if (mref.identifier in setOf("createSingleBodyLayer", "createDoubleBodyLeftLayer", "createDoubleBodyRightLayer")) {
                val scType = (mref.scope as? com.github.javaparser.ast.expr.TypeExpr)?.type
                if (scType?.asString()?.endsWith("ChestRenderer") == true) {
                    replacedChestModelRef = true
                    actions += mref to {
                        mref.setScope(
                            com.github.javaparser.ast.expr.TypeExpr(
                                StaticJavaParser.parseClassOrInterfaceType(CHEST_MODEL)
                            )
                        )
                    }
                }
            }
        }
        if (replacedChestModelRef) {
            actions += unit to {
                if (unit.types.none { td ->
                        td.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ChestRenderer" } ||
                            td.findAll(NameExpr::class.java).any { it.nameAsString == "ChestRenderer" }
                    }
                ) {
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == CHEST_RENDERER }.toList().forEach { it.remove() }
                }
            }
        }

        // ObjectCreationExpr: 6-arg PlayerSkin(...) -> 5-arg PlayerSkin(ClientAsset.Texture, ...)
        for (oce in unit.findAll(ObjectCreationExpr::class.java)) {
            if (oce.arguments.size != 6 || oce.type.nameAsString != "PlayerSkin") continue
            val createdFqn = resolveTypeFqn(oce.type) ?: if (unit.imports.any { it.nameAsString in setOf(PLAYER_SKIN_OLD, PLAYER_SKIN_NEW) }) PLAYER_SKIN_NEW else null
            if (createdFqn !in setOf(PLAYER_SKIN_OLD, PLAYER_SKIN_NEW)) continue
            uiHelperUsed = true
            val uiHelper = uiCompatFqn(project)
            fun assetExpr(e: Expression): Expression {
                if (e is MethodCallExpr && e.nameAsString == "texturePath" && e.arguments.isEmpty() && e.scope.isPresent) {
                    return e.scope.get().clone()
                }
                if (e is MethodCallExpr && e.nameAsString == "elytraTexture" && e.arguments.isEmpty() && e.scope.isPresent) {
                    return MethodCallExpr(e.scope.get().clone(), "elytra")
                }
                if (e is MethodCallExpr && e.nameAsString == "capeTexture" && e.arguments.isEmpty() && e.scope.isPresent) {
                    return MethodCallExpr(e.scope.get().clone(), "cape")
                }
                return MethodCallExpr(StaticJavaParser.parseExpression(uiHelper), "skinTexture", NodeList<Expression>(e.clone()))
            }
            actions += oce to {
                val bodyExpr = assetExpr(oce.getArgument(0))
                val capeExpr = assetExpr(oce.getArgument(2))
                val elytraExpr = assetExpr(oce.getArgument(3))
                val modelExpr = oce.getArgument(4).clone()
                val secureExpr = oce.getArgument(5).clone()
                oce.setType(StaticJavaParser.parseClassOrInterfaceType(PLAYER_SKIN_NEW))
                oce.setArguments(NodeList<Expression>(bodyExpr, capeExpr, elytraExpr, modelExpr, secureExpr))
            }
        }

        // MethodCallExpr: Cumulus, ModelManager#getAtlas, ArmorTrim#outer/innerTexture, Minecraft#forceSetScreen/disconnect,
        // ClientLevelData#getClearColorScale, BiomeSpecialEffects#getFogColor, InventoryScreen.renderEntityInInventory, Panorama#render
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when (call.nameAsString) {
                "panorama" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val arg0 = call.getArgument(0)
                    if (arg0 !is LambdaExpr && arg0 !is MethodReferenceExpr) {
                        val owner = resolveMethodOwner(call) ?: resolveExprFqn(call.scope.get())
                        if (owner == CUMULUS_MENU_PROPS || (owner == null && hasCumulusImport)) {
                            actions += arg0 to {
                                arg0.replace(
                                    StaticJavaParser.parseExpression<Expression>("() -> (${arg0.clone()})")
                                )
                            }
                        }
                    }
                }
                "setCustomSplash" -> if (call.arguments.size == 3 && call.scope.isPresent) {
                    val owner = resolveMethodOwner(call) ?: resolveExprFqn(call.scope.get())
                    if (owner == CUMULUS_MENU_HELPER || (owner == null && hasCumulusImport)) {
                        val arg2 = call.getArgument(2)
                        val arg2Type = runCatching { arg2.calculateResolvedType().describe() }.getOrNull()
                        if (arg2 is StringLiteralExpr || arg2Type == "java.lang.String") {
                            actions += arg2 to {
                                arg2.replace(
                                    MethodCallExpr(
                                        StaticJavaParser.parseExpression("net.minecraft.network.chat.Component"),
                                        "literal",
                                        NodeList<Expression>(arg2.clone())
                                    )
                                )
                            }
                        }
                    }
                }
                "cumulus\$getSplash" -> if (call.arguments.isEmpty()) {
                    val parent = call.parentNode.orElse(null) as? MethodCallExpr
                    if (parent?.nameAsString != "getString") {
                        actions += call to {
                            call.replace(MethodCallExpr(call.clone(), "getString"))
                        }
                    }
                }
                "getAtlas" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val scope = call.scope.get()
                    val owner = resolveMethodOwner(call) ?: resolveExprFqn(scope)
                    if (owner == MODEL_MANAGER || (scope is MethodCallExpr && scope.nameAsString == "getModelManager")) {
                        actions += call to {
                            call.replace(
                                MethodCallExpr(
                                    MethodCallExpr(
                                        StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance()"),
                                        "getAtlasManager"
                                    ),
                                    "getAtlasOrThrow",
                                    NodeList<Expression>(call.getArgument(0).clone())
                                )
                            )
                        }
                    }
                }
                "outerTexture", "innerTexture" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val owner = resolveMethodOwner(call) ?: resolveExprFqn(call.scope.get())
                    val arg0Fqn = resolveExprFqn(call.getArgument(0))
                    val scopeRaw = runCatching { call.scope.get().calculateResolvedType() }.getOrNull()
                    val arg0Raw = runCatching { call.getArgument(0).calculateResolvedType() }.getOrNull()
                    val handledByArmorMaterials = scopeRaw?.isReferenceType == true &&
                        scopeRaw.asReferenceType().qualifiedName == ARMOR_TRIM_OLD &&
                        arg0Raw?.isReferenceType == true &&
                        arg0Raw.asReferenceType().qualifiedName in setOf("net.minecraft.core.Holder", "net.minecraft.core.Holder.Reference", "net.neoforged.neoforge.registries.DeferredHolder") &&
                        arg0Raw.asReferenceType().typeParametersValues().firstOrNull()?.describe() == "net.minecraft.world.item.ArmorMaterial"
                    val looksLikeTrim = !handledByArmorMaterials &&
                        (owner == ARMOR_TRIM_OLD || owner == ARMOR_TRIM_NEW || hasArmorTrimImport) &&
                        (arg0Fqn?.endsWith(".LegacyArmorMaterial") == true || call.getArgument(0).toString().endsWith(".getMaterial()"))
                    if (looksLikeTrim) {
                        val layer = if (call.nameAsString == "innerTexture") "HUMANOID_LEGGINGS" else "HUMANOID"
                        actions += call to {
                            if (call.nameAsString !in setOf("outerTexture", "innerTexture") || call.arguments.size != 1) return@to
                            val mat = call.getArgument(0).clone()
                            call.setName("layerAssetId")
                            call.setArguments(
                                NodeList<Expression>(
                                    StaticJavaParser.parseExpression("net.minecraft.client.resources.model.EquipmentClientInfo.LayerType.$layer.trimAssetPrefix()"),
                                    MethodCallExpr(MethodCallExpr(mat, "value"), "assetId")
                                )
                            )
                        }
                    }
                }
                "forceSetScreen" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val scope = call.scope.get()
                    val owner = resolveMethodOwner(call) ?: resolveExprFqn(scope)
                    if (owner == MINECRAFT || scope.toString().endsWith("minecraft") || scope.toString().contains("Minecraft.getInstance")) {
                        uiHelperUsed = true
                        val uiHelper = uiCompatFqn(project)
                        actions += call to {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(uiHelper),
                                    "forceSetScreen",
                                    NodeList<Expression>(scope.clone(), call.getArgument(0).clone())
                                )
                            )
                        }
                    }
                }
                "disconnect" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val owner = resolveMethodOwner(call) ?: resolveExprFqn(call.scope.get())
                    val arg0Fqn = resolveExprFqn(call.getArgument(0))
                    if (owner == MINECRAFT && (arg0Fqn == null || arg0Fqn != "net.minecraft.network.chat.Component")) {
                        actions += call to {
                            call.addArgument(StaticJavaParser.parseExpression("false"))
                        }
                    }
                }
                "getClearColorScale" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    val scope = call.scope.get()
                    val owner = resolveMethodOwner(call) ?: resolveExprFqn(scope)
                    if (owner == CLIENT_LEVEL_DATA) {
                        uiHelperUsed = true
                        val uiHelper = uiCompatFqn(project)
                        actions += call to {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(uiHelper),
                                    "getClearColorScale",
                                    NodeList<Expression>(scope.clone())
                                )
                            )
                        }
                    }
                }
                "getFogColor" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    val sc = call.scope.get() as? MethodCallExpr
                    if (sc != null && sc.nameAsString in setOf("getModifiedSpecialEffects", "getSpecialEffects") &&
                        sc.arguments.isEmpty() && sc.scope.isPresent
                    ) {
                        val biomeHolderCall = sc.scope.get()
                        val useDirectHolder = biomeHolderCall is MethodCallExpr && biomeHolderCall.nameAsString == "value"
                        if (!useDirectHolder) {
                            val owner = resolveMethodOwner(call) ?: resolveExprFqn(sc)
                            if (owner != BIOME_SPECIAL_EFFECTS) continue
                        }
                        uiHelperUsed = true
                        val uiHelper = uiCompatFqn(project)
                        actions += call to {
                            val innerExpr = biomeHolderCall.clone()
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(uiHelper),
                                    "getFogColor",
                                    NodeList<Expression>(innerExpr)
                                )
                            )
                        }
                    }
                }
                "renderEntityInInventory" -> if (call.arguments.size == 8 && call.scope.isPresent) {
                    val owner = resolveMethodOwner(call)
                    val scopeName = (call.scope.get() as? NameExpr)?.nameAsString
                    if (owner == INVENTORY_SCREEN || scopeName == "InventoryScreen") {
                        uiHelperUsed = true
                        val uiHelper = uiCompatFqn(project)
                        actions += call to {
                            call.setScope(StaticJavaParser.parseExpression(uiHelper))
                        }
                    }
                }
                "render" -> if (call.arguments.size == 5 && call.scope.isPresent) {
                    val owner = resolveMethodOwner(call) ?: resolveExprFqn(call.scope.get())
                    if (owner == PANORAMA_RENDERER || owner == PANORAMA_NEW) {
                        actions += call to {
                            call.setName("extractRenderState")
                            call.setArguments(
                                NodeList<Expression>(
                                    call.getArgument(0).clone(),
                                    call.getArgument(1).clone(),
                                    call.getArgument(2).clone(),
                                    StaticJavaParser.parseExpression("true")
                                )
                            )
                        }
                    }
                }
                "connect" -> if (call.arguments.size == 3) {
                    val owner = resolveMethodOwner(call)
                    val arg1Fqn = resolveExprFqn(call.getArgument(1))
                    if (owner == "net.minecraft.client.quickplay.QuickPlay" &&
                        arg1Fqn == "net.minecraft.client.main.GameConfig.QuickPlayData"
                    ) {
                        val arg1 = call.getArgument(1)
                        actions += call to {
                            call.setArgument(1, MethodCallExpr(arg1.clone(), "variant"))
                        }
                    }
                }
                "say" -> if (call.arguments.size == 2) {
                    val owner = resolveMethodOwner(call)
                    if (owner == "com.mojang.text2speech.Narrator") {
                        actions += call to {
                            call.addArgument(
                                StaticJavaParser.parseExpression(
                                    "net.minecraft.client.Minecraft.getInstance().options.getFinalSoundSourceVolume(net.minecraft.sounds.SoundSource.VOICE)"
                                )
                            )
                        }
                    }
                }
            }
        }

        // new PanoramaRenderer(Screen.CUBE_MAP) -> new Panorama(); new FocusableTextWidget(...) -> FocusableTextWidget.builder(...)...build()
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent) continue
            val createdFqn = resolveTypeFqn(creation.type)
            if (creation.arguments.size == 1 &&
                (createdFqn == PANORAMA_RENDERER || (createdFqn == null && creation.type.nameAsString == "PanoramaRenderer" && hasPanoramaImport))
            ) {
                val arg0 = creation.getArgument(0)
                val isScreenCubeMap = when (arg0) {
                    is FieldAccessExpr -> arg0.nameAsString == "CUBE_MAP" &&
                        arg0.scope.toString() in setOf("Screen", "net.minecraft.client.gui.screens.Screen")
                    is NameExpr -> arg0.nameAsString == "CUBE_MAP" &&
                        runCatching { arg0.resolve().asField().declaringType().qualifiedName }.getOrNull() ==
                        "net.minecraft.client.gui.screens.Screen"
                    else -> false
                }
                if (isScreenCubeMap) {
                    actions += creation to {
                        creation.arguments.clear()
                    }
                }
            } else if (createdFqn == "net.minecraft.client.gui.components.FocusableTextWidget" && creation.arguments.size in 3..5) {
                val args = creation.arguments
                actions += creation to {
                    val maxWidth = args[0].clone()
                    val message = args[1].clone()
                    val font = args[2].clone()
                    val builderExpr: Expression = when (args.size) {
                        3 -> MethodCallExpr(
                            MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.client.gui.components.FocusableTextWidget"), "builder", NodeList(message, font)),
                            "maxWidth", NodeList(maxWidth)
                        )
                        4 -> MethodCallExpr(
                            MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.client.gui.components.FocusableTextWidget"), "builder", NodeList(message, font, args[3].clone())),
                            "maxWidth", NodeList(maxWidth)
                        )
                        else -> MethodCallExpr(
                            MethodCallExpr(
                                MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.client.gui.components.FocusableTextWidget"), "builder", NodeList(message, font, args[4].clone())),
                                "maxWidth", NodeList(maxWidth)
                            ),
                            "alwaysShowBorder", NodeList(args[3].clone())
                        )
                    }
                    check(creation.replace(MethodCallExpr(builderExpr, "build")))
                }
            }
        }

        // Client Mixins: AbstractClientPlayerMixin, PanoramaRendererMixin, ElytraLayerMixin, AdvancementToastMixin, BossHealthOverlayMixin, CreateWorldScreenMixin, ItemInHandRendererMixin, LogoRendererMixin, PauseScreenMixin, SplashRendererMixin, TippableArrowRendererMixin, TitleScreenMixin, JEI GuiEventHandlerMixin
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixin = cls.annotations.firstOrNull { it.nameAsString.endsWith("Mixin") } ?: continue
            val targetFqns = mixin.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).mapNotNull { ce ->
                (ce.type as? ClassOrInterfaceType)?.let { resolveTypeFqn(it) } ?: ce.type.asString()
            }
            if (targetFqns.any { it == ABSTRACT_CLIENT_PLAYER || it == "AbstractClientPlayer" }) {
                for (m in cls.methods) {
                    for (ann in m.annotations) {
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            if ("Lnet/minecraft/client/resources/PlayerSkin;" in lit.asString()) {
                                actions += lit to {
                                    lit.setValue(lit.asString().replace("Lnet/minecraft/client/resources/PlayerSkin;", "Lnet/minecraft/world/entity/player/PlayerSkin;"))
                                }
                            }
                        }
                    }
                }
            }
            if (targetFqns.any { it == PANORAMA_RENDERER || it == PANORAMA_NEW || it == "PanoramaRenderer" || it == "Panorama" }) {
                for (m in cls.methods) {
                    val inject = m.annotations.firstOrNull { it.nameAsString.endsWith("Inject") } as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
                    val methodPair = inject.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                    val methodLit = methodPair.value as? StringLiteralExpr ?: continue
                    if (!methodLit.asString().startsWith("render(") && methodLit.asString() != "render") continue
                    if (m.parameters.size != 6) continue
                    val p3 = m.getParameter(3).nameAsString
                    val p4 = m.getParameter(4).nameAsString
                    val body = m.body.orElse(null) ?: continue
                    val readsDeltas = body.findAll(NameExpr::class.java).any { it.nameAsString == p3 || it.nameAsString == p4 }
                    if (!readsDeltas) {
                        actions += m to {
                            methodLit.setValue("extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIZ)V")
                            m.setName("extractRenderState")
                            m.getParameter(3).setType("boolean")
                            m.getParameter(3).setName("modporterShouldSpin")
                            m.getParameter(4).remove()
                        }
                    }
                }
            }
            if (targetFqns.any { it == ELYTRA_LAYER || it == WINGS_LAYER || it == "ElytraLayer" || it == "WingsLayer" }) {
                val wearerFqn = "${pkgPrefix(project)}.client.entity.LegacyArmorWearer"
                for (m in cls.methods) {
                    val inject = m.annotations.firstOrNull { it.nameAsString.endsWith("Inject") } as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
                    val methodPair = inject.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                    val methodLit = methodPair.value as? StringLiteralExpr ?: continue
                    if (!methodLit.asString().startsWith("getElytraTexture")) continue
                    if (m.parameters.size != 3) continue
                    val stackName = m.getParameter(0).nameAsString
                    val entityName = m.getParameter(1).nameAsString
                    actions += cls to {
                        cls.typeParameters.clear()
                        inject.pairs.removeIf { it.nameAsString == "remap" }
                        methodLit.setValue("getPlayerElytraTexture(Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;)Lnet/minecraft/resources/Identifier;")
                        if (!m.isStatic) m.addModifier(Modifier.Keyword.STATIC)
                        val cirParam = m.getParameter(2).clone()
                        cirParam.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "ResourceLocation" }.forEach {
                            it.setName("Identifier")
                        }
                        m.setParameters(
                            NodeList<Parameter>(
                                Parameter(StaticJavaParser.parseType("net.minecraft.client.renderer.entity.state.HumanoidRenderState"), "modporterRenderState"),
                                cirParam
                            )
                        )
                        m.body.ifPresent { b ->
                            b.addStatement(0, StaticJavaParser.parseStatement("net.minecraft.world.entity.LivingEntity $entityName = $wearerFqn.current();"))
                            b.addStatement(0, StaticJavaParser.parseStatement("net.minecraft.world.item.ItemStack $stackName = modporterRenderState.chestEquipment;"))
                        }
                    }
                }
            }
            if (targetFqns.any { it == ADVANCEMENT_TOAST || it == "AdvancementToast" }) {
                for (f in cls.fields) {
                    if (f.variables.any { it.nameAsString == "playedSound" }) {
                        val shadowAnn = f.annotations.firstOrNull { it.nameAsString.endsWith("Shadow") }
                        if (shadowAnn != null) {
                            actions += shadowAnn to {
                                shadowAnn.replace(StaticJavaParser.parseAnnotation("@org.spongepowered.asm.mixin.Unique"))
                            }
                        }
                    }
                }
                for (m in cls.methods) {
                    val inject = m.annotations.firstOrNull { it.nameAsString.endsWith("Inject") } as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
                    val methodPair = inject.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                    val methodLit = methodPair.value as? StringLiteralExpr ?: continue
                    if (!methodLit.asString().startsWith("render(") || m.parameters.size != 4) continue
                    val ciParam = m.getParameter(3).nameAsString
                    val readsCir = m.body.map { b -> b.findAll(NameExpr::class.java).any { it.nameAsString == ciParam } }.orElse(false)
                    if (readsCir) continue
                    actions += m to {
                        inject.replace(StaticJavaParser.parseAnnotation(
                            "@org.spongepowered.asm.mixin.injection.Inject(at = @org.spongepowered.asm.mixin.injection.At(\"HEAD\"), method = \"update(Lnet/minecraft/client/gui/components/toasts/ToastManager;J)V\")"
                        ))
                        val toastParamName = m.getParameter(1).nameAsString
                        val timeParam = m.getParameter(2).clone()
                        m.setParameters(
                            NodeList<Parameter>(
                                Parameter(StaticJavaParser.parseType("net.minecraft.client.gui.components.toasts.ToastManager"), toastParamName),
                                timeParam,
                                Parameter(StaticJavaParser.parseType("org.spongepowered.asm.mixin.injection.callback.CallbackInfo"), "modporterCi")
                            )
                        )
                        if (cls.methods.none { it.nameAsString == "modporter\$suppressVanillaSound" }) {
                            cls.addMember(StaticJavaParser.parseBodyDeclaration(
                                "@org.spongepowered.asm.mixin.injection.Inject(at = @org.spongepowered.asm.mixin.injection.At(\"HEAD\"), method = \"getSoundEvent()Lnet/minecraft/sounds/SoundEvent;\", cancellable = true) " +
                                    "private void modporter\$suppressVanillaSound(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.sounds.SoundEvent> cir) { " +
                                    "if (this.playedSound) cir.setReturnValue(null); }"
                            ))
                        }
                    }
                }
            }
            if (targetFqns.any { it == BOSS_HEALTH_OVERLAY || it == "BossHealthOverlay" }) {
                for (m in cls.methods) {
                    val modVar = m.annotations.firstOrNull { it.nameAsString.endsWith("ModifyVariable") } as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
                    val methodLit = modVar.pairs.firstOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                    if (methodLit.asString() != "render(Lnet/minecraft/client/gui/GuiGraphics;)V") continue
                    val indexPair = modVar.pairs.firstOrNull { it.nameAsString == "index" }
                    actions += modVar to {
                        methodLit.setValue("extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V")
                        if (indexPair != null && indexPair.value.toString() == "7") {
                            indexPair.setValue(IntegerLiteralExpr("8"))
                        }
                    }
                }
            }
            if (targetFqns.any { it == CREATE_WORLD_SCREEN || it == "CreateWorldScreen" }) {
                for (m in cls.methods) {
                    val inject = m.annotations.firstOrNull { it.nameAsString.endsWith("Inject") } as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
                    val methodLit = inject.pairs.firstOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                    if (methodLit.asString() != "openFresh(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/gui/screens/Screen;)V") continue
                    if (m.parameters.size != 3) continue
                    val screenName = m.getParameter(1).nameAsString
                    val readsScreen = m.body.map { b -> b.findAll(NameExpr::class.java).any { it.nameAsString == screenName } }.orElse(false)
                    if (!readsScreen) {
                        actions += m to {
                            methodLit.setValue("openFresh(Lnet/minecraft/client/Minecraft;Ljava/lang/Runnable;Lnet/minecraft/client/gui/screens/worldselection/CreateWorldCallback;)V")
                            val mcParam = m.getParameter(0).clone()
                            val ciParam = m.getParameter(2).clone()
                            m.setParameters(
                                NodeList<Parameter>(
                                    mcParam,
                                    Parameter(StaticJavaParser.parseType("java.lang.Runnable"), "modporterOnClose"),
                                    Parameter(StaticJavaParser.parseType("net.minecraft.client.gui.screens.worldselection.CreateWorldCallback"), "modporterCallback"),
                                    ciParam
                                )
                            )
                        }
                    }
                }
            }
            if (targetFqns.any { it == ITEM_IN_HAND_RENDERER || it == "ItemInHandRenderer" }) {
                for (m in cls.methods) {
                    for (ann in m.annotations) {
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            if ("Lnet/minecraft/client/renderer/MultiBufferSource;" in lit.asString()) {
                                actions += lit to {
                                    lit.setValue(lit.asString().replace("Lnet/minecraft/client/renderer/MultiBufferSource;", "Lnet/minecraft/client/renderer/SubmitNodeCollector;"))
                                }
                            }
                        }
                    }
                    for (p in m.parameters) {
                        if (p.type.asString().substringAfterLast('.') == "MultiBufferSource") {
                            actions += p to {
                                p.setType(StaticJavaParser.parseType("net.minecraft.client.renderer.SubmitNodeCollector"))
                            }
                        }
                    }
                }
            }
            if (targetFqns.any { it == LOGO_RENDERER || it == "LogoRenderer" }) {
                for (m in cls.methods) {
                    val wrapOp = m.annotations.firstOrNull { it.nameAsString.endsWith("WrapOperation") } as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
                    val methodLit = wrapOp.pairs.firstOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                    if (methodLit.asString() != "renderLogo(Lnet/minecraft/client/gui/GuiGraphics;IFI)V" || m.parameters.size != 11) continue
                    val targetLit = wrapOp.pairs.firstOrNull { it.nameAsString == "at" }
                        ?.findAll(StringLiteralExpr::class.java)
                        ?.firstOrNull { "GuiGraphics" in it.asString() && "blit(" in it.asString() }
                    actions += m to {
                        methodLit.setValue("extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IFI)V")
                        targetLit?.setValue("Lnet/minecraft/client/gui/GuiGraphicsExtractor;blit(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIII)V")
                        val p0 = m.getParameter(0).clone()
                        if (p0.type.asString().substringAfterLast('.') == "GuiGraphics") {
                            p0.setType(StaticJavaParser.parseType("net.minecraft.client.gui.GuiGraphicsExtractor"))
                        }
                        val nextParams = NodeList<Parameter>(
                            p0,
                            Parameter(StaticJavaParser.parseType("com.mojang.blaze3d.pipeline.RenderPipeline"), "modporterPipeline")
                        )
                        for (idx in 1 until 10) {
                            nextParams.add(m.getParameter(idx).clone())
                        }
                        nextParams.add(Parameter(PrimitiveType.intType(), "modporterColor"))
                        nextParams.add(m.getParameter(10).clone())
                        m.setParameters(nextParams)
                        m.body.ifPresent { b ->
                            for (origCall in b.findAll(MethodCallExpr::class.java)) {
                                if (origCall.nameAsString == "call" && origCall.arguments.size == 10) {
                                    origCall.arguments.add(1, NameExpr("modporterPipeline"))
                                    origCall.arguments.add(NameExpr("modporterColor"))
                                }
                            }
                        }
                    }
                }
            }
            if (targetFqns.any { it == PAUSE_SCREEN || it == "PauseScreen" }) {
                for (m in cls.methods) {
                    val inject = m.annotations.firstOrNull { it.nameAsString.endsWith("Inject") } as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
                    val methodLit = inject.pairs.firstOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                    if (methodLit.asString() != "onDisconnect()V") continue
                    val atPair = inject.pairs.firstOrNull { it.nameAsString == "at" }
                    val isJoinMpTarget = atPair?.findAll(StringLiteralExpr::class.java)?.any { "JoinMultiplayerScreen" in it.asString() } == true
                    val isHead = !isJoinMpTarget && atPair?.findAll(StringLiteralExpr::class.java)?.any { it.asString() == "HEAD" } == true
                    when {
                        isHead -> actions += m to { methodLit.setValue("lambda\$createPauseMenu\$8()V") }
                        isJoinMpTarget -> actions += m to {
                            inject.replace(StaticJavaParser.parseAnnotation(
                                "@org.spongepowered.asm.mixin.injection.Inject(at = @org.spongepowered.asm.mixin.injection.At(\"TAIL\"), method = \"lambda\$createPauseMenu\$8()V\")"
                            ))
                            m.body.ifPresent { b ->
                                for (st in b.findAll(ExpressionStmt::class.java).toList()) {
                                    val c = st.expression as? MethodCallExpr ?: continue
                                    if (c.nameAsString == "cancel" && c.arguments.isEmpty()) st.remove()
                                }
                                val topIf = b.statements.firstOrNull { it is IfStmt } as? IfStmt
                                if (topIf != null) {
                                    val checkExpr = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                                        "net.minecraft.client.Minecraft.getInstance().screen instanceof net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen"
                                    )
                                    topIf.setCondition(BinaryExpr(EnclosedExpr(topIf.condition.clone()), checkExpr, BinaryExpr.Operator.AND))
                                }
                            }
                        }
                    }
                }
            }
            if (targetFqns.any { it == SPLASH_RENDERER || it == "SplashRenderer" }) {
                for (m in cls.methods) {
                    val wrapOp = m.annotations.firstOrNull { it.nameAsString.endsWith("WrapOperation") } as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
                    val methodLit = wrapOp.pairs.firstOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                    if (methodLit.asString() != "render(Lnet/minecraft/client/gui/GuiGraphics;ILnet/minecraft/client/gui/Font;I)V" || m.parameters.size != 5) continue
                    val targetLit = wrapOp.pairs.firstOrNull { it.nameAsString == "at" }
                        ?.findAll(StringLiteralExpr::class.java)
                        ?.firstOrNull { "PoseStack" in it.asString() && "translate" in it.asString() }
                    actions += m to {
                        methodLit.setValue("extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;ILnet/minecraft/client/gui/Font;F)V")
                        targetLit?.setValue("Lorg/joml/Matrix3x2f;translate(FF)Lorg/joml/Matrix3x2f;")
                        m.setType(StaticJavaParser.parseType("org.joml.Matrix3x2f"))
                        val p0Name = m.getParameter(0).nameAsString
                        val p1 = m.getParameter(1).clone()
                        val p2 = m.getParameter(2).clone()
                        val opName = m.getParameter(4).nameAsString
                        m.setParameters(
                            NodeList<Parameter>(
                                Parameter(StaticJavaParser.parseType("org.joml.Matrix3x2f"), p0Name),
                                p1,
                                p2,
                                Parameter(StaticJavaParser.parseType("com.llamalad7.mixinextras.injector.wrapoperation.Operation<org.joml.Matrix3x2f>"), opName)
                            )
                        )
                        m.body.ifPresent { b ->
                            for (st in b.findAll(ExpressionStmt::class.java).toList()) {
                                val c = st.expression as? MethodCallExpr ?: continue
                                if (c.nameAsString == "call" && c.arguments.size == 4) {
                                    st.replace(
                                        ReturnStmt(
                                            MethodCallExpr(
                                                c.scope.orElse(null)?.clone(),
                                                "call",
                                                NodeList<Expression>(c.getArgument(0).clone(), c.getArgument(1).clone(), c.getArgument(2).clone())
                                            )
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (targetFqns.any { it == TIPPABLE_ARROW_RENDERER || it == "TippableArrowRenderer" }) {
                for (m in cls.methods) {
                    val inject = m.annotations.firstOrNull { it.nameAsString.endsWith("Inject") } as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
                    val methodLit = inject.pairs.firstOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                    if (methodLit.asString() != "getTextureLocation(Lnet/minecraft/world/entity/projectile/Arrow;)Lnet/minecraft/resources/ResourceLocation;" || m.parameters.size != 2) continue
                    val entityName = m.getParameter(0).nameAsString
                    actions += cls to {
                        if (cls.fields.none { f -> f.variables.any { it.nameAsString == "MODPORTER_ARROWS" } }) {
                            cls.addMember(StaticJavaParser.parseBodyDeclaration(
                                "@org.spongepowered.asm.mixin.Unique private static final java.util.Map<net.minecraft.client.renderer.entity.state.TippableArrowRenderState, net.minecraft.world.entity.projectile.arrow.Arrow> MODPORTER_ARROWS = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());"
                            ))
                        }
                        if (cls.methods.none { it.nameAsString == "modporter\$captureArrow" }) {
                            cls.addMember(StaticJavaParser.parseBodyDeclaration(
                                "@org.spongepowered.asm.mixin.injection.Inject(at = @org.spongepowered.asm.mixin.injection.At(\"HEAD\"), method = \"extractRenderState(Lnet/minecraft/world/entity/projectile/arrow/Arrow;Lnet/minecraft/client/renderer/entity/state/TippableArrowRenderState;F)V\") " +
                                    "private void modporter\$captureArrow(net.minecraft.world.entity.projectile.arrow.Arrow modporterEntity, net.minecraft.client.renderer.entity.state.TippableArrowRenderState modporterState, float modporterPartialTick, org.spongepowered.asm.mixin.injection.callback.CallbackInfo modporterCi) { " +
                                    "MODPORTER_ARROWS.put(modporterState, modporterEntity); }"
                            ))
                        }
                        methodLit.setValue("getTextureLocation(Lnet/minecraft/client/renderer/entity/state/TippableArrowRenderState;)Lnet/minecraft/resources/Identifier;")
                        val cirParam = m.getParameter(1).clone()
                        cirParam.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "ResourceLocation" }.forEach {
                            it.setName("Identifier")
                        }
                        m.setParameters(
                            NodeList<Parameter>(
                                Parameter(StaticJavaParser.parseType("net.minecraft.client.renderer.entity.state.TippableArrowRenderState"), "modporterState"),
                                cirParam
                            )
                        )
                        m.body.ifPresent { b ->
                            b.addStatement(0, StaticJavaParser.parseStatement("if ($entityName == null) return;"))
                            b.addStatement(0, StaticJavaParser.parseStatement("net.minecraft.world.entity.projectile.arrow.Arrow $entityName = MODPORTER_ARROWS.get(modporterState);"))
                        }
                    }
                }
            }
            if (targetFqns.any { it == TITLE_SCREEN || it == "TitleScreen" }) {
                for (m in cls.methods) {
                    for (ann in m.annotations) {
                        if (!ann.nameAsString.endsWith("WrapOperation") && !ann.nameAsString.endsWith("Inject")) continue
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            if (lit.asString() == "render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V") {
                                actions += lit to { lit.setValue("extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V") }
                            }
                        }
                    }
                }
            }
            if (targetFqns.any { it == JEI_GUI_EVENT_HANDLER || it == "GuiEventHandler" }) {
                for (m in cls.methods) {
                    for (ann in m.annotations) {
                        if (!ann.nameAsString.endsWith("WrapOperation") && !ann.nameAsString.endsWith("Inject")) continue
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            if (lit.asString() == "onDrawScreenPost(Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/gui/GuiGraphics;II)V") {
                                actions += lit to {
                                    lit.setValue("drawPostForeground(Lnet/minecraft/client/gui/screens/Screen;Lmezz/jei/api/gui/handlers/IGuiProperties;Lnet/minecraft/client/gui/GuiGraphicsExtractor;II)V")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun planNitrogenJeiAndThirdPartyModCompat(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ): Set<ObjectCreationExpr> {
        fun resolveTypeFqn(type: ClassOrInterfaceType): String? = runCatching {
            val r = type.resolve()
            if (r.isReferenceType) r.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun resolveMethodOwner(call: MethodCallExpr): String? =
            runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()

        fun resolveExprFqn(expr: Expression): String? = runCatching {
            val r = Neo2612Resolution.type(expr, types)
            if (r.isReferenceType) r.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun isSubtype(decl: ResolvedReferenceTypeDeclaration, targetFqn: String): Boolean =
            decl.qualifiedName == targetFqn ||
                runCatching { decl.allAncestors.any { it.qualifiedName == targetFqn } }.getOrDefault(false)

        val hasJeiBlockRendererImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == NITROGEN_JEI_BLOCK_RENDERER }
        val hasJeiFluidRendererImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == NITROGEN_JEI_FLUID_RENDERER }
        val hasReiServerPluginImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == REI_SERVER_PLUGIN }
        val hasReiBasicDisplayImport = unit.imports.any { !it.isStatic && !it.isAsterisk && (it.nameAsString == REI_BASIC_DISPLAY || it.nameAsString == "$REI_BASIC_DISPLAY.Serializer") }
        val hasCuriosScreenImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == CURIOS_SCREEN_OLD }
        val hasRenderButtonImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == CURIOS_RENDER_BUTTON_OLD }
        val hasCuriosClassImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == CURIOS_OLD_MAIN }
        val hasCosmeticSlotImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == CURIOS_COSMETIC_SLOT }
        val hasCurioSlotImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == CURIOS_SLOT }
        val hasCuriosApiImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == CURIOS_API }
        val hasLootrConfigImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == LOOTR_CONFIG_MANAGER }
        val hasJadeVanillaImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == JADE_VANILLA_PLUGIN }

        // A. Imports rewrite / removal
        for (imp in unit.imports.toList()) {
            if (imp.isStatic || imp.isAsterisk) continue
            when (imp.nameAsString) {
                NITROGEN_JEI_BLOCK_RENDERER -> actions += imp to { imp.setName(NITROGEN_JEI_BLOCK_RENDERER_NEW) }
                NITROGEN_JEI_FLUID_RENDERER -> actions += imp to { imp.setName(NITROGEN_JEI_FLUID_RENDERER_NEW) }
                REI_SERVER_PLUGIN -> actions += imp to { imp.setName(REI_COMMON_PLUGIN) }
                CURIOS_SCREEN_OLD -> actions += imp to { imp.setName(CURIOS_SCREEN_NEW) }
                CURIOS_RENDER_BUTTON_OLD -> actions += imp to { imp.setName(CURIOS_RENDER_BUTTON_NEW) }
                CURIOS_OLD_MAIN, CURIOS_COSMETIC_SLOT, LOOTR_CONFIG_MANAGER -> actions += imp to { imp.remove() }
            }
        }

        // B. ClassOrInterfaceType renames (preserving generic type arguments)
        val trackedFluidCreations = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ObjectCreationExpr, Boolean>())
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            val qn = resolveTypeFqn(t)
            when {
                t.nameAsString == "BlockStateRenderer" && (qn == NITROGEN_JEI_BLOCK_RENDERER || (qn == null && hasJeiBlockRendererImport)) -> {
                    actions += t to {
                        if (t.scope.isPresent) {
                            t.setScope(StaticJavaParser.parseClassOrInterfaceType(NITROGEN_JEI_BLOCK_RENDERER_NEW.substringBeforeLast('.')))
                        }
                        t.setName("BlockStateIngredientRenderer")
                    }
                }
                t.nameAsString == "FluidStateRenderer" && (qn == NITROGEN_JEI_FLUID_RENDERER || (qn == null && hasJeiFluidRendererImport)) -> {
                    val parentOce = (t.parentNode.orElse(null) as? ObjectCreationExpr)?.takeIf { it.type === t }
                    if (parentOce != null) trackedFluidCreations += parentOce
                    actions += t to {
                        if (t.scope.isPresent) {
                            t.setScope(StaticJavaParser.parseClassOrInterfaceType(NITROGEN_JEI_FLUID_RENDERER_NEW.substringBeforeLast('.')))
                        }
                        t.setName("FluidStateIngredientRenderer")
                        if (parentOce != null && t.typeArguments.isEmpty) {
                            t.setTypeArguments(NodeList())
                        }
                    }
                }
                t.nameAsString == "REIServerPlugin" && (qn == REI_SERVER_PLUGIN || (qn == null && hasReiServerPluginImport)) -> {
                    actions += t to {
                        if (t.scope.isPresent) {
                            t.setScope(StaticJavaParser.parseClassOrInterfaceType(REI_COMMON_PLUGIN.substringBeforeLast('.')))
                        }
                        t.setName("REICommonPlugin")
                    }
                }
                t.nameAsString == "CuriosScreen" && t.scope.isPresent && (qn == CURIOS_SCREEN_OLD || (qn == null && hasCuriosScreenImport)) -> {
                    actions += t to {
                        t.setScope(StaticJavaParser.parseClassOrInterfaceType(CURIOS_SCREEN_NEW.substringBeforeLast('.')))
                    }
                }
                t.nameAsString == "RenderButton" && t.scope.isPresent && (qn == CURIOS_RENDER_BUTTON_OLD || (qn == null && hasRenderButtonImport)) -> {
                    actions += t to {
                        t.setScope(StaticJavaParser.parseClassOrInterfaceType(CURIOS_RENDER_BUTTON_NEW.substringBeforeLast('.')))
                    }
                }
            }
        }

        // C. ObjectCreationExpr: RenderButton anonymous class (renderWidget/render -> extractContents) & CurioSlot 8 -> 10 args
        for (oce in unit.findAll(ObjectCreationExpr::class.java)) {
            if (oce.type.nameAsString == "RenderButton" && oce.anonymousClassBody.isPresent) {
                val createdFqn = resolveTypeFqn(oce.type)
                if (createdFqn == CURIOS_RENDER_BUTTON_OLD || createdFqn == CURIOS_RENDER_BUTTON_NEW ||
                    (createdFqn == null && hasRenderButtonImport)
                ) {
                    for (member in oce.anonymousClassBody.get()) {
                        val m = member as? MethodDeclaration ?: continue
                        if (m.nameAsString in setOf("renderWidget", "render") && m.parameters.size == 4) {
                            actions += m to { m.setName("extractContents") }
                        }
                    }
                }
            } else if (oce.type.nameAsString == "CurioSlot" && oce.arguments.size == 8 && !oce.anonymousClassBody.isPresent) {
                val createdFqn = resolveTypeFqn(oce.type)
                if (createdFqn == CURIOS_SLOT || (createdFqn == null && hasCurioSlotImport)) {
                    val rendersExpr = oce.getArgument(6)
                    val activeStatesExpr: Expression = (rendersExpr as? MethodCallExpr)
                        ?.takeIf { it.nameAsString == "getRenders" && it.arguments.isEmpty() && it.scope.isPresent }
                        ?.let { MethodCallExpr(it.scope.get().clone(), "getActiveStates") }
                        ?: StaticJavaParser.parseExpression("net.minecraft.core.NonNullList.create()")
                    actions += oce to {
                        oce.arguments.add(7, activeStatesExpr.clone())
                        oce.arguments.add(9, StaticJavaParser.parseExpression("false"))
                    }
                }
            }
        }

        // D. InstanceOf CosmeticCurioSlot -> (expr instanceof CurioSlot v && v.isCosmetic())
        var cosmeticCounter = 0
        for (inst in unit.findAll(InstanceOfExpr::class.java)) {
            val instType = inst.type as? ClassOrInterfaceType ?: continue
            if (instType.nameAsString != "CosmeticCurioSlot") continue
            val resolvedFqn = resolveTypeFqn(instType)
            if (resolvedFqn == CURIOS_COSMETIC_SLOT || (resolvedFqn == null && hasCosmeticSlotImport)) {
                val suffix = if (cosmeticCounter++ == 0) "" else cosmeticCounter.toString()
                val patVar = "modporterCosmeticSlot$suffix"
                actions += inst to {
                    val operand = inst.expression.clone()
                    val parsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
                        .parseExpression<Expression>("($operand instanceof $CURIOS_SLOT $patVar && $patVar.isCosmetic())")
                        .result.orElseThrow()
                    inst.replace(parsed)
                }
            }
        }

        // E. FieldAccessExpr: Curios.MODID -> CuriosApi.MODID, VanillaPlugin.CLIENT_REGISTRATION -> WailaClientRegistration.instance()
        var touchedJadePluginField = false
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa.nameAsString == "MODID") {
                val scopeText = fa.scope.toString()
                val matches = scopeText == CURIOS_OLD_MAIN || (scopeText == "Curios" && hasCuriosClassImport)
                if (matches) {
                    actions += fa to { fa.replace(StaticJavaParser.parseExpression("$CURIOS_API.MODID")) }
                }
            } else if (fa.nameAsString == "CLIENT_REGISTRATION") {
                val scopeText = fa.scope.toString()
                val matches = scopeText == JADE_VANILLA_PLUGIN || (scopeText == "VanillaPlugin" && hasJadeVanillaImport)
                if (matches) {
                    touchedJadePluginField = true
                    actions += fa to { fa.replace(StaticJavaParser.parseExpression("$JADE_WAILA_CLIENT_REG.instance()")) }
                }
            }
        }
        if (touchedJadePluginField && hasJadeVanillaImport) {
            actions += unit to {
                val stillUsesVanillaPlugin = unit.findAll(NameExpr::class.java).any { it.nameAsString == "VanillaPlugin" } ||
                    unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "VanillaPlugin" }
                if (!stillUsesVanillaPlugin) {
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == JADE_VANILLA_PLUGIN }.toList().forEach { it.remove() }
                }
            }
        }

        // F. MethodCallExpr: REI / Curios / Lootr calls
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when (call.nameAsString) {
                "register" -> {
                    if (call.arguments.size != 2) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val owner = resolveMethodOwner(call) ?: resolveExprFqn(scope)
                    if (owner != REI_DISPLAY_SERIALIZER_REGISTRY) continue
                    val arg0 = call.getArgument(0)
                    if (arg0 is MethodCallExpr && arg0.nameAsString == "getIdentifier" && arg0.arguments.isEmpty()) continue
                    val arg0Fqn = resolveExprFqn(arg0)
                    if (arg0Fqn in setOf("net.minecraft.resources.Identifier", "net.minecraft.resources.ResourceLocation")) continue
                    actions += arg0 to { arg0.replace(MethodCallExpr(arg0.clone(), "getIdentifier")) }
                }
                "of" -> {
                    if (call.arguments.size !in 1..2) continue
                    val scopeText = call.scope.orElse(null)?.toString() ?: continue
                    val owner = resolveMethodOwner(call)
                    val isBasicSerializer = owner == "$REI_BASIC_DISPLAY.Serializer" ||
                        scopeText == "$REI_BASIC_DISPLAY.Serializer" ||
                        (scopeText == "BasicDisplay.Serializer" && (hasReiBasicDisplayImport || unit.imports.any { it.nameAsString == REI_BASIC_DISPLAY }))
                    if (!isBasicSerializer) continue
                    reiHelperUsed = true
                    val helper = reiCompatFqn(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "basicSerializer", NodeList<Expression>(call.arguments.map { it.clone() })))
                    }
                }
                "registerRecipeFiller" -> {
                    if (call.arguments.size != 3) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val scopeFqn = resolveExprFqn(scope)
                    val owner = resolveMethodOwner(call)
                    if (owner != REI_DISPLAY_REGISTRY && scopeFqn != REI_DISPLAY_REGISTRY &&
                        !unit.imports.any { it.nameAsString == REI_DISPLAY_REGISTRY }
                    ) continue
                    reiHelperUsed = true
                    val helper = reiCompatFqn(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(helper),
                                "registerRecipeFiller",
                                NodeList(scope.clone(), call.getArgument(0).clone(), call.getArgument(1).clone(), call.getArgument(2).clone())
                            )
                        )
                    }
                }
                "getRecipeManager" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val scopeFqn = resolveExprFqn(scope)
                    if (scopeFqn != REI_DISPLAY_REGISTRY) continue
                    reiHelperUsed = true
                    val helper = reiCompatFqn(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "getRecipeManager", NodeList(scope.clone())))
                    }
                }
                "getSlotName" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val owner = resolveMethodOwner(call) ?: resolveExprFqn(scope)
                    if (owner != CURIOS_SLOT && !(owner == null && hasCurioSlotImport && scope.toString().contains("Slot", ignoreCase = true))) continue
                    curiosHelperUsed = true
                    val helper = curiosCompatFqn(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "getSlotName", NodeList(scope.clone())))
                    }
                }
                "getItemStackSlots" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val owner = resolveMethodOwner(call)
                    if (owner != CURIOS_API && !(owner == null && hasCuriosApiImport && scope.toString() == "CuriosApi")) continue
                    val contextExpr = findCuriosContextExpression(call, ::isSubtype)
                        ?: StaticJavaParser.parseExpression("net.neoforged.fml.loading.FMLEnvironment.getDist().isClient()")
                    actions += call to { call.addArgument(contextExpr.clone()) }
                }
                "isVanillaTextures" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scopeText = call.scope.orElse(null)?.toString() ?: continue
                    if (scopeText == LOOTR_CONFIG_MANAGER || (scopeText == "ConfigManager" && hasLootrConfigImport)) {
                        actions += call to {
                            call.replace(StaticJavaParser.parseExpression("$LOOTR_API.isVanillaTextures()"))
                        }
                    }
                }
                "isNewTextures" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scopeText = call.scope.orElse(null)?.toString() ?: continue
                    if (scopeText == LOOTR_CONFIG_MANAGER || (scopeText == "ConfigManager" && hasLootrConfigImport)) {
                        actions += call to {
                            call.replace(StaticJavaParser.parseExpression("true"))
                        }
                    }
                }
            }
        }
        return trackedFluidCreations
    }

    private fun findCuriosContextExpression(
        node: Node,
        isSubtype: (ResolvedReferenceTypeDeclaration, String) -> Boolean
    ): Expression? {
        fun matchesContext(type: com.github.javaparser.ast.type.Type): Boolean {
            val resolved = runCatching { type.resolve() }.getOrNull() ?: return false
            if (!resolved.isReferenceType) return false
            val decl = resolved.asReferenceType().typeDeclaration.orElse(null) ?: return false
            return isSubtype(decl, "net.minecraft.world.entity.LivingEntity") ||
                isSubtype(decl, "net.minecraft.world.level.Level")
        }

        val method = node.findAncestor(MethodDeclaration::class.java).orElse(null)
        if (method != null) {
            for (param in method.parameters) {
                if (matchesContext(param.type)) return NameExpr(param.nameAsString)
            }
            val line = node.begin.map { it.line }.orElse(Int.MAX_VALUE)
            for (v in method.findAll(VariableDeclarator::class.java)) {
                if (v.begin.map { it.line }.orElse(Int.MAX_VALUE) >= line) continue
                if (matchesContext(v.type)) return NameExpr(v.nameAsString)
            }
        }
        val cls = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        if (cls != null) {
            for (field in cls.fields) {
                for (v in field.variables) {
                    if (matchesContext(v.type)) {
                        return if (field.isStatic) NameExpr(v.nameAsString) else FieldAccessExpr(ThisExpr(), v.nameAsString)
                    }
                }
            }
        }
        return null
    }

    private fun isIElementHelperGet(call: MethodCallExpr, owner: String?, hasJadeImport: Boolean): Boolean =
        call.nameAsString == "get" && call.arguments.isEmpty() &&
            (owner == JADE_ELEMENT_HELPER || (hasJadeImport && (call.scope.orElse(null) as? NameExpr)?.nameAsString == "IElementHelper"))

    private fun isJadeElementCall(
        call: MethodCallExpr,
        owner: String?,
        scopeFqn: String?,
        hasJadeImport: Boolean
    ): Boolean {
        if (owner == JADE_ELEMENT || owner == JADE_RESIZEABLE || scopeFqn == JADE_ELEMENT || scopeFqn == JADE_RESIZEABLE) return true
        val sc = call.scope.orElse(null) as? MethodCallExpr ?: return false
        val inner = sc.scope.orElse(null) as? MethodCallExpr ?: return false
        return hasJadeImport && inner.nameAsString == "get" && (inner.scope.orElse(null) as? NameExpr)?.nameAsString == "IElementHelper"
    }

    companion object {
        private const val TEXTURE_ATLAS_HOLDER = "net.minecraft.client.resources.TextureAtlasHolder"
        private const val HUMANOID_MODEL = "net.minecraft.client.model.HumanoidModel"
        private const val WOLF_MODEL_OLD = "net.minecraft.client.model.WolfModel"
        private const val WOLF_MODEL_NEW = "net.minecraft.client.model.animal.wolf.WolfModel"
        private const val ADULT_WOLF_MODEL = "net.minecraft.client.model.animal.wolf.AdultWolfModel"
        private const val ENTITY_RENDER_DISPATCHER = "net.minecraft.client.renderer.entity.EntityRenderDispatcher"
        private const val BER_CONTEXT = "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context"
        private const val SKULL_MODEL_BASE_OLD = "net.minecraft.client.model.SkullModelBase"
        private const val SKULL_MODEL_BASE_NEW = "net.minecraft.client.model.object.skull.SkullModelBase"
        private const val RESOLVABLE_PROFILE = "net.minecraft.world.item.component.ResolvableProfile"
        private const val SKIN_MANAGER = "net.minecraft.client.resources.SkinManager"
        private const val OLD_RENDER_TYPE = "net.minecraft.client.renderer.RenderType"
        private const val NEW_RENDER_TYPE = "net.minecraft.client.renderer.rendertype.RenderType"
        private const val NEW_RENDER_TYPES = "net.minecraft.client.renderer.rendertype.RenderTypes"
        private val RENDER_TYPES_METHODS = setOf(
            "translucentMovingBlock", "solidMovingBlock", "cutoutMovingBlock", "waterMask",
            "armorCutoutNoCull", "armorEntityGlint", "entityGlint", "glint", "glintTranslucent",
            "text", "textIntensity", "textSeeThrough", "textPolygonOffset", "textIntensityPolygonOffset",
            "textBackground", "textBackgroundSeeThrough"
        )
        private const val MULTI_LINE_LABEL = "net.minecraft.client.gui.components.MultiLineLabel"
        private const val CLICK_EVENT = "net.minecraft.network.chat.ClickEvent"
        private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
        private const val STRING_SPLITTER = "net.minecraft.client.StringSplitter"
        private const val LIGHTING = "com.mojang.blaze3d.platform.Lighting"
        private val LIGHTING_STRIP = setOf("setupForFlatItems", "setupFor3DItems", "setupForEntityInInventory")
        private const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        private const val CURIOS_DROP_RULE = "top.theillusivec4.curios.api.common.DropRule"
        private const val TOP_ELEMENT = "mcjty.theoneprobe.api.IElement"
        private const val TOP_ELEMENT_FACTORY = "mcjty.theoneprobe.api.IElementFactory"
        private const val REGISTRY_FRIENDLY_BYTE_BUF = "net.minecraft.network.RegistryFriendlyByteBuf"
        private const val JADE_ELEMENT_HELPER = "snownee.jade.api.ui.IElementHelper"
        private const val JADE_UI = "snownee.jade.api.ui.JadeUI"
        private const val JADE_ELEMENT = "snownee.jade.api.ui.Element"
        private const val JADE_RESIZEABLE = "snownee.jade.api.ui.ResizeableElement"
        private const val VEC2 = "net.minecraft.world.phys.Vec2"
        private const val JEI_INGREDIENT_HELPER = "mezz.jei.api.ingredients.IIngredientHelper"
        private const val JEI_INGREDIENT_REG = "mezz.jei.api.registration.IModIngredientRegistration"
        private const val ITEM = "net.minecraft.world.item.Item"
        private const val ITEM_EXT = "net.neoforged.neoforge.common.extensions.IItemExtension"
        private const val ITEM_INSTANCE = "net.minecraft.world.item.ItemInstance"
        private const val ITEM_INSTANCE_EXT = "net.neoforged.neoforge.common.extensions.ItemInstanceExtension"
        private const val KEY_MAPPING = "net.minecraft.client.KeyMapping"
        private const val NITROGEN_JEI_BLOCK_RENDERER = "com.aetherteam.nitrogen.integration.jei.BlockStateRenderer"
        private const val NITROGEN_JEI_BLOCK_RENDERER_NEW = "com.aetherteam.nitrogen.integration.jei.BlockStateIngredientRenderer"
        private const val NITROGEN_JEI_FLUID_RENDERER = "com.aetherteam.nitrogen.integration.jei.FluidStateRenderer"
        private const val NITROGEN_JEI_FLUID_RENDERER_NEW = "com.aetherteam.nitrogen.integration.jei.FluidStateIngredientRenderer"
        private const val NITROGEN_JEI_BLOCK_CATEGORY = "com.aetherteam.nitrogen.integration.jei.categories.block.AbstractBlockStateRecipeCategory"
        private const val REI_SERVER_PLUGIN = "me.shedaniel.rei.api.common.plugins.REIServerPlugin"
        private const val REI_COMMON_PLUGIN = "me.shedaniel.rei.api.common.plugins.REICommonPlugin"
        private const val REI_DISPLAY_SERIALIZER_REGISTRY = "me.shedaniel.rei.api.common.display.DisplaySerializerRegistry"
        private const val REI_DISPLAY = "me.shedaniel.rei.api.common.display.Display"
        private const val REI_BASIC_DISPLAY = "me.shedaniel.rei.api.common.display.basic.BasicDisplay"
        private const val REI_DISPLAY_REGISTRY = "me.shedaniel.rei.api.client.registry.display.DisplayRegistry"
        private const val CURIOS_SCREEN_OLD = "top.theillusivec4.curios.client.gui.CuriosScreen"
        private const val CURIOS_SCREEN_NEW = "top.theillusivec4.curios.client.screen.CuriosScreen"
        private const val CURIOS_RENDER_BUTTON_OLD = "top.theillusivec4.curios.client.gui.RenderButton"
        private const val CURIOS_RENDER_BUTTON_NEW = "top.theillusivec4.curios.client.screen.button.RenderButton"
        private const val CURIOS_OLD_MAIN = "top.theillusivec4.curios.Curios"
        private const val CURIOS_API = "top.theillusivec4.curios.api.CuriosApi"
        private const val CURIOS_COSMETIC_SLOT = "top.theillusivec4.curios.common.inventory.CosmeticCurioSlot"
        private const val CURIOS_SLOT = "top.theillusivec4.curios.common.inventory.CurioSlot"
        private const val LOOTR_CONFIG_MANAGER = "noobanidus.mods.lootr.neoforge.config.ConfigManager"
        private const val LOOTR_API = "noobanidus.mods.lootr.common.api.LootrAPI"
        private const val JADE_VANILLA_PLUGIN = "snownee.jade.addon.vanilla.VanillaPlugin"
        private const val JADE_WAILA_CLIENT_REG = "snownee.jade.impl.WailaClientRegistration"
        private const val CLIENT_INPUT_OLD = "net.minecraft.client.player.Input"
        private const val CLIENT_INPUT_NEW = "net.minecraft.client.player.ClientInput"
        private const val RECEIVING_LEVEL_SCREEN = "net.minecraft.client.gui.screens.ReceivingLevelScreen"
        private const val LEVEL_LOADING_SCREEN = "net.minecraft.client.gui.screens.LevelLoadingScreen"
        private const val PANORAMA_RENDERER = "net.minecraft.client.renderer.PanoramaRenderer"
        private const val PANORAMA_NEW = "net.minecraft.client.renderer.Panorama"
        private const val ELYTRA_LAYER = "net.minecraft.client.renderer.entity.layers.ElytraLayer"
        private const val WINGS_LAYER = "net.minecraft.client.renderer.entity.layers.WingsLayer"
        private const val SPLASH_RENDERER = "net.minecraft.client.gui.components.SplashRenderer"
        private const val CHEST_RENDERER = "net.minecraft.client.renderer.blockentity.ChestRenderer"
        private const val CHEST_MODEL = "net.minecraft.client.model.object.chest.ChestModel"
        private const val PLAYER_SKIN_OLD = "net.minecraft.client.resources.PlayerSkin"
        private const val PLAYER_SKIN_NEW = "net.minecraft.world.entity.player.PlayerSkin"
        private const val ABSTRACT_CLIENT_PLAYER = "net.minecraft.client.player.AbstractClientPlayer"
        private const val CUMULUS_MENU_PROPS = "com.aetherteam.cumulus.api.Menu.Properties"
        private const val CUMULUS_MENU_HELPER = "com.aetherteam.cumulus.api.MenuHelper"
        private const val MODEL_MANAGER = "net.minecraft.client.resources.model.ModelManager"
        private const val ARMOR_TRIM_OLD = "net.minecraft.world.item.armortrim.ArmorTrim"
        private const val ARMOR_TRIM_NEW = "net.minecraft.world.item.equipment.trim.ArmorTrim"
        private const val MINECRAFT = "net.minecraft.client.Minecraft"
        private const val CLIENT_LEVEL_DATA = "net.minecraft.client.multiplayer.ClientLevel.ClientLevelData"
        private const val BIOME_SPECIAL_EFFECTS = "net.minecraft.world.level.biome.BiomeSpecialEffects"
        private const val INVENTORY_SCREEN = "net.minecraft.client.gui.screens.inventory.InventoryScreen"
        private const val ADVANCEMENT_TOAST = "net.minecraft.client.gui.components.toasts.AdvancementToast"
        private const val BOSS_HEALTH_OVERLAY = "net.minecraft.client.gui.components.BossHealthOverlay"
        private const val CREATE_WORLD_SCREEN = "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen"
        private const val ITEM_IN_HAND_RENDERER = "net.minecraft.client.renderer.ItemInHandRenderer"
        private const val LOGO_RENDERER = "net.minecraft.client.gui.components.LogoRenderer"
        private const val PAUSE_SCREEN = "net.minecraft.client.gui.screens.PauseScreen"
        private const val TIPPABLE_ARROW_RENDERER = "net.minecraft.client.renderer.entity.TippableArrowRenderer"
        private const val TITLE_SCREEN = "net.minecraft.client.gui.screens.TitleScreen"
        private const val JEI_GUI_EVENT_HANDLER = "mezz.jei.gui.events.GuiEventHandler"

        val names: List<String> = listOf(
            "TextureAtlasHolder",
            "ArmPose",
            "WolfModel",
            "shouldRenderHitBoxes",
            "getModelSet",
            "getFont",
            "SkullModelBase",
            "gameProfile",
            "getInsecureSkin",
            "translucentMovingBlock",
            "armorCutoutNoCull",
            "armorEntityGlint",
            "waterMask",
            "MultiLineLabel",
            "ClickEvent",
            "handleComponentClicked",
            "componentStyleAtWidth",
            "Lighting",
            "applyModelViewMatrix",
            "overrideCameraOrientation",
            "setRenderShadow",
            "DropRule",
            "toBytes",
            "createElement",
            "IElementHelper",
            "IIngredientHelper",
            "IModIngredientRegistration",
            "hasCraftingRemainingItem",
            "text",
            "KeyMapping",
            "BlockStateRenderer",
            "FluidStateRenderer",
            "AbstractBlockStateRecipeCategory",
            "populateAdditionalInformation",
            "REIServerPlugin",
            "DisplaySerializerRegistry",
            "BasicDisplay",
            "registerRecipeFiller",
            "CuriosScreen",
            "RenderButton",
            "CosmeticCurioSlot",
            "CurioSlot",
            "getSlotName",
            "getItemStackSlots",
            "top.theillusivec4.curios.Curios",
            "noobanidus.mods.lootr",
            "VanillaPlugin",
            "setCustomRenderer",
            "SplashRenderer",
            "cumulus\$getSplash",
            "setCustomSplash",
            "panorama",
            "getAtlas",
            "outerTexture",
            "innerTexture",
            "createSingleBodyLayer",
            "forceSetScreen",
            "disconnect",
            "ReceivingLevelScreen",
            "getClearColorScale",
            "getFogColor",
            "renderEntityInInventory",
            "net.minecraft.client.player.Input",
            "PanoramaRenderer",
            "ElytraLayer",
            "PlayerSkin",
            "AbstractClientPlayer",
            "AdvancementToast",
            "BossHealthOverlay",
            "CreateWorldScreen",
            "ItemInHandRenderer",
            "leftImpulse",
            "forwardImpulse",
            "NeoForgeConfig",
            "setShaderTexture",
            "ParticleEngine",
            "BlockParticleOption",
            "Potion",
            "IShoulderSurfingPlugin",
            "getTags",
            "LogoRenderer",
            "PauseScreen",
            "TippableArrowRenderer",
            "TitleScreen",
            "GuiEventHandler",
            "getPositionTexShader",
            "GuiGraphics",
            "CharacterTyped",
            "getCodePoint",
            "getModifiers",
            "QuickPlay",
            "FocusableTextWidget",
            "Narrator"
        )

        /**
         * NeoForge's AutomaticEventSubscriber scans @EventBusSubscriber classes via Class#getDeclaredMethods().
         * Any lambda or method reference inside a ModList.isLoaded(...) branch generates a synthetic lambda method
         * directly on the subscriber class whose descriptor can link absent optional mod classes before isLoaded() runs.
         * Isolate matched static method bodies into a nested static holder class to defer optional class loading.
         */
        fun planLateOptionalSubscriberIsolation(unit: CompilationUnit): List<() -> Unit> {
            val actions = mutableListOf<() -> Unit>()
            for (clazz in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (clazz.isInterface) continue
                val isSubscriber = clazz.annotations.any { ann ->
                    ann.nameAsString == "EventBusSubscriber" || ann.nameAsString.endsWith(".EventBusSubscriber")
                }
                if (!isSubscriber) continue
                val candidates = clazz.methods.filter { method ->
                    if (!method.isStatic || !method.body.isPresent) return@filter false
                    val body = method.body.get()
                    val hasModListGuard = body.findAll(MethodCallExpr::class.java).any { call ->
                        call.nameAsString == "isLoaded" &&
                            call.arguments.size == 1 &&
                            call.scope.map { it.toString().contains("ModList") }.orElse(false)
                    }
                    if (!hasModListGuard) return@filter false
                    body.findAll(LambdaExpr::class.java).isNotEmpty() ||
                        body.findAll(MethodReferenceExpr::class.java).isNotEmpty()
                }
                if (candidates.isEmpty()) continue
                val existingNames = clazz.members.filterIsInstance<com.github.javaparser.ast.body.TypeDeclaration<*>>()
                    .map { it.nameAsString }.toSet()
                var holderName = "ModporterOptionalSubscribers"
                var suffix = 2
                while (holderName in existingNames) holderName = "ModporterOptionalSubscribers${suffix++}"

                actions += {
                    val holder = ClassOrInterfaceDeclaration(
                        NodeList(Modifier.privateModifier(), Modifier.staticModifier(), Modifier.finalModifier()),
                        false,
                        holderName
                    )
                    candidates.forEachIndexed { idx, method ->
                        val body = method.body.orElse(null) ?: return@forEachIndexed
                        val helperName = "modporter\$opt\$$idx"
                        val helper = MethodDeclaration(
                            NodeList(Modifier.privateModifier(), Modifier.staticModifier()),
                            method.type.clone(),
                            helperName
                        )
                        method.typeParameters.forEach { helper.addTypeParameter(it.clone()) }
                        method.parameters.forEach { helper.addParameter(it.clone()) }
                        method.thrownExceptions.forEach { helper.addThrownException(it.clone()) }
                        helper.setBody(body.clone())
                        holder.addMember(helper)

                        val forwardCall = MethodCallExpr(NameExpr(holderName), helperName)
                        if (method.typeParameters.isNotEmpty()) {
                            forwardCall.setTypeArguments(
                                NodeList<com.github.javaparser.ast.type.Type>(
                                    method.typeParameters.map { ClassOrInterfaceType(null, it.nameAsString) }
                                )
                            )
                        }
                        method.parameters.forEach { param -> forwardCall.addArgument(NameExpr(param.nameAsString)) }
                        val forwarding = BlockStmt()
                        if (method.type.isVoidType) {
                            forwarding.addStatement(ExpressionStmt(forwardCall))
                        } else {
                            forwarding.addStatement(ReturnStmt(forwardCall))
                        }
                        method.setBody(forwarding)
                    }
                    clazz.addMember(holder)
                }
            }
            return actions
        }

        private data class RecordCodecStackSite(
            val fieldOfCall: MethodCallExpr,
            val paramIndex: Int,
            val isOptional: Boolean,
            val groupIndex: Int,
            val updateGetter: (String) -> Unit
        )

        private data class ValidatedCodecBuilder(
            val builderCall: MethodCallExpr,
            val applyFactory: Expression,
            val factoryMethod: MethodDeclaration?,
            val sites: List<RecordCodecStackSite>
        )

        private const val ITEM_STACK_TYPE = "net.minecraft.world.item.ItemStack"
        private const val ITEM_STACK_TEMPLATE_TYPE = "net.minecraft.world.item.ItemStackTemplate"
        private val DIRECT_ITEM_STACK_CODECS = setOf(
            "ItemStack.CODEC",
            "$ITEM_STACK_TYPE.CODEC",
            "ItemStack.SINGLE_ITEM_CODEC",
            "$ITEM_STACK_TYPE.SINGLE_ITEM_CODEC",
            "ItemStack.STRICT_SINGLE_ITEM_CODEC",
            "$ITEM_STACK_TYPE.STRICT_SINGLE_ITEM_CODEC"
        )
        private val ITEM_HOLDER_CODECS = setOf(
            "ItemStack.ITEM_NON_AIR_CODEC",
            "$ITEM_STACK_TYPE.ITEM_NON_AIR_CODEC",
            "Item.CODEC",
            "net.minecraft.world.item.Item.CODEC"
        )

        private fun unwrapEnclosed(expr: Expression): Expression {
            var current = expr
            while (current is EnclosedExpr) current = current.inner
            return current
        }

        private fun singleBodyExpr(lambda: LambdaExpr): Expression? {
            if (lambda.expressionBody.isPresent) return unwrapEnclosed(lambda.expressionBody.get())
            val block = lambda.body as? BlockStmt ?: return null
            val ret = block.statements.singleOrNull() as? ReturnStmt ?: return null
            return ret.expression.orElse(null)?.let(::unwrapEnclosed)
        }

        private fun isItemStackNewRefOrLambda(expr: Expression): Boolean = when (val inner = unwrapEnclosed(expr)) {
            is MethodReferenceExpr -> inner.identifier == "new" &&
                inner.scope.toString() in setOf("ItemStack", ITEM_STACK_TYPE)
            is LambdaExpr -> if (inner.parameters.size != 1) false else {
                val p = inner.parameters[0].nameAsString
                val body = singleBodyExpr(inner) as? ObjectCreationExpr
                body != null && body.anonymousClassBody.isEmpty &&
                    body.type.asString() in setOf("ItemStack", ITEM_STACK_TYPE) &&
                    body.arguments.size == 1 &&
                    unwrapEnclosed(body.getArgument(0)).toString() == p
            }
            else -> false
        }

        private fun isItemStackHolderRefOrLambda(expr: Expression): Boolean = when (val inner = unwrapEnclosed(expr)) {
            is MethodReferenceExpr -> inner.identifier in setOf("getItemHolder", "typeHolder") &&
                inner.scope.toString() in setOf("ItemStack", ITEM_STACK_TYPE)
            is LambdaExpr -> if (inner.parameters.size != 1) false else {
                val p = inner.parameters[0].nameAsString
                val call = singleBodyExpr(inner) as? MethodCallExpr
                call != null && call.arguments.isEmpty() &&
                    call.nameAsString in setOf("getItemHolder", "typeHolder") &&
                    call.scope.map { unwrapEnclosed(it).toString() == p }.orElse(false)
            }
            else -> false
        }

        private fun extractSafeUnitItemStackCreation(arg: Expression): ObjectCreationExpr? {
            val inner = unwrapEnclosed(arg)
            val oce = when (inner) {
                is ObjectCreationExpr -> inner
                is LambdaExpr -> if (inner.parameters.isEmpty()) singleBodyExpr(inner) as? ObjectCreationExpr else null
                else -> null
            } ?: return null
            if (!oce.anonymousClassBody.isEmpty) return null
            if (oce.type.asString() !in setOf("ItemStack", ITEM_STACK_TYPE)) return null
            if (oce.arguments.size !in 1..2) return null
            val itemArgText = oce.getArgument(0).toString()
            if (itemArgText.endsWith(".AIR") || itemArgText == "AIR") return null
            return oce
        }

        private fun canRewriteItemStackCodecToTemplate(expr: Expression): Boolean {
            val inner = unwrapEnclosed(expr)
            val text = inner.toString()
            if (text in DIRECT_ITEM_STACK_CODECS) return true
            val call = inner as? MethodCallExpr ?: return false
            val scope = call.scope.orElse(null) ?: return false
            val scopeText = unwrapEnclosed(scope).toString()
            return when {
                call.nameAsString == "withAlternative" &&
                    call.arguments.size == 2 &&
                    scopeText.substringAfterLast('.') == "Codec" ->
                    canRewriteItemStackCodecToTemplate(call.getArgument(0)) &&
                        canRewriteItemStackCodecToTemplate(call.getArgument(1))
                call.nameAsString == "xmap" &&
                    call.arguments.size == 2 &&
                    (scopeText in ITEM_HOLDER_CODECS || scopeText.endsWith(".holderByNameCodec()")) ->
                    isItemStackNewRefOrLambda(call.getArgument(0)) &&
                        isItemStackHolderRefOrLambda(call.getArgument(1))
                call.nameAsString == "unit" &&
                    call.arguments.size == 1 &&
                    scopeText.substringAfterLast('.') in setOf("Codec", "LegacyUnitCodec") ->
                    extractSafeUnitItemStackCreation(call.getArgument(0)) != null
                else -> false
            }
        }

        private fun rewriteItemStackCodecToTemplate(expr: Expression): Expression {
            val inner = unwrapEnclosed(expr)
            if (inner.toString() in DIRECT_ITEM_STACK_CODECS) {
                return StaticJavaParser.parseExpression("$ITEM_STACK_TEMPLATE_TYPE.CODEC")
            }
            val call = inner as? MethodCallExpr ?: return expr.clone()
            val scope = call.scope.orElse(null) ?: return expr.clone()
            val scopeText = unwrapEnclosed(scope).toString()
            return when {
                call.nameAsString == "withAlternative" &&
                    call.arguments.size == 2 &&
                    scopeText.substringAfterLast('.') == "Codec" -> {
                    val cloned = call.clone()
                    cloned.setArgument(0, rewriteItemStackCodecToTemplate(call.getArgument(0)))
                    cloned.setArgument(1, rewriteItemStackCodecToTemplate(call.getArgument(1)))
                    cloned
                }
                call.nameAsString == "xmap" &&
                    call.arguments.size == 2 &&
                    (scopeText in ITEM_HOLDER_CODECS || scopeText.endsWith(".holderByNameCodec()")) -> {
                    val cloned = call.clone()
                    if (scopeText == "ItemStack.ITEM_NON_AIR_CODEC" || scopeText == "$ITEM_STACK_TYPE.ITEM_NON_AIR_CODEC") {
                        cloned.setScope(StaticJavaParser.parseExpression("net.minecraft.world.item.Item.CODEC"))
                    }
                    cloned.setArgument(0, StaticJavaParser.parseExpression("$ITEM_STACK_TEMPLATE_TYPE::new"))
                    cloned.setArgument(1, StaticJavaParser.parseExpression("$ITEM_STACK_TEMPLATE_TYPE::item"))
                    cloned
                }
                call.nameAsString == "unit" &&
                    call.arguments.size == 1 &&
                    scopeText.substringAfterLast('.') in setOf("Codec", "LegacyUnitCodec") -> {
                    val cloned = call.clone()
                    extractSafeUnitItemStackCreation(cloned.getArgument(0))?.let { oce ->
                        oce.setType(StaticJavaParser.parseClassOrInterfaceType(ITEM_STACK_TEMPLATE_TYPE))
                        val arg0 = oce.getArgument(0)
                        val arg0Text = arg0.toString()
                        if (arg0Text.startsWith("Blocks.") || arg0Text.startsWith("net.minecraft.world.level.block.Blocks.")) {
                            oce.setArgument(0, StaticJavaParser.parseExpression("($arg0Text).asItem()"))
                        }
                    }
                    cloned
                }
                else -> expr.clone()
            }
        }

        private fun isItemStackType(type: com.github.javaparser.ast.type.Type): Boolean {
            val raw = type.asString().substringBefore('<')
            return raw == "ItemStack" || raw == ITEM_STACK_TYPE
        }

        private fun isOptionalItemStackType(type: com.github.javaparser.ast.type.Type): Boolean {
            val cit = type as? ClassOrInterfaceType ?: return false
            val base = cit.nameAsString
            if (base != "Optional" && cit.toString().substringBefore('<') != "java.util.Optional") return false
            val arg = cit.typeArguments.orElse(null)?.singleOrNull() ?: return false
            return isItemStackType(arg)
        }

        private fun isShadowedInRecordMember(nameNode: NameExpr, boundary: Node): Boolean {
            val name = nameNode.nameAsString
            var current: Node? = nameNode.parentNode.orElse(null)
            while (current != null) {
                when (current) {
                    is LambdaExpr -> if (current.parameters.any { it.nameAsString == name }) return true
                    is MethodDeclaration -> if (current.parameters.any { it.nameAsString == name }) return true
                    is ConstructorDeclaration -> if (current.parameters.any { it.nameAsString == name }) return true
                    is com.github.javaparser.ast.stmt.ForEachStmt ->
                        if (current.variable.variables.any { it.nameAsString == name }) return true
                    is com.github.javaparser.ast.stmt.CatchClause ->
                        if (current.parameter.nameAsString == name) return true
                    is BlockStmt -> {
                        for (stmt in current.statements) {
                            if (stmt === current) break
                            val isBefore = stmt.range.isPresent && nameNode.range.isPresent &&
                                stmt.range.get().end.isBefore(nameNode.range.get().begin)
                            val containsNode = stmt.findAll(NameExpr::class.java).any { it === nameNode }
                            if (isBefore || containsNode) {
                                val decls = stmt.findAll(VariableDeclarator::class.java)
                                if (decls.any { decl ->
                                        decl.nameAsString == name &&
                                            !(decl.initializer.isPresent && decl.initializer.get().findAll(NameExpr::class.java).any { it === nameNode })
                                    }) {
                                    return true
                                }
                            }
                        }
                    }
                }
                if (current === boundary) break
                current = current.parentNode.orElse(null)
            }
            return false
        }

        /**
         * Dynamic datapack registries decode before server item Holder components are bound in 26.1.2,
         * so RecordCodecBuilder fields using ItemStack.CODEC throw IllegalStateException at RegistryDataLoader.
         * Rewrite eligible record components and codecs to ItemStackTemplate / ItemStackTemplate.CODEC while
         * keeping compatibility constructors and accessors for Java callers.
         */
        fun planLateDatapackRecordItemStackCodecs(
            unit: CompilationUnit,
            projectUnits: Collection<CompilationUnit>
        ): List<() -> Unit> {
            val actions = mutableListOf<() -> Unit>()
            val pkgName = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            for (record in unit.findAll(RecordDeclaration::class.java)) {
                if (record.compactConstructors.isNotEmpty()) continue
                if (record.constructors.any { it.parameters.size == record.parameters.size }) continue
                val paramIndexByName = record.parameters.mapIndexedNotNull { idx, param ->
                    if (isItemStackType(param.type)) param.nameAsString to idx else null
                }.toMap()
                if (paramIndexByName.isEmpty()) continue

                val builders = record.findAll(MethodCallExpr::class.java).filter { call ->
                    call.findAncestor(TypeDeclaration::class.java).orElse(null) === record &&
                        call.nameAsString in setOf("create", "mapCodec") &&
                        call.scope.map { s ->
                            val text = s.toString()
                            text == "RecordCodecBuilder" || text == "com.mojang.serialization.codecs.RecordCodecBuilder"
                        }.orElse(false)
                }
                if (builders.isEmpty()) continue

                val validatedBuilders = mutableListOf<ValidatedCodecBuilder>()
                var invalidFactory = false
                for (builderCall in builders) {
                    val applyCall = builderCall.findAll(MethodCallExpr::class.java).firstOrNull { call ->
                        call.findAncestor(TypeDeclaration::class.java).orElse(null) === record &&
                            call.nameAsString == "apply" &&
                            call.arguments.size == 2 &&
                            (call.scope.orElse(null) as? MethodCallExpr)?.nameAsString == "group"
                    } ?: continue
                    val groupCall = applyCall.scope.get() as MethodCallExpr
                    val sites = mutableListOf<RecordCodecStackSite>()
                    for ((groupIdx, groupArg) in groupCall.arguments.withIndex()) {
                        val forGetterCall = groupArg as? MethodCallExpr ?: continue
                        if (forGetterCall.nameAsString != "forGetter" || forGetterCall.arguments.size != 1) continue
                        val fieldOfCall = forGetterCall.scope.orElse(null) as? MethodCallExpr ?: continue
                        if (fieldOfCall.nameAsString !in setOf("fieldOf", "optionalFieldOf") || fieldOfCall.arguments.size != 1) continue
                        val codecScope = fieldOfCall.scope.orElse(null) ?: continue
                        if (!canRewriteItemStackCodecToTemplate(codecScope)) continue
                        val getterArg = forGetterCall.getArgument(0)
                        var matchedName: String? = null
                        var updater: ((String) -> Unit)? = null
                        when (getterArg) {
                            is MethodReferenceExpr -> {
                                if (getterArg.scope.toString().substringAfterLast('.') == record.nameAsString &&
                                    getterArg.identifier in paramIndexByName
                                ) {
                                    matchedName = getterArg.identifier
                                    updater = { tpl -> getterArg.setIdentifier(tpl) }
                                }
                            }
                            is LambdaExpr -> if (getterArg.parameters.size == 1) {
                                val lambdaVar = getterArg.parameters[0].nameAsString
                                val getterCalls = getterArg.body.findAll(MethodCallExpr::class.java).filter { call ->
                                    call.arguments.isEmpty() &&
                                        call.scope.map { it.toString() == lambdaVar }.orElse(false) &&
                                        call.nameAsString in paramIndexByName
                                }
                                if (getterCalls.size == 1) {
                                    val targetCall = getterCalls.single()
                                    matchedName = targetCall.nameAsString
                                    updater = { tpl -> targetCall.setName(tpl) }
                                }
                            }
                        }
                        val paramIdx = matchedName?.let(paramIndexByName::get) ?: continue
                        val updaterFn = updater ?: continue
                        sites += RecordCodecStackSite(
                            fieldOfCall = fieldOfCall,
                            paramIndex = paramIdx,
                            isOptional = fieldOfCall.nameAsString == "optionalFieldOf",
                            groupIndex = groupIdx,
                            updateGetter = updaterFn
                        )
                    }
                    if (sites.isEmpty()) continue

                    val factoryExpr = applyCall.getArgument(1)
                    var matchedFactoryMethod: MethodDeclaration? = null
                    val factoryOk = when (factoryExpr) {
                        is MethodReferenceExpr -> {
                            val scopeMatches = factoryExpr.scope.toString().substringAfterLast('.') == record.nameAsString
                            if (!scopeMatches) {
                                false
                            } else if (factoryExpr.identifier == "new") {
                                true
                            } else {
                                val candidates = record.methods.filter { m ->
                                    m.nameAsString == factoryExpr.identifier &&
                                        m.isPrivate &&
                                        m.isStatic &&
                                        m.parameters.size == groupCall.arguments.size
                                }
                                val uniqueMethod = candidates.singleOrNull()
                                val calledDirectly = uniqueMethod != null && record.findAll(MethodCallExpr::class.java).any { call ->
                                    call.nameAsString == uniqueMethod.nameAsString && call.arguments.size == uniqueMethod.parameters.size
                                }
                                if (uniqueMethod == null || calledDirectly) {
                                    false
                                } else {
                                    val typesOk = sites.all { site ->
                                        val paramType = uniqueMethod.getParameter(site.groupIndex).type
                                        if (site.isOptional) isOptionalItemStackType(paramType) else isItemStackType(paramType)
                                    }
                                    if (typesOk) matchedFactoryMethod = uniqueMethod
                                    typesOk
                                }
                            }
                        }
                        is LambdaExpr -> {
                            factoryExpr.parameters.size == groupCall.arguments.size && sites.all { site ->
                                val paramType = factoryExpr.getParameter(site.groupIndex).type
                                paramType is UnknownType ||
                                    if (site.isOptional) isOptionalItemStackType(paramType) else isItemStackType(paramType)
                            }
                        }
                        else -> false
                    }
                    if (!factoryOk) {
                        invalidFactory = true
                        break
                    }
                    validatedBuilders += ValidatedCodecBuilder(builderCall, factoryExpr, matchedFactoryMethod, sites)
                }
                if (invalidFactory || validatedBuilders.isEmpty()) continue

                val excludedRegions: Set<Node> = (validatedBuilders.map { it.builderCall } +
                    validatedBuilders.mapNotNull { it.factoryMethod }).toSet()
                val rawIndices = validatedBuilders.flatMap { it.sites }.map { it.paramIndex }.distinct()
                val keptIndices = rawIndices.filter { idx ->
                    val paramName = record.getParameter(idx).nameAsString
                    if (record.getMethodsByName(paramName).isNotEmpty()) return@filter false
                    val members = record.members.filter { member ->
                        member !in excludedRegions &&
                            (member is MethodDeclaration || member is InitializerDeclaration ||
                                member is ConstructorDeclaration || member is FieldDeclaration)
                    }
                    val hasDirectFieldUse = members.any { member ->
                        val thisField = member.findAll(FieldAccessExpr::class.java).any { fa ->
                            excludedRegions.none { region -> fa.isDescendantOf(region) } &&
                                fa.nameAsString == paramName &&
                                fa.scope is ThisExpr
                        }
                        val bareRead = member.findAll(NameExpr::class.java).any { ne ->
                            excludedRegions.none { region -> ne.isDescendantOf(region) } &&
                                ne.nameAsString == paramName &&
                                !isShadowedInRecordMember(ne, member)
                        }
                        thisField || bareRead
                    }
                    !hasDirectFieldUse
                }.toSet()
                if (keptIndices.isEmpty()) continue

                val templateNames = mutableMapOf<Int, String>()
                val existingNames = (record.parameters.map { it.nameAsString } + record.methods.map { it.nameAsString }).toMutableSet()
                for (idx in keptIndices.sorted()) {
                    val baseName = record.getParameter(idx).nameAsString
                    var candidate = "${baseName}Template"
                    var suffix = 2
                    while (candidate in existingNames) candidate = "${baseName}Template${suffix++}"
                    existingNames += candidate
                    templateNames[idx] = candidate
                }

                val isNullableByIndex = keptIndices.associateWith { idx ->
                    val param = record.getParameter(idx)
                    val hasNullableAnn = param.annotations.any { it.nameAsString.substringAfterLast('.') == "Nullable" }
                    val usedOptionalCodec = validatedBuilders.any { vb -> vb.sites.any { it.paramIndex == idx && it.isOptional } }
                    hasNullableAnn || usedOptionalCodec
                }

                val recordFqn = record.fullyQualifiedName.orElse(null)
                val recordSimple = record.nameAsString
                val paramCount = record.parameters.size
                val makePublicCtor = record.isPublic || (record.parentNode.orElse(null) as? ClassOrInterfaceDeclaration)?.isInterface == true
                val ctorModifier = when {
                    makePublicCtor -> Modifier.publicModifier()
                    record.isProtected -> Modifier.protectedModifier()
                    record.isPrivate -> Modifier.privateModifier()
                    else -> null
                }

                actions += {
                    if (keptIndices.all { isItemStackType(record.getParameter(it).type) } &&
                        !record.constructors.any { it.parameters.size == paramCount }
                    ) {
                        val compatParams = NodeList<Parameter>()
                        val forwardArgs = NodeList<Expression>()
                        record.parameters.forEachIndexed { idx, param ->
                            compatParams.add(param.clone())
                            val pName = param.nameAsString
                            if (idx in keptIndices) {
                                forwardArgs.add(StaticJavaParser.parseExpression(
                                    "($pName == null || $pName.isEmpty()) ? null : $ITEM_STACK_TEMPLATE_TYPE.fromNonEmptyStack($pName)"
                                ))
                            } else {
                                forwardArgs.add(NameExpr(pName))
                            }
                        }
                        val compatCtor = ConstructorDeclaration(
                            if (ctorModifier != null) NodeList(ctorModifier) else NodeList(),
                            recordSimple
                        )
                        compatCtor.setParameters(compatParams)
                        compatCtor.setBody(BlockStmt(NodeList(ExplicitConstructorInvocationStmt(true, null, forwardArgs))))

                        val accessors = keptIndices.sorted().map { idx ->
                            val origParam = record.getParameter(idx)
                            val origName = origParam.nameAsString
                            val tplName = templateNames.getValue(idx)
                            val method = MethodDeclaration(
                                NodeList(Modifier.publicModifier()),
                                StaticJavaParser.parseType(ITEM_STACK_TYPE),
                                origName
                            )
                            origParam.annotations.forEach { method.addAnnotation(it.clone()) }
                            val fallbackExpr = if (isNullableByIndex.getValue(idx)) "null" else "$ITEM_STACK_TYPE.EMPTY"
                            method.setBody(BlockStmt(NodeList(ReturnStmt(
                                StaticJavaParser.parseExpression("this.$tplName == null ? $fallbackExpr : this.$tplName.create()")
                            ))))
                            method
                        }

                        for (idx in keptIndices.sorted()) {
                            val param = record.getParameter(idx)
                            val tplName = templateNames.getValue(idx)
                            param.setName(tplName)
                            param.setType(StaticJavaParser.parseType(ITEM_STACK_TEMPLATE_TYPE))
                        }

                        for (vb in validatedBuilders) {
                            val activeSites = vb.sites.filter { it.paramIndex in keptIndices }
                            if (activeSites.isEmpty()) continue
                            for (site in activeSites) {
                                val tplName = templateNames.getValue(site.paramIndex)
                                site.fieldOfCall.scope.ifPresent { liveScope ->
                                    site.fieldOfCall.setScope(rewriteItemStackCodecToTemplate(liveScope))
                                }
                                site.updateGetter(tplName)
                            }
                            when (val factory = vb.applyFactory) {
                                is MethodReferenceExpr -> vb.factoryMethod?.let { fm ->
                                    for (site in activeSites) {
                                        val fp = fm.getParameter(site.groupIndex)
                                        if (site.isOptional) {
                                            fp.setType(StaticJavaParser.parseType("java.util.Optional<$ITEM_STACK_TEMPLATE_TYPE>"))
                                            val fpName = fp.nameAsString
                                            fm.findAll(MethodCallExpr::class.java).forEach { call ->
                                                if (call.nameAsString == "orElse" &&
                                                    call.arguments.size == 1 &&
                                                    call.scope.map { it.toString() == fpName }.orElse(false) &&
                                                    call.getArgument(0).toString() in setOf("ItemStack.EMPTY", "$ITEM_STACK_TYPE.EMPTY")
                                                ) {
                                                    call.setArgument(0, NullLiteralExpr())
                                                }
                                            }
                                        } else {
                                            fp.setType(StaticJavaParser.parseType(ITEM_STACK_TEMPLATE_TYPE))
                                        }
                                    }
                                }
                                is LambdaExpr -> {
                                    for (site in activeSites) {
                                        val fp = factory.getParameter(site.groupIndex)
                                        if (fp.type !is UnknownType) {
                                            if (site.isOptional) {
                                                fp.setType(StaticJavaParser.parseType("java.util.Optional<$ITEM_STACK_TEMPLATE_TYPE>"))
                                                val fpName = fp.nameAsString
                                                factory.findAll(MethodCallExpr::class.java).forEach { call ->
                                                    if (call.nameAsString == "orElse" &&
                                                        call.arguments.size == 1 &&
                                                        call.scope.map { it.toString() == fpName }.orElse(false) &&
                                                        call.getArgument(0).toString() in setOf("ItemStack.EMPTY", "$ITEM_STACK_TYPE.EMPTY")
                                                    ) {
                                                        call.setArgument(0, NullLiteralExpr())
                                                    }
                                                }
                                            } else {
                                                fp.setType(StaticJavaParser.parseType(ITEM_STACK_TEMPLATE_TYPE))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        record.addMember(compatCtor)
                        accessors.forEach { record.addMember(it) }

                        for (otherUnit in projectUnits) {
                            val otherPkg = otherUnit.packageDeclaration.map { it.nameAsString }.orElse("")
                            val importsMatch = otherUnit === unit ||
                                (pkgName.isNotEmpty() && otherPkg == pkgName) ||
                                (recordFqn != null && otherUnit.imports.any { imp ->
                                    !imp.isStatic && (imp.nameAsString == recordFqn ||
                                        (imp.isAsterisk && imp.nameAsString == pkgName))
                                })
                            for (oce in otherUnit.findAll(ObjectCreationExpr::class.java)) {
                                if (oce.arguments.size != paramCount) continue
                                if (oce.type.nameAsString != recordSimple) continue
                                val resolvedFqn = runCatching { oce.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                                val matchesTarget = if (resolvedFqn != null && recordFqn != null) {
                                    resolvedFqn == recordFqn
                                } else {
                                    importsMatch
                                }
                                if (!matchesTarget) continue
                                for (idx in keptIndices) {
                                    if (oce.getArgument(idx) is NullLiteralExpr) {
                                        oce.setArgument(idx, StaticJavaParser.parseExpression("(($ITEM_STACK_TYPE) null)"))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return actions
        }

        private val COMPOUND_TAG_MUTATORS = setOf(
            "put", "putBoolean", "putByte", "putByteArray", "putDouble", "putFloat",
            "putInt", "putIntArray", "putLong", "putLongArray", "putShort", "putString",
            "putUUID", "merge", "remove"
        )

        private data class CustomDataWritebackInsertion(
            val block: BlockStmt,
            val afterStmt: com.github.javaparser.ast.stmt.Statement,
            val stackName: String,
            val varName: String,
            val keyExprText: String,
            val rootVarName: String
        )

        /**
         * First-hop 1.20.1 -> 1.21.1 ports sometimes rewrote `ItemStack#getOrCreateTagElement(key)` into a
         * detached `stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getCompound[OrEmpty](key)`
         * local variable whose mutations are never written back to `stack`. Emit an explicit `CUSTOM_DATA`
         * write-back block after mutating statements when no write-back already exists in the block.
         */
        fun planLateCustomDataChildMutationWriteback(unit: CompilationUnit): List<() -> Unit> {
            val planned = mutableListOf<CustomDataWritebackInsertion>()
            var counter = 0
            for (block in unit.findAll(BlockStmt::class.java)) {
                val stmts = block.statements
                for (i in 0 until stmts.size) {
                    val exprStmt = stmts[i] as? ExpressionStmt ?: continue
                    val varExpr = exprStmt.expression as? VariableDeclarationExpr ?: continue
                    val decl = varExpr.variables.singleOrNull() ?: continue
                    val rawType = decl.type.asString()
                    if (rawType != "CompoundTag" && rawType != "net.minecraft.nbt.CompoundTag") continue
                    val getCompoundCall = decl.initializer.orElse(null) as? MethodCallExpr ?: continue
                    if (getCompoundCall.nameAsString !in setOf("getCompound", "getCompoundOrEmpty") ||
                        getCompoundCall.arguments.size != 1
                    ) continue
                    val keyExpr = getCompoundCall.getArgument(0)
                    if (keyExpr !is StringLiteralExpr && keyExpr !is NameExpr && keyExpr !is FieldAccessExpr) continue
                    val copyTagCall = getCompoundCall.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (copyTagCall.nameAsString != "copyTag" || copyTagCall.arguments.isNotEmpty()) continue
                    val getOrDefaultCall = copyTagCall.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (getOrDefaultCall.nameAsString != "getOrDefault" || getOrDefaultCall.arguments.size != 2) continue
                    if (!getOrDefaultCall.getArgument(0).toString().endsWith("DataComponents.CUSTOM_DATA")) continue
                    if (!getOrDefaultCall.getArgument(1).toString().endsWith("CustomData.EMPTY")) continue
                    val stackExpr = getOrDefaultCall.scope.orElse(null) as? NameExpr ?: continue

                    val varName = decl.nameAsString
                    val stackName = stackExpr.nameAsString
                    var lastMutIdx = -1
                    var alreadyUpdated = false
                    for (j in (i + 1) until stmts.size) {
                        val later = stmts[j]
                        if (later is ReturnStmt || later is ThrowStmt) break
                        val hasCustomDataSet = later.findAll(MethodCallExpr::class.java).any { call ->
                            (call.nameAsString == "set" &&
                                call.scope.map { it.toString() == stackName }.orElse(false) &&
                                call.arguments.isNotEmpty() &&
                                call.getArgument(0).toString().endsWith("DataComponents.CUSTOM_DATA")) ||
                                (call.nameAsString == "update" &&
                                    call.scope.map { it.toString().endsWith("CustomData") }.orElse(false) &&
                                    call.arguments.size >= 2 &&
                                    call.getArgument(0).toString().endsWith("DataComponents.CUSTOM_DATA") &&
                                    call.getArgument(1).toString() == stackName)
                        }
                        if (hasCustomDataSet) {
                            alreadyUpdated = true
                            break
                        }
                        val mutatesVar = later.findAll(MethodCallExpr::class.java).any { call ->
                            call.nameAsString in COMPOUND_TAG_MUTATORS &&
                                call.scope.map { it.toString() == varName }.orElse(false)
                        }
                        if (mutatesVar) lastMutIdx = j
                    }
                    if (alreadyUpdated || lastMutIdx == -1) continue
                    planned += CustomDataWritebackInsertion(
                        block = block,
                        afterStmt = stmts[lastMutIdx],
                        stackName = stackName,
                        varName = varName,
                        keyExprText = keyExpr.toString(),
                        rootVarName = "modporterCustomDataRoot${counter++}"
                    )
                }
            }
            if (planned.isEmpty()) return emptyList()
            return listOf({
                for (ins in planned.asReversed()) {
                    val idx = ins.block.statements.indexOf(ins.afterStmt)
                    if (idx < 0) continue
                    val snippet = """
                        {
                            net.minecraft.nbt.CompoundTag ${ins.rootVarName} = ${ins.stackName}.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag();
                            ${ins.rootVarName}.put(${ins.keyExprText}, ${ins.varName});
                            ${ins.stackName}.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(${ins.rootVarName}));
                        }
                    """.trimIndent()
                    ins.block.addStatement(idx + 1, StaticJavaParser.parseBlock(snippet))
                }
            })
        }
    }
}
