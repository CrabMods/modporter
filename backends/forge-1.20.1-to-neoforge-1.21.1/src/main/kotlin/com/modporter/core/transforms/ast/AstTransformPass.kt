package com.modporter.core.transforms.ast

import com.modporter.core.pipeline.*
import com.modporter.mapping.MappingDatabase
import com.modporter.resources.RESOURCE_ID_RENAMES_121
import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.visitor.ModifierVisitor
import com.github.javaparser.ast.visitor.Visitable
import mu.KotlinLogging
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

private val logger = KotlinLogging.logger {}

/**
 * Pass 2: AST-based transformations using JavaParser.
 * Handles structural code changes that require understanding Java syntax.
 */
class AstTransformPass internal constructor(
    private val mappingDb: MappingDatabase,
    private val dryRunOverlay: com.modporter.core.transforms.DryRunSourceOverlay?
) : Pass {
    constructor(mappingDb: MappingDatabase) : this(mappingDb, null)

    override val name = "AST Transform"
    override val order = 2

    override fun analyze(projectDir: Path): PassResult = processFiles(projectDir, dryRun = true)
    override fun apply(projectDir: Path): PassResult = processFiles(projectDir, dryRun = false)

    private fun processFiles(projectDir: Path, dryRun: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))

        val javaFiles = Files.walk(projectDir)
            .filter { it.extension == "java" }
            .filter { !projectDir.relativize(it).toString().replace('\\', '/').let { rel ->
                com.modporter.core.transforms.util.JavaSourceText.isInBuildOutputDirectory(rel)
            }}
            .toList()

        for (file in javaFiles) {
            try {
                val result = processFile(file, parser, dryRun, skipped)
                changes.addAll(result)
            } catch (e: Exception) {
                errors.add("AST parse error in ${file}: ${e.message}")
                logger.error(e) { "Failed to parse $file" }
            }
        }

        return PassResult(name, changes, errors, skipped)
    }

    private fun processFile(file: Path, parser: JavaParser, dryRun: Boolean, skipped: MutableList<String>): List<Change> {
        val source = dryRunOverlay?.readText(file) ?: file.readText()
        val parseResult = parser.parse(source)
        if (!parseResult.isSuccessful) {
            val problems = parseResult.problems.joinToString("; ") { it.verboseMessage }.ifBlank { "unknown parse failure" }
            val languageLevel = parser.parserConfiguration.languageLevel
            skipped.add("Could not parse $file for AST transforms (languageLevel=$languageLevel): $problems")
            logger.warn { "Could not parse $file for AST transforms (languageLevel=$languageLevel): $problems" }
            return emptyList()
        }

        val cu = parseResult.result.orElse(null) ?: return emptyList()
        val changes = mutableListOf<Change>()

        // Apply all AST transformations
        val transformers = listOf(
            ResourceLocationTransformer(file, changes),
            ModEntryPointTransformer(file, changes),
            CancelableAnnotationTransformer(file, changes),
            EventBusSubscriberTransformer(file, changes),
            EndVertexRemover(file, changes),
            WidgetRenderRenameTransformer(file, changes),
            SelectionListConstructorTransformer(file, changes)
        )

        for (transformer in transformers) {
            transformer.visit(cu, null)
        }

        if ("block/grass" in source) migrateBlockTextureLocations(cu, file, changes)
        if ("getOutputFolder" in source && ("/recipes/" in source || "/loot_tables/" in source)) {
            migrateCustomDataPaths(cu, file, changes)
        }
        val staleImportsRemoved = removeStaleImports(cu)

        // Add missing imports for types introduced by AST transforms
        if (changes.isNotEmpty()) {
            addMissingImports(cu)
        }

        if (staleImportsRemoved) {
            changes.add(Change(
                file = file,
                line = 1,
                description = "Remove stale Forge/NeoForge imports for APIs removed in 1.21",
                before = "stale removed API imports",
                after = "imports removed",
                confidence = Confidence.HIGH,
                ruleId = "ast-stale-imports"
            ))
        }

        if (changes.isNotEmpty()) {
            if (dryRun) {
                dryRunOverlay?.put(file, cu.toString())
            } else {
                file.writeText(cu.toString())
            }
        }

        return changes
    }

    // Custom providers can bypass PackOutput.PathProvider entirely and build
    // the old plural directory directly. Change only the registry segment.
    private fun migrateCustomDataPaths(cu: CompilationUnit, file: Path, changes: MutableList<Change>) {
        fun type(name: String, fqn: String): Boolean = name == fqn ||
            name == fqn.substringAfterLast('.') && cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
        fun parts(expr: Expression): List<Expression> =
            if (expr is BinaryExpr && expr.operator == BinaryExpr.Operator.PLUS) parts(expr.left) + parts(expr.right)
            else listOf(expr)
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "resolve" || call.arguments.size != 1) continue
            val folder = call.scope.orElse(null) as? MethodCallExpr ?: continue
            if (folder.nameAsString != "getOutputFolder" || folder.arguments.isNotEmpty()) continue
            val field = folder.scope.orElse(null) as? FieldAccessExpr ?: continue
            if (field.scope !is ThisExpr) continue
            val owner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (owner.implementedTypes.none { type(it.nameWithScope, "net.minecraft.data.DataProvider") }) continue
            val output = owner.getFieldByName(field.nameAsString).orElse(null)?.variables?.singleOrNull() ?: continue
            if (!type(output.typeAsString, "net.minecraft.data.PackOutput")) continue
            val path = parts(call.getArgument(0))
            if (path.size != 5 || (path[0] as? StringLiteralExpr)?.asString() != "data/" ||
                (path[4] as? StringLiteralExpr)?.asString() != ".json") continue
            val ns = path[1] as? MethodCallExpr ?: continue
            val tail = path[3] as? MethodCallExpr ?: continue
            val location = ns.scope.orElse(null) as? NameExpr ?: continue
            if (ns.nameAsString != "getNamespace" || tail.nameAsString != "getPath" ||
                ns.arguments.isNotEmpty() || tail.arguments.isNotEmpty() || tail.scope.orElse(null) != location) continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val key = method.parameters.singleOrNull { it.nameAsString == location.nameAsString } ?: continue
            if (!type(key.typeAsString, "net.minecraft.resources.ResourceLocation")) continue
            val literal = path[2] as? StringLiteralExpr ?: continue
            val before = literal.asString()
            if (!before.endsWith('/')) continue
            val after = when {
                before.startsWith("/recipes/") -> "/recipe/" + before.removePrefix("/recipes/")
                before.startsWith("/loot_tables/") -> "/loot_table/" + before.removePrefix("/loot_tables/")
                else -> continue
            }
            literal.setString(after)
            changes += Change(file = file, line = literal.begin.map { it.line }.orElse(0),
                description = "Emit custom data under the singular target registry path", before = before, after = after,
                confidence = Confidence.HIGH, ruleId = "ast-pack-output-registry-path")
        }
    }

    // A model generator may store a texture id before passing it to texture().
    // Match the location factory and exact vanilla path, never arbitrary strings.
    private fun migrateBlockTextureLocations(cu: CompilationUnit, file: Path, changes: MutableList<Change>) {
        val location = "net.minecraft.resources.ResourceLocation"
        val imported = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == location }
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            val owner = call.scope.orElse(null)?.toString() ?: continue
            if (owner != location && !(owner == "ResourceLocation" && imported)) continue
            val args = call.arguments
            val path = when (call.nameAsString) {
                "parse", "tryParse", "withDefaultNamespace" -> args.singleOrNull()
                "fromNamespaceAndPath", "tryBuild" -> if (args.size == 2 &&
                    (args[0] as? StringLiteralExpr)?.asString() == "minecraft") args[1] else null
                else -> null
            } as? StringLiteralExpr ?: continue
            val before = path.asString()
            val explicit = ':' in before
            if (explicit && call.nameAsString !in setOf("parse", "tryParse")) continue
            val id = if (explicit) before else "minecraft:$before"
            if (!id.startsWith("minecraft:block/")) continue
            val mapped = RESOURCE_ID_RENAMES_121[id] ?: continue
            val after = if (explicit) mapped else mapped.removePrefix("minecraft:")
            changes.add(Change(file = file, line = path.begin.map { it.line }.orElse(0),
                description = "Update vanilla block texture identifier in a resource location",
                before = before, after = after, confidence = Confidence.HIGH, ruleId = "ast-rl-block-texture"))
            path.setString(after)
        }
    }

    /**
     * Add imports for types introduced by AST transformations.
     */
    private fun addMissingImports(cu: CompilationUnit) {
        val existingImports = cu.imports.map { it.nameAsString }.toSet()
        val sourceCode = cu.toString()

        val neededImports = mapOf(
            "net.neoforged.fml.ModContainer" to "ModContainer",
            "net.neoforged.fml.common.EventBusSubscriber" to "@EventBusSubscriber",
            "net.neoforged.bus.api.ICancellableEvent" to "ICancellableEvent",
        )

        for ((importFqn, marker) in neededImports) {
            if (sourceCode.contains(marker) && importFqn !in existingImports) {
                cu.addImport(importFqn)
            }
        }

    }

    private fun removeStaleImports(cu: CompilationUnit): Boolean {
        val fmlLoadingContext = "net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext"
        val loadingContextStillUsed =
            cu.findAll(NameExpr::class.java).any { it.nameAsString == "FMLJavaModLoadingContext" } ||
                cu.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString == "FMLJavaModLoadingContext"
                }
        val staleImports = listOf(
            fmlLoadingContext,
            "net.minecraftforge.eventbus.api.Cancelable",
            "net.neoforged.bus.api.Cancelable",
        )
        val identifiers by lazy {
            cu.types.flatMap { it.findAll(SimpleName::class.java) }.mapTo(mutableSetOf()) { it.identifier }
        }
        return cu.imports.removeIf { entry ->
            val name = entry.nameAsString
            val optional = name.startsWith("javax.json.") || name == "net.neoforged.neoforge.common.data.ForgeItemTagsProvider"
            name in staleImports && (name != fmlLoadingContext || !loadingContextStillUsed) ||
                optional && !entry.isAsterisk && !entry.isStatic && entry.name.identifier !in identifiers
        }
    }
}

