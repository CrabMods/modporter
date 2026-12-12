package com.modporter.rules.forge1122to1165

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Plan automatic subscriber metadata. No listener body, registration code or GUI is generated. */
internal object AutomaticSubscriberRoutes {
    const val TARGET = "MODPORTER_FORGE1122_AUTOMATIC_SUBSCRIBER_TARGET_ABI"
    const val MARKERS = "MODPORTER_FORGE1122_AUTOMATIC_SUBSCRIBER_DIST_API"
    private const val AUTO = "EventBusSubscriber"
    private val identifier = Regex("[a-z][a-z0-9_]{1,63}")
    private const val REGISTRY = "net.minecraftforge.event.RegistryEvent"
    // These legacy families carry a new MOD marker in the target generation.
    // This set is a deny-only floor, never authorization to write on a guessed bus.
    private val special = setOf(REGISTRY, "net.minecraftforge.client.event.ModelRegistryEvent",
        "net.minecraftforge.client.event.ColorHandlerEvent", "net.minecraftforge.client.event.ModelBakeEvent",
        "net.minecraftforge.client.event.TextureStitchEvent", "net.minecraftforge.client.event.sound.SoundLoadEvent")

    fun inspect(
        unit: CompilationUnit,
        listeners: List<AnnotationExpr>,
        root: Path,
        route: (Set<String>) -> NativeSubscriberRouteAbi.Bus,
    ): List<Forge1122NativePlayerPositionAlias.Rename> {
        if (listeners.isEmpty()) return emptyList()
        val declarations = unit.findAll(AnnotationExpr::class.java).filter { it.name.identifier == AUTO }
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }
        val ordinary = imports.map { it.nameAsString }
        val parameters = listeners.mapNotNull { (it.parentNode.orElse(null) as? MethodDeclaration)?.parameters?.singleOrNull() }
        val moved = parameters.mapNotNull { parameter ->
            val spelling = parameter.type.asString().substringBefore('<')
            val outer = spelling.substringBefore('.')
            val named = ordinary.singleOrNull { it.substringAfterLast('.') == outer }
            val path = if (named == null) spelling else named + spelling.removePrefix(outer)
            val resolved = runCatching { parameter.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            special.firstOrNull { family ->
                path == family || path.startsWith("$family.") || resolved == family ||
                    resolved?.startsWith("$family.") == true
            }
        }
        require(REGISTRY !in moved) {
            "Registry listeners require a dedicated registration proof; moving SubscribeEvent alone loses the mod bus"
        }
        if (declarations.isEmpty()) {
            require(moved.isEmpty()) { "Manual mod-bus listener needs a registration proof" }
            return emptyList()
        }
        val explicitSide = declarations.any { annotation ->
            annotation.isSingleMemberAnnotationExpr ||
                annotation.isNormalAnnotationExpr && annotation.asNormalAnnotationExpr().pairs.any { it.nameAsString == "value" }
        }
        if (!explicitSide && moved.isEmpty()) return emptyList()

        val auto = declarations.singleOrNull() as? NormalAnnotationExpr
            ?: error("Expected one explicit native automatic subscriber")
        require(NativeSubscriberRouteAbi.OWNER in ordinary && auto.nameAsString == AUTO &&
            auto.resolve().qualifiedName == NativeSubscriberRouteAbi.OWNER) { "Unproved automatic subscriber owner" }
        val owner = auto.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            ?: error("Automatic subscriber must be a class")
        require(unit.types.singleOrNull() === owner && owner.isPublic && !owner.isInterface &&
            owner.extendedTypes.isEmpty() && owner.implementedTypes.isEmpty() &&
            owner.typeParameters.isEmpty() && owner.annotations.size == 1) {
            "Additional type markers, side stripping or inherited subscribers require a separate proof"
        }
        require(auto.pairs.size == 2 && auto.pairs.map { it.nameAsString }.toSet() == setOf("modid", "value")) {
            "Only explicit automatic owner and side metadata are supported"
        }
        val id = auto.pairs.single { it.nameAsString == "modid" }.value
        require(id is StringLiteralExpr && identifier.matches(id.value) || id is FieldAccessExpr && id.scope is NameExpr) {
            "Expected an unchanged literal or direct owner mod id"
        }
        val side = auto.pairs.single { it.nameAsString == "value" }.value as? FieldAccessExpr
            ?: error("Expected exactly one physical subscriber side")
        val qualifier = side.scope as? NameExpr ?: error("Expected imported native side")
        val sourceSide = side.nameAsString
        require(qualifier.nameAsString == "Side" && sourceSide in setOf("CLIENT", "SERVER") &&
            runCatching { qualifier.resolve() }.isFailure) { "Unproved native physical side qualifier" }
        require(ordinary.none { it.substringAfterLast('.') == "Dist" } &&
            ordinary.count { it.substringAfterLast('.') == "Side" } == 1 &&
            ordinary.count { it.substringAfterLast('.') == AUTO } == 1) { "Conflicting automatic subscriber import" }
        val sideImport = imports.single { it.nameAsString == NativeSubscriberRouteAbi.OLD_SIDE }
        require(unit.imports.none { it.isAsterisk || it.isStatic } &&
            unit.findAll(SimpleName::class.java).none { name ->
                name.identifier == "Dist" || name.identifier == "Side" && name !== qualifier.name ||
                    name.identifier == AUTO
            }) { "A subscriber type escapes, is shadowed, or collides with a target name" }
        val guarded = mutableMapOf(
            "net.minecraftforge.fml.common" to mutableSetOf("Mod", "Mod\$EventBusSubscriber", "Mod\$EventBusSubscriber\$Bus"),
            "net.minecraftforge.fml.relauncher" to mutableSetOf("Side"),
            "net.minecraftforge.api.distmarker" to mutableSetOf("Dist"),
        )
        val events = listeners.map { listener ->
            val function = listener.parentNode.orElse(null) as? MethodDeclaration
                ?: error("Expected a subscriber method")
            require(function.parentNode.orElse(null) === owner && function.isPublic && function.isStatic &&
                function.type.isVoidType && function.parameters.size == 1 && function.typeParameters.isEmpty() &&
                function.body.isPresent && function.annotations.singleOrNull() === listener)
            val parameter = function.parameters.single()
            val type = parameter.type as? ClassOrInterfaceType ?: error("Expected a direct native event")
            require(!parameter.isVarArgs && parameter.annotations.isEmpty() && type.typeArguments.isEmpty)
            val outer = type.nameWithScope.substringBefore('.')
            val imported = ordinary.single { it.substringAfterLast('.') == outer }
            val suffix = type.nameWithScope.removePrefix(outer)
            require(imported.startsWith("net.minecraftforge.") && type.resolve().asReferenceType().qualifiedName == imported + suffix) {
                "Subscriber event type is not the imported native event"
            }
            require(sourceSide != "SERVER" || !imported.startsWith("net.minecraftforge.client.")) {
                "A client declaration cannot become a dedicated-server subscription"
            }
            val binary = imported + suffix.replace('.', '$')
            val pkg = imported.substringBeforeLast('.')
            guarded.getOrPut(pkg) { mutableSetOf() }.addAll(listOf(outer, binary.substringAfterLast('.')))
            binary
        }.toSet()
        Forge1122NativeOwnerSourceGuard.check(root, guarded)
        val bus = route(events)
        val nextSide = if (sourceSide == "CLIENT") "CLIENT" else "DEDICATED_SERVER"
        return listOf(
            Forge1122NativePlayerPositionAlias.Rename(sideImport.name.range.orElseThrow(),
                NativeSubscriberRouteAbi.OLD_SIDE, NativeSubscriberRouteAbi.DIST),
            Forge1122NativePlayerPositionAlias.Rename(side.range.orElseThrow(), "Side.$sourceSide",
                "Dist.$nextSide, bus = $AUTO.Bus.${bus.name}"),
        )
    }
}
