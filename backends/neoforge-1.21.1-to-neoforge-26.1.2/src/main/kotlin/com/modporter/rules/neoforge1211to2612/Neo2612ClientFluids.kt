package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Client fluid appearance, fog and 1.21.1 blocks atlas sprites on 26.1.2.
 *
 * - 1.21.1 IClientFluidTypeExtensions answered a fluid's still/flowing/overlay textures and tint at every
 *   tesselation (LiquidBlockRenderer, FluidSpriteCache); 26.1.2 keeps only overlay/fog hooks there and draws the
 *   baked FluidModel of RegisterFluidModelsEvent. The API type delta renames the interface to the generated
 *   LegacyClientFluidTypeExtensions (the 1.21.1 accessors); LegacyFluidModels registers a FluidModel.Unbaked of
 *   every fluid whose extensions are this mod's, with a FluidTintSource that calls the 1.21.1 tint accessors and a
 *   CustomFluidRenderer that reads the positional textures and tint at every tesselation and draws them with vanilla
 *   FluidRenderer#tesselate. The no-argument texture accessors become the model's materials and must be constant
 *   (26.1.2 bakes them once per resource reload, where 1.21.1 read them per tesselation and per bucket model bake).
 * - The removed FluidType.initializeClient hook: every fluid type declaring it extends the generated LegacyFluidType,
 *   and LegacyFluidModels replays it in RegisterClientExtensionsEvent. A library (no mod id) ships LegacyFluidType and
 *   its extensions interface in its client-contract manifest; the consuming mod replays them for its own fluids.
 * - Fog: the 1.21.1 Vector3f modifyFogColor is bridged to the 26.1.2 Vector4f hook (LegacyClientFluidTypeExtensions,
 *   LegacyFogColorMixin); a modifyFogRender of RenderSystem fog start/end/shape writes the FogData fields vanilla
 *   26.1.2 fluid fog environments set from those values. Fog inputs 26.1.2 hands in another form fail closed.
 * - Readers of the accessors keep the 1.21.1 calls; a fluid without this mod's extensions answers from another
 *   port's extensions or its 26.1.2 FluidModel (LegacyClientFluidTypeExtensions.Ported/ModelView).
 * - Minecraft.getTextureAtlas(BLOCK_ATLAS) and the 1.21.1 client Material of the blocks atlas read sprites through
 *   LegacyAtlases, which answers only where the 1.21.1 and 26.1.2 blocks atlases stitch the same texture.
 */
class Neo2612ClientFluids {
    private companion object {
        const val EXT = "net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions"
        const val FLUID_TYPE = "net.neoforged.neoforge.fluids.FluidType"
        const val FLUID_STACK = "net.neoforged.neoforge.fluids.FluidStack"
        const val WORLD_GETTER = "net.minecraft.world.level.BlockAndTintGetter"
        const val BLOCK_GETTER = "net.minecraft.world.level.BlockGetter"
        const val MATERIAL = "net.minecraft.client.resources.model.Material"
        const val MODEL_BAKER = "net.minecraft.client.resources.model.ModelBaker"
        const val MINECRAFT = "net.minecraft.client.Minecraft"
        const val IDENTIFIER = "net.minecraft.resources.ResourceLocation"
        const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        const val FOG_SHAPE = "com.mojang.blaze3d.shaders.FogShape"
        const val LEGACY_FOG_RENDERER = "net.minecraft.client.renderer.FogRenderer"
        const val FOG_ENVIRONMENT = "net.minecraft.client.renderer.fog.environment.FogEnvironment"
        const val FOG_DATA = "net.minecraft.client.renderer.fog.FogData"
        /** minecraft-patched-26.1.2.126-sources.jar entry the fog colour mixin targets. */
        const val FOG_RENDERER_SOURCE = "net/minecraft/client/renderer/fog/FogRenderer.java"
        const val FOG_RENDERER_SHA256 = "cc9c9e1d87fa95f2f8d2db8deb5abfa834ac21db986db1ab76e1f9f16ecfc364"
        val BLOCK_ATLAS = setOf("net.minecraft.world.inventory.InventoryMenu.BLOCK_ATLAS", "net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS")
        const val TARGET_BLOCK_ATLAS = "net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS"
        /**
         * 1.21.1 Sheets.CHEST_SHEET and 26.1.2 Sheets.CHEST_SHEET are both "minecraft:textures/atlas/chest.png" (Sheets.java:37 in
         * both), stitched from the minecraft:chests atlas definition (1.21.1 ModelManager.java:52, 26.1.2 AtlasManager.java:38) whose
         * `minecraft:single` source codec is unchanged (SingleFile: `resource`, optional `sprite`, sprite id = sprite or resource).
         */
        const val CHEST_SHEET = "net.minecraft.client.renderer.Sheets.CHEST_SHEET"
        const val CHEST_RENDERER = "net.minecraft.client.renderer.blockentity.ChestRenderer"
        val STANDARD_SHEET_ATLASES = linkedMapOf(
            "net.minecraft.client.renderer.Sheets.SHIELD_SHEET" to ("shield_patterns.json" to "textures/atlas/shield_patterns.png"),
            "net.minecraft.client.renderer.Sheets.BANNER_SHEET" to ("banner_patterns.json" to "textures/atlas/banner_patterns.png"),
            "net.minecraft.client.renderer.Sheets.BED_SHEET" to ("beds.json" to "textures/atlas/beds.png"),
            "net.minecraft.client.renderer.Sheets.SHULKER_SHEET" to ("shulker_boxes.json" to "textures/atlas/shulker_boxes.png"),
            "net.minecraft.client.renderer.Sheets.SIGN_SHEET" to ("signs.json" to "textures/atlas/signs.png"),
            "net.minecraft.client.renderer.Sheets.DECORATED_POT_SHEET" to ("decorated_pot.json" to "textures/atlas/decorated_pot.png")
        )
        const val CHEST_TYPE = "net.minecraft.world.level.block.state.properties.ChestType"
        const val TARGET_IDENTIFIER = "net.minecraft.resources.Identifier"
        const val SLOT = "net.minecraft.world.inventory.Slot"
        const val PAIR = "com.mojang.datafixers.util.Pair"
        const val ENTITY_RENDERER = "net.minecraft.client.renderer.entity.EntityRenderer"
        const val LIVING_RENDERER = "net.minecraft.client.renderer.entity.LivingEntityRenderer"
        /** 1.21.1 blocks atlas slot icons whose 26.1.2 constants of the same name are pixel-equal GUI sprites. */
        val SLOT_ICONS = listOf("HELMET", "CHESTPLATE", "LEGGINGS", "BOOTS", "SHIELD").map { "net.minecraft.world.inventory.InventoryMenu.EMPTY_ARMOR_SLOT_$it" }.toSet()
        val TEXTURES = setOf("getStillTexture", "getFlowingTexture", "getOverlayTexture")
        /** BlockGetter members of 1.21.1 (with its supertypes) that 26.1.2 BlockGetter keeps. */
        val GETTER_OWNERS = setOf(BLOCK_GETTER, "net.minecraft.world.level.LevelHeightAccessor", "net.neoforged.neoforge.common.extensions.IBlockGetterExtension")
        /** 1.21.1 accessors whose 26.1.2 counterpart is not a FluidModel value. */
        val REFUSED = mapOf(
            "renderFluid" to "1.21.1 custom fluid tesselation into a VertexConsumer; 26.1.2 CustomFluidRenderer draws into FluidRenderer.Output",
            "renderOverlay" to "a 1.21.1 screen overlay drawn into a PoseStack; 26.1.2 draws it into a MultiBufferSource")
        /** 1.21.1 modifyFogRender parameters 26.1.2 ClientHooks#onSetupFog no longer passes in the same form. */
        val FOG_RENDER_INPUTS = mapOf(1 to "fog mode (1.21.1 called the hook for the sky and the terrain pass; 26.1.2 once per frame with a FogEnvironment)",
            2 to "render distance (1.21.1 passed blocks, 26.1.2 passes chunks)", 4 to "near distance", 5 to "far distance",
            6 to "fog shape (26.1.2 environmental fog is spherical)")
    }

    private var extensions = false
    private var providers = false
    private var atlases = false
    private var materials = false
    /** Sprite ids this project's own 1.21.1 chest atlas definition stitches (`minecraft:single` sources), once a chest Material needs them. */
    private var chestSprites: Set<String>? = null
    private var fluidTypes = false
    private val ownModelOwners = linkedSetOf<Neo2612GeneratedMixins.Owner>()
    private var fogColor = false
    /** The project names 1.21.1 net.minecraft.util.FastColor, which the API type delta renames to LegacyFastColor. */
    private var fastColor = false
    /** Qualified names of project fluid types whose `extends FluidType` becomes LegacyFluidType ([prepare]). */
    private val roots = linkedSetOf<String>()
    private val prepareErrors = mutableListOf<String>()
    private val notes = mutableListOf<ReportNote>()
    private val slotIconCopies = linkedMapOf<Path, ByteArray>()

    fun slotIconTextures(): Map<Path, ByteArray> = slotIconCopies.toMap()
    private val reprinted = mutableListOf<ObjectCreationExpr>()
    /** 1.21.1 level parameters that become BlockGetter ([levels], identity: JavaParser nodes compare structurally). */
    private val levelTargets: MutableSet<Parameter> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
    /** Project calls of a one-argument getTextureLocation ([prepare]): readers of entity renderer texture locations. */
    private var textureReads: List<MethodCallExpr> = emptyList()
    /** (LegacyFluidType, LegacyClientFluidTypeExtensions) of the linked libraries that ship fluid client hooks. */
    var linkedFluids: List<Pair<String, String>> = emptyList()