/**
 * Transforms `new ResourceLocation(ns, path)` -> `ResourceLocation.fromNamespaceAndPath(ns, path)`
 * and `new ResourceLocation(str)` -> `ResourceLocation.parse(str)`
 */
class ResourceLocationTransformer(
    private val file: Path,
    private val changes: MutableList<Change>
) : ModifierVisitor<Void>() {

    override fun visit(n: ObjectCreationExpr, arg: Void?): Visitable {
        if (n.typeAsString == "ResourceLocation") {
            val line = n.begin.map { it.line }.orElse(0)
            val args = n.arguments

            when (args.size) {
                2 -> {
                    // new ResourceLocation(ns, path) -> ResourceLocation.fromNamespaceAndPath(ns, path)
                    val replacement = MethodCallExpr(
                        NameExpr("ResourceLocation"),
                        "fromNamespaceAndPath",
                        n.arguments
                    )
                    changes.add(Change(
                        file = file, line = line,
                        description = "ResourceLocation constructor -> fromNamespaceAndPath",
                        before = n.toString(),
                        after = replacement.toString(),
                        confidence = Confidence.HIGH,
                        ruleId = "ast-rl-two-arg"
                    ))
                    return replacement
                }
                1 -> {
                    // new ResourceLocation(str) -> ResourceLocation.parse(str)
                    val replacement = MethodCallExpr(
                        NameExpr("ResourceLocation"),
                        "parse",
                        n.arguments
                    )
                    changes.add(Change(
                        file = file, line = line,
                        description = "ResourceLocation constructor -> parse",
                        before = n.toString(),
                        after = replacement.toString(),
                        confidence = Confidence.HIGH,
                        ruleId = "ast-rl-one-arg"
                    ))
                    return replacement
                }
            }
        }
        return super.visit(n, arg)
    }
}

