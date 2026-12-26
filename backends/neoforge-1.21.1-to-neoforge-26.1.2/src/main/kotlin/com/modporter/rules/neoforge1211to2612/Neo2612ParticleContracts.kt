package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap
import java.util.zip.ZipFile

@Serializable
private data class ParticleStateCall(val name: String, val arguments: List<String> = emptyList())
/** A 1.21.1 blend factor enum of RenderSystem#blendFunc and the 26.1.2 enum whose constants of the same names have its GL values. */
@Serializable
private data class BlendFactorEnum(val target: String, val names: List<String>)
/**
 * A library call that binds texture unit 0 of a particle batch to a library texture whose every texel is one colour, keyed by
 * the library module, its exact 1.21.1 version, the owner class file's sha256 and the texture resource's sha256 in that jar.
 */
@Serializable
private data class LibraryTexture(val module: String, val sourceVersion: String, val owner: String, val classSha256: String,
    val constant: String, val method: String, val resource: String, val resourceSha256: String, val width: Int, val height: Int,
    val argb: String, val license: String, val evidence: String)
/**
 * A library scene renderer whose 1.21.1 version drew the particles of every render type of its scenes and whose pinned 26.1.2
 * version extracts only the vanilla particle groups: the 1.21.1 module and class (sha256 of the class file in the jar the
 * project resolves), the pinned 26.1.2 coordinate (dependencies.json) and the target class of the generated mixin with its
 * sha256 in that pinned jar.
 */
@Serializable
private data class SceneRenderer(val module: String, val sourceVersion: String, val sourceClass: String, val sourceClassSha256: String,
    val targetCoordinate: String, val targetClass: String, val targetClassSha256: String, val mixin: String, val license: String, val evidence: String)
@Serializable
private data class ParticleContracts(val textureOwner: String, val renderOwner: String, val providerOwner: String,
    val targetQuad: String, val sourceRenderFields: List<String>, val layers: Map<String, String>,
    /** Source layers whose 1.21.1 atlas held textures 26.1.2 splits across atlases: the target layer follows the sprite. */
    val spriteAtlasLayers: Map<String, String> = emptyMap(),
    val stateOwner: String, val atlasOwner: String, val atlases: List<String>, val particleShader: String,
    val vertexBegin: List<String>, val defaultTranslucent: Boolean,
    val blendFactors: Map<String, BlendFactorEnum> = emptyMap(),
    val libraryTextures: List<LibraryTexture> = emptyList(),
    val sceneRenderers: List<SceneRenderer> = emptyList())

/** Texture unit 0 of a project particle batch. */
private sealed interface ParticleTexture
private data class AtlasTexture(val field: String) : ParticleTexture
private data class UniformTexture(val contract: LibraryTexture) : ParticleTexture

/** The blend function a project render type's `begin` set: RenderSystem#defaultBlendFunc, or #blendFunc(source, dest). */
private sealed interface ParticleBlend
private object DefaultParticleBlend : ParticleBlend
private data class PlainParticleBlend(val source: String, val dest: String) : ParticleBlend

/**
 * A project render type whose source `begin` set every GL state the legacy particle pass inherited, except possibly the depth
 * test: a null [depthTest] is the state 1.21.1 ParticleEngine#render established, which [Neo2612ParticleContracts] proves.
 */
private data class CustomParticleLayer(val translucent: Boolean, val texture: ParticleTexture, val depthTest: Boolean?, val depthWrite: Boolean,
    val blend: Boolean, val function: ParticleBlend?, val noAlphaCutoff: Boolean = false)

/** A project render type served by a generated 26.1.2 particle group, for project Particle subclasses with their own geometry. */
private data class ParticleGroupSpec(val field: String, val source: String, val location: String, val layer: CustomParticleLayer, val inheritedDepthTest: Boolean)

private fun bundledParticleContracts(): String =
    requireNotNull(Neo2612ParticleContracts::class.java.getResourceAsStream("/rules/neoforge1211to2612/particle-contracts.json")).bufferedReader().use { it.readText() }