    private fun pkg(project: Path) = "com.modporter.generated.${requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
        "Client fluid and atlas contracts need a mod id or rootProject.name"
    }}.v2612.client.render"

    private fun qualified(type: ClassOrInterfaceType): String? = runCatching {
        type.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null }
    }.getOrNull()

    private fun ancestry(declaration: ResolvedReferenceTypeDeclaration?): Set<String> = if (declaration == null) emptySet() else
        runCatching { declaration.allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet()) + declaration.qualifiedName

    private fun declaringType(call: MethodCallExpr): String? = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()

    private fun paramTypes(method: MethodDeclaration): List<String>? = runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull()

    private fun isBlocksAtlasIdentifierExpr(expr: Expression): Boolean {
        val call = (expr as? EnclosedExpr)?.inner as? MethodCallExpr ?: expr as? MethodCallExpr ?: return false
        val owner = call.scope.orElse(null)?.toString()?.substringAfterLast('.')
        if (owner != null && owner !in setOf("ResourceLocation", "Identifier")) return false
        return when (call.nameAsString) {
            "fromNamespaceAndPath" -> call.arguments.size == 2 &&
                (call.getArgument(0) as? StringLiteralExpr)?.asString() == "minecraft" &&
                (call.getArgument(1) as? StringLiteralExpr)?.asString() == "textures/atlas/blocks.png"
            "withDefaultNamespace" -> call.arguments.size == 1 &&
                (call.getArgument(0) as? StringLiteralExpr)?.asString() == "textures/atlas/blocks.png"
            "parse", "tryParse" -> call.arguments.size == 1 &&
                (call.getArgument(0) as? StringLiteralExpr)?.asString() in setOf("minecraft:textures/atlas/blocks.png", "textures/atlas/blocks.png")
            else -> false
        }
    }

    /** The field a name or field access reads, as `Owner.NAME`, or null. */
    private fun fieldName(expression: Expression): String? {
        val declaration = runCatching {
            when (expression) { is NameExpr -> expression.resolve(); is FieldAccessExpr -> expression.resolve(); else -> null }
        }.getOrNull() ?: return null
        if (!declaration.isField) return null
        return "${declaration.asField().declaringType().qualifiedName}.${declaration.name}"
    }

    /** The enum constant a name or field access reads, as `Enum.NAME`, or null. */
    private fun enumConstant(expression: Expression): String? {
        val declaration = runCatching {
            when (expression) { is NameExpr -> expression.resolve(); is FieldAccessExpr -> expression.resolve(); else -> null }
        }.getOrNull() ?: return null
        if (!declaration.isEnumConstant) return null
        return runCatching { "${declaration.asEnumConstant().type.describe()}.${declaration.name}" }.getOrNull()
    }

    private fun location(project: Path, node: Node): String = node.findCompilationUnit().flatMap { it.storage }
        .map { runCatching { project.toAbsolutePath().normalize().relativize(it.path.toAbsolutePath().normalize()) }.getOrDefault(it.path).toString().replace('\\', '/') }
        .orElse("<source>") + node.range.map { ":${it.begin.line}" }.orElse("")

    /** A fluid type declaring the 1.21.1 initializeClient hook: the class or anonymous creation that declares it. */
    private fun hooks(unit: CompilationUnit): List<Pair<MethodDeclaration, Node>> = unit.findAll(MethodDeclaration::class.java).mapNotNull { method ->
        if (method.nameAsString != "initializeClient" || method.parameters.size != 1 || method.isStatic) return@mapNotNull null
        val parent = method.parentNode.orElse(null)
        val types = when (parent) {
            is ClassOrInterfaceDeclaration -> ancestry(runCatching { parent.resolve() }.getOrNull())
            is ObjectCreationExpr -> ancestry(runCatching { parent.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull())
            else -> emptySet()
        }
        if (FLUID_TYPE in types) method to parent else null
    }

    /**
     * The project classes whose superclass is FluidType and that are, or are superclasses of, a fluid type declaring
     * initializeClient: they extend LegacyFluidType instead (no other member changes), so the replay reaches every hook.
     */
    fun prepare(units: Collection<CompilationUnit>) {
        val declarations = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
            .mapNotNull { declaration -> declaration.fullyQualifiedName.orElse(null)?.let { it to declaration } }.toMap()
        fun root(start: String?, where: String) {
            var name = start
            val seen = mutableSetOf<String>()
            while (name != null && seen.add(name)) {
                val declaration = declarations[name]
                if (declaration == null) {
                    prepareErrors += "$where: its fluid type chain leaves the project at $name before NeoForge FluidType; the 26.1.2 replay of initializeClient cannot reach it"
                    return
                }
                val parent = declaration.extendedTypes.firstOrNull()?.let(::qualified)
                if (parent == FLUID_TYPE) { roots += name; return }
                name = parent
            }
            prepareErrors += "$where: no NeoForge FluidType superclass found for $start"
        }
        levels(units)
        textureReads = units.flatMap { unit -> unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getTextureLocation" && it.arguments.size == 1 } }
        for (unit in units) for ((method, owner) in hooks(unit)) {
            val where = "${method.declarationAsString} of ${(owner as? ClassOrInterfaceDeclaration)?.nameAsString ?: "anonymous fluid type"}"
            when (owner) {
                is ClassOrInterfaceDeclaration -> root(owner.fullyQualifiedName.orElse(null), where)
                is ObjectCreationExpr -> qualified(owner.type).takeIf { it != FLUID_TYPE }?.let { root(it, where) }
            }
        }
    }

    fun plan(project: Path, unit: CompilationUnit, cylindricalFog: Boolean = false): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val pkg by lazy { pkg(project) }
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "IClientFluidTypeExtensions" && qualified(it) == EXT } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == "IClientFluidTypeExtensions" } ||
            unit.findAll(FieldAccessExpr::class.java).any { it.toString() == EXT }) extensions = true
        val before = actions.size
        if (unit.findAll(NameExpr::class.java).any { it.nameAsString == "FastColor" } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "FastColor" && qualified(it) == "net.minecraft.util.FastColor" } ||
            unit.imports.any { it.nameAsString.startsWith("net.minecraft.util.FastColor") }) fastColor = true
        providers(project, unit, actions, cylindricalFog)
        for (parameter in unit.findAll(Parameter::class.java)) if (parameter in levelTargets) actions += { parameter.setType(StaticJavaParser.parseClassOrInterfaceType(BLOCK_GETTER)) }
        readers(unit, actions)
        if (actions.size > before) actions += {
            // 26.1.2 has no net.minecraft.world.level.BlockAndTintGetter: an import nothing else names goes.
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "BlockAndTintGetter" && !it.scope.isPresent }) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == WORLD_GETTER }.toList().forEach { it.remove() }
            }
        }
        initializeClient(project, unit, actions) { pkg }
        // 26.1.2 has neither the 1.21.1 FogShape nor net.minecraft.client.renderer.FogRenderer: imports nothing names go.
        actions += {
            for (import in unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in setOf(FOG_SHAPE, LEGACY_FOG_RENDERER) }.toList()) {
                val simple = import.nameAsString.substringAfterLast('.')
                val named = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple && !it.scope.isPresent } ||
                    unit.findAll(NameExpr::class.java).any { it.nameAsString == simple } ||
                    unit.findAll(FieldAccessExpr::class.java).any { (it.scope as? NameExpr)?.nameAsString == simple }
                if (!named) import.remove()
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getTextureAtlas" && it.arguments.size == 1 }) {
            if (declaringType(call) != MINECRAFT) continue
            val atlasArg = call.getArgument(0)
            val isBlocksAtlas = fieldName(atlasArg) in BLOCK_ATLAS || isBlocksAtlasIdentifierExpr(atlasArg)
            if (!isBlocksAtlas) continue
            val scope = call.scope.orElse(null)
            // The dropped receiver is the client instance: Minecraft.getInstance() or a variable or field holding it.
            require(scope is NameExpr || scope is FieldAccessExpr || scope is MethodCallExpr && scope.nameAsString == "getInstance" &&
                scope.arguments.isEmpty() && declaringType(scope) == MINECRAFT) { "Blocks atlas lookup on a client receiver with possible effects: $call" }
            atlases = true
            actions += { call.replace(StaticJavaParser.parseExpression("$pkg.LegacyAtlases.blocks()")) }
        }
        materials(project, unit, actions, { pkg })
        slotIcons(project, unit, actions)
        textureLocations(project, unit, actions)
        return actions
    }

    /**
     * 1.21.1 Slot#getNoItemIcon answered a (blocks atlas, sprite) Pair that AbstractContainerScreen#renderSlot blitted
     * at 16x16 (AbstractContainerScreen 238); 26.1.2 answers a GUI sprite id that renderSlot blits at 16x16 with
     * blitSprite (AbstractContainerScreen 263). The vanilla empty armour slot icons moved from item/empty_armor_slot_* to
     * gui/sprites/container/slot/(name) under the same InventoryMenu constant names; their RGBA pixels are equal (shield: 48
     * fully transparent texels differ in RGB only), so an override answering one of them keeps its picture. Other
     * sprites and every other read of those constants (whose value changed) fail closed.
     */
    private fun slotIcons(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val accepted: MutableSet<Node> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "getNoItemIcon" || method.parameters.isNotEmpty() || method.isStatic) continue
            val types = when (val owner = method.parentNode.orElse(null)) {
                is ClassOrInterfaceDeclaration -> ancestry(runCatching { owner.resolve() }.getOrNull())
                is ObjectCreationExpr -> ancestry(runCatching { owner.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull())
                else -> emptySet()
            }
            if (SLOT !in types) continue
            val where = "`${location(project, method)}` ${method.declarationAsString}"
            val icons = mutableListOf<Pair<MethodCallExpr, Expression>>()
            for (statement in method.findAll(ReturnStmt::class.java)) {
                require(statement.findAncestor(LambdaExpr::class.java).map { !method.isAncestorOf(it) }.orElse(true)) { "$where: a slot icon returned from a lambda" }
                val value = statement.expression.orElse(null)
                if (value is NullLiteralExpr) continue
                val call = value as? MethodCallExpr
                require(call != null && call.nameAsString == "of" && call.arguments.size == 2 && declaringType(call) == PAIR && fieldName(call.getArgument(0)) in BLOCK_ATLAS) {
                    "$where answers `$value`, not a blocks atlas sprite Pair: 26.1.2 Slot#getNoItemIcon names a GUI sprite, with no proven counterpart"
                }
                val sprite = call.getArgument(1)
                val replacement = if (vanillaIcon(sprite, accepted)) sprite.clone() else copyOwnedSlotIcon(project, sprite)
                require(replacement != null) {
                    "$where answers blocks atlas sprite `$sprite`: the 26.1.2 GUI sprite needs a proven vanilla mapping or an owned source texture"
                }
                accepted += sprite
                icons += call to replacement
            }
            notes += ReportNote("Client fluids", "$where: the source slot icon is carried into the GUI sprite atlas and drawn at 16x16")
            actions += {
                method.setType(StaticJavaParser.parseClassOrInterfaceType(TARGET_IDENTIFIER))
                for ((call, replacement) in icons) check(call.replace(replacement)) { "Slot icon Pair left its return: $call" }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getNoItemIcon" && it.arguments.isEmpty() }) {
            require(SLOT !in ancestry(runCatching { call.resolve().declaringType() }.getOrNull())) {
                "`${location(project, call)}` reads 1.21.1 Slot#getNoItemIcon (`$call`): its (atlas, sprite) Pair is a GUI sprite id in 26.1.2"
            }
        }
        for (read in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString.startsWith("EMPTY_ARMOR_SLOT_") } +
            unit.findAll(NameExpr::class.java).filter { it.nameAsString.startsWith("EMPTY_ARMOR_SLOT_") }) {
            if (fieldName(read) !in SLOT_ICONS || accepted.any { it === read || it.isAncestorOf(read) }) continue
            throw IllegalArgumentException("`${location(project, read)}` reads 1.21.1 ${fieldName(read)} outside a slot icon (`${read.parentNode.orElse(read)}`): " +
                "it named a blocks atlas sprite, its 26.1.2 value names a GUI sprite")
        }
    }

    /** Copy a project's own static 16x16 blocks-atlas sprite under a dedicated `modporter_slot_icon/` GUI-atlas identifier to avoid `AtlasManager` duplicate sprite collisions between `gui.png` and `items.png`/`blocks.png`. */
    private fun copyOwnedSlotIcon(project: Path, sprite: Expression): Expression? {
        fun fieldInitializer(expression: Expression): Expression? = runCatching {
            val resolved = when (expression) {
                is NameExpr -> expression.resolve()
                is FieldAccessExpr -> expression.resolve()
                else -> return@runCatching null
            }
            if (!resolved.isField) return@runCatching null
            val node = resolved.asField().toAst().orElse(null) ?: return@runCatching null
            val field = when (node) {
                is FieldDeclaration -> node
                is VariableDeclarator -> node.parentNode.orElse(null) as? FieldDeclaration
                else -> null
            } ?: return@runCatching null
            if (!field.isStatic || !field.isFinal) return@runCatching null
            field.variables.singleOrNull { it.nameAsString == resolved.name }?.initializer?.orElse(null)
        }.getOrNull()
        fun literal(expression: Expression): String? =
            ((expression as? StringLiteralExpr) ?: fieldInitializer(expression) as? StringLiteralExpr)?.asString()

        val id = (sprite as? MethodCallExpr ?: fieldInitializer(sprite) as? MethodCallExpr) ?: return null
        if (declaringType(id) !in setOf("net.minecraft.resources.ResourceLocation", TARGET_IDENTIFIER)) return null
        val (namespace, path) = when (id.nameAsString) {
            "fromNamespaceAndPath" -> {
                if (id.arguments.size != 2) return null
                literal(id.getArgument(0)) to literal(id.getArgument(1))
            }
            "parse" -> {
                if (id.arguments.size != 1) return null
                val value = literal(id.getArgument(0)) ?: return null
                value.substringBefore(':', "") to value.substringAfter(':', "")
            }
            else -> return null
        }
        if (namespace == null || path == null || namespace != Neo2612ModMetadata.modIdOrNull(project)) return null
        if (!path.matches(Regex("(?:item|block)/[a-z0-9_./-]+")) || path.split('/').any { it in setOf("", ".", "..") }) return null
        val roots = listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources"))
        if (roots.any { root ->
            listOf("blocks.json", "gui.json").any { Files.exists(root.resolve("assets/minecraft/atlases/$it")) }
        }) return null
        val relative = "assets/$namespace/textures/$path.png"
        val matches = roots.map { it to it.resolve(relative) }.filter { (_, file) ->
            Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
        }
        val (root, source) = matches.singleOrNull() ?: return null
        if (!source.toRealPath().startsWith(root.toRealPath()) || Files.exists(source.resolveSibling(source.fileName.toString() + ".mcmeta"))) return null
        val image = runCatching { javax.imageio.ImageIO.read(source.toFile()) }.getOrNull() ?: return null
        if (image.width != 16 || image.height != 16) return null
        val guiPath = "modporter_slot_icon/$path"
        val destinations = roots.map { it.resolve("assets/$namespace/textures/gui/sprites/$guiPath.png") }
        if (destinations.any { Files.exists(it.resolveSibling(it.fileName.toString() + ".mcmeta")) }) return null
        val target = destinations.first()
        val bytes = Files.readAllBytes(source)
        val existing = destinations.filter { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
        if (existing.isNotEmpty()) {
            val file = existing.singleOrNull() ?: return null
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !Files.readAllBytes(file).contentEquals(bytes)) return null
        } else {
            val prior = slotIconCopies.putIfAbsent(target, bytes)
            if (prior != null && !prior.contentEquals(bytes)) return null
        }
        return StaticJavaParser.parseExpression("$TARGET_IDENTIFIER.fromNamespaceAndPath(\"$namespace\", \"$guiPath\")")
    }

    /** A vanilla empty armour slot icon constant, or an element of a private static final array of them that only slot icons read. */
    private fun vanillaIcon(sprite: Expression, accepted: MutableSet<Node>): Boolean {
        if (fieldName(sprite) in SLOT_ICONS) return true
        val access = sprite as? ArrayAccessExpr ?: return false
        val field = runCatching { (access.name as? NameExpr)?.resolve() ?: (access.name as? FieldAccessExpr)?.resolve() }.getOrNull()?.takeIf { it.isField }?.asField() ?: return false
        val declaration = runCatching { field.toAst().orElse(null) as? FieldDeclaration }.getOrNull() ?: return false
        if (!declaration.isPrivate || !declaration.isStatic || !declaration.isFinal || declaration.variables.size != 1) return false
        val values = when (val initializer = declaration.variables[0].initializer.orElse(null)) {
            is ArrayInitializerExpr -> initializer.values
            is ArrayCreationExpr -> initializer.initializer.map { it.values }.orElse(null)
            else -> null
        } ?: return false
        if (values.isEmpty() || values.any { fieldName(it) !in SLOT_ICONS }) return false
        val owner = declaration.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val reads = (owner.findAll(NameExpr::class.java) + owner.findAll(FieldAccessExpr::class.java)).filter { read ->
            read.nameAsString == field.name && runCatching { (if (read is NameExpr) read.resolve() else (read as FieldAccessExpr).resolve()).let {
                it.isField && it.asField().declaringType().qualifiedName == field.declaringType().qualifiedName } }.getOrDefault(true)
        }
        // Every read of the array is an element read answered as a blocks atlas slot icon (so nothing writes or leaks it).
        fun iconElement(read: Expression): Boolean {
            val element = read.parentNode.orElse(null) as? ArrayAccessExpr ?: return false
            val call = element.parentNode.orElse(null) as? MethodCallExpr ?: return false
            val returned = call.parentNode.orElse(null) as? ReturnStmt ?: return false
            return element.name === read && call.nameAsString == "of" && call.arguments.size == 2 && call.getArgument(1) === element &&
                declaringType(call) == PAIR && fieldName(call.getArgument(0)) in BLOCK_ATLAS &&
                returned.findAncestor(MethodDeclaration::class.java).map { it.nameAsString == "getNoItemIcon" && it.parameters.isEmpty() }.orElse(false)
        }
        if (!reads.all(::iconElement)) return false
        accepted += values
        return true
    }

    /**
     * 1.21.1 InventoryMenu.BLOCK_ATLAS is TextureAtlas.LOCATION_BLOCKS ("minecraft:textures/atlas/blocks.png", InventoryMenu
     * 30, 26.1.2 TextureAtlas 40). A plain (non-living) entity renderer answering it from getTextureLocation answers the same
     * id: 1.21.1 vanilla read a texture location only through LivingEntityRenderer and its layers, the generated
     * LegacyEntityRenderer never reads it, and no project code may read it here.
     */
    private fun textureLocations(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "getTextureLocation" || method.parameters.size != 1 || method.isStatic) continue
            val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            val types = ancestry(runCatching { owner.resolve() }.getOrNull())
            if (ENTITY_RENDERER !in types) continue
            val reads = method.findAll(FieldAccessExpr::class.java).filter { fieldName(it) == "net.minecraft.world.inventory.InventoryMenu.BLOCK_ATLAS" }
            if (reads.isEmpty()) continue
            val where = "`${location(project, method)}` ${owner.nameAsString}.${method.declarationAsString}"
            require(LIVING_RENDERER !in types && reads.all { it.parentNode.orElse(null) is ReturnStmt }) {
                "$where answers 1.21.1 InventoryMenu.BLOCK_ATLAS where a living renderer or its layers bind it: the 26.1.2 blocks atlas stitches other sprites"
            }
            val name = owner.fullyQualifiedName.orElse(owner.nameAsString)
            // A project call reaches this override when its receiver's static type is this renderer or one of its supertypes.
            val reaching = textureReads.filter { call ->
                val scope = call.scope.orElse(null)
                val receiver = if (scope == null || scope is ThisExpr) call.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null)
                    else runCatching { scope.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
                receiver == null || receiver in types
            }
            require(reaching.isEmpty()) { "$where: project code reads its texture location (${reaching.joinToString { "`$it`" }}), and the 26.1.2 blocks atlas stitches other sprites" }
            notes += ReportNote("Client fluids", "$where: 1.21.1 InventoryMenu.BLOCK_ATLAS -> TextureAtlas.LOCATION_BLOCKS (the same id); $name is a plain entity renderer whose texture location nothing reads")
            actions += { for (read in reads) read.replace(StaticJavaParser.parseExpression(TARGET_BLOCK_ATLAS)) }
        }
    }

    /** Classes and anonymous classes implementing the 1.21.1 extensions: each accessor keeps its 1.21.1 reads. */
    private fun providers(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>, cylindricalFog: Boolean) {
        val bodies = mutableListOf<Pair<String, List<MethodDeclaration>>>()
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface || EXT !in ancestry(runCatching { type.resolve() }.getOrNull())) continue
            bodies += type.nameAsString to type.methods
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val body = creation.anonymousClassBody.orElse(null) ?: continue
            if (EXT !in ancestry(runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull())) continue
            bodies += "anonymous ${creation.type.nameAsString}" to body.filterIsInstance<MethodDeclaration>()
        }
        for ((owner, methods) in bodies) {
            providers = true
            for (method in methods.filter { !it.isStatic }) {
                val name = method.nameAsString
                val where = "$owner.${method.declarationAsString}"
                REFUSED[name]?.let { reason ->
                    val shapes = mapOf("renderFluid" to 5, "renderOverlay" to 2)
                    if (method.parameters.size == shapes[name]) throw IllegalArgumentException("$where overrides 1.21.1 IClientFluidTypeExtensions#$name: $reason")
                }
                if (name in TEXTURES) when (method.parameters.size) {
                    0 -> requireConstant(project, method, where)
                    1 -> notes += ReportNote("Client fluids", "`${location(project, method)}` $where answers a texture per FluidStack: this mod's " +
                        "readers keep calling it; 1.21.1 vanilla and NeoForge never read it (FluidSpriteCache read the positional accessors, " +
                        "DynamicFluidContainerModel the no-argument one), and 26.1.2 has no per-stack texture query for other mods")
                    3 -> {
                        notes += ReportNote("Client fluids", "`${location(project, method)}` $where answers a texture per position: the generated " +
                            "CustomFluidRenderer reads it at every tesselation, as 1.21.1 FluidSpriteCache did, and draws with vanilla 26.1.2 FluidRenderer")
                    }
                }
                if (name == "modifyFogColor" && method.parameters.size == 6) {
                    fogColor = true
                    notes += ReportNote("Client fluids", "`${location(project, method)}` $where (1.21.1 Vector3f fog colour) is bridged to the " +
                        "26.1.2 Vector4f hook with alpha kept and the ComputeFogColor result stored back into the returned vector, as 1.21.1 " +
                        "ClientHooks#getFogColor did; the colour 26.1.2 hands in is computed by its FogEnvironments (environment attributes, " +
                        "sRGB blending) for every fluid, vanilla water included")
                }
                if (name == "modifyFogRender" && method.parameters.size == 7) fogRender(project, method, where, actions, cylindricalFog)
            }
        }
    }

    /**
     * 1.21.1 FogRenderer#setupFog set RenderSystem fog start, end and shape, then called the fluid's modifyFogRender,
     * whose RenderSystem calls replaced them for the sky, terrain and cloud passes. 26.1.2 FogRenderer#setupFog lets the
     * FogEnvironment fill FogData and hands it to the hook; vanilla 26.1.2 water, lava and powder snow environments set
     * environmentalStart from their start and environmentalEnd, skyEnd and cloudEnd from their one end. A hook body
     * reading fog inputs that 26.1.2 passes differently, or using other RenderSystem fog state, fails closed.
     */
    private fun fogRender(project: Path, method: MethodDeclaration, where: String, actions: MutableList<() -> Unit>,
                          cylindricalFog: Boolean) {
        val body = method.body.orElse(null) ?: return
        for ((index, input) in FOG_RENDER_INPUTS) {
            val parameter = method.getParameter(index)
            val read = body.findAll(NameExpr::class.java).any { use ->
                use.nameAsString == parameter.nameAsString && runCatching { use.resolve().toAst().orElse(null) }.getOrNull() === parameter
            }
            require(!read) { "$where reads the 1.21.1 fog $input, which 26.1.2 ClientHooks#onSetupFog does not hand to the hook in that form" }
        }
        val calls = body.findAll(MethodCallExpr::class.java).filter { declaringType(it) == RENDER_SYSTEM && it.nameAsString.contains("Fog") }
        val starts = mutableListOf<MethodCallExpr>()
        val ends = mutableListOf<MethodCallExpr>()
        val shapes = mutableListOf<Pair<MethodCallExpr, String>>()
        for (call in calls) {
            val statement = call.parentNode.orElse(null) as? ExpressionStmt
            require(statement != null && call.arguments.size == 1) { "$where uses 1.21.1 RenderSystem fog state other than a set statement: $call" }
            when (call.nameAsString) {
                "setShaderFogStart" -> starts += call
                "setShaderFogEnd" -> ends += call
                "setShaderFogShape" -> {
                    val shape = enumConstant(call.getArgument(0))
                    require(shape == "$FOG_SHAPE.SPHERE" || shape == "$FOG_SHAPE.CYLINDER") { "$where sets a fog shape that is not a 1.21.1 FogShape constant: $call" }
                    shapes += call to shape!!.substringAfterLast('.')
                }
                else -> throw IllegalArgumentException("$where uses 1.21.1 RenderSystem#${call.nameAsString}, which has no 26.1.2 FogData counterpart: $call")
            }
        }
        require(body.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "FogShape" } &&
            body.findAll(FieldAccessExpr::class.java).none { field -> enumConstant(field)?.startsWith("$FOG_SHAPE.") == true && shapes.none { it.first.getArgument(0) === field } }) {
            "$where uses the 1.21.1 FogShape outside a RenderSystem#setShaderFogShape statement"
        }
        val data = "modporterFogData"
        require(body.findAll(NameExpr::class.java).none { it.nameAsString == data }) { "$where already names $data" }
        if (cylindricalFog) {
            val shape = shapes.single()
            val shapeBlock = shape.first.parentNode.orElseThrow().parentNode.orElseThrow()
            require(shape.second == "CYLINDER" && starts.size == 1 && ends.size == 1 &&
                (starts + ends).all { it.parentNode.orElseThrow().parentNode.orElse(null) === shapeBlock }) {
                "$where changed its source cylindrical fog write sequence"
            }
            notes += ReportNote("Client fluids", "`${location(project, method)}` $where: the authored near and far distances use " +
                "26.1.2 cylindrical render-distance fog without a spherical environmental contribution. Sky and clouds retain the " +
                "authored end, and falloff follows the target's linear fog shader.")
        } else {
            notes += ReportNote("Client fluids", "`${location(project, method)}` $where: RenderSystem fog start -> FogData.environmentalStart, fog end -> " +
                "environmentalEnd, skyEnd and cloudEnd (as vanilla 26.1.2 fluid FogEnvironments set them); platform: 26.1.2 environmental fog is " +
                "spherical and linear (1.21.1 smoothstep), max-combined with a cylindrical render-distance fog, sky and cloud fog start at 0, " +
                "ViewportEvent.RenderFog receives the hook's values, and the hook runs once per frame instead of for the sky and terrain passes" +
                (if (shapes.isEmpty()) "" else "; 1.21.1 FogShape.${shapes.map { it.second }.distinct().joinToString("/")} has no 26.1.2 counterpart " +
                    "(vanilla 1.21.1 water's cylinder clamp is gone as well)"))
        }
        val startField = if (cylindricalFog) "renderDistanceStart" else "environmentalStart"
        val endField = if (cylindricalFog) "renderDistanceEnd" else "environmentalEnd"
        actions += {
            fun fog(field: String) = FieldAccessExpr(NameExpr(data), field)
            for (call in starts) (call.parentNode.get() as ExpressionStmt).setExpression(AssignExpr(fog(startField), call.getArgument(0).clone(), AssignExpr.Operator.ASSIGN))
            for (call in ends) (call.parentNode.get() as ExpressionStmt).setExpression(AssignExpr(fog(endField),
                AssignExpr(fog("skyEnd"), AssignExpr(fog("cloudEnd"), call.getArgument(0).clone(), AssignExpr.Operator.ASSIGN), AssignExpr.Operator.ASSIGN), AssignExpr.Operator.ASSIGN))
            for ((call, _) in shapes) {
                val statement = call.parentNode.get() as ExpressionStmt
                if (cylindricalFog) {
                    check(statement.replace(StaticJavaParser.parseBlock(
                        "{ $data.environmentalStart = Float.MAX_VALUE; $data.environmentalEnd = Float.MAX_VALUE; }")))
                } else {
                    check(statement.remove())
                }
            }
            val parameters = method.parameters
            parameters.set(1, Parameter(StaticJavaParser.parseClassOrInterfaceType(FOG_ENVIRONMENT), "modporterFogEnvironment"))
            parameters.set(2, Parameter(PrimitiveType.floatType(), "modporterRenderDistance"))
            parameters.removeAt(6); parameters.removeAt(5); parameters.removeAt(4)
            parameters.add(Parameter(StaticJavaParser.parseClassOrInterfaceType(FOG_DATA), data))
        }
    }

    /**
     * 1.21.1 read a texture accessor at every tesselation; 26.1.2 bakes it once per resource reload. A body of one constant
     * return is constant. So is a body whose returns are all constant, whose branches test only constants, and whose other
     * statements only log constant messages (lead decision, round 12): its answer never changes, only the number of log
     * lines does, since 26.1.2 calls it once per FluidModel bake plus at every tesselation (CustomFluidRenderer through the
     * positional defaults), where 1.21.1 called it at every tesselation and every bucket model bake.
     */
    private fun requireConstant(project: Path, method: MethodDeclaration, where: String) {
        val statements = method.body.orElse(null)?.statements
        val returned = (statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
        if (returned != null && constant(returned, method)) return
        val logs = mutableListOf<MethodCallExpr>()
        require(statements != null && statements.isNotEmpty() && statements.last() is ReturnStmt && statements.all { loggedConstant(it, method, logs) } && logs.isNotEmpty()) {
            "$where is not a constant texture: 1.21.1 read it at every tesselation and bucket model bake, 26.1.2 bakes the FluidModel once per resource reload"
        }
        notes += ReportNote("Client fluids", "`${location(project, method)}` $where answers a constant texture and logs (${logs.joinToString("; ") { "`$it`" }}) " +
            "on a constant condition: 26.1.2 reads it once per FluidModel bake (resource reload) and at every tesselation through the generated " +
            "CustomFluidRenderer's positional defaults, where 1.21.1 read it at every tesselation and every bucket model bake, so the number of " +
            "these log lines differs; the texture is the same (lead decision: accepted, a library cannot prove the log dead for unknown consumers)")
    }

    /** A statement of a constant accessor: a constant return, a branch on constants, or a log call with constant arguments. */
    private fun loggedConstant(statement: com.github.javaparser.ast.stmt.Statement, method: MethodDeclaration, logs: MutableList<MethodCallExpr>): Boolean = when (statement) {
        is ReturnStmt -> statement.expression.map { constant(it, method) }.orElse(false)
        is com.github.javaparser.ast.stmt.BlockStmt -> statement.statements.all { loggedConstant(it, method, logs) }
        is com.github.javaparser.ast.stmt.IfStmt -> constantCondition(statement.condition, method) && loggedConstant(statement.thenStmt, method, logs) &&
            statement.elseStmt.map { loggedConstant(it, method, logs) }.orElse(true)
        is ExpressionStmt -> (statement.expression as? MethodCallExpr)?.takeIf { log(it, method) }?.let { logs += it; true } ?: false
        else -> false
    }

    private fun constantCondition(expression: Expression, method: MethodDeclaration): Boolean = when (expression) {
        is EnclosedExpr -> constantCondition(expression.inner, method)
        is UnaryExpr -> expression.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && constantCondition(expression.expression, method)
        is BinaryExpr -> when (expression.operator) {
            BinaryExpr.Operator.AND, BinaryExpr.Operator.OR -> constantCondition(expression.left, method) && constantCondition(expression.right, method)
            BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS -> constant(expression.left, method) && constant(expression.right, method)
            else -> false
        }
        else -> false
    }

    /** An SLF4J or Log4j logger call on a static final logger field with constant arguments: its only effect is the log line. */
    private fun log(call: MethodCallExpr, method: MethodDeclaration): Boolean {
        if (call.nameAsString !in setOf("trace", "debug", "info", "warn", "error", "fatal")) return false
        val scope = call.scope.orElse(null) ?: return false
        if (scope !is NameExpr && scope !is FieldAccessExpr) return false
        val field = runCatching { if (scope is NameExpr) scope.resolve() else (scope as FieldAccessExpr).resolve() }.getOrNull()?.takeIf { it.isField }?.asField() ?: return false
        val logger = runCatching { field.type.describe() }.getOrNull()
        if (logger !in setOf("org.slf4j.Logger", "org.apache.logging.log4j.Logger") || !field.isStatic) return false
        val final = runCatching { (field.toAst().orElse(null) as? FieldDeclaration)?.isFinal }.getOrNull()
        return final == true && call.arguments.all { constant(it, method) }
    }

    private fun constant(expression: Expression, method: MethodDeclaration): Boolean = when (expression) {
        is NullLiteralExpr, is StringLiteralExpr -> true
        is EnclosedExpr -> constant(expression.inner, method)
        is BinaryExpr -> expression.operator == BinaryExpr.Operator.PLUS && constant(expression.left, method) && constant(expression.right, method)
        is MethodCallExpr -> expression.nameAsString in setOf("fromNamespaceAndPath", "withDefaultNamespace", "parse") &&
            declaringType(expression) == IDENTIFIER && runCatching { expression.resolve().isStatic }.getOrDefault(false) &&
            expression.arguments.all { constant(it, method) }
        is NameExpr, is FieldAccessExpr -> constantValue(expression, method)
        else -> false
    }

    /** A static final field, a final field, a private field written only by its class' constructors, or a captured local. */
    private fun constantValue(expression: Expression, method: MethodDeclaration): Boolean {
        if (expression is FieldAccessExpr && expression.scope !is ThisExpr && fieldName(expression) == null) return false
        val declaration = runCatching { if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve() }.getOrNull() ?: return false
        if (!declaration.isField) {
            // A local or parameter of an enclosing method that an anonymous body captures is effectively final.
            val node = runCatching { declaration.toAst().orElse(null) }.getOrNull() ?: return false
            return (declaration.isParameter || declaration.isVariable) && !generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any { it === method }
        }
        val field = declaration.asField()
        if (field.isStatic) return runCatching { (field.toAst().orElse(null) as? FieldDeclaration)?.isFinal }.getOrNull() == true
        val ast = runCatching { field.toAst().orElse(null) as? FieldDeclaration }.getOrNull() ?: return false
        if (ast.isFinal) return true
        if (!ast.isPrivate) return false
        val owner = ast.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val writes = owner.findAll(AssignExpr::class.java).filter { assign ->
            runCatching { (assign.target as? NameExpr)?.resolve() ?: (assign.target as? FieldAccessExpr)?.resolve() }.getOrNull()
                ?.let { it.isField && it.name == field.name && it.asField().declaringType().qualifiedName == field.declaringType().qualifiedName } == true
        }
        val increments = owner.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString == field.name || (it.expression as? FieldAccessExpr)?.nameAsString == field.name }
        return !increments && writes.all { write ->
            write.findAncestor(ConstructorDeclaration::class.java).orElse(null)?.findAncestor(ClassOrInterfaceDeclaration::class.java)?.orElse(null) === owner
        }
    }

    private fun levelUse(use: NameExpr): Boolean {
        val parent = use.parentNode.orElse(null)
        val member = parent is MethodCallExpr && parent.scope.orElse(null) === use && declaringType(parent) in GETTER_OWNERS
        val positional = parent is MethodCallExpr && parent.arguments.size == 3 && parent.arguments.indexOfFirst { it === use } == 1 &&
            (parent.nameAsString in TEXTURES || parent.nameAsString == "getTintColor") && declaringType(parent) == EXT
        return member || positional
    }

    /**
     * Positional accessors (state, level, pos): 26.1.2 hands them a client BlockAndTintGetter, readers a 1.21.1 Level or
     * render region. Both are the BlockGetter the accessor declares when it reads the level as one, directly or through
     * project methods whose 1.21.1 level parameter does; those parameters become BlockGetter too, with every project
     * method overriding or overridden by them (an override of a platform method fails closed).
     */
    private fun levels(units: Collection<CompilationUnit>) {
        fun key(owner: String, name: String, types: List<String>) = "$owner#$name(${types.joinToString(",")})"
        val index = linkedMapOf<String, MethodDeclaration>()
        val classes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        for (type in classes) {
            val owner = type.fullyQualifiedName.orElse(null) ?: continue
            for (method in type.methods) paramTypes(method)?.let { index[key(owner, method.nameAsString, it)] = method }
        }
        val anonymous = units.flatMap { it.findAll(ObjectCreationExpr::class.java) }.filter { it.anonymousClassBody.isPresent }
        val ancestries = java.util.IdentityHashMap<Node, Set<String>>()
        fun ancestryOf(node: Node): Set<String> = ancestries.getOrPut(node) {
            when (node) {
                is ClassOrInterfaceDeclaration -> ancestry(runCatching { node.resolve() }.getOrNull())
                is ObjectCreationExpr -> ancestry(runCatching { node.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull())
                else -> emptySet()
            }
        }
        val work = ArrayDeque<Triple<MethodDeclaration, Int, String>>()
        for (node in classes + anonymous) {
            if (node is ClassOrInterfaceDeclaration && node.isInterface || EXT !in ancestryOf(node)) continue
            val methods = if (node is ClassOrInterfaceDeclaration) node.methods else (node as ObjectCreationExpr).anonymousClassBody.get().filterIsInstance<MethodDeclaration>()
            for (method in methods) {
                if (method.isStatic || method.parameters.size != 3 || method.nameAsString !in TEXTURES + "getTintColor") continue
                if ((method.getParameter(1).type as? ClassOrInterfaceType)?.let(::qualified) != WORLD_GETTER) continue
                val owner = (node as? ClassOrInterfaceDeclaration)?.nameAsString ?: "anonymous ${(node as ObjectCreationExpr).type.nameAsString}"
                work += Triple(method, 1, "$owner.${method.declarationAsString}")
            }
        }
        while (work.isNotEmpty()) {
            val (method, position, where) = work.removeFirst()
            val parameter = method.getParameter(position)
            if (!levelTargets.add(parameter)) continue
            val parent = method.parentNode.orElse(null)
            val types = paramTypes(method)
            if (parent is ClassOrInterfaceDeclaration && types != null && !method.isStatic && !method.isPrivate && " -> " in where) {
                // The override family of a project method the level flows into keeps one signature.
                val owner = parent.fullyQualifiedName.orElse("")
                val resolved = runCatching { parent.resolve() }.getOrNull()
                for (ancestor in runCatching { resolved?.allAncestors.orEmpty() }.getOrDefault(emptyList())) {
                    val name = ancestor.qualifiedName
                    val project = index[key(name, method.nameAsString, types)]
                    if (project != null) { work += Triple(project, position, where); continue }
                    val platform = runCatching { ancestor.typeDeclaration.orElse(null)?.declaredMethods.orEmpty()
                        .any { it.name == method.nameAsString && ClientContracts.signature(it) == types } }.getOrDefault(false)
                    if (platform) prepareErrors += "$where: its level flows into ${method.nameAsString}, which overrides $name#${method.nameAsString}; the 1.21.1 level type of a platform signature cannot become BlockGetter"
                }
                for (type in classes) {
                    if (type === parent || owner !in ancestryOf(type)) continue
                    index[key(type.fullyQualifiedName.orElse(""), method.nameAsString, types)]?.let { work += Triple(it, position, where) }
                }
                for (creation in anonymous) {
                    if (owner !in ancestryOf(creation)) continue
                    creation.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()
                        .filter { it.nameAsString == method.nameAsString && paramTypes(it) == types }.forEach { work += Triple(it, position, where) }
                }
            }
            for (use in method.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }) {
                if (runCatching { use.resolve().toAst().orElse(null) }.getOrNull() !== parameter) continue
                if (levelUse(use)) continue
                val call = use.parentNode.orElse(null) as? MethodCallExpr
                val argument = call?.arguments?.indexOfFirst { it === use } ?: -1
                val resolved = if (argument < 0) null else runCatching { call!!.resolve() }.getOrNull()
                val target = resolved?.let { index[key(it.declaringType().qualifiedName, it.name, ClientContracts.signature(it))] }
                val next = target?.parameters?.getOrNull(argument)
                if (target == null || next == null || next.isVarArgs || (next.type as? ClassOrInterfaceType)?.let(::qualified) != WORLD_GETTER) {
                    prepareErrors += "$where reads its level as a 1.21.1 BlockAndTintGetter: ${use.parentNode.orElse(use)}"
                    continue
                }
                work += Triple(target, argument, if (" -> " in where) where else "$where -> ${target.nameAsString}")
            }
        }
    }
    /**
     * 1.21.1 ClientExtensionsManager.earlyInit called FluidType.initializeClient, which 26.1.2 removed: every project
     * fluid type declaring it extends LegacyFluidType ([prepare]), anonymous `new FluidType(...) {...}` included.
     */
    private fun initializeClient(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>, pkg: () -> String) {
        for ((method, owner) in hooks(unit)) {
            require(paramTypes(method) == listOf("java.util.function.Consumer<$EXT>")) { "Fluid type client hook needs a 1.21.1 extension consumer: ${method.declarationAsString}" }
            require(method.isPublic) { "Fluid type client hook is not the public 1.21.1 override: ${method.declarationAsString}" }
            fluidTypes = true
            if (ClientContracts.isLibrary(project)) {
                val source = unit.storage.map { it.path.toAbsolutePath().normalize() }.orElseThrow()
                val relative = project.toAbsolutePath().normalize().relativize(source)
                require(relative.nameCount >= 3 && relative.getName(0).toString() == "src") {
                    "A library fluid client hook has no conventional source-set path: $source"
                }
                val sourceSet = relative.getName(1).toString()
                if (sourceSet != "main") {
                    val mod = requireNotNull(Neo2612ModMetadata.sourceSetOwner(project, sourceSet)) {
                        "Source set $sourceSet has a fluid client hook but no single literal mod id: $source"
                    }
                    require(Neo2612ModMetadata.namespaceOwner(project, mod.modId) == mod) {
                        "Fluid model namespace ${mod.modId} has no unique source-set owner: $source"
                    }
                    ownModelOwners += mod
                }
            }
            if (owner is ObjectCreationExpr && qualified(owner.type) == FLUID_TYPE) {
                reprinted += owner
                actions += { owner.setType(StaticJavaParser.parseClassOrInterfaceType("${pkg()}.LegacyFluidType")) }
            }
            for (statement in method.body.map { it.statements.toList() }.orElse(emptyList())) {
                val call = ((statement as? ExpressionStmt)?.expression as? MethodCallExpr) ?: continue
                // 1.21.1 FluidType.initializeClient was empty, like LegacyFluidType's.
                if (call.nameAsString == "initializeClient" && call.scope.map { it.isSuperExpr }.orElse(false) && declaringType(call) == FLUID_TYPE) {
                    actions += { statement.remove() }
                }
            }
        }
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val name = declaration.fullyQualifiedName.orElse(null) ?: continue
            if (name !in roots) continue
            val extended = declaration.extendedTypes.first()
            fluidTypes = true
            actions += { extended.replace(StaticJavaParser.parseClassOrInterfaceType("${pkg()}.LegacyFluidType")) }
        }
    }

    /** Readers of the 1.21.1 accessors keep their calls; only shapes with no 26.1.2 counterpart fail. */
    private fun readers(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (access in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "DEFAULT" }) {
            require(fieldName(access) != "$EXT.DEFAULT") { "1.21.1 IClientFluidTypeExtensions.DEFAULT has no 26.1.2 accessor counterpart: $access" }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "of" && it.arguments.size == 1 }) {
            if (declaringType(call) != EXT) continue
            val argument = runCatching { call.resolve().getParam(0).type.describe() }.getOrNull()
            require(argument != FLUID_TYPE) { "IClientFluidTypeExtensions.of(FluidType) has no 26.1.2 FluidModel of a single fluid: $call" }
        }
        // A level parameter that only feeds positional accessors (0.4.0 getFluidSprites helpers) is a BlockGetter.
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            for (parameter in method.parameters) {
                val type = parameter.type as? ClassOrInterfaceType ?: continue
                if (qualified(type) != WORLD_GETTER) continue
                val uses = method.findAll(NameExpr::class.java).filter { use ->
                    use.nameAsString == parameter.nameAsString && runCatching { use.resolve().toAst().orElse(null) }.getOrNull() === parameter
                }
                if (uses.isEmpty()) continue
                val positional = uses.all { use ->
                    val parent = use.parentNode.orElse(null)
                    parent is MethodCallExpr && parent.arguments.size == 3 && parent.arguments.indexOfFirst { it === use } == 1 &&
                        (parent.nameAsString in TEXTURES || parent.nameAsString == "getTintColor") && declaringType(parent) == EXT
                }
                if (positional) actions += { parameter.setType(StaticJavaParser.parseClassOrInterfaceType(BLOCK_GETTER)) }
            }
        }
    }

    /**
     * The 1.21.1 client Material outside ModelBaker implementations (those are the baked model family's): a blocks
     * atlas material created in source becomes LegacyMaterials.Material; Materials of 1.21.1 APIs and other atlases fail.
     */
    private fun materials(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>, pkg: () -> String) {
        val root = project.toAbsolutePath().normalize()
        fun projectType(declaration: com.github.javaparser.resolution.declarations.ResolvedTypeDeclaration): Boolean = runCatching {
            declaration.toAst().flatMap { it.findCompilationUnit() }.flatMap { it.storage }.map { it.path.toAbsolutePath().normalize().startsWith(root) }.orElse(false)
        }.getOrDefault(false)
        val types = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "Material" && qualified(it) == MATERIAL }
        val creations = unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "Material" && qualified(it.type) == MATERIAL }
        if (types.isEmpty() && creations.isEmpty()) return
        val bakers = unit.findAll(ClassOrInterfaceDeclaration::class.java).any { MODEL_BAKER in ancestry(runCatching { it.resolve() }.getOrNull()) } ||
            unit.findAll(ObjectCreationExpr::class.java).any { creation -> creation.anonymousClassBody.isPresent &&
                MODEL_BAKER in ancestry(runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()) }
        // A unit naming the 1.21.1 model or geometry API is the baked model family's as a whole (Neo2612BakedModels
        // retypes its Material); only Materials of other units are this family's.
        val bakedNames = (Neo2612BakedModels.MODEL_TYPES + Neo2612BakedModels.GEOMETRY_TYPES)
        val bakedModelUnit = unit.findAll(ClassOrInterfaceType::class.java).any { type ->
            bakedNames.any { it.substringAfterLast('.') == type.nameAsString } && qualified(type)?.let { it in bakedNames } == true
        }
        if (bakers || bakedModelUnit) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getBlockMaterial" || call.arguments.size != 1) continue
                val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
                if (resolved.declaringType().qualifiedName != "net.neoforged.neoforge.client.ClientHooks") continue
                materials = true
                atlases = true
                val helper = "${pkg()}.LegacyMaterials"
                actions += {
                    val arg = call.getArgument(0).clone()
                    call.replace(StaticJavaParser.parseExpression(
                        "new $helper.Material(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS, $arg)"
                    ))
                    val hasRemainingClientHooks = unit.findAll(NameExpr::class.java).any { it.nameAsString == "ClientHooks" } ||
                        unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ClientHooks" }
                    if (!hasRemainingClientHooks) {
                        unit.imports.removeIf { !it.isStatic && it.nameAsString == "net.neoforged.neoforge.client.ClientHooks" }
                    }
                }
            }
            return
        }
        materials = true
        atlases = true
        val target = "${pkg()}.LegacyMaterials.Material"
        for (creation in creations) {
            require(creation.arguments.size == 2 && !creation.anonymousClassBody.isPresent) { "1.21.1 Material creation of an unknown shape: $creation" }
            val atlas = creation.getArgument(0)
            if (fieldName(atlas) == CHEST_SHEET) {
                // A chest sheet material keeps its atlas; its 26.1.2 SpriteId (LegacyMaterials.Material#spriteId) asserts at run
                // time that the texture is one the project's own chest atlas definition stitches.
                if (chestSprites == null) chestSprites = chestSprites(project)
                require(chestSprites!!.isNotEmpty()) {
                    "1.21.1 Material of atlas `$atlas`: this project's assets/minecraft/atlases/chests.json stitches no sprite of its own (`minecraft:single`, " +
                        "or `minecraft:directory` over its textures), so no " +
                        "26.1.2 chest SpriteId of it is proven: $creation"
                }
                continue
            }
            val standardSheet = STANDARD_SHEET_ATLASES[fieldName(atlas)]
            if (standardSheet != null) {
                val (atlasFileName, _) = standardSheet
                val sprites = atlasSprites(project, atlasFileName)
                require(sprites.isNotEmpty()) {
                    "1.21.1 Material of atlas `$atlas`: this project's assets/minecraft/atlases/$atlasFileName stitches no sprite of its own (`minecraft:single`, " +
                        "or `minecraft:directory` over its textures), so no " +
                        "26.1.2 sprite counterpart of it is proven: $creation"
                }
                continue
            }
            require(fieldName(atlas) in BLOCK_ATLAS) {
                "1.21.1 Material of atlas `$atlas`: only the blocks atlas has a proven 26.1.2 sprite counterpart (LegacyAtlases): $creation"
            }
            if (fieldName(atlas) != TARGET_BLOCK_ATLAS) actions += { atlas.replace(StaticJavaParser.parseExpression(TARGET_BLOCK_ATLAS)) }
        }
        // A ChestRenderer subclass's 1.21.1 getMaterial(T, ChestType) override: 1.21.1 ChestRenderer#render asked it once per
        // draw with the block entity and the block state's TYPE (SINGLE without one); 26.1.2 ChestRenderer#extractRenderState
        // asks getCustomSprite(T, ChestRenderState) once per extraction with the same block entity and state.type computed the
        // same way, and draws Sheets#chooseSprite of its own material when that returns null. 1.21.1 super.getMaterial
        // (Sheets#chooseMaterial: ender, christmas Dec 24-26, trapped, regular) and that 26.1.2 vanilla selection name the same
        // sprites (minecraft:entity/chest/{normal,trapped,christmas,ender}[_left|_right] on Sheets.CHEST_SHEET) for every
        // non-copper chest (copper chests are 26.1.2 blocks), so a returned super.getMaterial becomes null.
        val vanillaSelections = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (CHEST_RENDERER !in ancestry(runCatching { type.resolve() }.getOrNull())) continue
            val overrides = type.methods.filter { it.nameAsString == "getMaterial" && it.parameters.size == 2 && paramTypes(it)?.get(1) == CHEST_TYPE }
            for (call in type.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getMaterial" && it.scope.orElse(null) is SuperExpr }) {
                var child: Node = call
                var parent = call.parentNode.orElse(null)
                while (parent is EnclosedExpr || parent is ConditionalExpr && parent.condition !== child) { child = parent; parent = parent.parentNode.orElse(null) }
                require(parent is ReturnStmt && overrides.any { override -> call.findAncestor(MethodDeclaration::class.java).orElse(null) === override }) {
                    "1.21.1 `$call` outside a value returned by the renderer's getMaterial(T, ChestType) override: 26.1.2 has no ChestRenderer#getMaterial, " +
                        "only the vanilla selection getCustomSprite's null falls back to"
                }
                vanillaSelections += call
            }
            for (override in overrides) {
                val entity = override.parameters[0].type.toString()
                val where = "${type.nameAsString}#getMaterial(${override.parameters.joinToString { it.type.toString() }})"
                notes += ReportNote("Client materials", "$where: the 1.21.1 ChestRenderer#getMaterial override answers the generated 26.1.2 " +
                    "ChestRenderer#getCustomSprite(T, ChestRenderState) with the same block entity and chest type (ChestRenderState#type); a chest " +
                    "sheet material becomes its 26.1.2 SpriteId (same atlas location, a texture this project's assets/minecraft/atlases/chests.json " +
                    "stitches, asserted at run time); a returned super.getMaterial becomes null, the 26.1.2 vanilla selection of the same sprite ids. " +
                    "Platform: 26.1.2 reads the christmas dates per extraction (SpecialDates#isExtendedChristmas), 1.21.1 once per renderer")
                actions += {
                    override.annotations.filter { it.nameAsString.substringAfterLast('.') == "Override" }.toList().forEach { it.remove() }
                    // The lexical printer keeps no Javadoc on an added member; the report note documents it.
                    type.addMember(StaticJavaParser.parseBodyDeclaration(
                        "@Override\n" +
                            "protected net.minecraft.client.resources.model.sprite.SpriteId getCustomSprite($entity blockEntity, " +
                            "net.minecraft.client.renderer.blockentity.state.ChestRenderState renderState) {\n" +
                            "    $target material = this.getMaterial(blockEntity, renderState.type);\n" +
                            "    return material == null ? null : material.spriteId();\n" +
                            "}"))
                }
            }
        }
        if (vanillaSelections.isNotEmpty()) actions += { for (call in vanillaSelections) call.replace(NullLiteralExpr()) }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in vanillaSelections) continue
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            val returns = runCatching { resolved.returnType.let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null } }.getOrNull()
            if (resolved.declaringType().qualifiedName == MATERIAL) {
                require(call.nameAsString in setOf("atlasLocation", "texture", "sprite", "renderType", "equals", "hashCode", "toString") ||
                    call.nameAsString == "buffer" && call.arguments.size == 2) {
                    "1.21.1 Material#${call.nameAsString}/${call.arguments.size} has no LegacyMaterials counterpart (26.1.2 glint buffers differ): $call"
                }
            } else if (returns == MATERIAL) {
                val ownerName = resolved.declaringType().qualifiedName
                val chestParams = call.arguments.size == 3 &&
                    runCatching { resolved.getParam(0).type.describe() == "net.minecraft.world.level.block.entity.BlockEntity" }.getOrDefault(false) &&
                    runCatching { resolved.getParam(1).type.describe() == CHEST_TYPE }.getOrDefault(false) &&
                    runCatching { resolved.getParam(2).type.describe() == "boolean" }.getOrDefault(false)
                if (ownerName == "net.minecraft.client.renderer.Sheets" && call.nameAsString == "chooseMaterial" && chestParams) {
                    materials = true
                    atlases = true
                    val helper = "${pkg(project)}.LegacyMaterials"
                    actions += {
                        call.setScope(StaticJavaParser.parseExpression(helper))
                        call.setName("chooseChestMaterial")
                    }
                } else if (ownerName == "net.neoforged.neoforge.client.ClientHooks" && call.nameAsString == "getBlockMaterial" && call.arguments.size == 1) {
                    materials = true
                    atlases = true
                    val helper = "${pkg(project)}.LegacyMaterials"
                    actions += {
                        val arg = call.getArgument(0).clone()
                        call.replace(StaticJavaParser.parseExpression(
                            "new $helper.Material(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS, $arg)"
                        ))
                        val hasRemainingClientHooks = unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java)
                            .any { it.nameAsString == "ClientHooks" } ||
                            unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                                .any { it.nameAsString == "ClientHooks" }
                        if (!hasRemainingClientHooks) {
                            unit.imports.removeIf { !it.isStatic && it.nameAsString == "net.neoforged.neoforge.client.ClientHooks" }
                        }
                    }
                } else {
                    // A Material of a 1.21.1 API (Sheets, ModelBakery) is a 26.1.2 SpriteId of another atlas set.
                    require(projectType(resolved.declaringType())) {
                        "1.21.1 API `$call` returns a client Material, which 26.1.2 replaced by SpriteId: no proven transport"
                    }
                }
            }
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            val declaration = runCatching { access.resolve() }.getOrNull() ?: continue
            if (!declaration.isField || runCatching { declaration.asField().type.describe() }.getOrNull() != MATERIAL) continue
            require(projectType(declaration.asField().declaringType())) {
                "1.21.1 API field `$access` is a client Material, which 26.1.2 replaced by SpriteId: no proven transport"
            }
        }
        val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == MATERIAL }
        for (type in types) {
            if (imported != null && !type.scope.isPresent) continue
            require(type.scope.isPresent) { "1.21.1 Material named without its single-type import: $type" }
            actions += { type.replace(StaticJavaParser.parseClassOrInterfaceType(target)) }
        }
        if (imported != null) actions += { imported.setName(target) }
    }

    /**
     * Sprite ids this project's own assets/minecraft/atlases/chests.json files stitch from its own resources (1.21.1 and
     * 26.1.2 SpriteSourceList both concatenate every pack's sources; both source codecs are unchanged): a `minecraft:single`
     * source's sprite (else resource), and for a `minecraft:directory` source (DirectoryLister: `source`, `prefix`) each of
     * the project's textures/<source>/<path>.png as <namespace>:<prefix><path>.
     */
    private fun chestSprites(project: Path): Set<String> = atlasSprites(project, "chests.json")

    private fun atlasSprites(project: Path, atlasFileName: String): Set<String> {
        val result = linkedSetOf<String>()
        val roots = listOf("src/main/resources", "src/generated/resources").map { project.resolve(it) }
        fun includeDirectory(directory: String, prefix: String) {
            if (!directory.matches(Regex("[a-z0-9_./-]+")) || ".." in directory || directory.startsWith('/')) return
            for (assets in roots.map { it.resolve("assets").toFile() }.filter { it.isDirectory }) {
                for (namespace in assets.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(Regex("[a-z0-9_.-]+")) }) {
                    val base = namespace.resolve("textures/$directory")
                    if (!base.isDirectory) continue
                    base.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }.filter {
                        it.name.endsWith(".png") && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
                    }.forEach { texture ->
                        val suffix = texture.relativeTo(base).invariantSeparatorsPath.removeSuffix(".png")
                        if (suffix.matches(Regex("[a-z0-9_./-]+"))) result += "${namespace.name}:$prefix$suffix"
                    }
                }
            }
        }
        // The pinned 1.21.1 and 26.1.2 vanilla signs.json both scan every namespace's
        // entity/signs directory, including hanging signs. No extra pack is needed.
        // Skip implicit inference for custom atlas definitions, which may remove sprites.
        if (atlasFileName == "signs.json" && roots.none { Files.exists(it.resolve("assets/minecraft/atlases/signs.json")) }) {
            includeDirectory("entity/signs", "entity/signs/")
        }
        for (root in roots) {
            val file = root.resolve("assets/minecraft/atlases/$atlasFileName").toFile()
            if (!file.isFile) continue
            val json = kotlinx.serialization.json.Json.parseToJsonElement(file.readText()) as kotlinx.serialization.json.JsonObject
            for (source in (json["sources"] as? kotlinx.serialization.json.JsonArray).orEmpty()) {
                val entry = source as? kotlinx.serialization.json.JsonObject ?: continue
                fun field(name: String) = (entry[name] as? kotlinx.serialization.json.JsonPrimitive)?.content
                when (field("type")?.let { if (':' in it) it else "minecraft:$it" }) {
                    "minecraft:single" -> {
                        val id = field("sprite") ?: field("resource") ?: continue
                        result += if (':' in id) id else "minecraft:$id"
                    }
                    "minecraft:directory" -> {
                        val directory = field("source") ?: continue
                        val prefix = field("prefix") ?: continue
                        includeDirectory(directory, prefix)
                    }
                }
            }
        }
        return result
    }

    fun projectErrors(project: Path): List<String> = prepareErrors.toList()

    /** A library's fluid client hooks for its client-contract manifest: (LegacyFluidType, extensions interface), or null. */
    fun libraryFluids(project: Path): Pair<String, String>? {
        if (!ClientContracts.isLibrary(project) || !providers && !fluidTypes) return null
        val pkg = pkg(project)
        return "$pkg.LegacyFluidType" to "$pkg.LegacyClientFluidTypeExtensions"
    }

    /** The generated mixin storing the 26.1.2 ComputeFogColor result into the 1.21.1 hook's vector, or null. */
    fun mixin(project: Path): Neo2612GeneratedMixins.Mixin? {
        if (!fogColor || Neo2612ModMetadata.modIdOrNull(project) == null) return null
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFogColorMixin.java.template"))
            .bufferedReader().use { it.readText() }.replace("@EXTENSIONS@", "${pkg(project)}.LegacyClientFluidTypeExtensions")
        return Neo2612GeneratedMixins.Mixin("LegacyFogColorMixin", source, "net.minecraft.client.renderer.fog.FogRenderer",
            FOG_RENDERER_SOURCE, FOG_RENDERER_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = "client fluid fog colour")
    }

    /** The baked model runtime names the 1.21.1 Material as LegacyMaterials.Material (one legacy Material per port). */
    fun requireMaterials() {
        materials = true
        atlases = true
    }

    fun notes(): List<ReportNote> = notes.toList()

    /** Anonymous fluid type creations whose type became LegacyFluidType: the lexical printer does not observe the new type. */
    fun reprints(unit: CompilationUnit): List<Expression> = reprinted.filter { it.findCompilationUnit().orElse(null) === unit }

    fun generated(project: Path): Map<Path, String> {
        val result = linkedMapOf<Path, String>()
        if (fastColor) {
            val util = "com.modporter.generated.${requireNotNull(Neo2612ModMetadata.supportOwner(project))}.v2612.util"
            result[project.resolve("src/main/java/${util.replace('.', '/')}/LegacyFastColor.java")] = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFastColor.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", util)
        }
        val modId = Neo2612ModMetadata.modIdOrNull(project)
        // A mod linking a library that ships fluid client hooks (its client-contract manifest names them) may create its
        // fluids only through that library's builder, naming no extensions itself: 1.21.1 still ran the library type's
        // initializeClient for those fluids, so the mod replays it and registers their FluidModels (LegacyFluidModels).
        val linkedModels = linkedFluids.isNotEmpty() && modId != null
        if (!extensions && !providers && !fluidTypes && !atlases && !materials && !linkedModels) return result
        val pkg = pkg(project)
        val folder = project.resolve("src/main/java/${pkg.replace('.', '/')}")
        fun template(name: String, packageName: String = pkg) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", packageName)
        if (extensions || providers || fluidTypes || linkedModels) {
            result[folder.resolve("LegacyClientFluidTypeExtensions.java")] = template("LegacyClientFluidTypeExtensions")
            // The extensions' CustomFluidRenderer reads sprites through LegacyAtlases.
            atlases = true
        }
        if (fluidTypes) result[folder.resolve("LegacyFluidType.java")] = template("LegacyFluidType")
        if ((providers || fluidTypes || linkedModels) && modId != null) {
            val dispatch = linkedFluids.joinToString("\n") { (types, _) ->
                "            if (type instanceof $types source && own(type)) {\n" +
                    "                source.initializeClient(extensions -> event.registerFluidType(extensions, type));\n" +
                    "                continue;\n" +
                    "            }"
            }
            val linked = linkedFluids.joinToString("\n") { (_, interfaces) ->
                "        if (registered instanceof $interfaces && NAMESPACE.equals(BuiltInRegistries.FLUID.getKey(fluid).getNamespace())) {\n" +
                    "            return LegacyClientFluidTypeExtensions.Ported.of(registered);\n" +
                    "        }"
            }
            result[folder.resolve("LegacyFluidModels.java")] = template("LegacyFluidModels").replace("@MODID@", modId)
                .replace("@DISPATCH@\n", if (dispatch.isEmpty()) "" else "$dispatch\n").replace("@LINKED_EXTENSIONS@\n", if (linked.isEmpty()) "" else "$linked\n")
                .replace("@LIBRARY_IMPORTS@\n", "").replace("@TYPE_FILTER@", "").replace("@FLUID_FILTER@\n", "")
            if (!fluidTypes) result[folder.resolve("LegacyFluidType.java")] = template("LegacyFluidType")
        }
        for (owner in ownModelOwners) {
            val consumer = "com.modporter.generated.${owner.modId}.v2612.client.render"
            val libraryImports = listOf("LegacyFluidType", "LegacyClientFluidTypeExtensions", "LegacyAtlases")
                .joinToString("\n") { "import $pkg.$it;" }
            result[project.resolve("src/${owner.sourceSet}/java/${consumer.replace('.', '/')}/LegacyFluidModels.java")] =
                template("LegacyFluidModels", consumer).replace("@MODID@", owner.modId)
                    .replace("@DISPATCH@\n", "").replace("@LINKED_EXTENSIONS@\n", "")
                    .replace("@LIBRARY_IMPORTS@", libraryImports).replace("@TYPE_FILTER@", " && own(type)")
                    .replace("@FLUID_FILTER@", "        if (!NAMESPACE.equals(BuiltInRegistries.FLUID.getKey(fluid).getNamespace())) return null;")
        }
        if (atlases) result[folder.resolve("LegacyAtlases.java")] = template("LegacyAtlases")
            .replace("@SOURCE_SHA256@", Neo2612VanillaResources.sourceSha256).replace("@TARGET_SHA256@", Neo2612VanillaResources.targetSha256)
        if (materials) {
            val sheetSpritesEntries = STANDARD_SHEET_ATLASES.values.mapNotNull { (atlasFileName, atlasTexturePath) ->
                val sprites = atlasSprites(project, atlasFileName)
                if (sprites.isEmpty()) null else
                    "Map.entry(Identifier.withDefaultNamespace(\"$atlasTexturePath\"), Set.of(${sprites.joinToString(", ") { "\"$it\"" }}))"
            }
            result[folder.resolve("LegacyMaterials.java")] = template("LegacyMaterials")
                .replace("@CHEST_SPRITES@", chestSprites.orEmpty().joinToString(", ") { "\"$it\"" })
                .replace("@SHEET_SPRITES@", sheetSpritesEntries.joinToString(",\n        "))
        }
        return result
    }
}
