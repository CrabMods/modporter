package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.AnnotationDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.stmt.LocalRecordDeclarationStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.types.ResolvedReferenceType
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl

/**
 * Replace the supported client-only method contracts with explicit side dispatch on the target loader.
 *
 * 1.21.1 (NeoForge 21.1.230, FML loader 4.0.42): RuntimeDistCleaner (net/neoforged/fml/common/asm/RuntimeDistCleaner,
 * loader 4.0.38 sources :51-141) removes every method annotated `@OnlyIn` for another dist, and the synthetic lambda
 * methods inside it, from the class bytes as the class loads on that dist; a class annotated for another dist fails to
 * load. On the dedicated server a client-only method therefore does not exist: a call resolves the next inherited
 * implementation, or fails with NoSuchMethodError at link time. 26.1.2 (NeoForge 26.1.2.126, FML 11): the annotation
 * stays but "the runtime member-stripping behaviour of this annotation is no longer present"
 * (net/neoforged/neoforge/common/OnlyInWarningsHandler.java:39); every member exists on both dists.
 */
internal object Neo2612ClientBoundaries {
    private const val CLIENT_HOLDER = "ModporterClientOnly"
    private const val POSE_STACK = "com.mojang.blaze3d.vertex.PoseStack"
    private const val PARTICLE_EVENT = "net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent"
    private const val SPRITE_PROVIDER = "net.minecraft.client.particle.ParticleEngine.SpriteParticleRegistration"
    private const val PARTIAL_MODEL = "dev.engine_room.flywheel.lib.model.baked.PartialModel"
    private const val AFFINE = "dev.engine_room.flywheel.lib.transform.Affine"

    /**
     * Packages with no class on the 26.1.2 dedicated server: the client jar's classes minus server-26.1.2.jar's (both
     * Mojang 26.1.2 downloads: 3331 client-only classes, all under the first four prefixes), and LWJGL, which the server
     * bundle's META-INF/libraries.list does not ship.
     */
    private val SERVER_ABSENT = listOf("net.minecraft.client.", "com.mojang.blaze3d.", "com.mojang.realmsclient.", "net.minecraft.realms.", "org.lwjgl.")

    /** Class queries that read a class literal's name without enumerating its methods. */
    private val NAME_QUERIES = setOf("getName", "getSimpleName", "getCanonicalName", "getTypeName", "getPackageName")

    private fun hasClientOnlyIn(m: MethodDeclaration): Boolean = m.annotations.any { ann ->
        ann.name.identifier == "OnlyIn" &&
            runCatching { ann.resolve().qualifiedName }.getOrNull() == "net.neoforged.api.distmarker.OnlyIn" &&
            annotationMarksClient(ann)
    }

    internal class ReflectionSites(internal val units: Collection<CompilationUnit>) {
        internal val projectTypes: Map<String, ClassOrInterfaceDeclaration> by lazy {
            units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
                .mapNotNull { decl -> decl.fullyQualifiedName.orElse(null)?.let { it to decl } }.toMap()
        }
        internal val clientOnlyInterfaces: Set<String> by lazy {
            projectTypes.entries.filter { (_, decl) ->
                decl.isInterface && decl.methods.any { m -> !m.isStatic && hasClientOnlyIn(m) }
            }.map { it.key }.toSet()
        }
        private val sites by lazy {
            units.map { unit ->
                val literals = unit.findAll(ClassExpr::class.java).groupBy {
                    (it.type as? ClassOrInterfaceType)?.nameAsString
                }
                val registrations = unit.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString == "register" && it.arguments.size == 1 && it.arguments[0] !is ClassExpr
                }
                literals to registrations
            }
        }
        private val names = java.util.IdentityHashMap<ClassExpr, String?>()
        private val busCalls = java.util.IdentityHashMap<MethodCallExpr, Boolean>()
        private val types = java.util.IdentityHashMap<MethodCallExpr, ResolvedType?>()
        private val exposures = java.util.IdentityHashMap<TypeDeclaration<*>, String?>()

        private fun mayBeEventBus(call: MethodCallExpr): Boolean = busCalls.getOrPut(call) {
            val scope = call.scope.orElse(null) ?: return@getOrPut false
            val resolved = runCatching { scope.calculateResolvedType() }.getOrNull() ?: return@getOrPut true
            resolved.isReferenceType && resolved.asReferenceType().let { ref ->
                ref.qualifiedName == "net.neoforged.bus.api.IEventBus" ||
                    runCatching { ref.allAncestors.any { it.qualifiedName == "net.neoforged.bus.api.IEventBus" } }.getOrDefault(true)
            }
        }

        fun exposure(declaring: TypeDeclaration<*>): String? {
            if (!exposures.containsKey(declaring)) exposures[declaring] = findExposure(declaring)
            return exposures[declaring]
        }

        /**
         * Client-only members in the source were stripped before reflection. Check the same per-unit order of
         * class literals and registration calls without traversing and resolving the project again for every owner.
         */
        private fun findExposure(declaring: TypeDeclaration<*>): String? {
            declaring.annotations.firstOrNull { it.name.identifier == "EventBusSubscriber" && !clientOnlySubscriber(it) }
                ?.let { return it.toString() }
            val resolved = declaring.resolve()
            val self = ReferenceTypeImpl(resolved)
            for ((literals, calls) in sites) {
                for (literal in literals[declaring.nameAsString].orEmpty()) {
                    if (!names.containsKey(literal)) {
                        names[literal] = runCatching { literal.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                    }
                    val named = names[literal]
                    if (named != null && named != resolved.qualifiedName) continue
                    val parent = literal.parentNode.orElse(null) as? MethodCallExpr
                    val nameOnly = parent != null && (parent.scope.orElse(null) === literal && parent.nameAsString in NAME_QUERIES ||
                        parent.nameAsString == "getLogger" && parent.arguments.any { it === literal })
                    if (!nameOnly) return "${parent ?: literal}"
                }
                for (call in calls) {
                    if (!mayBeEventBus(call)) continue
                    if (!types.containsKey(call)) types[call] = runCatching { call.arguments[0].calculateResolvedType() }.getOrNull()
                    val type = types[call]
                    if (type == null || type.isReferenceType && runCatching { self.isAssignableBy(type) }.getOrDefault(true)) return "$call"
                }
            }
            return null
        }
    }