/** Bind legacy factories and constant layers before any source type aliases are applied. */
class Neo2612ParticleContracts(private val project: Path, units: List<CompilationUnit>, types: TypeSolver,
                               private val modules: () -> List<ResolvedSourceModule> = { emptyList() },
                               contract: String = bundledParticleContracts()) {
    private val data = Json.decodeFromString<ParticleContracts>(contract)
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var used = false
    private var providers = false
    private val spriteLayers = linkedSetOf<String>()
    private val groups = mutableListOf<ParticleGroupSpec>()
    private var usesCustomGroup = false
    /**
     * Generated mixins of library scene renderers ([SceneRenderer]): a library on the project's resolved 1.21.1 classpath whose
     * 1.21.1 scenes drew the particles of every render type, so the generated groups drew there too.
     */
    val sceneMixins = mutableListOf<Neo2612GeneratedMixins.Mixin>()
    private val sceneNotes = mutableListOf<ReportNote>()
    private var emitsNoAlphaCutoffShader = false
    private val projectUnits = units
    private var classpathRenderTypesCache: List<String>? = null
    internal companion object {
        private const val PARTICLE = "net.minecraft.client.particle.Particle"
        private const val SIMPLE_ANIMATED = "net.minecraft.client.particle.SimpleAnimatedParticle"
        /** The 26.1.2 particle group key, a record of the same name as the 1.21.1 render type interface. */
        private const val GROUP_TYPE = "net.minecraft.client.particle.ParticleRenderType"
        private val NO_ALPHA_CUTOFF_PARTICLE_FSH = """
            #version 330

            #moj_import <minecraft:fog.glsl>
            #moj_import <minecraft:dynamictransforms.glsl>

            uniform sampler2D Sampler0;

            in float sphericalVertexDistance;
            in float cylindricalVertexDistance;
            in vec2 texCoord0;
            in vec4 vertexColor;

            out vec4 fragColor;

            void main() {
                vec4 color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
                fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
            }
        """.trimIndent() + "\n"
        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        /**
         * 1.21.1 vanilla TextureSheetParticle subclasses whose 26.1.2 class (a SingleQuadParticle) takes the sprite as a last
         * constructor argument, with the arity of the 1.21.1 constructor: 1.21.1 DripParticle(ClientLevel, double, double,
         * double, Fluid) (protected) is 26.1.2 DripParticle(ClientLevel, double, double, double, Fluid, TextureAtlasSprite)
         * (public; target-members-26.1.2: its only constructor). The other members a project subclass reaches keep their
         * 1.21.1 meaning: the 1.21.1 constructor body (size 0.01, gravity 0.06, fluid) is the 26.1.2 one, and the layer
         * (PARTICLE_SHEET_OPAQUE, 26.1.2 OPAQUE), tick and fluid getter are inherited unchanged.
         */
        val SPRITE_BASES = mapOf(
            "net.minecraft.client.particle.DripParticle" to 5,
            "net.minecraft.client.particle.WaterDropParticle" to 4,
            "net.minecraft.client.particle.SuspendedTownParticle" to 7,
            "net.minecraft.client.particle.PortalParticle" to 7
        )
    }

    /**
     * A direct project subclass of a sprite base: its `super(...)` calls of the 1.21.1 arity pass a null sprite, and it gets the
     * 1.21.1 TextureSheetParticle#pickSprite (`setSprite(sprites.get(this.random))`), so the sprite is chosen where and with the
     * random 1.21.1 chose it (the particle's own random, after construction), as LegacyTextureSheetParticle does; 26.1.2
     * stores the constructor's sprite and reads it only when the particle is extracted.
     */
    private fun bindSpriteBase(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, base: String) {
        val arity = SPRITE_BASES.getValue(base)
        require(type.getMethodsByName("pickSprite").isEmpty() && type.getMethodsByName("setSprite").isEmpty()) {
            "A project subclass of ${base.substringAfterLast('.')} declares its own sprite selection, which the 26.1.2 sprite constructor needs a contract for: ${type.nameAsString}"
        }
        require(type.constructors.isNotEmpty()) { "A project subclass of ${base.substringAfterLast('.')} needs a constructor calling the 1.21.1 one: ${type.nameAsString}" }
        val calls = type.constructors.map { constructor ->
            val first = constructor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
            require(first != null && (first.isThis || first.arguments.size == arity)) {
                "A ${type.nameAsString} constructor must call the 1.21.1 ${base.substringAfterLast('.')} constructor of $arity arguments: ${constructor.declarationAsString}"
            }
            first
        }.filter { !it.isThis }
        actions.getOrPut(unit) { mutableListOf() } += {
            calls.forEach { it.addArgument(com.github.javaparser.ast.expr.NullLiteralExpr()) }
            type.addMember(StaticJavaParser.parseBodyDeclaration(
                "public void pickSprite(net.minecraft.client.particle.SpriteSet sprites) { this.setSprite(sprites.get(this.random)); }"))
        }
    }

    /**
     * 1.21.1 TERRAIN_SHEET: a blended translucent batch over the blocks atlas, which then also held
     * item textures. 26.1.2 keeps the translucent particle pipeline but splits blocks and items into
     * separate atlases (TextureAtlas.LOCATION_ITEMS), so the batch follows the sprite's own atlas.
     */
    private fun spriteLayerMethod(name: String) = """

    protected final SingleQuadParticle.Layer $name() {
        return new SingleQuadParticle.Layer(true, this.sprite.atlasLocation(), net.minecraft.client.renderer.RenderPipelines.TRANSLUCENT_PARTICLE);
    }
"""
    private val modId by lazy { Neo2612Datagen().modId(project) }
    private val pkg by lazy { "com.modporter.generated.$modId.v2612.client.particle" }

    init {
        val sourceTypes = units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).map { unit to it } }
        val roots = sourceTypes.filter { (_, type) -> type.extendedTypes.any {
            it.nameAsString == data.textureOwner.substringAfterLast('.') && it.resolve().asReferenceType().qualifiedName == data.textureOwner
        } }
        val owned = roots.associate { (_, type) -> type.resolve().qualifiedName to type }.toMutableMap()
        // 26.1.2 keeps the SimpleAnimatedParticle constructor, fade and tick, with native quad extraction
        // through SingleQuadParticle. A project override still needs its old render layer and geometry bound.
        sourceTypes.filter { (_, type) -> type.extendedTypes.any {
            it.nameAsString == "SimpleAnimatedParticle" && it.resolve().asReferenceType().qualifiedName == SIMPLE_ANIMATED
        } }.forEach { (_, type) -> owned[type.resolve().qualifiedName] = type }
        // Project subclasses of a 1.21.1 vanilla sheet particle whose 26.1.2 class takes the sprite in its constructor.
        for ((unit, type) in sourceTypes) {
            val base = type.extendedTypes.firstNotNullOfOrNull { extended ->
                runCatching { extended.resolve().asReferenceType().qualifiedName }.getOrNull()?.takeIf { it in SPRITE_BASES } } ?: continue
            bindSpriteBase(unit, type, base)
            owned[type.resolve().qualifiedName] = type
        }
        for ((unit, type) in roots) {
            val index = type.extendedTypes.indexOfFirst { it.nameAsString == data.textureOwner.substringAfterLast('.') && it.resolve().asReferenceType().qualifiedName == data.textureOwner }
            actions.getOrPut(unit) { mutableListOf() } += {
                type.extendedTypes[index] = StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyTextureSheetParticle")
            }
        }
        var changed = true
        while (changed) {
            changed = false
            for ((_, type) in sourceTypes) {
                if (owned.values.any { it === type }) continue
                if (type.extendedTypes.none { it.nameAsString in owned.values.map { parent -> parent.nameAsString } && it.resolve().asReferenceType().qualifiedName in owned }) continue
                owned[type.resolve().qualifiedName] = type; changed = true
            }
        }
        // 1.21.1 Particle.getLightColor(float) is 26.1.2 Particle.getLightCoords(float): both are
        // the quad light the base particle reads while emitting its geometry. A source override
        // without @Override would otherwise silently stop overriding.
        val particleTypes = sourceTypes.filter { (_, type) -> runCatching { type.resolve().allAncestors.any { it.qualifiedName == PARTICLE } }.getOrDefault(false) }
        for ((unit, type) in particleTypes) for (light in type.methods.filter { it.nameAsString == "getLightColor" && it.parameters.size == 1 && !it.isStatic }) {
            if (runCatching { light.getParameter(0).type.resolve().describe() }.getOrNull() != "float") continue
            actions.getOrPut(unit) { mutableListOf() } += { light.setName("getLightCoords") }
        }
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getLightColor" && it.arguments.size == 1 }) {
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            if (owner.qualifiedName != PARTICLE && owner.allAncestors.none { it.qualifiedName == PARTICLE }) continue
            actions.getOrPut(unit) { mutableListOf() } += { call.setName("getLightCoords") }
        }
        val allowedTypes = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        val allowedValues = Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())
        // Project-declared constant render types become constant target layers. Their legacy
        // `begin` state is bound statement by statement; anything it inherited is refused.
        val customLayers = linkedMapOf<String, Pair<VariableDeclarator, CustomParticleLayer>>()
        // Where each project constant is declared: its unit, initializer, pipeline location and source name.
        val layerSites = linkedMapOf<String, Triple<CompilationUnit, ObjectCreationExpr, Pair<String, String>>>()
        for ((unit, type) in sourceTypes) for (field in type.fields) for (variable in field.variables) {
            val creation = variable.initializer.orElse(null) as? ObjectCreationExpr ?: continue
            if (creation.type.nameAsString != data.renderOwner.substringAfterLast('.') ||
                creation.type.resolve().asReferenceType().qualifiedName != data.renderOwner) continue
            val key = type.resolve().qualifiedName + "#" + variable.nameAsString
            val effectivelyConstant = field.isFinal || isUnreassignedStaticField(units, key, variable.nameAsString)
            require(field.isStatic && effectivelyConstant && field.variables.size == 1 && creation.anonymousClassBody.isPresent && creation.arguments.isEmpty()) {
                "Particle render type needs one static final source constant with a bound state body: $field"
            }
            val layer = customLayer(creation)
            customLayers[key] = variable to layer
            require(!JavaParserFactory.getContext(creation, types).solveSymbol("net").isSolved && !JavaParserFactory.getContext(creation, types).solveSymbol("com").isSolved) {
                "Particle layer target package is shadowed by a source value: $field"
            }
            variable.type.findAll(ClassOrInterfaceType::class.java).forEach { allowedTypes += it }
            val location = camelSnake(type.nameAsString) + "/" + variable.nameAsString.lowercase()
            require(location.matches(Regex("[a-z0-9_./-]+"))) { "Particle pipeline location is not a valid identifier path: $location" }
            layerSites[key] = Triple(unit, creation, location to "${type.nameAsString}#${variable.nameAsString}")
        }
        val customFields = customLayers.values.map { it.first }
        fun customKey(declaration: com.github.javaparser.resolution.declarations.ResolvedValueDeclaration?): String? =
            if (declaration?.isField == true) (declaration.asField().declaringType().qualifiedName + "#" + declaration.name).takeIf { it in customLayers } else null
        fun customField(declaration: com.github.javaparser.resolution.declarations.ResolvedValueDeclaration?): Boolean = customKey(declaration) != null
        // Project constants returned by sprite quad particles (target layers) and by particles with their own geometry (groups).
        val quadKeys = linkedSetOf<String>()
        val groupKeys = linkedSetOf<String>()
        for ((unit, type) in sourceTypes.filter { (_, type) -> owned.values.any { it === type } }) {
            used = true
            // A render override that only prepares particle state and then emits the inherited quad
            // with its own arguments extracts the same quad: 26.1.2 SingleQuadParticle.extract builds
            // that quad from the same fields once per frame, where 1.21.1 render emitted it.
            val prelude = type.methods.filter { it.nameAsString == "render" }.map { render ->
                val parameters = render.parameters
                val tail = (render.body.orElse(null)?.statements?.lastOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr
                val signature = !render.isStatic && parameters.size == 3 && runCatching { parameters.map { it.type.resolve().describe() } }.getOrNull() ==
                    listOf("com.mojang.blaze3d.vertex.VertexConsumer", "net.minecraft.client.Camera", "float") &&
                    render.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString in parameters.map { p -> p.nameAsString } }
                val inherited = signature && tail != null && tail.nameAsString == "render" && tail.scope.map { it.isSuperExpr }.orElse(false) &&
                    tail.arguments.map { it.toString() } == parameters.map { it.nameAsString } &&
                    render.findAll(NameExpr::class.java).filter { it.nameAsString == parameters[0].nameAsString }.all { use -> tail.arguments.any { it === use } }
                val rotated: (() -> Unit)? = if (signature && !inherited) cameraRotation(type, render) else null
                val emitted: (() -> Unit)? = if (signature && !inherited) rotated ?: customQuad(render) ?: repeatedQuad(render) else null
                require(inherited || emitted != null) {
                    "Particle custom rendering or constructor dispatch needs an explicit extraction contract: ${type.nameAsString}"
                }
                Triple(render, tail.takeIf { inherited }, emitted)
            }
            require(type.methods.none { it.nameAsString in setOf("renderRotatedQuad", "getGroup", "getLayer", "setSize", "setPos", "extract") }) {
                "Particle custom rendering or constructor dispatch needs an explicit extraction contract: ${type.nameAsString}"
            }
            for ((render, tail, emitted) in prelude) actions.getOrPut(unit) { mutableListOf() } += {
                emitted?.invoke()
                render.setName("extract")
                render.getParameter(0).setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.state.level.QuadParticleRenderState"))
                tail?.setName("extract")
            }
            val method = type.getMethodsByName("getRenderType").singleOrNull { it.parameters.isEmpty() } ?: continue
            require(!method.isStatic && method.type.resolve().asReferenceType().qualifiedName == data.renderOwner) {
                "Particle layer getter does not implement the source render contract: $method"
            }
            val value = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                ?: throw IllegalArgumentException("Particle layer getter must return a source constant without effects: $method")
            fun planBranch(expr: Expression): (() -> Unit)? {
                val field = when (expr) { is NameExpr -> expr.resolve(); is FieldAccessExpr -> expr.resolve(); else -> null }
                val custom = customField(field)
                customKey(field)?.let { quadKeys += it }
                val sdkLayer = field?.isField == true && field.asField().declaringType().qualifiedName == data.renderOwner
                val spriteLayer = if (sdkLayer) data.spriteAtlasLayers[field!!.name] else null
                // The 1.21.1 engine binds the same particle shader before both opaque begin calls.
                // AttackSweepParticle, GustParticle and HugeExplosionParticle carry the lit sheet
                // to SingleQuadParticle.Layer.OPAQUE in 26.1.2, keeping their own light-colour logic.
                require(custom || (sdkLayer && (field!!.name in data.layers || spriteLayer != null))) {
                    "Particle layer needs a source-bound target pipeline: $method"
                }
                // The sprite-atlas layer is a generated base method; a source member of that name would shadow it.
                require(spriteLayer == null || generateSequence(type) { child -> owned.values.firstOrNull { parent ->
                        child.extendedTypes.any { it.nameAsString == parent.nameAsString } } }.none { it.getMethodsByName(spriteLayer).isNotEmpty() }) {
                    "Particle sprite layer helper collides with a source method: ${type.nameAsString}.$spriteLayer"
                }
                allowedValues += expr
                spriteLayer?.let { spriteLayers += it }
                return when {
                    custom -> null
                    spriteLayer != null -> { { check(expr.replace(StaticJavaParser.parseExpression("$spriteLayer()"))) } }
                    else -> { { check(expr.replace(StaticJavaParser.parseExpression("${data.targetQuad}.Layer.${data.layers.getValue(requireNotNull(field).name)}"))) } }
                }
            }
            val branchEdits: List<() -> Unit> = if (value is ConditionalExpr) {
                listOfNotNull(planBranch(value.thenExpr), planBranch(value.elseExpr))
            } else {
                listOfNotNull(planBranch(value))
            }
            require(!JavaParserFactory.getContext(method, types).solveSymbol("net").isSolved) { "Particle layer target package is shadowed by a source value: $method" }
            allowedTypes += method.type.asClassOrInterfaceType()
            actions.getOrPut(unit) { mutableListOf() } += {
                method.setName("getLayer").setType("${data.targetQuad}.Layer")
                branchEdits.forEach { it() }
            }
        }
        // Direct project subclasses of the 1.21.1 Particle (not sprite quads) that return a project render type draw their own
        // geometry in 1.21.1 render(VertexConsumer, Camera, float), batched by that type. 26.1.2 Particle has no render method and
        // keys particles by getGroup(); the generated LegacyParticleGroups registers one group per such type whose extraction
        // calls the source render where 1.21.1 ParticleEngine#render did (LegacyParticle supplies the removed 1.21.1 members).
        val geometry = linkedMapOf<String, Pair<CompilationUnit, ClassOrInterfaceDeclaration>>()
        val geometryRoots = mutableSetOf<String>()
        for ((unit, type) in sourceTypes) {
            if (owned.values.any { it === type }) continue
            val direct = type.extendedTypes.any { it.nameAsString == "Particle" && runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == PARTICLE }
            if (!direct) continue
            val getter = type.getMethodsByName("getRenderType").singleOrNull { it.parameters.isEmpty() } ?: continue
            val returned = (getter.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            val declaration = when (returned) { is NameExpr -> runCatching { returned.resolve() }.getOrNull(); is FieldAccessExpr -> runCatching { returned.resolve() }.getOrNull(); else -> null }
            val isVanillaCustom = declaration != null && declaration.isField &&
                declaration.asField().declaringType().qualifiedName == data.renderOwner && declaration.name == "CUSTOM"
            if (customKey(declaration) == null && !isVanillaCustom) continue
            val name = type.resolve().qualifiedName
            geometry[name] = unit to type; geometryRoots += name
        }
        var grownGeometry = geometry.isNotEmpty()
        while (grownGeometry) {
            grownGeometry = false
            for ((unit, type) in sourceTypes) {
                val name = runCatching { type.resolve().qualifiedName }.getOrNull() ?: continue
                if (name in geometry) continue
                if (type.extendedTypes.none { it.nameAsString in geometry.values.map { (_, parent) -> parent.nameAsString } &&
                        runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() in geometry }) continue
                geometry[name] = unit to type; grownGeometry = true
            }
        }
        for ((name, site) in geometry) {
            val (unit, type) = site
            require(type.methods.none { it.nameAsString == "getGroup" }) {
                "Particle with its own geometry declares getGroup, which the 26.1.2 particle group key needs: ${type.nameAsString}"
            }
            for (method in type.getMethodsByName("getRenderType")) {
                require(method.parameters.isEmpty() && !method.isStatic && runCatching { method.type.resolve().asReferenceType().qualifiedName }.getOrNull() == data.renderOwner) {
                    "Particle layer getter does not implement the source render contract: $method"
                }
                val value = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                    ?: throw IllegalArgumentException("Particle layer getter must return a source constant without effects: $method")
                val decl = when (value) { is NameExpr -> value.resolve(); is FieldAccessExpr -> value.resolve(); else -> null }
                val isVanillaCustom = decl != null && decl.isField &&
                    decl.asField().declaringType().qualifiedName == data.renderOwner && decl.name == "CUSTOM"
                require(!JavaParserFactory.getContext(method, types).solveSymbol("net").isSolved) { "Particle layer target package is shadowed by a source value: $method" }
                if (isVanillaCustom) {
                    usesCustomGroup = true
                    allowedTypes += method.type.asClassOrInterfaceType(); allowedValues += value
                    actions.getOrPut(unit) { mutableListOf() } += {
                        method.setName("getGroup").setType(GROUP_TYPE)
                        value.replace(StaticJavaParser.parseExpression("$pkg.LegacyParticleGroups.CUSTOM"))
                    }
                } else {
                    val key = customKey(decl)
                        ?: throw IllegalArgumentException("Particle with its own geometry needs a project render type constant for its 26.1.2 group: $method")
                    groupKeys += key
                    allowedTypes += method.type.asClassOrInterfaceType(); allowedValues += value
                    actions.getOrPut(unit) { mutableListOf() } += { method.setName("getGroup").setType(GROUP_TYPE) }
                }
            }
            if (name in geometryRoots) {
                val index = type.extendedTypes.indexOfFirst { it.nameAsString == "Particle" }
                actions.getOrPut(unit) { mutableListOf() } += { type.extendedTypes[index] = StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyParticle") }
            }
        }
        quadKeys.intersect(groupKeys).firstOrNull()?.let { key ->
            throw IllegalArgumentException("Particle render type serves both sprite quads and particles with their own geometry: $key")
        }
        val provenDefaultBlends = provenInheritedState(customLayers.mapValues { it.value.second }, quadKeys)
        val groupNames = mutableSetOf<String>()
        for ((key, site) in layerSites) {
            val (unit, creation, naming) = site
            val (variable, layer) = customLayers.getValue(key)
            val proven = layer.copy(
                depthTest = layer.depthTest ?: true,
                function = if (key in provenDefaultBlends) DefaultParticleBlend else layer.function
            )
            if (proven.noAlphaCutoff) emitsNoAlphaCutoffShader = true
            if (key in groupKeys) {
                val base = camelSnake(naming.second.substringBefore('#')).uppercase() + "__" + variable.nameAsString.uppercase()
                var field = base
                var suffix = 2
                while (!groupNames.add(field)) field = base + "_" + suffix++
                require(field.matches(Regex("[A-Z_][A-Z0-9_]*"))) { "Particle group field is not a Java constant name: $field" }
                groups += ParticleGroupSpec(field, key, naming.first, proven, layer.depthTest == null)
                actions.getOrPut(unit) { mutableListOf() } += {
                    variable.setType(StaticJavaParser.parseClassOrInterfaceType(GROUP_TYPE))
                    creation.replace(StaticJavaParser.parseExpression("$pkg.LegacyParticleGroups.$field"))
                }
            } else {
                require(proven.texture is AtlasTexture) { "Particle sprite layer needs a source-bound target atlas: $key" }
                val expr = if (key in provenDefaultBlends && !proven.noAlphaCutoff && proven.translucent && proven.depthTest != false && proven.depthWrite &&
                    proven.texture == AtlasTexture("LOCATION_PARTICLES") && proven.blend && proven.function == DefaultParticleBlend) {
                    "${data.targetQuad}.Layer.TRANSLUCENT"
                } else {
                    layerExpression(proven, naming.first)
                }
                actions.getOrPut(unit) { mutableListOf() } += {
                    variable.setType(StaticJavaParser.parseClassOrInterfaceType("${data.targetQuad}.Layer"))
                    creation.replace(StaticJavaParser.parseExpression(expr))
                }
            }
        }
        if (used || customLayers.isNotEmpty() || usesCustomGroup) {
            for (unit in units) {
                for (reference in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == data.renderOwner.substringAfterLast('.') }) {
                    // The legacy state body itself is replaced by its bound target layer.
                    if (customFields.any { field -> isInside(reference, field.initializer.orElse(null)) }) continue
                    if (reference.resolve().asReferenceType().qualifiedName == data.renderOwner) require(reference in allowedTypes) {
                        "Particle render-type value escapes the source layer getter: $reference in " +
                            "${unit.storage.map { it.fileName }.orElse("<source>")}:${reference.begin.map { it.line }.orElse(0)}"
                    }
                }
                for (expression in unit.findAll(Expression::class.java)) {
                    val name = when (expression) { is NameExpr -> expression.nameAsString; is FieldAccessExpr -> expression.nameAsString; else -> continue }
                    if (customFields.any { isInside(expression, it.initializer.orElse(null)) }) continue
                    val known = name in data.sourceRenderFields || customFields.any { it.nameAsString == name }
                    if (!known) continue
                    val field = runCatching { if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve() }.getOrNull()
                    if ((field?.isField == true && field.asField().declaringType().qualifiedName == data.renderOwner) || customField(field)) require(expression in allowedValues) {
                        "Particle render-type constant is used outside a verified layer getter: $expression"
                    }
                }
                for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getRenderType" && it.arguments.isEmpty() }) {
                    if (customFields.any { isInside(call, it.initializer.orElse(null)) }) continue
                    val owner = call.resolve().declaringType().qualifiedName
                    require(owner !in owned && owner !in geometry && owner != "net.minecraft.client.particle.Particle") {
                        "Particle render-type query needs explicit target layer transport: $call"
                    }
                }
                for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "getRenderType" }) {
                    val owner = reference.resolve().declaringType().qualifiedName
                    require(owner !in owned && owner !in geometry && owner != "net.minecraft.client.particle.Particle") { "Particle render-type reference needs explicit target layer transport: $reference" }
                }
                unit.imports.filter { it.nameAsString == data.renderOwner || it.isStatic && it.nameAsString.startsWith(data.renderOwner + ".") }
                    .forEach { imported -> actions.getOrPut(unit) { mutableListOf() } += { imported.remove() } }
                // Imports only the replaced legacy state body used no longer name a live reference.
                val bodies = customFields.mapNotNull { field -> field.initializer.orElse(null)?.takeIf { it.findCompilationUnit().orElse(null) === unit } }
                if (bodies.isNotEmpty()) {
                    val outside = (unit.findAll(ClassOrInterfaceType::class.java).filter { type -> bodies.none { isInside(type, it) } }.map { it.nameAsString } +
                        unit.findAll(NameExpr::class.java).filter { name -> bodies.none { isInside(name, it) } }.map { it.nameAsString } +
                        unit.findAll(FieldAccessExpr::class.java).filter { access -> bodies.none { isInside(access, it) } }.map { it.toString().substringBefore('.') }).toSet()
                    val inside = bodies.flatMap { body -> body.findAll(ClassOrInterfaceType::class.java).map { it.nameAsString } +
                        body.findAll(NameExpr::class.java).map { it.nameAsString } + body.findAll(FieldAccessExpr::class.java).map { it.toString().substringBefore('.') } +
                        body.findAll(MethodReferenceExpr::class.java).map { it.scope.toString().substringBefore('.') } }.toSet()
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') in inside &&
                        it.nameAsString.substringAfterLast('.') !in outside && it.nameAsString != data.renderOwner }
                        .forEach { imported -> actions.getOrPut(unit) { mutableListOf() } += { imported.remove() } }
                }
            }
        }
        val providerCandidates = sourceTypes.map { (unit, factory) ->
            Triple(unit, factory as com.github.javaparser.ast.body.TypeDeclaration<*>, factory.implementedTypes)
        } + units.flatMap { unit ->
            unit.findAll(com.github.javaparser.ast.body.RecordDeclaration::class.java).map { factory ->
                Triple(unit, factory as com.github.javaparser.ast.body.TypeDeclaration<*>, factory.implementedTypes)
            }
        }
        for ((unit, factory, implemented) in providerCandidates) {
            val provider = implemented.singleOrNull { it.nameAsString == data.providerOwner.substringAfterLast('.') && it.resolve().asReferenceType().qualifiedName == data.providerOwner } ?: continue
            if (provider.resolve().asReferenceType().typeDeclaration.orElseThrow().declaredMethods.none {
                    it.name == "createParticle" && it.numberOfParams == 8 }) continue
            if (factory is ClassOrInterfaceDeclaration) {
                require(!factory.isInterface && factory.extendedTypes.isEmpty()) { "Particle provider superclass dispatch is not bound: ${factory.nameAsString}" }
            }
            val create = factory.getMethodsByName("createParticle").singleOrNull { it.parameters.size == 8 && !it.isStatic && it.isPublic && it.body.isPresent }
                ?: throw IllegalArgumentException("Particle provider needs one source creation method: ${factory.nameAsString}")
            require(create.parameters.drop(1).map { it.type.resolve().describe() } == listOf("net.minecraft.client.multiplayer.ClientLevel") + List(6) { "double" }) {
                "Particle provider parameter transport is not bound: $create"
            }
            require(factory.getMethodsByName("createParticle").none { it.parameters.size == 9 }) {
                "Particle provider target entry point collides with a source overload: ${factory.nameAsString}"
            }
            val option = provider.typeArguments.orElseThrow().single().toString()
            actions.getOrPut(unit) { mutableListOf() } += {
                if (factory is ClassOrInterfaceDeclaration) factory.addImplementedType("$pkg.LegacyParticleProvider<$option>")
                else (factory as com.github.javaparser.ast.body.RecordDeclaration).addImplementedType("$pkg.LegacyParticleProvider<$option>")
            }
            providers = true
        }
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            val ev = method.parameters.firstOrNull { param ->
                runCatching { param.type.resolve().describe() }.getOrNull() == "net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent"
            } ?: continue
            for (call in method.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "register" || call.arguments.size != 2 || call.scope.isEmpty) continue
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                val targetName = if (resolved != null) {
                    if (resolved.declaringType().qualifiedName != "net.minecraft.client.particle.ParticleEngine") continue
                    when (runCatching { resolved.getParam(1).type.erasure().describe() }.getOrNull()) {
                        "net.minecraft.client.particle.ParticleEngine.SpriteParticleRegistration" -> "registerSpriteSet"
                        "net.minecraft.client.particle.ParticleProvider" -> "registerSpecial"
                        else -> continue
                    }
                } else {
                    val receiverType = runCatching {
                        Neo2612Resolution.type(call.scope.orElseThrow(), types).asReferenceType().qualifiedName
                    }.getOrNull()
                    if (receiverType != "net.minecraft.client.particle.ParticleEngine") continue
                    when (val arg1 = call.getArgument(1)) {
                        is com.github.javaparser.ast.expr.MethodReferenceExpr -> {
                            if (arg1.identifier != "new") continue
                            val refDecl = runCatching {
                                Neo2612Resolution.referenceScope(arg1.scope, types).asReferenceType().typeDeclaration.orElse(null)
                            }.getOrNull() ?: continue
                            val hasSpriteCtor = refDecl.constructors.any { ctor ->
                                ctor.numberOfParams == 1 && runCatching {
                                    ctor.getParam(0).type.erasure().describe()
                                }.getOrNull() == "net.minecraft.client.particle.SpriteSet"
                            }
                            if (hasSpriteCtor) "registerSpriteSet"
                            else if (refDecl.constructors.any { it.numberOfParams == 0 } &&
                                refDecl.allAncestors.any { it.qualifiedName == "net.minecraft.client.particle.ParticleProvider" }
                            ) "registerSpecial" else continue
                        }
                        is com.github.javaparser.ast.expr.LambdaExpr -> when (arg1.parameters.size) {
                            1 -> "registerSpriteSet"
                            8 -> "registerSpecial"
                            else -> continue
                        }
                        else -> continue
                    }
                }
                actions.getOrPut(unit) { mutableListOf() } += {
                    call.setScope(NameExpr(ev.nameAsString))
                    call.setName(targetName)
                }
            }
        }
        if (groups.isNotEmpty() || usesCustomGroup) for (renderer in data.sceneRenderers) sceneMixin(renderer)?.let { sceneMixins += it }
    }

    /**
     * The mixin of [renderer] when the project resolves its 1.21.1 module: the exact 1.21.1 version and class of the contract
     * (the class that drew every type), and dependencies.json pinning the contract's 26.1.2 coordinate, whose class the
     * mixin targets. Null when the project does not resolve the module (no 1.21.1 scene of that library drew these groups).
     */
    private fun sceneMixin(renderer: SceneRenderer): Neo2612GeneratedMixins.Mixin? {
        val (group, name) = renderer.module.split(':')
        val resolved = modules().filter { it.group == group && it.module == name }.map { it.version to it.file }.distinct()
        if (resolved.isEmpty()) return null
        val sourceClass = renderer.sourceClass.substringAfterLast('.')
        for ((version, file) in resolved) {
            require(version == renderer.sourceVersion) {
                "Particle groups of this mod drew in ${renderer.module}:${renderer.sourceVersion} scenes ($sourceClass, every render type); the project resolves " +
                    "$version, which has no scene renderer contract"
            }
            ZipFile(file.toFile()).use { jar ->
                val bytes = jar.getEntry(renderer.sourceClass.replace('.', '/') + ".class")?.let { entry -> jar.getInputStream(entry).use { it.readBytes() } }
                require(bytes != null && sha256(bytes) == renderer.sourceClassSha256) {
                    "The scene renderer contract of ${renderer.module} was derived from $sourceClass sha256 ${renderer.sourceClassSha256.take(16)}; ${file.fileName} " +
                        (if (bytes == null) "lacks the class" else "holds sha256 ${sha256(bytes).take(16)}")
                }
            }
        }
        val pinned = pinnedCoordinate(renderer.module)
        require(pinned == renderer.targetCoordinate) {
            "The scene renderer contract of ${renderer.module} targets ${renderer.targetCoordinate}; dependencies.json pins ${pinned ?: "no 26.1.2 coordinate"}"
        }
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/${renderer.mixin}.java.template")) { "No mixin template ${renderer.mixin}" }
            .bufferedReader().use { it.readText() }.replace("@PARTICLE_PACKAGE@", pkg).replace("@TARGET_CLASS@", renderer.targetClass)
            .replace("@SOURCE_LIBRARY@", "1.21.1 ${renderer.module}:${renderer.sourceVersion}").replace("@TARGET_LIBRARY@", "26.1.2 ${renderer.targetCoordinate}")
        sceneNotes += ReportNote("Particle extraction", "${renderer.module}:${renderer.sourceVersion} $sourceClass drew the particles of every render type in its " +
            "scenes, unculled; ${renderer.targetCoordinate} ${renderer.targetClass.substringAfterLast('.')} (class sha256 ${renderer.targetClassSha256.take(16)}) " +
            "extracts only the vanilla groups, so the generated mixin `${renderer.mixin}` adds this mod's particle groups " +
            "(${groups.joinToString { it.field }}) to its scenes after the vanilla groups, unculled, as the level orders them; without that library the mixin is skipped")
        return Neo2612GeneratedMixins.Mixin(renderer.mixin, source, renderer.targetClass,
            "${renderer.targetCoordinate}!/${renderer.targetClass.replace('.', '/')}.class", renderer.targetClassSha256,
            Neo2612GeneratedMixins.Side.CLIENT, family = "particle extraction")
    }

    /** The 26.1.2 coordinate dependencies.json pins for a 1.21.1 module, or null. */
    private fun pinnedCoordinate(module: String): String? {
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/dependencies.json")).bufferedReader().use { it.readText() }
        return Json.parseToJsonElement(text).jsonObject["pins"]?.jsonArray?.map { it.jsonObject }
            ?.firstOrNull { it["module"]?.jsonPrimitive?.content == module }?.get("coordinate")?.jsonPrimitive?.content
    }

    /**
     * A render override that emits its one camera-facing quad itself, in the 1.21.1 form
     *
     *     Vector3f[] corners = new Vector3f[]{ new Vector3f(+-1, +-1, 0) x4 };
     *     float size = this.getQuadSize(partial);
     *     for (int i = 0; i < 4; i++) { Vector3f c = corners[i]; c.rotate(q); c.mul(size); c.add(x, y, z); }
     *     float u0 = this.getU0(); ... int light = this.getLightColor(partial);
     *     buffer.addVertex(corners[k].x(), corners[k].y(), corners[k].z()).setUv(u, v).setColor(this.rCol, this.gCol, this.bCol, this.alpha).setLight(light); x4
     *
     * after any prelude that does not touch the buffer. 26.1.2 SingleQuadParticle.extractRotatedQuad
     * emits, in order, the vanilla corners (1,-1) (1,1) (-1,1) (-1,-1) with UVs (u1,v1) (u1,v0)
     * (u0,v0) (u0,v1), each rotated, scaled by getQuadSize, offset, coloured with
     * ARGB.colorFromFloat(alpha, r, g, b) (the 1.21.1 float setColor packing for 0..1) and lit by
     * getLightCoords, the 26.1.2 name of the source getLightColor override. The source vertex j
     * must carry template UV j and the template corner j under a planar symmetry whose
     * quaternion is exact in float: none, or a half turn about z, y or x. The emitted quad is then
     * the template rotated by `q * symmetry`, with the same vertex order and so the same winding.
     * The segment reads only locals and the getters extractRotatedQuad reads again after it.
     */
    /**
     * A render override that substitutes the camera rotation around the inherited quad, statement for statement:
     * `R = camera.rotation(); P = new Quaternionf(R); R.set(c0, c1, c2, c3); [R.normalize();] super.render(buffer, camera, partial);
     * R.set(0, 0, 0, 1); R.mul(P);` (constants c0..c3 numeric literals). 1.21.1 Camera#rotation() returned the camera's own
     * quaternion; during the inherited SingleQuadParticle#render its only reader is the LOOKAT_XYZ facing mode, which copies it
     * into the quad rotation before the roll (SingleQuadParticle.java:32-40, FacingCameraMode.LOOKAT_XYZ :109; renderRotatedQuad
     * reads only the camera position), and the restore leaves the camera's quaternion as before (the identity times P is P). So the
     * quad's rotation is the constant quaternion: 26.1.2 SingleQuadParticle#extract takes the rotation from getFacingCameraMode
     * before the same roll (:45-53), which the particle then overrides with the same set and normalize, and the camera is not
     * touched. Neither the particle nor a project superclass may declare getFacingCameraMode, and no project superclass another
     * render (super.render is the vanilla one).
     */
    private fun cameraRotation(type: ClassOrInterfaceDeclaration, render: MethodDeclaration): (() -> Unit)? {
        val names = render.parameters.map { it.nameAsString }
        val statements = render.body.orElse(null)?.statements ?: return null
        fun call(index: Int): MethodCallExpr? = (statements.getOrNull(index) as? ExpressionStmt)?.expression as? MethodCallExpr
        fun declared(index: Int): VariableDeclarator? =
            ((statements.getOrNull(index) as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull()
        fun number(expression: Expression): Boolean = expression is IntegerLiteralExpr || expression is DoubleLiteralExpr ||
            expression is UnaryExpr && expression.operator == UnaryExpr.Operator.MINUS && number(expression.expression)
        fun quaternion(type: com.github.javaparser.ast.type.Type) = runCatching { type.resolve().describe() }.getOrNull() == "org.joml.Quaternionf"
        val rotation = declared(0) ?: return null
        val previous = declared(1) ?: return null
        val source = rotation.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (!quaternion(rotation.type) || source.nameAsString != "rotation" || source.arguments.isNotEmpty() ||
            (source.scope.orElse(null) as? NameExpr)?.nameAsString != names[1] ||
            runCatching { source.resolve().declaringType().qualifiedName }.getOrNull() != "net.minecraft.client.Camera") return null
        val copy = previous.initializer.orElse(null) as? ObjectCreationExpr ?: return null
        if (!quaternion(previous.type) || !quaternion(copy.type) || copy.anonymousClassBody.isPresent || copy.arguments.size != 1 ||
            (copy.getArgument(0) as? NameExpr)?.nameAsString != rotation.nameAsString) return null
        fun on(call: MethodCallExpr?, name: String, arguments: Int) = call != null && call.nameAsString == name && call.arguments.size == arguments &&
            (call.scope.orElse(null) as? NameExpr)?.nameAsString == rotation.nameAsString
        val set = call(2)
        if (!on(set, "set", 4) || !set!!.arguments.all(::number)) return null
        val normalized = on(call(3), "normalize", 0)
        val next = if (normalized) 4 else 3
        val inherited = call(next) ?: return null
        if (inherited.nameAsString != "render" || !inherited.scope.map { it.isSuperExpr }.orElse(false) || inherited.arguments.map { it.toString() } != names) return null
        val reset = call(next + 1)
        if (!on(reset, "set", 4) || reset!!.arguments.map { it.toString() } != listOf("0", "0", "0", "1")) return null
        val restore = call(next + 2)
        if (!on(restore, "mul", 1) || (restore!!.getArgument(0) as? NameExpr)?.nameAsString != previous.nameAsString || statements.size != next + 3) return null
        val ancestors = runCatching { type.resolve().getAllAncestors().mapNotNull { it.typeDeclaration.orElse(null) } }.getOrNull()
            ?: throw IllegalArgumentException("Particle camera rotation override needs resolved superclasses: ${type.nameAsString}")
        val project = ancestors.filter { !it.qualifiedName.startsWith("net.minecraft.") && !it.qualifiedName.startsWith("java.") }
        require(type.getMethodsByName("getFacingCameraMode").isEmpty() && project.none { declaration ->
            declaration.declaredMethods.any { it.name == "getFacingCameraMode" || it.name == "render" && it.numberOfParams == 3 }
        }) { "Particle camera rotation override needs the vanilla facing mode and render of its superclasses: ${type.nameAsString}" }
        val constants = set.arguments.joinToString(", ")
        return {
            render.remove()
            type.addMember(StaticJavaParser.parseBodyDeclaration("@Override public net.minecraft.client.particle.SingleQuadParticle.FacingCameraMode getFacingCameraMode() " +
                "{ return (target, camera, partialTick) -> { target.set($constants);${if (normalized) " target.normalize();" else ""} }; }"))
        }
    }

    private fun customQuad(render: MethodDeclaration): (() -> Unit)? =
        render.body.orElse(null)?.let { quadEmission(render, it, emptyList()) }

    /** Preserve a loop of planes with one local-space translation and an ordered native quad per iteration. */
    private fun repeatedQuad(render: MethodDeclaration): (() -> Unit)? {
        val body = render.body.orElse(null) ?: return null
        val loop = body.statements.lastOrNull() as? ForStmt ?: return null
        val planes = loop.body as? BlockStmt ?: return null
        return quadEmission(render, planes, body.statements.dropLast(1), loop)
    }

    private fun quadEmission(render: MethodDeclaration, plane: BlockStmt, outside: List<Statement>,
                             repetition: ForStmt? = null): (() -> Unit)? {
        val statements = plane.statements
        val buffer = render.getParameter(0).nameAsString
        val partial = render.getParameter(2).nameAsString
        if (statements.size < 7) return null
        fun name(expression: Expression?) = (expression as? NameExpr)?.nameAsString
        fun ownCall(expression: Expression?, method: String, arguments: List<String>): Boolean {
            val call = expression as? MethodCallExpr ?: return false
            if (call.nameAsString != method || call.arguments.map { it.toString() } != arguments) return false
            if (call.scope.isPresent && !(call.scope.get().isThisExpr && call.scope.get().asThisExpr().typeName.isEmpty)) return false
            return runCatching { call.resolve().declaringType().let { it.qualifiedName == data.targetQuad || it.qualifiedName == data.textureOwner ||
                it.qualifiedName == PARTICLE || it.allAncestors.any { ancestor -> ancestor.qualifiedName == PARTICLE } } }.getOrDefault(false)
        }
        fun particleField(expression: Expression, field: String): Boolean {
            val named = when (expression) {
                is FieldAccessExpr -> expression.nameAsString == field && expression.scope.isThisExpr && expression.scope.asThisExpr().typeName.isEmpty
                is NameExpr -> expression.nameAsString == field
                else -> false
            }
            if (!named) return false
            val declaration = runCatching { if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve() }.getOrNull() ?: return false
            return declaration.isField && declaration.asField().declaringType().let { it.qualifiedName == PARTICLE || it.qualifiedName == data.targetQuad || it.qualifiedName == data.textureOwner }
        }
        fun unit(expression: Expression): Double? = when (expression) {
            is DoubleLiteralExpr -> expression.value.trimEnd('F', 'f', 'D', 'd').toDoubleOrNull()
            is IntegerLiteralExpr -> expression.value.toDoubleOrNull()
            is UnaryExpr -> if (expression.operator == UnaryExpr.Operator.MINUS) unit(expression.expression)?.let { -it } else null
            else -> null
        }
        // Emission: the last four statements.
        data class Vertex(val corner: Int, val u: String, val v: String)
        val locals = linkedMapOf<String, VariableDeclarator>()
        for (statement in outside + statements) {
            val declaration = (statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
            if (declaration.variables.size == 1) locals[declaration.variables[0].nameAsString] = declaration.variables[0]
        }
        val uvProperties = listOf("getU0", "getU1", "getV0", "getV1")
        fun directGetter(expression: Expression?) = uvProperties.firstOrNull { ownCall(expression, it, emptyList()) }
        fun textureGetter(initializer: Expression?): String? {
            directGetter(initializer)?.let { return it }
            val conditional = initializer as? ConditionalExpr ?: return null
            val enabled = directGetter(conditional.thenExpr) ?: return null
            val disabled = directGetter(conditional.elseExpr) ?: return null
            if (enabled == disabled || enabled.dropLast(1) != disabled.dropLast(1)) return null
            return disabled
        }
        fun getter(expression: Expression): String? {
            val local = locals[name(expression) ?: return null] ?: return null
            return textureGetter(local.initializer.orElse(null))
        }
        val emissions = statements.takeLast(4)
        var cornersName: String? = null
        var lightName: String? = null
        val vertices = emissions.map { statement ->
            val light = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            val color = light.scope.orElse(null) as? MethodCallExpr ?: return null
            val uv = color.scope.orElse(null) as? MethodCallExpr ?: return null
            val vertex = uv.scope.orElse(null) as? MethodCallExpr ?: return null
            if (light.nameAsString != "setLight" || light.arguments.size != 1 || color.nameAsString != "setColor" || color.arguments.size != 4 ||
                uv.nameAsString != "setUv" || uv.arguments.size != 2 || vertex.nameAsString != "addVertex" || vertex.arguments.size != 3 ||
                name(vertex.scope.orElse(null)) != buffer) return null
            if (!listOf("rCol", "gCol", "bCol", "alpha").withIndex().all { (index, field) -> particleField(color.getArgument(index), field) }) return null
            val lightLocal = name(light.getArgument(0)) ?: return null
            if (lightName != null && lightName != lightLocal) return null
            lightName = lightLocal
            val corners = vertex.arguments.mapIndexed { index, argument ->
                var coordinate = argument
                if (repetition != null) {
                    while (true) coordinate = when (coordinate) {
                        is EnclosedExpr -> coordinate.inner
                        is CastExpr -> {
                            if (coordinate.type.asString() !in setOf("float", "double")) return null
                            coordinate.expression
                        }
                        else -> break
                    }
                }
                val component = coordinate as? MethodCallExpr ?: return null
                if (component.nameAsString != listOf("x", "y", "z")[index] || component.arguments.isNotEmpty()) return null
                val access = component.scope.orElse(null) as? ArrayAccessExpr ?: return null
                val array = name(access.name) ?: return null
                if (cornersName != null && cornersName != array) return null
                cornersName = array
                (access.index as? IntegerLiteralExpr)?.asNumber()?.toInt() ?: return null
            }
            if (corners.distinct().size != 1) return null
            val u = getter(uv.getArgument(0)) ?: return null
            val v = getter(uv.getArgument(1)) ?: return null
            if (!u.startsWith("getU") || !v.startsWith("getV")) return null
            Vertex(corners[0], u, v)
        }
        val lightLocal = lightName?.let { locals[it] } ?: return null
        val lightInit = lightLocal.initializer.orElse(null)
        if (!lightLocal.type.isPrimitiveType || lightLocal.type.asString() != "int" || lightInit == null) return null
        val plainLight = ownCall(lightInit, "getLightColor", listOf(partial)) || ownCall(lightInit, "getLightCoords", listOf(partial))
        // Corner array, size, and the transform loop.
        val cornersLocal = cornersName?.let { locals[it] } ?: return null
        val creation = cornersLocal.initializer.orElse(null) as? ArrayCreationExpr ?: return null
        val values = creation.initializer.orElse(null)?.values ?: return null
        if (values.size != 4) return null
        val corners = values.map { value ->
            val created = value as? ObjectCreationExpr ?: return null
            if (runCatching { created.type.resolve().asReferenceType().qualifiedName }.getOrNull() != "org.joml.Vector3f" || created.arguments.size != 3) return null
            val point = created.arguments.map { unit(it) ?: return null }
            if (point[2] != 0.0 || kotlin.math.abs(point[0]) != 1.0 || kotlin.math.abs(point[1]) != 1.0) return null
            point[0].toInt() to point[1].toInt()
        }
        val loop = statements.filterIsInstance<ForStmt>().singleOrNull() ?: return null
        val index = (loop.initialization.singleOrNull() as? VariableDeclarationExpr)?.variables?.singleOrNull() ?: return null
        val increment = loop.update.singleOrNull() as? UnaryExpr ?: return null
        if (index.initializer.orElse(null)?.toString() != "0" || loop.compare.orElse(null)?.toString() != "${index.nameAsString} < 4" ||
            name(increment.expression) != index.nameAsString ||
            increment.operator !in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT)) return null
        val body = (loop.body as? BlockStmt)?.statements ?: return null
        val shifted = repetition != null
        if (body.size != if (shifted) 5 else 4) return null
        val element = ((body[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull() ?: return null
        val selected = element.initializer.orElse(null) as? ArrayAccessExpr ?: return null
        if (name(selected.name) != cornersName || name(selected.index) != index.nameAsString) return null
        fun step(statement: Statement, method: String, arity: Int): List<Expression>? {
            val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            if (call.nameAsString != method || call.arguments.size != arity || name(call.scope.orElse(null)) != element.nameAsString) return null
            return call.arguments
        }
        val shift = if (shifted) step(body[1], "add", 3)?.map { unit(it) ?: return null } ?: return null else null
        if (shift != null && shift != listOf(0.0, 1.0, 0.0)) return null
        val rotation = step(body[body.size - 3], "rotate", 1)?.single() as? NameExpr ?: return null
        val scale = step(body[body.size - 2], "mul", 1)?.single() as? NameExpr ?: return null
        val offset = step(body[body.size - 1], "add", 3)?.map { it as? NameExpr ?: return null } ?: return null
        if (runCatching { rotation.calculateResolvedType().describe() }.getOrNull() != "org.joml.Quaternionf") return null
        if (offset.any { runCatching { it.calculateResolvedType().describe() }.getOrNull() != "float" }) return null
        val sizeLocal = locals[scale.nameAsString] ?: return null
        if (!ownCall(sizeLocal.initializer.orElse(null), "getQuadSize", listOf(partial))) return null
        // The segment: exactly the recognized statements, from the first of them to the end.
        val textureLocals = vertices.flatMap { listOf(it.u, it.v) }.distinct().associateWith { getterName ->
            locals.values.singleOrNull { local -> textureGetter(local.initializer.orElse(null)) == getterName &&
                emissions.any { it.findAll(NameExpr::class.java).any { use -> use.nameAsString == local.nameAsString } } } ?: return null
        }
        val nativeEmission = shift != null || !plainLight || textureLocals.values.any { it.initializer.orElse(null) is ConditionalExpr }
        val rotationLocal = locals[rotation.nameAsString]
        val cornersStatement = cornersLocal.findAncestor(ExpressionStmt::class.java).orElseThrow()
        val rotationStatement = rotationLocal?.findAncestor(ExpressionStmt::class.java)?.orElse(null)
        val keptRotation = rotationStatement != null &&
            statements.indexOfFirst { it === rotationStatement } > statements.indexOfFirst { it === cornersStatement }
        val declarations = (listOf(cornersLocal, sizeLocal, lightLocal) + textureLocals.values +
            listOfNotNull(rotationLocal.takeIf { nativeEmission && keptRotation }))
            .map { it.findAncestor(ExpressionStmt::class.java).orElseThrow() }
            .filter { declaration -> statements.any { it === declaration } }
        val segment = Collections.newSetFromMap(IdentityHashMap<Statement, Boolean>())
        segment += declarations; segment += loop; segment += emissions
        val start = statements.indexOfFirst { it in segment }
        if (start < 0 || statements.subList(start, statements.size).any { it !in segment } || statements.size - start != segment.size) return null
        fun position(statement: Statement) = statements.indexOfFirst { it === statement }
        if (position(cornersLocal.findAncestor(ExpressionStmt::class.java).orElseThrow()) > position(loop) ||
            position(sizeLocal.findAncestor(ExpressionStmt::class.java).orElseThrow()) > position(loop)) return null
        // Segment locals are only read inside the segment; the prelude never touches the buffer
        // or redeclares the transform inputs after the segment starts.
        val prelude = statements.subList(0, start)
        if ((outside + prelude).any { statement -> statement.findAll(NameExpr::class.java).any { it.nameAsString == buffer } }) return null
        if (repetition != null && (repetition.initialization + repetition.update + listOfNotNull(repetition.compare.orElse(null)))
                .any { it.findAll(NameExpr::class.java).any { name -> name.nameAsString == buffer } }) return null
        val inputs = (listOf(rotation) + offset).map { it.nameAsString }.toSet()
        if (statements.subList(start, statements.size).any { statement -> statement.findAll(AssignExpr::class.java).isNotEmpty() ||
                statement.findAll(UnaryExpr::class.java).any { it.operator.name.contains("CREMENT") && name(it.expression) in inputs } }) return null
        // Map the source quad onto the 26.1.2 template.
        val template = listOf(Triple(1 to -1, "getU1", "getV1"), Triple(1 to 1, "getU1", "getV0"), Triple(-1 to 1, "getU0", "getV0"), Triple(-1 to -1, "getU0", "getV1"))
        if (vertices.indices.any { vertices[it].u != template[it].second || vertices[it].v != template[it].third }) return null
        val symmetries = linkedMapOf<String?, (Pair<Int, Int>) -> Pair<Int, Int>>(
            null to { point -> point },
            "new org.joml.Quaternionf(0.0F, 0.0F, 1.0F, 0.0F)" to { point -> -point.first to -point.second },
            "new org.joml.Quaternionf(0.0F, 1.0F, 0.0F, 0.0F)" to { point -> -point.first to point.second },
            "new org.joml.Quaternionf(1.0F, 0.0F, 0.0F, 0.0F)" to { point -> point.first to -point.second })
        val symmetry = symmetries.entries.firstOrNull { (_, map) -> vertices.indices.all { corners[vertices[it].corner] == map(template[it].first) } } ?: return null
        val quaternion = symmetry.key?.let { "new org.joml.Quaternionf(${rotation.nameAsString}).mul($it)" } ?: rotation.nameAsString
        if (nativeEmission) {
            // Keep authored UV and light reads. A local-space shift moves the native quad centre by the rotated offset.
            val center = "modporterQuadCenter"
            val angle = "modporterQuadRotation"
            if (render.findAll(SimpleName::class.java).any { it.identifier in setOf(center, angle) }) return null
            val coordinates = offset.joinToString(", ") { it.nameAsString }
            val uv = uvProperties.joinToString(", ") { textureLocals.getValue(it).nameAsString }
            val origin = if (shift == null) coordinates else "$center.x(), $center.y(), $center.z()"
            val replacement = "$buffer.add(this.getLayer(), $origin, " +
                "$angle.x(), $angle.y(), $angle.z(), $angle.w(), ${scale.nameAsString}, $uv, " +
                "net.minecraft.util.ARGB.colorFromFloat(this.alpha, this.rCol, this.gCol, this.bCol), ${lightLocal.nameAsString});"
            return {
                val snapshotRotation = if (symmetry.key == null) "new org.joml.Quaternionf($quaternion)" else quaternion
                plane.statements.addBefore(StaticJavaParser.parseStatement("org.joml.Quaternionf $angle = $snapshotRotation;"), loop)
                if (shift == null) loop.remove() else loop.replace(StaticJavaParser.parseStatement(
                    "org.joml.Vector3f $center = new org.joml.Vector3f(0.0F, 1.0F, 0.0F)" +
                        ".rotate(${rotation.nameAsString}).mul(${scale.nameAsString}).add($coordinates);"))
                cornersStatement.remove()
                emissions.first().replace(StaticJavaParser.parseStatement(replacement))
                emissions.drop(1).forEach { it.remove() }
            }
        }
        val call = "this.extractRotatedQuad($buffer, $quaternion, ${offset.joinToString(", ") { it.nameAsString }}, $partial);"
        val removed = statements.subList(start, statements.size).toList()
        return {
            val anchor = removed.first()
            anchor.replace(StaticJavaParser.parseStatement(call))
            removed.drop(1).forEach { it.remove() }
        }
    }

    private fun isInside(node: Node, root: Node?): Boolean {
        if (root == null) return false
        var current: Node? = node
        while (current != null) { if (current === root) return true; current = current.parentNode.orElse(null) }
        return false
    }

    private fun camelSnake(name: String) = name.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()

    /**
     * Interpret a legacy `begin(Tesselator, TextureManager)` as the complete GL state of its
     * particle batch. 1.21.1 ParticleEngine set only the particle shader before calling it, so
     * blend, depth test, depth write and the bound atlas must all be set by the body itself.
     */
    private fun customLayer(creation: ObjectCreationExpr): CustomParticleLayer {
        var translucent = data.defaultTranslucent
        var begin: MethodDeclaration? = null
        for (member in creation.anonymousClassBody.orElseThrow()) {
            require(member is MethodDeclaration && !member.isStatic && member.body.isPresent) { "Particle render type member needs a target layer contract: $member" }
            when {
                member.nameAsString == "begin" && member.parameters.size == 2 -> begin = member
                member.nameAsString == "toString" && member.parameters.isEmpty() ->
                    require((member.body.get().statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) is StringLiteralExpr) {
                        "Particle render type name must be a source literal: $member"
                    }
                member.nameAsString == "isTranslucent" && member.parameters.isEmpty() -> {
                    val literal = (member.body.get().statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? BooleanLiteralExpr
                        ?: throw IllegalArgumentException("Particle render type translucency must be a source literal: $member")
                    translucent = literal.value
                }
                else -> throw IllegalArgumentException("Particle render type member needs a target layer contract: ${member.declarationAsString}")
            }
        }
        val method = requireNotNull(begin) { "Particle render type has no source begin state: $creation" }
        require(method.parameters.map { it.type.resolve().describe() } == listOf("com.mojang.blaze3d.vertex.Tesselator", "net.minecraft.client.renderer.texture.TextureManager")) {
            "Particle render type begin does not implement the source contract: ${method.declarationAsString}"
        }
        val statements = method.body.get().statements
        val tesselator = method.getParameter(0).nameAsString
        var depthTest: Boolean? = null; var depthWrite: Boolean? = null; var blend: Boolean? = null; var function: ParticleBlend? = null
        var texture: ParticleTexture? = null
        var activeUnit = 0
        var noAlphaCutoff = false
        for (statement in statements.dropLast(1)) {
            val call = ((statement as? ExpressionStmt)?.expression as? MethodCallExpr)
                ?: throw IllegalArgumentException("Particle render state needs a straight-line source state call: $statement")
            if (isRedundantLightLayerEnable(call)) {
                require(activeUnit == 0) { "Particle render state executes on non-zero active texture unit GL_TEXTURE$activeUnit: $call" }
                continue
            }
            val library = libraryTexture(call)
            if (library != null) {
                require(activeUnit == 0) { "Particle render state executes on non-zero active texture unit GL_TEXTURE$activeUnit: $call" }
                texture = UniformTexture(library); continue
            }
            val resolved = call.resolve()
            require(resolved.isStatic && resolved.declaringType().qualifiedName == data.stateOwner && call.scope.map { it.toString() }.orElse("") in
                setOf(data.stateOwner, data.stateOwner.substringAfterLast('.'))) {
                "Particle render state call is not a bound source state call: $call"
            }
            if (call.nameAsString == "activeTexture" && call.arguments.size == 1) {
                val unitIndex = parseGlTextureUnit(call.getArgument(0))
                    ?: throw IllegalArgumentException("Particle render activeTexture needs a GL_TEXTUREn constant: $call")
                activeUnit = unitIndex
                continue
            }
            require(activeUnit == 0) { "Particle render state executes on non-zero active texture unit GL_TEXTURE$activeUnit: $call" }
            fun literal(index: Int) = (call.getArgument(index) as? BooleanLiteralExpr)?.value
                ?: throw IllegalArgumentException("Particle render state argument must be a source literal: $call")
            fun factor(index: Int, owner: String): String {
                val argument = call.getArgument(index)
                val constant = when (argument) { is FieldAccessExpr -> runCatching { argument.resolve() }.getOrNull(); is NameExpr -> runCatching { argument.resolve() }.getOrNull(); else -> null }
                val factors = data.blendFactors[owner]
                require(constant != null && constant.isEnumConstant && constant.asEnumConstant().type.describe() == owner && factors != null && constant.name in factors.names) {
                    "Particle render blend factor must be a source ${owner.substringAfterLast('.')} constant with a 26.1.2 counterpart: $call"
                }
                return constant.name
            }
            when (call.nameAsString) {
                "depthMask" -> depthWrite = literal(0)
                "enableDepthTest" -> depthTest = true
                "disableDepthTest" -> depthTest = false
                "enableBlend" -> blend = true
                "disableBlend" -> blend = false
                "defaultBlendFunc" -> function = DefaultParticleBlend
                // 1.21.1 RenderSystem#blendFunc(SourceFactor, DestFactor) is glBlendFunc(source, dest): both colour and alpha.
                "blendFunc" -> {
                    require(call.arguments.size == 2 && resolved.getParam(0).type.describe() == "com.mojang.blaze3d.platform.GlStateManager.SourceFactor") {
                        "Particle render blend function needs source factor constants: $call"
                    }
                    function = PlainParticleBlend(factor(0, "com.mojang.blaze3d.platform.GlStateManager.SourceFactor"), factor(1, "com.mojang.blaze3d.platform.GlStateManager.DestFactor"))
                }
                "setShaderTexture" -> {
                    require(call.arguments.size == 2 && call.getArgument(0).toString() == "0") { "Particle render texture unit is not bound: $call" }
                    val argument = call.getArgument(1)
                    val field = when (argument) { is FieldAccessExpr -> argument.resolve(); is NameExpr -> argument.resolve(); else -> null }
                    require(field?.isField == true && field.asField().declaringType().qualifiedName == data.atlasOwner && field.name in data.atlases) {
                        "Particle render texture needs a source-bound target atlas: $call"
                    }
                    texture = AtlasTexture(field!!.name)
                }
                "setShader" -> {
                    val arg = call.arguments.singleOrNull()
                    val reference = arg as? MethodReferenceExpr
                    if (reference != null && reference.identifier == data.particleShader.substringAfterLast('#') &&
                        reference.scope.isTypeExpr && reference.scope.asTypeExpr().type.resolve().describe() == data.particleShader.substringBefore('#')) {
                        noAlphaCutoff = false
                    } else if (arg != null && isVerifiedNoAlphaCutoffParticleShader(arg)) {
                        noAlphaCutoff = true
                    } else {
                        throw IllegalArgumentException("Particle render shader needs a source-bound target pipeline: $call")
                    }
                }
                else -> throw IllegalArgumentException("Particle render state call needs a target pipeline contract: $call")
            }
        }
        require(activeUnit == 0) { "Particle render type leaves active texture unit at GL_TEXTURE$activeUnit: ${method.declarationAsString}" }
        fun constant(expression: Expression): String? {
            val resolved = when (expression) { is FieldAccessExpr -> expression.resolve(); is NameExpr -> expression.resolve(); else -> return null }
            return when {
                resolved.isEnumConstant -> resolved.asEnumConstant().type.describe() + "." + resolved.name
                resolved.isField -> resolved.asField().declaringType().qualifiedName + "." + resolved.name
                else -> null
            }
        }
        val returned = (statements.lastOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr
        require(returned != null && returned.nameAsString == "begin" && returned.scope.map { it.toString() }.orElse("") == tesselator &&
            returned.arguments.map(::constant) == data.vertexBegin) {
            "Particle render type must begin the legacy particle vertex batch: ${method.declarationAsString}"
        }
        // The depth test alone may be inherited: provenInheritedState binds it to the state 1.21.1 ParticleEngine#render set.
        require(depthWrite != null && blend != null && texture != null) {
            "Particle render type inherits legacy GL state from the previous batch: ${method.declarationAsString}"
        }
        require(blend == false || function != null) { "Particle render blend function is inherited from the previous batch: ${method.declarationAsString}" }
        // A disabled GL depth test also suppresses depth writes.
        return CustomParticleLayer(translucent, texture!!, depthTest, depthTest != false && depthWrite!!, blend!!, function, noAlphaCutoff)
    }

    private fun isRedundantLightLayerEnable(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "turnOnLightLayer" || call.arguments.isNotEmpty()) return false
        return runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.client.renderer.LightTexture"
    }

    private fun parseGlTextureUnit(expr: Expression): Int? {
        if (expr is com.github.javaparser.ast.expr.IntegerLiteralExpr) {
            val v = expr.asNumber().toInt()
            return if (v in 33984..34015) v - 33984 else null
        }
        val name = when (expr) {
            is FieldAccessExpr -> expr.nameAsString
            is NameExpr -> expr.nameAsString
            else -> return null
        }
        val m = Regex("^GL_TEXTURE(\\d+)$").matchEntire(name) ?: return null
        val index = m.groupValues[1].toIntOrNull()?.takeIf { it in 0..31 } ?: return null
        val owner = when (expr) {
            is FieldAccessExpr -> runCatching { expr.resolve().asField().declaringType().qualifiedName }.getOrNull()
                ?: expr.scope.toString()
            is NameExpr -> runCatching { expr.resolve().asField().declaringType().qualifiedName }.getOrNull()
            else -> null
        } ?: return null
        return if (owner in setOf("org.lwjgl.opengl.GL13", "org.lwjgl.opengl.GL11", "org.lwjgl.opengl.GL30", "GL13", "GL11", "GL30")) index else null
    }

    private fun isVerifiedNoAlphaCutoffParticleShader(arg: Expression): Boolean {
        val fieldName = when (arg) {
            is NameExpr -> arg.nameAsString
            is FieldAccessExpr -> arg.nameAsString
            else -> return false
        }
        val resolvedField = runCatching {
            when (arg) {
                is NameExpr -> arg.resolve()
                is FieldAccessExpr -> arg.resolve()
                else -> null
            }
        }.getOrNull()?.takeIf { it.isField }?.asField() ?: return false
        val ownerFqn = resolvedField.declaringType().qualifiedName
        val declOwner = projectUnits.asSequence()
            .flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java).asSequence() }
            .firstOrNull { it.fullyQualifiedName.orElse(null) == ownerFqn } ?: return false
        val fieldDecl = declOwner.fields.firstOrNull { f -> f.isStatic && f.variables.any { it.nameAsString == fieldName } } ?: return false
        val variable = fieldDecl.variables.singleOrNull { it.nameAsString == fieldName } ?: return false
        val initRef = variable.initializer.orElse(null) as? MethodReferenceExpr ?: return false
        if (initRef.identifier != data.particleShader.substringAfterLast('#') || !initRef.scope.isTypeExpr ||
            runCatching { initRef.scope.asTypeExpr().type.resolve().describe() }.getOrNull() != data.particleShader.substringBefore('#')) return false
        val assignments = projectUnits.flatMap { it.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java) }.filter { assign ->
            val target = assign.target
            val tName = when (target) {
                is NameExpr -> target.nameAsString
                is FieldAccessExpr -> target.nameAsString
                else -> return@filter false
            }
            if (tName != fieldName) return@filter false
            val targetOwner = runCatching {
                when (target) {
                    is NameExpr -> target.resolve().asField().declaringType().qualifiedName
                    is FieldAccessExpr -> target.resolve().asField().declaringType().qualifiedName
                    else -> null
                }
            }.getOrNull()
            targetOwner == ownerFqn || (targetOwner == null && target.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === declOwner)
        }
        if (assignments.isEmpty()) return false
        for (assign in assignments) {
            val rhsLambda = assign.value as? LambdaExpr ?: return false
            val returnedVar = (rhsLambda.expressionBody.orElse(null) as? NameExpr)?.nameAsString ?: return false
            val outerLambda = assign.findAncestor(LambdaExpr::class.java).orElse(null)?.takeIf { it !== rhsLambda } ?: return false
            if (outerLambda.parameters.singleOrNull()?.nameAsString != returnedVar) return false
            val regCall = outerLambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
            if (regCall.nameAsString != "registerShader" || regCall.arguments.size != 2 || regCall.getArgument(1) !== outerLambda) return false
            val regOwner = runCatching { regCall.resolve().declaringType().qualifiedName }.getOrNull()
            if (regOwner != "net.neoforged.neoforge.client.event.RegisterShadersEvent") return false
            val shaderArg = regCall.getArgument(0)
            val creation = when (shaderArg) {
                is ObjectCreationExpr -> shaderArg
                is NameExpr -> {
                    val enclosing = regCall.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
                    enclosing.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == shaderArg.nameAsString }
                        ?.initializer?.orElse(null) as? ObjectCreationExpr ?: return false
                }
                else -> return false
            }
            if (creation.arguments.size != 3 ||
                runCatching { creation.type.resolve().erasure().describe() }.getOrNull() != "net.minecraft.client.renderer.ShaderInstance") return false
            val idPair = extractShaderId(creation.getArgument(1)) ?: return false
            if (!verifyNoAlphaCutoffShaderFiles(idPair.first, idPair.second)) return false
        }
        return true
    }

    private fun extractShaderId(expr: Expression): Pair<String, String>? {
        return when (expr) {
            is ObjectCreationExpr -> when (expr.arguments.size) {
                2 -> {
                    val ns = (expr.getArgument(0) as? StringLiteralExpr)?.asString() ?: return null
                    val path = (expr.getArgument(1) as? StringLiteralExpr)?.asString() ?: return null
                    ns to path
                }
                1 -> {
                    val raw = (expr.getArgument(0) as? StringLiteralExpr)?.asString() ?: return null
                    if (':' in raw) raw.substringBefore(':') to raw.substringAfter(':') else "minecraft" to raw
                }
                else -> null
            }
            is MethodCallExpr -> when {
                expr.arguments.size == 2 && expr.nameAsString in setOf("fromNamespaceAndPath", "tryBuild") -> {
                    val ns = (expr.getArgument(0) as? StringLiteralExpr)?.asString() ?: return null
                    val path = (expr.getArgument(1) as? StringLiteralExpr)?.asString() ?: return null
                    ns to path
                }
                expr.arguments.size == 1 && expr.nameAsString in setOf("parse", "tryParse") -> {
                    val raw = (expr.getArgument(0) as? StringLiteralExpr)?.asString() ?: return null
                    if (':' in raw) raw.substringBefore(':') to raw.substringAfter(':') else "minecraft" to raw
                }
                expr.arguments.size == 1 && expr.getArgument(0) is StringLiteralExpr -> {
                    val retType = runCatching { expr.calculateResolvedType().erasure().describe() }.getOrNull()
                    if (retType == "net.minecraft.resources.ResourceLocation") {
                        modId to (expr.getArgument(0) as StringLiteralExpr).asString()
                    } else null
                }
                else -> null
            }
            else -> null
        }
    }

    private fun verifyNoAlphaCutoffShaderFiles(ns: String, path: String): Boolean {
        val jsonPath = project.resolve("src/main/resources/assets/$ns/shaders/core/$path.json")
        if (!java.nio.file.Files.isRegularFile(jsonPath)) return false
        val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(java.nio.file.Files.readString(jsonPath)) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return false
        val vertex = (root["vertex"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return false
        if (vertex != "particle" && vertex != "minecraft:particle") return false
        val fragment = (root["fragment"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return false
        val fragNs = if (':' in fragment) fragment.substringBefore(':') else "minecraft"
        val fragPath = if (':' in fragment) fragment.substringAfter(':') else fragment
        val fshPath = project.resolve("src/main/resources/assets/$fragNs/shaders/core/$fragPath.fsh")
        if (!java.nio.file.Files.isRegularFile(fshPath)) return false
        val raw = java.nio.file.Files.readString(fshPath)
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), " ")
            .replace(Regex("//[^\\r\\n]*"), " ")
        if (raw.contains("discard")) return false
        if (!Regex("#moj_import\\s*<(?:minecraft:)?fog\\.glsl>").containsMatchIn(raw)) return false
        val uniforms = Regex("uniform\\s+\\w+\\s+(\\w+)\\s*;").findAll(raw).map { it.groupValues[1] }.toSet()
        if (!uniforms.all { it in setOf("Sampler0", "ColorModulator", "FogStart", "FogEnd", "FogColor") }) return false
        val mainBody = Regex("void\\s+main\\s*\\(\\s*\\)\\s*\\{([\\s\\S]*)\\}").find(raw)?.groupValues?.get(1)?.trim() ?: return false
        val stmts = mainBody.split(';').map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }
        if (stmts.size != 2) return false
        val colorMatch = Regex("^vec4\\s+(\\w+)\\s*=\\s*texture\\s*\\(\\s*Sampler0\\s*,\\s*texCoord0\\s*\\)\\s*\\*\\s*vertexColor\\s*\\*\\s*ColorModulator$").matchEntire(stmts[0])
            ?: return false
        val colorVar = colorMatch.groupValues[1]
        val fogRegex = Regex("^fragColor\\s*=\\s*linear_fog\\s*\\(\\s*${Regex.escape(colorVar)}\\s*,\\s*vertexDistance\\s*,\\s*FogStart\\s*,\\s*FogEnd\\s*,\\s*FogColor\\s*\\)$")
        return fogRegex.matches(stmts[1])
    }

    /**
     * A `<library enum>.<CONSTANT>.<method>()` statement of a contract in particle-contracts.json: the library module must be on
     * the project's resolved 1.21.1 classpath at the contract's exact version, with the owner class and the texture resource of
     * the contract's sha256 values. Any other library call is not a texture binding (null).
     */
    private fun libraryTexture(call: MethodCallExpr): LibraryTexture? {
        if (call.arguments.isNotEmpty()) return null
        val scope = call.scope.orElse(null) ?: return null
        val constant = when (scope) { is FieldAccessExpr -> runCatching { scope.resolve() }.getOrNull(); is NameExpr -> runCatching { scope.resolve() }.getOrNull(); else -> null }
        if (constant == null || !constant.isEnumConstant) return null
        val owner = constant.asEnumConstant().type.describe()
        val contract = data.libraryTextures.singleOrNull { it.owner == owner && it.constant == constant.name && it.method == call.nameAsString } ?: return null
        require(runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == owner) { "Particle render texture call does not resolve to ${contract.owner}#${contract.method}: $call" }
        val (group, name) = contract.module.split(':')
        val resolved = modules().filter { it.group == group && it.module == name }.map { it.version to it.file }.distinct()
        require(resolved.isNotEmpty()) { "Particle render texture ${owner.substringAfterLast('.')}.${contract.constant} needs ${contract.module} on the resolved 1.21.1 classpath: $call" }
        for ((version, file) in resolved) {
            require(version == contract.sourceVersion) { "Particle render texture ${owner.substringAfterLast('.')}.${contract.constant} was derived from ${contract.module}:${contract.sourceVersion}; the project resolves $version" }
            ZipFile(file.toFile()).use { jar ->
                fun bytes(entry: String) = jar.getEntry(entry)?.let { jar.getInputStream(it).use { input -> input.readBytes() } }
                val type = bytes(owner.replace('.', '/') + ".class")
                require(type != null && sha256(type) == contract.classSha256) {
                    "Particle render texture ${owner.substringAfterLast('.')}.${contract.constant} was derived from class sha256 ${contract.classSha256.take(16)}; ${file.fileName} " +
                        (if (type == null) "lacks the class" else "holds sha256 ${sha256(type).take(16)}")
                }
                val image = bytes(contract.resource)
                require(image != null && sha256(image) == contract.resourceSha256) {
                    "Particle render texture ${contract.resource} was derived from sha256 ${contract.resourceSha256.take(16)}; ${file.fileName} " +
                        (if (image == null) "lacks it" else "holds sha256 ${sha256(image).take(16)}")
                }
            }
        }
        return contract
    }

    /**
     * Classes of the project's resolved 1.21.1 classpath implementing ParticleRenderType, other than the vanilla types
     * (1.21.1 ParticleRenderType's anonymous constants). Each could run its begin before a project batch in the same pass.
     */
    private fun classpathRenderTypes(): List<String> = classpathRenderTypesCache ?: scanClasspathRenderTypes().also { classpathRenderTypesCache = it }

    private fun isUnreassignedStaticField(units: List<CompilationUnit>, key: String, fieldName: String): Boolean {
        for (unit in units) {
            for (assign in unit.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java)) {
                val target = assign.target
                val targetName = when (target) {
                    is NameExpr -> target.nameAsString
                    is FieldAccessExpr -> target.nameAsString
                    else -> continue
                }
                if (targetName != fieldName) continue
                val resolved = runCatching {
                    when (target) {
                        is NameExpr -> target.resolve()
                        is FieldAccessExpr -> target.resolve()
                        else -> null
                    }
                }.getOrNull() ?: return false
                if (resolved.isField && resolved.asField().declaringType().qualifiedName + "#" + resolved.name == key) {
                    return false
                }
            }
        }
        return true
    }

    private fun requiredDependencyModIds(): Set<String>? {
        val toml = listOf(
            project.resolve("src/main/resources/META-INF/neoforge.mods.toml"),
            project.resolve("src/main/templates/META-INF/neoforge.mods.toml")
        ).firstOrNull { java.nio.file.Files.isRegularFile(it) } ?: return null
        val text = runCatching { java.nio.file.Files.readString(toml).replace("\r\n", "\n") }.getOrNull() ?: return null
        val required = linkedSetOf<String>()
        val depHeader = Regex("""(?m)^\s*\[\[dependencies\.[^]\r\n]+]]\s*(#.*)?$""")
        for (match in depHeader.findAll(text)) {
            val rest = text.substring(match.range.last + 1)
            val block = rest.substring(0, Regex("""(?m)^\s*\[""").find(rest)?.range?.first ?: rest.length)
            val depModId = Regex("""(?m)^\s*modId\s*=\s*"([^"]*)"""").find(block)?.groupValues?.get(1) ?: return null
            if (depModId.contains("\${")) return null
            if (depModId in setOf("minecraft", "neoforge", "javafml")) continue
            val type = Regex("""(?m)^\s*type\s*=\s*"([^"]*)"""").find(block)?.groupValues?.get(1)
            val mandatory = Regex("""(?m)^\s*mandatory\s*=\s*(true|false)""").find(block)?.groupValues?.get(1)
            val isRequired = when {
                type != null -> type.equals("required", ignoreCase = true)
                mandatory != null -> mandatory.equals("true", ignoreCase = true)
                else -> true
            }
            if (isRequired) required += depModId
        }
        return required
    }

    private fun jarDeclaredModIds(jar: ZipFile): Set<String>? {
        val entry = jar.getEntry("META-INF/neoforge.mods.toml") ?: jar.getEntry("META-INF/mods.toml") ?: return null
        val text = runCatching { jar.getInputStream(entry).bufferedReader().use { it.readText() }.replace("\r\n", "\n") }.getOrNull() ?: return null
        val modHeader = Regex("""(?m)^\s*\[\[mods]]\s*(#.*)?$""")
        val ids = linkedSetOf<String>()
        for (match in modHeader.findAll(text)) {
            val rest = text.substring(match.range.last + 1)
            val block = rest.substring(0, Regex("""(?m)^\s*\[""").find(rest)?.range?.first ?: rest.length)
            val id = Regex("""(?m)^\s*modId\s*=\s*"([^"]*)"""").find(block)?.groupValues?.get(1) ?: return null
            if (id.isEmpty() || id.contains("\${")) return null
            ids += id
        }
        return ids.takeIf { it.isNotEmpty() }
    }

    private fun scanClasspathRenderTypes(): List<String> {
        val needle = "net/minecraft/client/particle/ParticleRenderType".toByteArray()
        val requiredMods = requiredDependencyModIds()
        fun contains(bytes: ByteArray): Boolean {
            outer@ for (start in 0..bytes.size - needle.size) {
                for (i in needle.indices) if (bytes[start + i] != needle[i]) continue@outer
                return true
            }
            return false
        }
        return modules().map { it.file }.distinct().flatMap { file ->
            ZipFile(file.toFile()).use { jar ->
                // Optional/dev-only mod JARs not declared as required in neoforge.mods.toml do not load in the base runtime.
                if (requiredMods != null) {
                    val jarMods = jarDeclaredModIds(jar)
                    if (jarMods != null && jarMods.none { it in requiredMods || it == modId }) {
                        return@use emptyList()
                    }
                }
                jar.entries().asSequence().filter { it.name.endsWith(".class") && !it.name.startsWith("net/minecraft/client/particle/ParticleRenderType") }
                    .mapNotNull { entry ->
                        val bytes = jar.getInputStream(entry).use { it.readBytes() }
                        if (!contains(bytes)) return@mapNotNull null
                        // A class file naming the type that cannot be read counts as a possible implementer.
                        val supertypes = runCatching { Neo2612OptionalIntegrations.supertypes(bytes) }.getOrNull()
                            ?: return@mapNotNull "${file.fileName}!${entry.name} (unreadable class file)"
                        if (data.renderOwner in supertypes) "${file.fileName}!${entry.name}" else null
                    }.toList()
            }
        }
    }

    /**
     * The inherited GL state of project particle batches, from the 1.21.1 particle pass (NeoForge 21.1.230 sources):
     *
     * - LevelRenderer#renderLevel draws translucent particle types (ParticleRenderType#isTranslucent, the default) right after
     *   renderSectionLayer(RenderType.tripwire()) (LevelRenderer.java:1179-1184 Fabulous, 1200-1202 otherwise). That call ends
     *   with tripwire's clearRenderState (:1338), after its stage event (:1337); tripwire keeps the builder's default
     *   LEQUAL_DEPTH_TEST, whose clear runs RenderSystem.disableDepthTest() and depthFunc(515) (RenderStateShard.java:428-438).
     *   Between it and the particle pass only particlesTarget.clear/copyDepthFrom and PARTICLES_TARGET's framebuffer bind run.
     * - ParticleEngine#render (ParticleEngine.java:455-490) then calls RenderSystem.enableDepthTest() and, per type with live
     *   particles, setShader(particle), the type's begin and BufferUploader.drawWithShader: no depth function.
     * - Types iterate vanilla first (TERRAIN_SHEET, PARTICLE_SHEET_*, CUSTOM: their begins set only blend, blend function, depth
     *   mask, shader and texture), then the other custom types by identity hash (ClientHooks.java:878-891).
     *
     * A batch without its own depth test therefore drew with the depth test enabled and GL_LEQUAL (26.1.2
     * CompareOp.LESS_THAN_OR_EQUAL, GlConst.java:148) when no other custom type of the project or its resolved classpath can run
     * before it with a different depth test, and only for translucent types. RenderSystem#blendFunc(src, dst) is
     * GlStateManager#_blendFunc, which skips glBlendFunc when the cached colour factors already equal (src, dst), keeping the
     * previous alpha factors: the vanilla begins and tripwire's clear leave (SRC_ALPHA, ONE_MINUS_SRC_ALPHA) cached
     * (defaultBlendFunc), so a different pair sets all four factors under the same condition on other custom types.
     * For a translucent sprite-quad layer calling blendFunc(SRC_ALPHA, ONE_MINUS_SRC_ALPHA), when no other custom type of the
     * project or required classpath changes the cached blend factors, that call is a proven no-op preserving defaultBlendFunc().
     */
    private fun provenInheritedState(layers: Map<String, CustomParticleLayer>, quadKeys: Set<String>): Set<String> {
        val provenDefaultBlends = linkedSetOf<String>()
        for ((key, layer) in layers) {
            if (layer.depthTest == null) {
                require(layer.translucent) { "Particle render type inherits the depth test outside the translucent particle pass, which has no proven depth state: $key" }
                layers.entries.firstOrNull { it.value.depthTest == false }?.let { other ->
                    throw IllegalArgumentException("Particle render type $key inherits the depth test, which ${other.key} disables in a batch that may precede it")
                }
            }
            val plain = layer.function as? PlainParticleBlend
            val isDefaultPair = layer.blend && plain != null && plain.source == "SRC_ALPHA" && plain.dest == "ONE_MINUS_SRC_ALPHA"
            if (isDefaultPair) {
                val otherChangesBlend = layers.entries.any { (otherKey, other) ->
                    otherKey != key && other.blend && other.function is PlainParticleBlend &&
                        (other.function.source != "SRC_ALPHA" || other.function.dest != "ONE_MINUS_SRC_ALPHA")
                }
                require(key in quadKeys && layer.translucent && !otherChangesBlend) {
                    "Particle render blend function $key keeps the cached alpha factors of the previous batch: RenderSystem.blendFunc(SRC_ALPHA, ONE_MINUS_SRC_ALPHA)"
                }
                provenDefaultBlends += key
            }
            if (layer.depthTest == null || (layer.blend && plain != null)) classpathRenderTypes().firstOrNull()?.let { other ->
                throw IllegalArgumentException("Particle render type $key inherits GL state that the classpath render type $other may change before it")
            }
        }
        return provenDefaultBlends
    }

    /** The 26.1.2 blend function of a blended layer: 1.21.1 glBlendFunc(src, dst) sets the same pair for colour and alpha. */
    private fun blendFunction(layer: CustomParticleLayer): String? {
        if (!layer.blend) return null
        return when (val blend = layer.function) {
            is PlainParticleBlend -> if (blend.source == "ONE" && blend.dest == "ONE") "com.mojang.blaze3d.pipeline.BlendFunction.ADDITIVE"
                else "new com.mojang.blaze3d.pipeline.BlendFunction(${data.blendFactors.getValue("com.mojang.blaze3d.platform.GlStateManager.SourceFactor").target}.${blend.source}, " +
                    "${data.blendFactors.getValue("com.mojang.blaze3d.platform.GlStateManager.DestFactor").target}.${blend.dest})"
            else -> "com.mojang.blaze3d.pipeline.BlendFunction.TRANSLUCENT"
        }
    }

    private fun blendExpression(layer: CustomParticleLayer): String =
        blendFunction(layer)?.let { "new com.mojang.blaze3d.pipeline.ColorTargetState($it)" } ?: "com.mojang.blaze3d.pipeline.ColorTargetState.DEFAULT"

    private fun pipelineExpression(layer: CustomParticleLayer, location: String): String {
        val depth = "new com.mojang.blaze3d.pipeline.DepthStencilState(com.mojang.blaze3d.platform.CompareOp.${if (layer.depthTest != false) "LESS_THAN_OR_EQUAL" else "ALWAYS_PASS"}, ${layer.depthWrite})"
        val fragment = if (layer.noAlphaCutoff) {
            emitsNoAlphaCutoffShader = true
            ".withFragmentShader(net.minecraft.resources.Identifier.fromNamespaceAndPath(\"$modId\", \"core/modporter_particle_no_alpha_cutoff\"))"
        } else ""
        return "com.mojang.blaze3d.pipeline.RenderPipeline.builder(net.minecraft.client.renderer.RenderPipelines.PARTICLE_SNIPPET)" +
            ".withLocation(net.minecraft.resources.Identifier.fromNamespaceAndPath(\"$modId\", \"pipeline/particle/$location\"))" +
            fragment +
            ".withColorTargetState(${blendExpression(layer)}).withDepthStencilState($depth).build()"
    }

    private fun layerExpression(layer: CustomParticleLayer, location: String): String =
        "new ${data.targetQuad}.Layer(${layer.translucent}, ${data.atlasOwner}.${(layer.texture as AtlasTexture).field}, ${pipelineExpression(layer, location)})"

    private fun textureExpression(texture: ParticleTexture): String = when (texture) {
        is AtlasTexture -> "resource(${data.atlasOwner}.${texture.field})"
        is UniformTexture -> "uniform(\"$modId:${texture.contract.resource.substringAfterLast('/').substringBefore('.')}\", ${texture.contract.width}, " +
            "${texture.contract.height}, 0x${texture.contract.argb})"
    }

    private fun groupsSource(): String {
        val customFieldDecl = if (!usesCustomGroup) "" else
            "\n    /** 1.21.1 ParticleRenderType.CUSTOM: direct custom-geometry particle pass without shared quad buffer. */\n" +
                "    public static final ParticleRenderType CUSTOM = new ParticleRenderType(\"$modId:custom\");\n"
        val allTypeNames = groups.map { it.field } + if (usesCustomGroup) listOf("CUSTOM") else emptyList()
        val fields = groups.joinToString("") { group ->
            val texture = when (val bound = group.layer.texture) {
                is AtlasTexture -> "${data.atlasOwner.substringAfterLast('.')}.${bound.field}"
                is UniformTexture -> "${bound.contract.owner.substringAfterLast('.')}.${bound.contract.constant} (${bound.contract.module}:${bound.contract.sourceVersion}): " +
                    "every texel 0x${bound.contract.argb}"
            }
            "\n    /** 1.21.1 ${group.source}: texture $texture. */\n" +
                "    public static final ParticleRenderType ${group.field} = new ParticleRenderType(\"$modId:${group.location}\");\n" +
                "    private static final Spec ${group.field}_SPEC = new Spec(${pipelineExpression(group.layer, group.location)},\n" +
                "        ${group.layer.translucent}, ${textureExpression(group.layer.texture)});\n"
        } + customFieldDecl + "\n    /** The groups in registration order, which the level renders them in after the vanilla groups. */\n" +
            "    public static final List<ParticleRenderType> TYPES = List.of(${allTypeNames.joinToString(", ")});\n"
        val registrations = groups.joinToString("") { group ->
            "        event.register(${group.field}, engine -> new Group(engine, ${group.field}, ${group.field}_SPEC));\n"
        } + if (usesCustomGroup) "        event.register(CUSTOM, engine -> new CustomGroup(engine, CUSTOM));\n" else ""
        return requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyParticleGroups.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg).replace("@MODID@", modId)
            .replace(Regex("@GROUPS@\\r?\\n"), fields).replace(Regex("@REGISTRATIONS@\\r?\\n"), registrations)
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun generated(): Map<Path, String> {
        val hasGroups = groups.isNotEmpty() || usesCustomGroup
        val templates = (if (used) listOf("LegacyTextureSheetParticle") else emptyList()) + (if (providers) listOf("LegacyParticleProvider") else emptyList()) +
            (if (hasGroups) listOf("LegacyParticle") else emptyList())
        val files = templates.associate { name ->
            val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
                .replace(Regex("@SPRITE_ATLAS_LAYER@\\r?\\n"), spriteLayers.joinToString("") { spriteLayerMethod(it) })
            project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to source
        }
        val base = if (!hasGroups) files else files + (project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyParticleGroups.java") to groupsSource())
        return if (!emitsNoAlphaCutoffShader) base else base + (
            project.resolve("src/main/resources/assets/$modId/shaders/core/modporter_particle_no_alpha_cutoff.fsh") to NO_ALPHA_CUTOFF_PARTICLE_FSH
        )
    }

    fun notes(): List<ReportNote> = groups.map { group ->
        val texture = when (val bound = group.layer.texture) {
            is AtlasTexture -> "${data.atlasOwner.substringAfterLast('.')}.${bound.field}"
            is UniformTexture -> "a generated ${bound.contract.width}x${bound.contract.height} texture of 0x${bound.contract.argb} texels, the content of " +
                "${bound.contract.module}:${bound.contract.sourceVersion} ${bound.contract.resource} (sha256 ${bound.contract.resourceSha256.take(16)}) that " +
                "${bound.contract.owner.substringAfterLast('.')}.${bound.contract.constant}.${bound.contract.method}() bound"
        }
        ReportNote("Particle extraction", "`${group.source}` particles with their own geometry draw their 1.21.1 render() vertices through the generated " +
            "particle group `${group.field}` (${if (group.layer.translucent) "translucent" else "solid"} particle pass) with blend " +
            "${blendFunction(group.layer)?.replace("com.mojang.blaze3d.pipeline.", "")?.replace("com.mojang.blaze3d.platform.", "") ?: "disabled"}, " +
            "depth write ${group.layer.depthWrite}, depth test " +
            "${if (group.layer.depthTest != false) "LESS_THAN_OR_EQUAL" else "ALWAYS_PASS"}" +
            (if (group.inheritedDepthTest) " (inherited in 1.21.1: ParticleEngine#render enabled the depth test after tripwire's LEQUAL clear set GL_LEQUAL, " +
                "and no other custom render type of the project or its resolved classpath could change it before this batch)" else "") +
            ", texture $texture. Platform-wide (vanilla 26.1.2 particles too): the " +
            "frustum 26.1.2 hands particle extraction is the cull frustum offset by -3 (1.21.1: the level culling frustum); the culling test is still " +
            "1.21.1 frustum.isVisible(getRenderBoundingBox(partialTick)); fog and lightmap sampling follow the 26.1.2 particle shader.")
    } + sceneNotes
}