/**
 * Transforms @Mod constructor to accept IEventBus and ModContainer parameters.
 * Removes FMLJavaModLoadingContext.get().getModEventBus() calls.
 */
class ModEntryPointTransformer(
    private val file: Path,
    private val changes: MutableList<Change>
) : ModifierVisitor<Void>() {

    override fun visit(n: ClassOrInterfaceDeclaration, arg: Void?): Visitable {
        // Check if class has @Mod annotation
        val modAnnotation = n.annotations.find { it.nameAsString == "Mod" }
        if (modAnnotation != null) {
            // Find constructors and check if they already have ModContainer param
            for (constructor in n.constructors) {
                val hasModContainer = constructor.parameters.any {
                    it.typeAsString == "ModContainer"
                }
                if (!hasModContainer) {
                    transformModConstructor(constructor, n)
                }
            }
        }
        return super.visit(n, arg)
    }

    private fun transformModConstructor(constructor: ConstructorDeclaration, classDecl: ClassOrInterfaceDeclaration) {
        val line = constructor.begin.map { it.line }.orElse(0)

        // In NeoForge 1.21.1 the @Mod constructor receives only ModContainer (no IEventBus).
        // The mod obtains the event bus via modContainer.getEventBus().
        val beforeParams = constructor.parameters.joinToString(", ") { "${it.type} ${it.name}" }

        constructor.addParameter("ModContainer", "modContainer")

        val afterParams = constructor.parameters.joinToString(", ") { "${it.type} ${it.name}" }

        changes.add(Change(
            file = file, line = line,
            description = "Add ModContainer to @Mod constructor (NeoForge 1.21 style)",
            before = "public ${classDecl.nameAsString}($beforeParams)",
            after = "public ${classDecl.nameAsString}($afterParams)",
            confidence = Confidence.HIGH,
            ruleId = "ast-mod-constructor"
        ))

        // Replace FMLJavaModLoadingContext.get().getModEventBus() with modContainer.getEventBus()
        for (stmt in constructor.body.statements) {
            val stmtStr = stmt.toString()
            if (stmtStr.contains("FMLJavaModLoadingContext.get().getModEventBus()")) {
                // If it's an assignment like: IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
                // Replace RHS with modContainer.getEventBus()
                if (stmt is com.github.javaparser.ast.stmt.ExpressionStmt) {
                    val expr = stmt.expression
                    if (expr is com.github.javaparser.ast.expr.VariableDeclarationExpr) {
                        for (v in expr.variables) {
                            val init = v.initializer.orElse(null)?.toString() ?: ""
                            if (init.contains("FMLJavaModLoadingContext.get().getModEventBus()")) {
                                v.setInitializer(com.github.javaparser.StaticJavaParser.parseExpression("modContainer.getEventBus()"))
                                changes.add(Change(
                                    file = file,
                                    line = stmt.begin.map { it.line }.orElse(0),
                                    description = "Replace FMLJavaModLoadingContext.get().getModEventBus() with modContainer.getEventBus()",
                                    before = stmtStr.trim(),
                                    after = stmt.toString().trim(),
                                    confidence = Confidence.HIGH,
                                    ruleId = "ast-replace-fmljavamod-eventbus"
                                ))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Transforms @Cancelable annotation to implements ICancellableEvent.
 */
class CancelableAnnotationTransformer(
    private val file: Path,
    private val changes: MutableList<Change>
) : ModifierVisitor<Void>() {

    override fun visit(n: ClassOrInterfaceDeclaration, arg: Void?): Visitable {
        val cancelable = n.annotations.find {
            it.nameAsString == "Cancelable" || it.nameAsString == "net.minecraftforge.eventbus.api.Cancelable"
        }
        if (cancelable != null) {
            n.annotations.remove(cancelable)
            // Add ICancellableEvent to implements list
            if (!n.implementedTypes.any { it.nameAsString == "ICancellableEvent" }) {
                n.addImplementedType("ICancellableEvent")
            }
            val line = cancelable.begin.map { it.line }.orElse(0)
            changes.add(Change(
                file = file, line = line,
                description = "@Cancelable -> implements ICancellableEvent",
                before = "@Cancelable",
                after = "implements ICancellableEvent",
                confidence = Confidence.HIGH,
                ruleId = "ast-cancelable"
            ))
        }
        return super.visit(n, arg)
    }
}

/**
 * Transforms @Mod.EventBusSubscriber to @EventBusSubscriber.
 */
class EventBusSubscriberTransformer(
    private val file: Path,
    private val changes: MutableList<Change>
) : ModifierVisitor<Void>() {

    override fun visit(n: ClassOrInterfaceDeclaration, arg: Void?): Visitable {
        val annotation = n.annotations.find {
            it.nameAsString == "Mod.EventBusSubscriber"
        }
        if (annotation != null) {
            val line = annotation.begin.map { it.line }.orElse(0)
            // Replace annotation name
            annotation.setName("EventBusSubscriber")
            changes.add(Change(
                file = file, line = line,
                description = "@Mod.EventBusSubscriber -> @EventBusSubscriber",
                before = "@Mod.EventBusSubscriber",
                after = "@EventBusSubscriber",
                confidence = Confidence.HIGH,
                ruleId = "ast-eventbus-subscriber"
            ))
        }
        return super.visit(n, arg)
    }
}

/**
 * Removes .endVertex() calls (no longer needed in 1.21).
 */
class EndVertexRemover(
    private val file: Path,
    private val changes: MutableList<Change>
) : ModifierVisitor<Void>() {

    override fun visit(n: MethodDeclaration, arg: Void?): Visitable? {
        if (n.nameAsString == "endVertex" && n.parameters.isEmpty() && n.type.isVoidType) {
            val owner = n.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val isVertexConsumer = owner != null && (
                owner.implementedTypes.any { it.nameAsString == "VertexConsumer" } ||
                    owner.extendedTypes.any { it.nameAsString == "VertexConsumer" }
                )
            if (isVertexConsumer) {
                val overrideAnn = n.annotations.firstOrNull { it.nameAsString == "Override" }
                if (overrideAnn != null) {
                    val line = overrideAnn.begin.map { it.line }.orElse(0)
                    overrideAnn.remove()
                    changes.add(Change(
                        file = file, line = line,
                        description = "Remove obsolete @Override on endVertex() (removed from VertexConsumer in 1.21)",
                        before = "@Override",
                        after = "",
                        confidence = Confidence.HIGH,
                        ruleId = "ast-remove-endvertex"
                    ))
                }
            }
        }
        return super.visit(n, arg)
    }

    override fun visit(n: ExpressionStmt, arg: Void?): Visitable? {
        val expr = n.expression
        if (expr is MethodCallExpr && expr.nameAsString == "endVertex" && expr.arguments.isEmpty()) {
            val scope = expr.scope.orElse(null)
            if (scope == null || !isStatementExpression(scope)) {
                val line = n.begin.map { it.line }.orElse(0)
                changes.add(Change(
                    file = file, line = line,
                    description = "Remove standalone endVertex() statement (auto-flushed in 1.21)",
                    before = n.toString(),
                    after = "",
                    confidence = Confidence.HIGH,
                    ruleId = "ast-remove-endvertex"
                ))
                return null
            }
        }
        return super.visit(n, arg)
    }

    private fun isStatementExpression(expr: Expression): Boolean =
        expr is MethodCallExpr ||
            expr is AssignExpr ||
            expr is ObjectCreationExpr ||
            (expr is UnaryExpr && expr.operator in setOf(
                UnaryExpr.Operator.POSTFIX_INCREMENT,
                UnaryExpr.Operator.POSTFIX_DECREMENT,
                UnaryExpr.Operator.PREFIX_INCREMENT,
                UnaryExpr.Operator.PREFIX_DECREMENT
            ))

    override fun visit(n: MethodCallExpr, arg: Void?): Visitable {
        if (n.nameAsString == "endVertex" && n.arguments.isEmpty()) {
            val line = n.begin.map { it.line }.orElse(0)
            val replacement = n.scope.map { it.toString() }.orElse("")
            changes.add(Change(
                file = file, line = line,
                description = "Remove endVertex() call (auto-flushed in 1.21)",
                before = n.toString(),
                after = replacement,
                confidence = Confidence.HIGH,
                ruleId = "ast-remove-endvertex"
            ))
            // Return the scope expression (the object the method was called on)
            // so the chain continues without endVertex
            return n.scope.orElse(n)
        }
        return super.visit(n, arg)
    }
}

/**
 * Renames render() to renderWidget() in classes that extend AbstractWidget subclasses.
 * In NeoForge 1.21.1, AbstractWidget.render() is final; subclasses must override renderWidget() instead.
 * Affected superclasses: EditBox, Button, AbstractButton, AbstractSliderButton,
 * AbstractWidget, ObjectSelectionList, AbstractSelectionList.
 * Screen subclasses must keep render().
 */
class WidgetRenderRenameTransformer(
    private val file: Path,
    private val changes: MutableList<Change>
) : ModifierVisitor<Void>() {

    companion object {
        /** Known AbstractWidget subclasses where render() became renderWidget() */
        private val WIDGET_PARENT_TYPES = setOf(
            "AbstractWidget", "EditBox", "Button", "AbstractButton",
            "AbstractSliderButton", "ImageButton", "StateSwitchingButton",
            "ObjectSelectionList", "AbstractSelectionList"
        )
    }

    override fun visit(n: ClassOrInterfaceDeclaration, arg: Void?): Visitable {
        // Check if this class extends a known widget type
        val extendsWidget = n.extendedTypes.any { ext -> isWidgetType(ext.nameAsString) }

        if (extendsWidget) {
            // Find render methods with the GuiGraphics signature and rename to renderWidget
            for (method in n.methods) {
                renameWidgetRenderMethod(method)
            }
        }
        return super.visit(n, arg)
    }

    override fun visit(n: ObjectCreationExpr, arg: Void?): Visitable {
        if (isWidgetType(n.type.nameAsString)) {
            n.anonymousClassBody.ifPresent { body ->
                body.filterIsInstance<MethodDeclaration>()
                    .forEach { renameWidgetRenderMethod(it) }
            }
        }
        return super.visit(n, arg)
    }

    private fun isWidgetType(typeName: String): Boolean =
        WIDGET_PARENT_TYPES.any { typeName == it || typeName.endsWith(".$it") }

    private fun renameWidgetRenderMethod(method: MethodDeclaration) {
        if (method.nameAsString == "render" && hasGuiGraphicsSignature(method)) {
            val line = method.begin.map { it.line }.orElse(0)
            changes.add(Change(
                file = file, line = line,
                description = "Widget render() -> renderWidget() (AbstractWidget.render is final in 1.21)",
                before = "public void render(GuiGraphics ...)",
                after = "public void renderWidget(GuiGraphics ...)",
                confidence = Confidence.HIGH,
                ruleId = "ast-widget-render-rename"
            ))
            // AbstractWidget.render is final and calls renderWidget virtually. Re-entering
            // that dispatcher from the renamed hook recurses instead of drawing its parent.
            for (call in method.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "render" || call.arguments.size != 4 ||
                    call.scope.orElse(null) !is SuperExpr || call.findAncestor(MethodDeclaration::class.java).orElse(null) !== method) continue
                call.setName("renderWidget")
            }
            method.setName("renderWidget")
        }
    }

    private fun hasGuiGraphicsSignature(method: MethodDeclaration): Boolean {
        // render(GuiGraphics, int, int, float) — the standard widget render signature
        val params = method.parameters
        return params.size == 4 &&
            params[0].typeAsString.contains("GuiGraphics") &&
            params[1].typeAsString == "int" &&
            params[2].typeAsString == "int" &&
            params[3].typeAsString == "float"
    }
}

/**
 * Transforms ObjectSelectionList/AbstractSelectionList super() constructor calls
 * from 6-param (Forge) to 5-param (NeoForge).
 * Forge:    super(mc, width, height, top, bottom, slotHeight)
 * NeoForge: super(mc, width, height, y, itemHeight)
 * The 'bottom' parameter (5th) is removed; 'height' (3rd) is no longer full screen height
 * but the visible area height (bottom - top).
 */
class SelectionListConstructorTransformer(
    private val file: Path,
    private val changes: MutableList<Change>
) : ModifierVisitor<Void>() {

    companion object {
        private val SELECTION_LIST_TYPES = setOf(
            "ObjectSelectionList", "AbstractSelectionList", "ContainerObjectSelectionList"
        )
        private val LEGACY_BOUNDS_RENAMES = mapOf(
            ("setLeftPos" to 1) to "setX",
            ("getLeft" to 0) to "getX",
            ("getTop" to 0) to "getY"
        )
        private val REMOVED_SELECTION_LIST_SETTERS = setOf(
            "setRenderBackground", "setRenderTopAndBottom"
        )
    }

    override fun visit(n: ClassOrInterfaceDeclaration, arg: Void?): Visitable {
        val extendsSelectionList = n.extendedTypes.any { ext ->
            SELECTION_LIST_TYPES.any { ext.nameAsString == it || ext.nameAsString.endsWith(".$it") }
        }

        if (extendsSelectionList) {
            // Transform super() calls in constructors from 6 args to 5 args
            for (constructor in n.constructors) {
                val removedBottomArg = transformSuperCall(constructor)
                transformConstructorParams(constructor, removedBottomArg)
            }
            rewriteLegacyBoundsCalls(n)
            for (stmt in n.findAll(ExpressionStmt::class.java).toList()) {
                val call = stmt.expression as? MethodCallExpr ?: continue
                if (call.arguments.size != 1) continue
                val scope = call.scope.orElse(null)
                if (scope != null && scope !is ThisExpr) continue
                if (call.nameAsString in REMOVED_SELECTION_LIST_SETTERS) {
                    val line = stmt.begin.map { it.line }.orElse(0)
                    val before = stmt.toString().trim()
                    stmt.remove()
                    changes.add(Change(
                        file = file, line = line,
                        description = "Remove ${call.nameAsString}() call (removed from AbstractSelectionList in 1.21.1)",
                        before = before,
                        after = "",
                        confidence = Confidence.HIGH,
                        ruleId = "ast-selection-list-setters"
                    ))
                }
            }
        }
        return super.visit(n, arg)
    }

    /**
     * Transform super(mc, width, height, top, bottom, slotHeight) to super(mc, width, height, y, itemHeight)
     * and return the removed 5th argument expression, if transformed.
     */
    private fun transformSuperCall(constructor: ConstructorDeclaration): Expression? {
        for (stmt in constructor.body.statements) {
            if (stmt is ExplicitConstructorInvocationStmt && !stmt.isThis && stmt.arguments.size == 6) {
                val line = stmt.begin.map { it.line }.orElse(0)
                val before = stmt.toString().trim()

                // Remove the 5th argument (index 4 = bottom)
                val removed = stmt.arguments.removeAt(4)

                val after = stmt.toString().trim()
                changes.add(Change(
                    file = file, line = line,
                    description = "ObjectSelectionList super() 6-param -> 5-param (remove bottom)",
                    before = before,
                    after = after,
                    confidence = Confidence.HIGH,
                    ruleId = "ast-selection-list-super"
                ))
                return removed
            }
        }
        return null
    }

    /**
     * Only remove the 'bottom' parameter from the subclass constructor when `super(...)` actually
     * removed a bare parameter reference matching that parameter and it is no longer referenced
     * anywhere in the constructor body. Constructors accepting `(..., x, y, width, height, slotHeight)`
     * and computing `y + height` for `super(...)` keep their parameter list intact.
     */
    private fun transformConstructorParams(constructor: ConstructorDeclaration, removedBottomArg: Expression?) {
        val removedName = (removedBottomArg as? NameExpr)?.nameAsString ?: return
        val params = constructor.parameters
        if (params.size < 6) return
        val bottomIdx = params.indexOfFirst { it.typeAsString == "int" && it.nameAsString == removedName }
        if (bottomIdx < 0) return
        val stillReferenced = constructor.body.findAll(NameExpr::class.java).any { it.nameAsString == removedName }
        if (stillReferenced) return

        val line = constructor.begin.map { it.line }.orElse(0)
        val bottomParam = params[bottomIdx]
        changes.add(Change(
            file = file, line = line,
            description = "Remove 'bottom' parameter from SelectionList subclass constructor",
            before = "..., ${bottomParam.typeAsString} ${bottomParam.nameAsString}, ...",
            after = "(parameter removed)",
            confidence = Confidence.HIGH,
            ruleId = "ast-selection-list-constructor"
        ))
        params.removeAt(bottomIdx)
    }

    /**
     * In Minecraft 1.21.1, AbstractSelectionList extends AbstractContainerWidget/AbstractWidget:
     * setLeftPos(int) -> setX(int), getLeft() -> getX(), getTop() -> getY().
     * Only rewrites calls scoped to the selection list itself when the subclass does not declare its own method.
     */
    private fun rewriteLegacyBoundsCalls(classDecl: ClassOrInterfaceDeclaration) {
        val declaredMethods = classDecl.methods.map { it.nameAsString to it.parameters.size }.toSet()
        for (call in classDecl.findAll(MethodCallExpr::class.java)) {
            if (call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) !== classDecl) continue
            val key = call.nameAsString to call.arguments.size
            val replacement = LEGACY_BOUNDS_RENAMES[key] ?: continue
            if (key in declaredMethods) continue
            val scope = call.scope.orElse(null)
            if (scope != null && scope !is ThisExpr && scope !is SuperExpr) continue
            val before = call.toString()
            call.setName(replacement)
            changes.add(Change(
                file = file,
                line = call.begin.map { it.line }.orElse(0),
                description = "AbstractSelectionList.${key.first}() -> AbstractWidget.$replacement()",
                before = before,
                after = call.toString(),
                confidence = Confidence.HIGH,
                ruleId = "forge-1.20.1-to-neoforge-1.21.1.ast.selection-list-widget-bounds"
            ))
        }
    }
}