    @JvmOverloads
    fun plan(unit: CompilationUnit, changingTypes: Set<String> = emptySet(), projectUnits: Collection<CompilationUnit> = emptyList(),
             project: java.nio.file.Path? = null, reflection: ReflectionSites = ReflectionSites(projectUnits.ifEmpty { listOf(unit) }),
             layeredClientParameters: (MethodDeclaration) -> Map<Int, String> = { emptyMap() },
             layeredClaims: Set<com.github.javaparser.ast.Node> = emptySet(),
             nativeClientMethod: MethodDeclaration? = null,
             typeRenames: Map<String, String> = emptyMap()): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val copycatAppearance = Neo2612CopycatAppearance.plan(unit, project)
        actions += copycatAppearance
        actions += trackOverlayCall(unit)
        var replacesSpriteProvider = false
        val units = projectUnits.ifEmpty { listOf(unit) }
        val handledMethods = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodDeclaration, Boolean>())
        for (annotation in unit.findAll(AnnotationExpr::class.java).filter { it.name.identifier == "OnlyIn" }) {
            if (nativeClientMethod != null && annotation.parentNode.orElse(null) === nativeClientMethod) continue
            if (annotation.resolve().qualifiedName != "net.neoforged.api.distmarker.OnlyIn") continue
            require(annotationMarksClient(annotation)) {
                "OnlyIn side needs an explicit target dispatch contract: $annotation"
            }
            fun linksClientSdkRef(type: ResolvedReferenceTypeDeclaration) =
                type.qualifiedName.startsWith("net.minecraft.client.") && type.qualifiedName !in changingTypes ||
                    type.allAncestors.any { it.qualifiedName.startsWith("net.minecraft.client.") && it.qualifiedName !in changingTypes }
            fun linksClientSdk(type: TypeDeclaration<*>) = linksClientSdkRef(type.resolve())
            fun isClientOnlyAnnotated(node: com.github.javaparser.ast.nodeTypes.NodeWithAnnotations<*>) = node.annotations.any { candidate ->
                candidate !== annotation && candidate.name.identifier == "OnlyIn" &&
                    runCatching { candidate.resolve().qualifiedName }.getOrNull() == "net.neoforged.api.distmarker.OnlyIn" &&
                    annotationMarksClient(candidate)
            }
            fun hasClientEnclosingScope(start: Node?): Boolean = generateSequence(start?.parentNode?.orElse(null)) { it.parentNode.orElse(null) }.any { ancestor ->
                when (ancestor) {
                    is MethodDeclaration -> isClientOnlyAnnotated(ancestor)
                    is TypeDeclaration<*> -> isClientOnlyAnnotated(ancestor) || linksClientSdk(ancestor)
                    is ObjectCreationExpr -> ancestor.anonymousClassBody.isPresent &&
                        runCatching { ancestor.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()?.let(::linksClientSdkRef) == true
                    else -> false
                }
            }
            val annotated = annotation.parentNode.orElse(null)
            // Overrides of a client-erased project interface method must still erase their client-only parameter types
            // even when declared inside an already client-only class, so every override matches the erased interface descriptor.
            val interfaceOverride = (annotated as? MethodDeclaration)?.let {
                clientInterfaceContract(it, units, reflection, changingTypes, typeRenames)
            }
            // Such a class already requires an unchanged SDK client superclass
            // or interface to link, or sits inside an already client-only method/type/anonymous class.
            // The legacy annotation adds no server-side loadability; remove it from that class and its members.
            val clientOwner = (annotated as? TypeDeclaration<*>) ?: annotation.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (interfaceOverride == null && ((clientOwner != null && linksClientSdk(clientOwner)) || hasClientEnclosingScope(annotated))) {
                actions += { annotation.remove() }
                continue
            }
            // FML 4 (1.21.1) RuntimeDistCleaner rejected loading an annotated class on the
            // dedicated server; FML 11 (26.1.2) only masks the SDK's own manifest-listed
            // classes. Keep the class client-only by failing its first initialization on a
            // non-client dist, before any of its own static state is created.
            if (annotated is TypeDeclaration<*>) {
                require(annotated is RecordDeclaration || (annotated is ClassOrInterfaceDeclaration && !annotated.isInterface)) {
                    "OnlyIn ${if (annotated is EnumDeclaration) "enum constants initialize" else "type loading needs"} before a target class load guard: ${annotated.nameAsString}"
                }
                require(annotated.resolve().allFields.none { it.name == "net" }) {
                    "OnlyIn class load guard package is shadowed by a source field: ${annotated.nameAsString}"
                }
                val name = annotated.resolve().qualifiedName
                actions += {
                    annotation.remove()
                    val guard = StaticJavaParser.parseBodyDeclaration("""
                        static {
                            if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() != net.neoforged.api.distmarker.Dist.CLIENT) {
                                throw new java.lang.RuntimeException("Attempted to load class $name for invalid dist " + net.neoforged.fml.loading.FMLLoader.getCurrent().getDist());
                            }
                        }
                    """.trimIndent()) as InitializerDeclaration
                    annotated.members.addFirst(guard)
                }
                continue
            }
            // A member of a client-only class needs no transport of its own: the class load
            // guard above already fails before any of its members can run on the server.
            val declaring = annotated?.parentNode?.orElse(null) as? TypeDeclaration<*>
            if (declaring != null && declaring.annotations.any { classAnnotation -> classAnnotation !== annotation &&
                    classAnnotation.name.identifier == "OnlyIn" && classAnnotation.resolve().qualifiedName == "net.neoforged.api.distmarker.OnlyIn" &&
                    classAnnotation.toString().contains("CLIENT") }) {
                actions += { annotation.remove() }
                continue
            }
            // A stripped field changes JVM field resolution only when a supertype
            // declares the same name; otherwise every server access already failed.
            if (annotated is FieldDeclaration) {
                val owner = annotated.findAncestor(TypeDeclaration::class.java).orElseThrow()
                val inherited = owner.resolve().allAncestors.flatMap { ancestor -> ancestor.declaredFields.map { it.name } }.toSet()
                require(annotated.variables.none { it.nameAsString in inherited }) {
                    "OnlyIn field stripping exposes an inherited field on the server: $annotated"
                }
                actions += { annotation.remove() }
                continue
            }
            // Constructors are not inherited; a stripped constructor only made server `new` fail.
            if (annotated is ConstructorDeclaration) {
                actions += { annotation.remove() }
                continue
            }
            val method = annotated as? MethodDeclaration
                ?: throw IllegalArgumentException("OnlyIn member stripping needs a target class/field/constructor transport: $annotation")
            // 26.1.2 Slot#getNoItemIcon() returns common Identifier on both dists; if a Slot override references no client-only types,
            // removing @OnlyIn preserves identical server/client signature without relocating to ModporterClientOnly.
            if (method.nameAsString == "getNoItemIcon" && method.parameters.isEmpty() && !method.isStatic &&
                isSlotOwner(method.parentNode.orElse(null)) && !referencesServerAbsent(method)) {
                actions += { annotation.remove() }
                continue
            }
            val clientPose = clientPoseParameter(method, project)
            val particleFactory = particleFactory(method, project)
            if (particleFactory == ParticleFactory.SPRITE) replacesSpriteProvider = true
            val layered = layeredClientParameters(method)
            val transport = trackOverlay(method, project) ?: when {
                layered.isNotEmpty() -> ClientTransport(layered.map { (index, type) ->
                    val parameter = method.getParameter(index)
                    ErasedParameter(parameter, type, "modporterArgument${index}")
                })
                clientPose != null -> ClientTransport(listOf(ErasedParameter(clientPose, POSE_STACK, "modporterPose")))
                particleFactory != null -> particleFactoryTransport(method, particleFactory)
                else -> particleRegistration(method, project) ?: interfaceOverride
            }
            handledMethods.add(method)
            if (method.body.isEmpty) {
                val menuEntry = menuClientEntry(method, project)
                require(transport != null || menuEntry != null ||
                    abstractClientDispatch(method, units, reflection, changingTypes, project)) {
                    "OnlyIn method without a body needs a target side-specific implementation: ${method.declarationAsString}"
                }
                actions += {
                    menuEntry?.invoke()
                    transport?.erase(method)
                    annotation.remove()
                }
                continue
            }
            // 1.21.1 removed the method from the class bytes on the server before the class was verified; 26.1.2
            // verifies every body on both sides, and a client type in an assignability check (ASMHooks#music passes a
            // ClientLevel as a Level) would load it. The body moves to a holder that only a client call links, and the
            // method keeps its descriptor and does off the client what the 1.21.1 server did without it.
            val server = if (layered.isNotEmpty()) serverPath(method, units, reflection).also {
                require(it is Missing) { "OnlyIn armour drawing has an inherited server implementation: ${method.declarationAsString}" }
            } else if (transport != null) Missing("java.lang.NoSuchMethodError")
                else serverPath(method, units, reflection, copycatAppearance.isNotEmpty() &&
                    (declaring as? ClassOrInterfaceDeclaration)?.let { Neo2612CopycatAppearance.isCopycatBlock(it) } == true)
            actions += relocate(method, annotation, server, reflection, transport, if (layered.isEmpty()) emptySet() else layeredClaims)
        }
        // Unannotated overrides of an @OnlyIn(Dist.CLIENT) project interface method whose client-only parameter types
        // were erased to java.lang.Object must receive the exact same parameter erasure and client body relocation.
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method in handledMethods || method.isStatic) continue
            if (nativeClientMethod != null && method === nativeClientMethod) continue
            val ifaceTransport = clientInterfaceContract(method, units, reflection, changingTypes, typeRenames) ?: continue
            handledMethods.add(method)
            if (method.body.isEmpty) {
                actions += { ifaceTransport.erase(method) }
            } else {
                actions += relocate(method, null, Missing("java.lang.NoSuchMethodError"), reflection, ifaceTransport)
            }
        }
        if (actions.isNotEmpty()) actions += {
            if (unit.findAll(AnnotationExpr::class.java).none { it.name.identifier == "OnlyIn" }) {
                unit.imports.filter { it.nameAsString == "net.neoforged.api.distmarker.OnlyIn" }.forEach { it.remove() }
            }
            if (replacesSpriteProvider) unit.imports.filter { it.nameAsString == SPRITE_PROVIDER }.forEach { it.remove() }
        }
        return actions
    }

    private fun annotationMarksClient(annotation: AnnotationExpr): Boolean {
        val side = when (annotation) {
            is SingleMemberAnnotationExpr -> annotation.memberValue
            is NormalAnnotationExpr -> annotation.pairs.singleOrNull { it.nameAsString == "value" }?.value
            else -> null
        } as? FieldAccessExpr ?: return false
        return side.nameAsString == "CLIENT" && side.calculateResolvedType().describe() == "net.neoforged.api.distmarker.Dist"
    }

    private fun strippedInterfaceMember(method: ResolvedMethodDeclaration): Boolean = runCatching {
        val declaration = method.toAst().orElse(null) as? MethodDeclaration ?: return@runCatching false
        declaration.annotations.any { annotation ->
            annotation.name.identifier == "OnlyIn" && annotation.resolve().qualifiedName == "net.neoforged.api.distmarker.OnlyIn" &&
                annotationMarksClient(annotation)
        }
    }.getOrDefault(false)

    /** Keep the abstract signature when only the client can link any project reference to it. */
    private fun abstractClientDispatch(method: MethodDeclaration, units: Collection<CompilationUnit>,
                                       reflection: ReflectionSites, changingTypes: Set<String>, project: java.nio.file.Path?): Boolean {
        val owner = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: return false
        val descriptor = listOf(method.type) + method.parameters.map { it.type } + method.thrownExceptions
        if (descriptor.any { type -> runCatching { serverAbsent(type.resolve()) }.getOrDefault(true) } ||
            reflection.exposure(owner) != null ||
            (serverPath(method, units, reflection) as? Missing)?.error != "java.lang.NoSuchMethodError") return false
        val signature = method.resolve().qualifiedSignature
        // A non-annotated caller inside a JEI IRecipeCategory#getTooltipStrings runs only from a client JEI plugin.
        val assemblyTooltip = (owner as? ClassOrInterfaceDeclaration)?.isInterface == true && method.nameAsString == "getDescriptionForAssembly"
        fun clientOnly(site: Node): Boolean = generateSequence(site.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any { enclosing ->
            when (enclosing) {
                is IfStmt -> enclosing.thenStmt.isAncestorOf(site) && physicalClientGuard(enclosing.condition)
                is MethodDeclaration -> enclosing.annotations.any { annotation -> annotation.name.identifier == "OnlyIn" &&
                    annotation.resolve().qualifiedName == "net.neoforged.api.distmarker.OnlyIn" && annotationMarksClient(annotation) } ||
                    assemblyTooltip && enclosing.nameAsString == "getTooltipStrings" &&
                    (enclosing.parentNode.orElse(null) as? TypeDeclaration<*>)?.let { decl ->
                        runCatching { decl.resolve().allAncestors.any { it.qualifiedName == "mezz.jei.api.recipe.category.IRecipeCategory" } }
                            .getOrDefault(false)
                    } == true
                is TypeDeclaration<*> -> enclosing.annotations.any { annotation -> annotation.name.identifier == "OnlyIn" &&
                    runCatching { annotation.resolve().qualifiedName }.getOrNull() == "net.neoforged.api.distmarker.OnlyIn" &&
                    annotationMarksClient(annotation) } || enclosing.resolve().allAncestors.any {
                    it.qualifiedName.startsWith("net.minecraft.client.") && it.qualifiedName !in changingTypes
                }
                else -> false
            }
        }
        val variableArity = method.parameters.any { it.isVarArgs }
        return units.all { unit ->
            unit.findAll(MethodCallExpr::class.java).asSequence()
                .filter { it.nameAsString == method.nameAsString && (variableArity || it.arguments.size == method.parameters.size) }
                .all calls@{ call ->
                    val called = runCatching { call.resolve().qualifiedSignature }.getOrNull() ?: return@calls false
                    called != signature || clientOnly(call)
                } &&
            unit.findAll(MethodReferenceExpr::class.java).asSequence().filter { it.identifier == method.nameAsString }.all references@{ reference ->
                val called = runCatching { reference.resolve().qualifiedSignature }.getOrNull() ?: return@references false
                called != signature || clientOnly(reference)
            }
        }
    }

    private fun physicalClientGuard(condition: Expression): Boolean {
        if (condition is EnclosedExpr) return physicalClientGuard(condition.inner)
        if (condition !is BinaryExpr) return false
        if (condition.operator == BinaryExpr.Operator.AND) return physicalClientGuard(condition.left) || physicalClientGuard(condition.right)
        if (condition.operator != BinaryExpr.Operator.EQUALS) return false
        fun comparison(left: Expression, right: Expression): Boolean {
            val getter = left as? MethodCallExpr ?: return false
            val dist = right as? FieldAccessExpr ?: return false
            if (getter.nameAsString != "getDist" || getter.arguments.isNotEmpty() || dist.nameAsString != "CLIENT") return false
            return runCatching {
                val declared = getter.resolve()
                declared.isStatic && declared.declaringType().qualifiedName == "net.neoforged.fml.loading.FMLLoader" &&
                    dist.resolve().isEnumConstant && dist.calculateResolvedType().describe() == "net.neoforged.api.distmarker.Dist"
            }.getOrDefault(false)
        }
        return comparison(condition.left, condition.right) || comparison(condition.right, condition.left)
    }

    /** What a 1.21.1 dedicated server did when code invoked the stripped method. */
    private sealed interface Server
    /**
     * Virtual dispatch reached the superclass implementation [target] (a qualified signature). [empty]: a 1.21.1 vanilla
     * body that did nothing and that 26.1.2 removed (Block#appendHoverText, Block.java:494); its block family
     * ([Neo2612BlockTooltips]) drops the super calls to it, so off the client the method just returns.
     */
    private class Inherited(val target: String, val empty: Boolean = false, val scope: String = "super") : Server
    /** A stripped event listener was never registered, so nothing ran. */
    private object Unregistered : Server
    /** The invocation failed with [error]. */
    private class Missing(val error: String) : Server

    /** Vanilla and NeoForge 1.21.1 classes outside the client packages carry no OnlyIn (neoforge-21.1.230.jar). */
    private val UNSTRIPPED = listOf("net.minecraft.", "com.mojang.", "net.neoforged.", "java.")

    private fun superclass(type: ResolvedReferenceTypeDeclaration): ResolvedReferenceType? =
        type.ancestors.firstOrNull { ancestor -> ancestor.typeDeclaration.map { it.isClass }.orElse(false) }

    private fun overrides(candidate: ResolvedMethodDeclaration, owner: ResolvedReferenceType, name: String, erasures: List<String>) =
        candidate.name == name && !candidate.isStatic && candidate.numberOfParams == erasures.size &&
            candidate.accessSpecifier() != AccessSpecifier.PRIVATE &&
            erasures.indices.all { owner.useThisTypeParametersOnTheGivenType(candidate.getParam(it).type).erasure().describe() == erasures[it] }

    /**
     * The 1.21.1 server outcome of invoking [method] once RuntimeDistCleaner had removed it. A static method resolved
     * nothing (NoSuchMethodError, whatever its result) unless an ancestor declared a static of the same descriptor. An
     * instance method dispatched to the nearest superclass implementation: a concrete one ran (vanilla and NeoForge
     * keep theirs on the server; a project one is transported by this same rule), an abstract one raised
     * AbstractMethodError, and without any the call failed with NoSuchMethodError (an abstract interface declaration
     * also gives AbstractMethodError). A stripped `@SubscribeEvent` listener of a class registered on the server was never
     * registered there.
     */
    private fun serverPath(method: MethodDeclaration, units: Collection<CompilationUnit>, reflection: ReflectionSites,
                           copycatAppearance: Boolean = false): Server {
        val resolved = method.resolve()
        val declaring = resolved.declaringType()
        // A `@SubscribeEvent` method is a listener only where its owner is registered on the server; elsewhere it is a
        // plain method whose server calls failed.
        val holderType = method.parentNode.orElse(null) as? TypeDeclaration<*>
        val listener = method.type.isVoidType && method.annotations.any { it.name.identifier == "SubscribeEvent" } &&
            holderType != null && reflection.exposure(holderType) != null
        if (listener) {
            // 26.1.2 registers the method, which must then do nothing on the server. A direct call failed instead on a
            // 1.21.1 server, which the same method cannot also express.
            val called = units.any { candidate ->
                candidate.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString == method.nameAsString && runCatching { it.resolve().qualifiedSignature }.getOrNull() == resolved.qualifiedSignature
                } || candidate.findAll(MethodReferenceExpr::class.java).any {
                    it.identifier == method.nameAsString && runCatching { it.resolve().qualifiedSignature }.getOrNull() == resolved.qualifiedSignature
                }
            }
            require(!called) {
                "OnlyIn event listener ${resolved.qualifiedSignature} is also invoked directly: a 1.21.1 server call failed while the stripped listener was never registered"
            }
        }
        if (method.isStatic) {
            // invokestatic resolves an inherited static of the same descriptor once the method is stripped.
            val hidden = declaring.allAncestors.flatMap { ancestor ->
                ancestor.typeDeclaration.orElseThrow().declaredMethods.filter { it.name == method.nameAsString && it.numberOfParams == method.parameters.size }
            }.any { declaration ->
                (declaration.toAst().orElse(null) as? MethodDeclaration)?.annotations?.any { it.name.identifier == "OnlyIn" && it.toString().contains("CLIENT") } != true
            }
            require(!hidden) { "OnlyIn static method hides an inherited method that 1.21.1 servers resolved instead: ${method.declarationAsString}" }
            return if (listener) Unregistered else Missing("java.lang.NoSuchMethodError")
        }
        val erasures = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.erasure().describe() }
        var owner = superclass(declaring)
        while (owner != null) {
            val current: ResolvedReferenceType = owner
            val type = current.typeDeclaration.orElseThrow()
            val found = type.declaredMethods.filter { overrides(it, current, method.nameAsString, erasures) }.singleOrNull()
            // A package-private method of another package is not overridden: dispatch skips it.
            if (found != null && !(found.accessSpecifier() == AccessSpecifier.NONE && type.packageName != declaring.packageName)) {
                if (found.isAbstract) return if (listener) Unregistered else Missing("java.lang.AbstractMethodError")
                require(found.toAst().isPresent || UNSTRIPPED.any(type.qualifiedName::startsWith)) {
                    "OnlyIn method ${resolved.qualifiedSignature} inherits ${found.qualifiedSignature}, whose 1.21.1 dist annotations are not in source"
                }
                val legacyExtension = when (type.qualifiedName) {
                    "net.minecraft.world.item.Item" -> "IClientItemExtensions"
                    "net.minecraft.world.level.block.Block" -> "IClientBlockExtensions"
                    else -> null
                }
                val emptyClientHook = legacyExtension != null && found.name == "initializeClient" && found.numberOfParams == 1 &&
                    found.getParam(0).type.describe() ==
                    "java.util.function.Consumer<net.neoforged.neoforge.client.extensions.common.$legacyExtension>"
                return Inherited(found.qualifiedSignature, emptyClientHook ||
                    Neo2612BlockTooltips.emptyLegacyTarget(type.qualifiedName, found.name, found.numberOfParams))
            }
            owner = superclass(type)
        }
        val interfaces = declaring.allAncestors.filter { it.typeDeclaration.map { type -> type.isInterface }.orElse(false) }.flatMap { ancestor ->
            ancestor.typeDeclaration.orElseThrow().declaredMethods.filter { overrides(it, ancestor, method.nameAsString, erasures) }
        }.distinctBy { it.qualifiedSignature }
        val declared = interfaces.filterNot(::strippedInterfaceMember)
        if (declared.any { !it.isAbstract }) {
            val default = interfaces.singleOrNull()?.takeIf {
                it.isDefaultMethod && (it.toAst().isPresent || stableServerDefault(it, copycatAppearance))
            }
            val interfaceName = default?.declaringType()?.qualifiedName
            val throughSuperclass = superclass(declaring)?.allAncestors?.any { it.qualifiedName == interfaceName } == true
            val direct = declaring.ancestors.filter { ancestor ->
                ancestor.typeDeclaration.map { it.isInterface }.orElse(false) &&
                    (ancestor.qualifiedName == interfaceName || ancestor.allAncestors.any { it.qualifiedName == interfaceName })
            }.singleOrNull()
            // Invoke the proven default through the superclass when it inherits it, or through the sole directly
            // declared superinterface that supplies it.
            require(default != null && (throughSuperclass || direct != null)) {
                "OnlyIn method ${resolved.qualifiedSignature} inherits an interface default without a proven target super call"
            }
            return Inherited(default.qualifiedSignature, scope = if (throughSuperclass) "super" else "${direct!!.qualifiedName}.super")
        }
        return when {
            listener -> Unregistered
            declared.isNotEmpty() -> Missing("java.lang.AbstractMethodError")
            else -> Missing("java.lang.NoSuchMethodError")
        }
    }

    /** Both pinned SDKs return true for external hiding and the input state for a block's default appearance. */
    private fun stableServerDefault(method: ResolvedMethodDeclaration, copycatAppearance: Boolean): Boolean {
        if (method.declaringType().qualifiedName != "net.neoforged.neoforge.common.extensions.IBlockExtension") return false
        val state = "net.minecraft.world.level.block.state.BlockState"
        val parameters = (0 until method.numberOfParams).map { method.getParam(it).type.describe() }
        return when (method.name) {
            "supportsExternalFaceHiding" -> parameters == listOf(state) && method.returnType.describe() == "boolean"
            "getAppearance" -> copycatAppearance && method.returnType.describe() == state &&
                parameters == listOf(state, "net.minecraft.world.level.BlockAndTintGetter", "net.minecraft.core.BlockPos",
                    "net.minecraft.core.Direction", state, "net.minecraft.core.BlockPos")
            else -> false
        }
    }

    /** The buffer constructor was the sole reference to an abstract menu's physically client-only factory. */
    private fun menuClientEntry(method: MethodDeclaration, project: java.nio.file.Path?): (() -> Unit)? {
        if (method.nameAsString != "createOnClient" || method.parameters.size != 1) return null
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (runCatching { owner.resolve().allAncestors.any { it.qualifiedName == "net.minecraft.world.inventory.AbstractContainerMenu" } }
                .getOrDefault(false).not()) return null
        val call = owner.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == method.nameAsString } ?: return null
        val constructor = call.findAncestor(ConstructorDeclaration::class.java).orElse(null) ?: return null
        val initialize = (call.parentNode.orElse(null) as? MethodCallExpr)?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
            ?: return null
        if (constructor.body.statements.indexOf(initialize) != 1) return null
        val signature = method.resolve().qualifiedSignature
        return {
            constructor.body.addStatement(1, StaticJavaParser.parseStatement("""
                if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() != net.neoforged.api.distmarker.Dist.CLIENT) {
                    throw new java.lang.NoSuchMethodError("Client-only method: $signature");
                }
            """.trimIndent()))
        }
    }

    private fun clientPoseParameter(method: MethodDeclaration, project: java.nio.file.Path?): Parameter? {
        if (!method.type.isVoidType) return null
        val ownerDecl = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: return null
        val paramTypes = runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull() ?: return null
        val isEntity = runCatching { ownerDecl.resolve().allAncestors.any { it.qualifiedName == "net.minecraft.world.entity.Entity" } }
            .getOrDefault(false)
        val matches = when {
            isEntity && method.nameAsString == "applyLocalTransforms" -> paramTypes == listOf(POSE_STACK, "float")
            isEntity && method.isPrivate -> paramTypes == listOf(POSE_STACK, "float", "net.minecraft.world.entity.Entity")
            method.nameAsString == "transform" && paramTypes.size == 3 &&
                paramTypes[0] == POSE_STACK && paramTypes[2] == "float" -> {
                val arg1 = method.getParameter(1).type
                runCatching { arg1.resolve().asReferenceType().allAncestors.any { it.qualifiedName == "net.minecraft.world.entity.Entity" } }
                    .getOrDefault(false)
            }
            else -> false
        }
        return if (matches) method.parameters.firstOrNull() else null
    }

    private enum class ParticleFactory(val getter: String, val sourceType: String, val targetType: String) {
        SPECIAL("getFactory", "net.minecraft.client.particle.ParticleProvider", "net.minecraft.client.particle.ParticleProvider"),
        SPRITE("getMetaFactory", SPRITE_PROVIDER, "net.minecraft.client.particle.ParticleResources.SpriteParticleRegistration");

        fun typed(arguments: String) = "$targetType<$arguments>"
    }

    /** Custom particle data factories return ParticleProvider or SpriteParticleRegistration solely for client registration. */
    private fun particleFactory(method: MethodDeclaration, project: java.nio.file.Path?): ParticleFactory? {
        val factory = ParticleFactory.entries.singleOrNull { it.getter == method.nameAsString } ?: return null
        if (method.parameters.isNotEmpty()) return null
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return null
        val owner = resolved.declaringType()
        val hasInterfaceMethod = owner.isInterface || runCatching {
            owner.allAncestors.any { ancestor ->
                val ast = ancestor.typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration ?: return@any false
                ast.isInterface && ast.getMethodsByName(factory.getter).any { it.parameters.isEmpty() }
            }
        }.getOrDefault(false)
        if (!hasInterfaceMethod) return null
        val returnType = runCatching { resolved.returnType.asReferenceType().qualifiedName }.getOrNull() ?: return null
        if (returnType != factory.sourceType) return null
        return factory
    }

    private class ErasedParameter(val parameter: Parameter, val clientType: String, val holderName: String)

    private class ClientTransport(
        val parameters: List<ErasedParameter> = emptyList(),
        val clientReturn: String? = null,
        val eraseTypeParameters: Boolean = false,
        val unchecked: Boolean = false,
        val editBody: () -> Unit = {}
    ) {
        fun erase(method: MethodDeclaration) {
            parameters.forEach { it.parameter.setType("java.lang.Object") }
            if (clientReturn != null) method.setType("java.lang.Object")
            if (eraseTypeParameters) method.typeParameters.clear()
        }
    }

    private fun particleFactoryTransport(method: MethodDeclaration, factory: ParticleFactory): ClientTransport {
        val arguments = method.type.asClassOrInterfaceType().typeArguments.orElseThrow().single().toString()
        val provider = method.body.orElse(null)?.findAll(LambdaExpr::class.java)?.singleOrNull { it.parameters.size == 8 }
        return ClientTransport(clientReturn = factory.typed(arguments)) {
            // The target SPI adds a RandomSource argument. Construction stays in the original body.
            provider?.parameters?.add(Parameter(UnknownType(), "modporterRandom"))
        }
    }

    /** Keep the event-bus entry typed. Erase its event argument only after it enters the registration chain. */
    private fun particleRegistration(method: MethodDeclaration, project: java.nio.file.Path?): ClientTransport? {
        if (method.nameAsString !in setOf("register", "registerFactory") || method.parameters.isEmpty()) return null
        val event = method.parameters.last()
        if (runCatching { event.type.resolve().describe() }.getOrNull() != PARTICLE_EVENT) return null
        val calls = method.body.orElse(null)?.findAll(MethodCallExpr::class.java).orEmpty()
        val matchingFactory = ParticleFactory.entries.firstNotNullOfOrNull { candidate ->
            calls.singleOrNull { call -> call.nameAsString == candidate.getter && call.arguments.isEmpty() }?.let { candidate to it }
        }
        val factory = matchingFactory?.first
        val cast = matchingFactory?.let { it.second to it.first.typed("T") }
        return ClientTransport(listOf(ErasedParameter(event, PARTICLE_EVENT, "modporterEvent")), unchecked = cast != null) {
            if (cast != null) {
                val (getter, type) = cast
                check(getter.replace(CastExpr(StaticJavaParser.parseType(type), getter.clone())))
            }
        }
    }

    /** Shared block/track interfaces may declare @OnlyIn(Dist.CLIENT) PartialModel overlay helpers. */
    private fun trackOverlay(method: MethodDeclaration, project: java.nio.file.Path?): ClientTransport? {
        if (method.nameAsString !in setOf("prepareTrackOverlay", "prepareAssemblyOverlay") || method.parameters.isEmpty()) return null
        if (runCatching { method.type.resolve().describe() }.getOrNull() != PARTIAL_MODEL) return null
        val track = method.nameAsString == "prepareTrackOverlay"
        val parameter = if (track) method.parameters.first() else method.parameters.last()
        val clientType = if (track) "$AFFINE<Self>" else POSE_STACK
        if (runCatching { parameter.type.resolve().describe() }.getOrNull() != clientType) return null
        if (track && method.typeParameters.singleOrNull()?.nameAsString != "Self") return null
        if (!track && method.typeParameters.isNotEmpty()) return null
        return ClientTransport(listOf(ErasedParameter(parameter, clientType, if (track) "modporterAffine" else "modporterPose")),
            PARTIAL_MODEL, eraseTypeParameters = track, unchecked = track)
    }

    /** Cast back the PartialModel returned from relocated prepareTrackOverlay / prepareAssemblyOverlay calls. */
    private fun trackOverlayCall(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("prepareTrackOverlay", "prepareAssemblyOverlay")) continue
            val result = call.parentNode.orElse(null) as? VariableDeclarator ?: continue
            if (runCatching { result.type.resolve().describe() }.getOrNull() != PARTIAL_MODEL) continue
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            if (runCatching { resolved.returnType.describe() }.getOrNull() != PARTIAL_MODEL) continue
            val decl = resolved.toAst().orElse(null) as? MethodDeclaration ?: continue
            if (decl.annotations.none { it.name.identifier == "OnlyIn" && annotationMarksClient(it) }) continue
            actions += { check(call.replace(CastExpr(StaticJavaParser.parseType(PARTIAL_MODEL), call.clone()))) }
        }
        return actions
    }

    /**
     * Move the original nodes into a nested holder that links only when called on the client. An instance body takes
     * its receiver explicitly, so source `this` and unqualified instance access still address the same object.
     * A source `super` call goes through a private accessor on its original class. The holder is a nestmate and
     * can still access private members. The original method keeps the source's dedicated server dispatch outcome.
     *
     * Keep the descriptor unless the hierarchy proves that the render callers and every
     * override can share a server-linkable parameter. Otherwise, a missing client type in a reflectively enumerated
     * common declaration fails closed.
     */
    /**
     * Erases server-absent parameter types to {@code java.lang.Object} on a project interface's {@code @OnlyIn(Dist.CLIENT)}
     * method and all its project overrides when return/throws types are server-linkable, no overload collision occurs,
     * no reflective exposure exists, no anonymous class implements the interface, and every call/reference site is client-only.
     */
    private fun targetTypeDescription(type: ResolvedType, typeRenames: Map<String, String>): String = when {
        type.isReferenceType -> {
            val ref = type.asReferenceType()
            val base = typeRenames[ref.qualifiedName] ?: ref.qualifiedName
            val args = ref.typeParametersValues()
            if (args.isEmpty()) base
            else "$base<${args.joinToString(", ") { targetTypeDescription(it, typeRenames) }}>"
        }
        type.isWildcard -> {
            val w = type.asWildcard()
            when {
                w.isExtends -> "? extends ${targetTypeDescription(w.boundedType, typeRenames)}"
                w.isSuper -> "? super ${targetTypeDescription(w.boundedType, typeRenames)}"
                else -> "?"
            }
        }
        type.isArray -> "${targetTypeDescription(type.asArrayType().componentType, typeRenames)}[]"
        else -> type.describe()
    }

    private fun clientInterfaceContract(method: MethodDeclaration, units: Collection<CompilationUnit>,
                                        reflection: ReflectionSites, changingTypes: Set<String>,
                                        typeRenames: Map<String, String> = emptyMap()): ClientTransport? {
        if (method.isStatic || method.typeParameters.isNotEmpty() || method.parameters.isEmpty() || method.parameters.any { it.isVarArgs }) return null
        val declaringNode = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val projectTypes = if (units === reflection.units) reflection.projectTypes else {
            units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
                .mapNotNull { decl -> decl.fullyQualifiedName.orElse(null)?.let { it to decl } }.toMap()
        }
        val clientOnlyInterfaces = if (units === reflection.units) reflection.clientOnlyInterfaces else {
            projectTypes.entries.filter { (_, decl) ->
                decl.isInterface && decl.methods.any { m -> !m.isStatic && hasClientOnlyIn(m) }
            }.map { it.key }.toSet()
        }
        if (clientOnlyInterfaces.isEmpty()) return null
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return null
        val declaring = resolved.declaringType()
        val erasures = runCatching { (0 until resolved.numberOfParams).map { resolved.getParam(it).type.erasure().describe() } }.getOrNull() ?: return null
        val rootPair: Pair<ClassOrInterfaceDeclaration, MethodDeclaration> = if (declaringNode.isInterface && hasClientOnlyIn(method)) {
            declaringNode to method
        } else {
            val candidates = declaring.allAncestors.filter { ancestor ->
                ancestor.qualifiedName in clientOnlyInterfaces
            }.mapNotNull { ancestor ->
                val ifaceDecl = projectTypes[ancestor.qualifiedName] ?: return@mapNotNull null
                val found = ifaceDecl.methods.filter { candidate ->
                    !candidate.isStatic && candidate.nameAsString == method.nameAsString &&
                        candidate.parameters.size == erasures.size && hasClientOnlyIn(candidate) &&
                        runCatching { overrides(candidate.resolve(), ancestor, method.nameAsString, erasures) }.getOrDefault(false)
                }.singleOrNull() ?: return@mapNotNull null
                ifaceDecl to found
            }.distinctBy { it.first.fullyQualifiedName.orElse("") + "#" + it.second.nameAsString }
            if (candidates.size != 1) return null
            candidates.single()
        }
        val (rootInterface, rootMethod) = rootPair
        val rootQualified = rootInterface.fullyQualifiedName.orElse(null) ?: return null
        if (rootMethod.typeParameters.isNotEmpty() || rootMethod.parameters.any { it.isVarArgs }) return null
        // No external/SDK ancestor may declare this signature (cannot erase an external supertype's ABI).
        val checkAncestors = (declaring.allAncestors + rootInterface.resolve().allAncestors).distinctBy { it.qualifiedName }
        for (ancestor in checkAncestors) {
            if (ancestor.qualifiedName in projectTypes) continue
            val ancestorDecl = ancestor.typeDeclaration.orElse(null) ?: return null
            if (ancestorDecl.declaredMethods.any { overrides(it, ancestor, method.nameAsString, erasures) }) return null
        }
        // Fail closed if any anonymous class implements the interface (cannot relocate anonymous overrides without a named holder).
        val hasAnonymousImpl = units.any { u ->
            u.findAll(ObjectCreationExpr::class.java).any { creation ->
                creation.anonymousClassBody.isPresent && runCatching {
                    val ref = creation.type.resolve().asReferenceType()
                    ref.qualifiedName == rootQualified || ref.allAncestors.any { it.qualifiedName == rootQualified }
                }.getOrDefault(false)
            }
        }
        if (hasAnonymousImpl) return null
        if (reflection.exposure(rootInterface) != null || reflection.exposure(declaringNode) != null) return null
        // Return type and thrown exceptions must remain server-linkable.
        val returnAndThrows = listOf(rootMethod.type, method.type) + rootMethod.thrownExceptions + method.thrownExceptions
        if (returnAndThrows.any { t -> runCatching { serverAbsent(t.resolve()) }.getOrDefault(true) }) return null
        // Identify server-absent parameter indices; all must be concrete non-wildcard reference types.
        val clientIndices = mutableListOf<Int>()
        for (i in 0 until rootMethod.parameters.size) {
            val rootType = runCatching { rootMethod.getParameter(i).type.resolve() }.getOrNull() ?: return null
            val ownType = runCatching { method.getParameter(i).type.resolve() }.getOrNull() ?: return null
            val rootAbsent = runCatching { serverAbsent(rootType) }.getOrDefault(true)
            val ownAbsent = runCatching { serverAbsent(ownType) }.getOrDefault(true)
            if (rootAbsent != ownAbsent) return null
            if (rootAbsent) {
                if (!ownType.isReferenceType || ownType.asReferenceType().typeParametersValues().any { it.isWildcard }) return null
                clientIndices += i
            }
        }
        if (clientIndices.isEmpty()) return null
        val erasedDescriptor = erasures.mapIndexed { idx, desc -> if (idx in clientIndices) "java.lang.Object" else desc }
        // Check overload collision across rootInterface and every project subtype of rootInterface.
        val familyTypes = projectTypes.values.filter { decl ->
            decl === rootInterface || runCatching { decl.resolve().allAncestors.any { it.qualifiedName == rootQualified } }.getOrDefault(false)
        }
        val familySignatures = mutableSetOf<String>()
        for (memberType in familyTypes) {
            for (candidate in memberType.methods) {
                if (candidate.nameAsString != method.nameAsString || candidate.parameters.size != erasures.size) continue
                val candResolved = runCatching { candidate.resolve() }.getOrNull() ?: return null
                val candErasures = (0 until candResolved.numberOfParams).map { candResolved.getParam(it).type.erasure().describe() }
                if (candErasures == erasures && !candidate.isStatic) {
                    familySignatures += candResolved.qualifiedSignature
                } else if (candErasures == erasedDescriptor) {
                    return null
                }
            }
        }
        // Every project call site and method reference targeting the interface family must be client-only.
        fun clientOnlySite(site: Node): Boolean = generateSequence(site.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any { enclosing ->
            when (enclosing) {
                is IfStmt -> enclosing.thenStmt.isAncestorOf(site) && physicalClientGuard(enclosing.condition)
                is MethodDeclaration -> hasClientOnlyIn(enclosing)
                is TypeDeclaration<*> -> enclosing.annotations.any { ann ->
                    ann.name.identifier == "OnlyIn" &&
                        runCatching { ann.resolve().qualifiedName }.getOrNull() == "net.neoforged.api.distmarker.OnlyIn" &&
                        annotationMarksClient(ann)
                } || runCatching {
                    enclosing.resolve().allAncestors.any { it.qualifiedName.startsWith("net.minecraft.client.") && it.qualifiedName !in changingTypes }
                }.getOrDefault(false)
                else -> false
            }
        }
        fun mayTargetFamily(scope: Expression?, site: Node): Boolean {
            if (scope == null) {
                val enc = site.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return true
                return enc === rootInterface || runCatching { enc.resolve().allAncestors.any { it.qualifiedName == rootQualified } }.getOrDefault(true)
            }
            val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull() ?: return true
            if (!scopeType.isReferenceType) return false
            val ref = scopeType.asReferenceType()
            return ref.qualifiedName == rootQualified || runCatching { ref.allAncestors.any { it.qualifiedName == rootQualified } }.getOrDefault(true)
        }
        val allCallsClientOnly = units.all { u ->
            u.findAll(MethodCallExpr::class.java).asSequence()
                .filter { it.nameAsString == method.nameAsString && it.arguments.size == method.parameters.size }
                .all calls@{ call ->
                    val called = runCatching { call.resolve().qualifiedSignature }.getOrNull()
                    if (called == null) return@calls !mayTargetFamily(call.scope.orElse(null), call)
                    called !in familySignatures || clientOnlySite(call)
                } &&
            u.findAll(MethodReferenceExpr::class.java).asSequence()
                .filter { it.identifier == method.nameAsString }
                .all refs@{ ref ->
                    val called = runCatching { ref.resolve().qualifiedSignature }.getOrNull()
                    if (called == null) return@refs !mayTargetFamily(ref.scope, ref)
                    called !in familySignatures || clientOnlySite(ref)
                }
        }
        if (!allCallsClientOnly) return null
        val erased = clientIndices.map { i ->
            val parameter = method.getParameter(i)
            val paramType = parameter.type.resolve().asReferenceType()
            ErasedParameter(parameter, targetTypeDescription(paramType, typeRenames), "modporterArgument$i")
        }
        val unchecked = clientIndices.any { i -> method.getParameter(i).type.resolve().asReferenceType().typeParametersValues().isNotEmpty() }
        return ClientTransport(erased, unchecked = unchecked)
    }

    private fun relocate(method: MethodDeclaration, annotation: AnnotationExpr?, server: Server,
                         reflection: ReflectionSites,
                         transport: ClientTransport? = null,
                         replacedNodes: Set<com.github.javaparser.ast.Node> = emptySet()): () -> Unit {
        val declaring = method.parentNode.orElse(null) as? TypeDeclaration<*>
        require(declaring != null && declaring !is AnnotationDeclaration) {
            "OnlyIn method needs a named type to hold its client body: ${method.declarationAsString}"
        }
        val instance = !method.isStatic
        val interfaceOwner = declaring is ClassOrInterfaceDeclaration && declaring.isInterface
        val parent = declaring.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        val enclosing = if (instance && declaring is ClassOrInterfaceDeclaration && declaring.isInnerClass && parent?.isInterface != true) {
            require(!declaring.isLocalClassDeclaration && parent != null && parent.typeParameters.isEmpty() &&
                (parent.isTopLevelType || parent.isStatic)) {
                "OnlyIn inner class needs a named, non-generic enclosing instance: ${method.declarationAsString}"
            }
            parent
        } else null
        if (instance && declaring is ClassOrInterfaceDeclaration) require(!declaring.isLocalClassDeclaration) {
            "OnlyIn local class cannot name its enclosing scope in the client holder: ${method.declarationAsString}"
        }
        val name = holderMethodName(method)
        val accessor = "modporterSuper" + method.nameAsString.replaceFirstChar { it.uppercaseChar() }
        require(declaring.members.none { it is TypeDeclaration<*> && it.nameAsString == CLIENT_HOLDER }) {
            "Client-only body holder name is taken in ${declaring.nameAsString}"
        }
        val body = method.body.orElseThrow()
        val holderMethods = declaring.methods.filter { candidate ->
            candidate.body.isPresent && (candidate === method || candidate.annotations.any { it.name.identifier == "OnlyIn" })
        }.map(::holderMethodName).toSet()
        require(declaring.methods.none { it.nameAsString == name || it.nameAsString == accessor } && body.findAll(MethodCallExpr::class.java).none {
            !it.scope.isPresent && it.nameAsString in holderMethods }) {
            "Client-only body holder method name is taken in ${declaring.nameAsString}: $name"
        }
        require(method.parameters.none { it.nameAsString == CLIENT_HOLDER || it.nameAsString == "net" }) {
            "OnlyIn method parameter shadows the side dispatch: ${method.declarationAsString}"
        }
        // A static holder method redeclares the owner's type parameters, bounds included, for the receiver's type.
        val ownerParameters = when (declaring) {
            is ClassOrInterfaceDeclaration -> declaring.typeParameters.toList()
            is RecordDeclaration -> declaring.typeParameters.toList()
            else -> emptyList()
        }.takeIf { instance }.orEmpty()
        val classParameters = ownerParameters.map { it.nameAsString }
        require(method.typeParameters.none { it.nameAsString in classParameters }) {
            "OnlyIn method type parameter shadows its owner's: ${method.declarationAsString}"
        }
        val taken = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() + method.parameters.map { it.nameAsString } +
            body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString } +
            body.findAll(com.github.javaparser.ast.body.Parameter::class.java).map { it.nameAsString }
        var self = "modporterSelf"
        while (self in taken) self += "_"
        var outerName = "modporterOuter"
        while (outerName in taken) outerName += "_"
        val outer = enclosing?.let { it to outerName }
        val outerType = enclosing?.fullyQualifiedName?.orElseThrow()
        val receiver = if (instance) receiver(method, declaring, self, outer, accessor, server, replacedNodes) else Receiver(emptyList(), false)
        val clientParameters = transport?.parameters.orEmpty()
        val signatureTypes = listOfNotNull(method.type.takeIf { transport?.clientReturn == null }) +
            method.parameters.filter { parameter -> clientParameters.none { it.parameter === parameter } }.map { it.type } + method.thrownExceptions
        val serverAbsent = signatureTypes.filter { type -> runCatching { serverAbsent(type.resolve()) }.getOrDefault(true) }
        if (serverAbsent.isNotEmpty()) {
            val exposure = reflection.exposure(declaring)
            require(exposure == null) {
                "OnlyIn method ${method.nameAsString} names ${serverAbsent.joinToString()}, which the 26.1.2 server does not ship; " +
                    "${declaring.nameAsString} is enumerated reflectively ($exposure), which on 26.1.2 resolves that signature on the server, " +
                    "where 1.21.1 had stripped the method"
            }
        }
        val signature = method.resolve().qualifiedSignature
        val void = method.type.isVoidType
        val holderNames = taken.toMutableSet().apply { add(self); add(outerName) }
        val erasedParameters = clientParameters.map { parameter ->
            val holderName = generateSequence(parameter.holderName) { it + "_" }.first(holderNames::add)
            parameter to holderName
        }
        if (erasedParameters.isNotEmpty()) {
            require(!receiver.superAccessor) {
                "OnlyIn method with erased client parameters cannot synthesize a super accessor naming client types: ${method.declarationAsString}"
            }
        }
        return {
            receiver.edits.forEach { it() }
            val holder = declaring.members.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull { it.nameAsString == CLIENT_HOLDER }
                ?: (StaticJavaParser.parseBodyDeclaration(
                    // A member type of an interface is implicitly public and static and cannot be private.
                    (if (interfaceOwner) "final class" else "private static final class") + " $CLIENT_HOLDER {\n}") as ClassOrInterfaceDeclaration)
                    .also { declaring.addMember(it) }
            val typeNames = classParameters + method.typeParameters.map { it.nameAsString }
            val ownTypeParameters = method.typeParameters.joinToString(", ")
            val typeParameters = (ownerParameters.map { it.toString() } + listOfNotNull(ownTypeParameters.takeIf { it.isNotEmpty() }))
                .let { if (it.isEmpty()) "" else it.joinToString(", ", "<", "> ") }
            val witness = if (typeNames.isEmpty() || transport?.eraseTypeParameters == true) "" else typeNames.joinToString(", ", "<", ">")
            val thrown = if (method.thrownExceptions.isEmpty()) "" else " throws " + method.thrownExceptions.joinToString(", ")
            val selfType = declaring.nameAsString + if (classParameters.isEmpty()) "" else classParameters.joinToString(", ", "<", ">")
            val parameters = listOfNotNull("$selfType $self".takeIf { instance }, outerType?.let { "$it $outerName" }) +
                method.parameters.map { parameter ->
                    erasedParameters.firstOrNull { it.first.parameter === parameter }?.let { "java.lang.Object ${it.second}" } ?: parameter.toString()
                }
            val moved = StaticJavaParser.parseMethodDeclaration(
                "static $typeParameters${transport?.clientReturn ?: method.type} $name(${parameters.joinToString(", ")})$thrown {\n}")
            val forward = method.parameters.joinToString(", ") { it.nameAsString }
            val forwarded = listOfNotNull("this".takeIf { instance }, outerType?.let { "$it.this" }) +
                method.parameters.map { it.nameAsString }
            val call = "$CLIENT_HOLDER.$witness$name(${forwarded.joinToString(", ")});"
            val stop = when (server) {
                is Inherited -> if (server.empty) "return;"
                    else if (void) "${server.scope}.${method.nameAsString}($forward); return;"
                    else "return ${server.scope}.${method.nameAsString}($forward);"
                Unregistered -> "return;"
                is Missing -> "throw new ${server.error}(\"Client-only method: $signature\");"
            }
            if (receiver.superAccessor) {
                val generic = if (method.typeParameters.isEmpty()) "" else "<$ownTypeParameters> "
                declaring.addMember(StaticJavaParser.parseMethodDeclaration("private $generic${method.type} $accessor(${method.parameters.joinToString(", ")})$thrown {\n" +
                    (if (void) "" else "return ") + "super.${method.nameAsString}($forward);\n}"))
            }
            // The common descriptor stays linkable while the holder owns the client types.
            for ((index, binding) in erasedParameters.withIndex()) {
                val (transportParameter, erasedParameter) = binding
                val type = transportParameter.clientType
                body.addStatement(index, StaticJavaParser.parseStatement("$type ${transportParameter.parameter.nameAsString} = ($type) $erasedParameter;"))
            }
            if (transport?.unchecked == true) moved.addSingleMemberAnnotation("SuppressWarnings", StringLiteralExpr("unchecked"))
            transport?.editBody?.invoke()
            transport?.erase(method)
            method.setBody(StaticJavaParser.parseBlock("{\n" +
                "if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() != net.neoforged.api.distmarker.Dist.CLIENT) { $stop }\n" +
                (if (void) "" else "return ") + "$call\n}"))
            moved.setBody(body)
            holder.addMember(moved)
            annotation?.remove()
        }
    }

    private class Receiver(val edits: List<() -> Unit>, val superAccessor: Boolean)

    /** The planned receiver translation of an instance body; see [relocate]. */
    private fun receiver(method: MethodDeclaration, declaring: TypeDeclaration<*>, self: String,
                         outer: Pair<ClassOrInterfaceDeclaration, String>?, accessor: String, server: Server,
                         replacedNodes: Set<com.github.javaparser.ast.Node>): Receiver {
        val body = method.body.orElseThrow()
        fun <T : com.github.javaparser.ast.Node> remaining(type: Class<T>): List<T> =
            body.findAll(type).filterNot { node ->
                replacedNodes.isNotEmpty() && generateSequence<com.github.javaparser.ast.Node>(node) { it.parentNode.orElse(null) }
                    .takeWhile { it !== body }.any { it in replacedNodes }
            }
        val owner = declaring.resolve()
        val signature = method.declarationAsString
        require(body.findAll(LocalClassDeclarationStmt::class.java).isEmpty() && body.findAll(LocalRecordDeclarationStmt::class.java).isEmpty() &&
            body.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent }) {
            "OnlyIn instance method declares a class in its client body, whose own receiver needs a separate transport: $signature"
        }
        val edits = mutableListOf<() -> Unit>()
        fun live(node: com.github.javaparser.ast.Node) = require(node.findAncestor(MethodDeclaration::class.java).orElse(null) === method) {
            "Another API contract replaced a receiver use in the client body of $signature: $node"
        }
        val enclosing = outer?.first?.resolve()
        val ownTypes = enclosing?.let { owner.allAncestors.map { it.qualifiedName }.toSet() + owner.qualifiedName }.orEmpty()
        val enclosingTypes = enclosing?.let { it.allAncestors.map { ancestor -> ancestor.qualifiedName }.toSet() + it.qualifiedName }.orEmpty()
        fun receiverOf(declaration: String): String = when {
            outer == null || declaration in ownTypes -> self
            declaration in enclosingTypes -> outer.second
            else -> throw IllegalArgumentException("Unproven enclosing receiver $declaration in the client body of $signature")
        }
        for (expression in remaining(ThisExpr::class.java)) {
            val type = if (expression.typeName.isPresent) runCatching { expression.resolve().qualifiedName }.getOrNull() else owner.qualifiedName
            val target = when {
                type == owner.qualifiedName -> self
                outer != null && type == enclosing?.qualifiedName -> outer.second
                else -> throw IllegalArgumentException("Unproven qualified this in the client body of $signature: $expression")
            }
            edits += { live(expression); replaceBodyReceiver(expression, NameExpr(target)) }
        }
        var superAccessor = false
        for (expression in remaining(SuperExpr::class.java)) {
            val call = expression.parentNode.orElse(null) as? MethodCallExpr
            val target = call?.takeIf { !expression.typeName.isPresent && it.scope.orElse(null) === expression }?.let { runCatching { it.resolve().qualifiedSignature }.getOrNull() }
            // Only the overridden method's super call has a source-typed accessor: the method's own signature.
            require(target != null && server is Inherited && target == server.target) {
                "A super use other than the overridden method's call needs a generated accessor in the client body of $signature: ${expression.parentNode.orElse(expression)}"
            }
            if ((server as Inherited).empty) {
                // The empty 1.21.1 target's family has removed this call by the time the body moves.
                edits += { require(call.findAncestor(MethodDeclaration::class.java).orElse(null) !== method) {
                    "A super call of the empty 1.21.1 ${server.target} is still in the client body of $signature: $call"
                } }
                continue
            }
            superAccessor = true
            edits += { live(call); call.setScope(NameExpr(self)); call.setName(accessor) }
        }
        val instanceFields = (owner.allFields + enclosing?.allFields.orEmpty()).filter { !it.isStatic }.map { it.name }.toSet()
        for (expression in remaining(NameExpr::class.java)) {
            val value = runCatching { expression.resolve() }.getOrNull()
            if (value == null) {
                // A qualifier that is not a value is a type or package name; an instance field of that name stays ambiguous.
                val parent = expression.parentNode.orElse(null)
                val qualifier = parent is FieldAccessExpr && parent.scope === expression || parent is MethodCallExpr && parent.scope.orElse(null) === expression ||
                    parent is MethodReferenceExpr && parent.scope === expression
                require(qualifier && expression.nameAsString !in instanceFields) { "Unresolved name in the client body of $signature: $expression" }
                continue
            }
            if (!value.isField || value.asField().isStatic) continue
            val target = receiverOf(value.asField().declaringType().qualifiedName)
            edits += { live(expression); replaceBodyReceiver(expression, FieldAccessExpr(NameExpr(target), expression.nameAsString)) }
        }
        for (call in remaining(MethodCallExpr::class.java)) {
            if (call.scope.isPresent) continue
            val resolved = call.resolve()
            if (resolved.isStatic) continue
            val target = receiverOf(resolved.declaringType().qualifiedName)
            edits += { live(call); call.setScope(NameExpr(target)) }
        }
        for (reference in body.findAll(MethodReferenceExpr::class.java)) {
            require(reference.scope !is SuperExpr) { "A super method reference in the client body of $signature needs a generated accessor: $reference" }
        }
        for (creation in body.findAll(ObjectCreationExpr::class.java)) {
            if (creation.scope.isPresent) continue
            val created = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) }.getOrNull()
            require(!(created is ClassOrInterfaceDeclaration && created.isNestedType && !created.isStatic && !created.isInterface)) {
                "Inner class creation in the client body of $signature needs its enclosing instance: $creation"
            }
        }
        return Receiver(edits, superAccessor)
    }

    private fun replaceBodyReceiver(source: Expression, replacement: Expression) {
        val pattern = (source.parentNode.orElse(null) as? InstanceOfExpr)?.takeIf {
            it.expression === source && it.pattern.isPresent
        }
        if (pattern == null) {
            check(source.replace(replacement)) { "Cannot qualify client body receiver: $source" }
            return
        }
        // JavaParser's lexical model for InstanceOfExpr omits its extra pattern child when its operand changes.
        val complete = pattern.clone().setExpression(replacement)
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val target = parser.parseExpression<InstanceOfExpr>(complete.toString())
        check(target.isSuccessful) { "Cannot print qualified client body pattern: ${target.problems}" }
        val printed = LexicalPreservingPrinter.setup(target.result.orElseThrow())
        check(pattern.replace(printed)) { "Cannot replace qualified client body pattern: $pattern" }
    }

    private fun isSlotOwner(owner: Node?): Boolean {
        val slot = "net.minecraft.world.inventory.Slot"
        val resolved = when (owner) {
            is ClassOrInterfaceDeclaration -> runCatching { owner.resolve() }.getOrNull()
            is ObjectCreationExpr -> if (owner.anonymousClassBody.isPresent) runCatching { owner.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() else null
            else -> null
        } ?: return false
        return resolved.qualifiedName == slot || resolved.allAncestors.any { it.qualifiedName == slot }
    }

    private fun referencesServerAbsent(method: MethodDeclaration): Boolean {
        val signatureTypes = listOf(method.type) + method.parameters.map { it.type } + method.thrownExceptions
        if (signatureTypes.any { runCatching { serverAbsent(it.resolve()) }.getOrDefault(false) }) return true
        val body = method.body.orElse(null) ?: return false
        return body.findAll(ClassOrInterfaceType::class.java).any { runCatching { serverAbsent(it.resolve()) }.getOrDefault(false) } ||
            body.findAll(ObjectCreationExpr::class.java).any { runCatching { serverAbsent(it.type.resolve()) }.getOrDefault(false) } ||
            body.findAll(MethodCallExpr::class.java).any { call ->
                runCatching {
                    val m = call.resolve()
                    serverAbsent(ReferenceTypeImpl(m.declaringType())) || serverAbsent(m.returnType)
                }.getOrDefault(false)
            } ||
            body.findAll(FieldAccessExpr::class.java).any { access ->
                runCatching {
                    val f = access.resolve()
                    (f.isField && serverAbsent(ReferenceTypeImpl(f.asField().declaringType().asReferenceType()))) || serverAbsent(f.type)
                }.getOrDefault(false)
            }
    }

    /** Whether loading [type]'s erasure on the 26.1.2 server needs a class the server does not ship. */
    private fun serverAbsent(type: ResolvedType): Boolean = when {
        type.isPrimitive || type.isVoid -> false
        type.isArray -> serverAbsent(type.asArrayType().componentType)
        type.isTypeVariable -> type.asTypeParameter().bounds.any { serverAbsent(it.type) }
        type.isReferenceType -> type.asReferenceType().let { reference ->
            (listOf(reference.qualifiedName) + reference.allAncestors.map { it.qualifiedName }).any { name -> SERVER_ABSENT.any(name::startsWith) }
        }
        else -> true
    }

    private fun holderMethodName(method: MethodDeclaration): String =
        "modporterClient" + method.nameAsString.replaceFirstChar { it.uppercaseChar() }

    /** `@EventBusSubscriber(Dist.CLIENT)`: the server never registers the class. */
    private fun clientOnlySubscriber(annotation: AnnotationExpr): Boolean {
        val value = when (annotation) {
            is SingleMemberAnnotationExpr -> annotation.memberValue
            is NormalAnnotationExpr -> annotation.pairs.singleOrNull { it.nameAsString == "value" }?.value
            else -> null
        } ?: return false
        val sides = if (value is ArrayInitializerExpr) value.values.toList() else listOf(value)
        return sides.isNotEmpty() && sides.all { it is FieldAccessExpr && it.nameAsString == "CLIENT" || it is NameExpr && it.nameAsString == "CLIENT" }
    }
}
