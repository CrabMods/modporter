package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.resolution.TypeSolver
import com.modporter.platforms.neoforge.ResolvedSourceModule

/** Keep CC:Tweaked's item detail registry and give it the registry access of the originating level. */
internal class Neo2612ComputerDetails(
    private val enabled: Boolean,
    sourceModules: () -> List<ResolvedSourceModule>,
    private val units: Collection<CompilationUnit> = emptyList()
) {
    private val bound by lazy {
        val modules = sourceModules()
        Neo2612LibraryApiSurfaces.matchesSourceClass(
            modules, SOURCE_API, "1.116.1", DETAIL_REGISTRY,
            "e1170738b5c3a628e9497ab29391b13c50eb212d3591d4d74520f14b1f419ff4"
        ) && Neo2612LibraryApiSurfaces.matchesSourceClass(
            modules, SOURCE_API, "1.116.1", DETAIL_FIELDS,
            "cf875c2c0954d7f16046f7f831c4da6a3fb497126fb40030ddfaf15e85527f65"
        )
    }

    private data class UtilityKey(val ownerFqn: String, val name: String, val paramCount: Int)
    private data class CarrierInfo(val fqn: String, val alreadyTakesRegistries: Boolean)

    private var cachedGraph: Pair<Set<UtilityKey>, Map<String, CarrierInfo>>? = null

    private fun detailGraph(types: TypeSolver, fallbackUnit: CompilationUnit): Pair<Set<UtilityKey>, Map<String, CarrierInfo>> {
        cachedGraph?.let { return it }
        val scopeUnits = units.ifEmpty { listOf(fallbackUnit) }
        val utilityKeys = linkedSetOf<UtilityKey>()
        val carrierMap = linkedMapOf<String, CarrierInfo>()

        fun hasBlockEntityField(decl: ClassOrInterfaceDeclaration): Boolean =
            decl.getFieldByName("blockEntity").isPresent ||
                runCatching { decl.resolve().allFields.any { it.name == "blockEntity" } }.getOrDefault(false)

        fun isNullableBlockEntityCarrier(decl: ClassOrInterfaceDeclaration): Boolean {
            if (decl.constructors.size != 1) return false
            val fqn = decl.fullyQualifiedName.orElse(null) ?: return false
            if (!hasBlockEntityField(decl)) return true
            // A Lua object whose constructor accepts null for blockEntity (e.g. from DetailProvider) cannot rely on blockEntity.getLevel().
            return scopeUnits.any { u ->
                u.findAll(ObjectCreationExpr::class.java).any { creation ->
                    creation.type.nameAsString == decl.nameAsString &&
                        runCatching { creation.resolve().declaringType().qualifiedName == fqn }.getOrDefault(false) &&
                        creation.arguments.any { it.isNullLiteralExpr }
                }
            }
        }

        fun recordCarrier(decl: ClassOrInterfaceDeclaration) {
            val fqn = decl.fullyQualifiedName.orElse(null) ?: return
            val ctor = decl.constructors.singleOrNull() ?: return
            val existing = ctor.parameters.lastOrNull()?.let {
                it.nameAsString == "registries" && runCatching { it.type.resolve().describe() == PROVIDER }.getOrDefault(false)
            } == true
            carrierMap[fqn] = CarrierInfo(fqn, existing)
        }

        for (u in scopeUnits) {
            if (u.imports.none { it.nameAsString == DETAIL_FIELDS }) continue
            for (decl in u.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = decl.fullyQualifiedName.orElse(null) ?: continue
                for (method in decl.methods) {
                    val callsDetail = method.findAll(MethodCallExpr::class.java).any { isDetailCall(it, types) }
                    if (callsDetail && method.isPublic && method.isStatic) {
                        val lastIsProvider = method.parameters.lastOrNull()?.let {
                            runCatching { it.type.resolve().describe() == PROVIDER }.getOrDefault(false)
                        } == true
                        if (!lastIsProvider) {
                            utilityKeys += UtilityKey(fqn, method.nameAsString, method.parameters.size)
                        }
                    } else if (callsDetail && isNullableBlockEntityCarrier(decl)) {
                        recordCarrier(decl)
                    }
                }
                for (call in decl.findAll(MethodCallExpr::class.java)) {
                    if (!isAddProviderCall(call)) continue
                    val lambda = call.arguments.singleOrNull() as? LambdaExpr ?: continue
                    for (creation in lambda.findAll(ObjectCreationExpr::class.java)) {
                        val targetDecl = runCatching { creation.resolve().declaringType() }.getOrNull() ?: continue
                        val targetUnitDecl = scopeUnits.asSequence()
                            .flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java).asSequence() }
                            .firstOrNull { it.fullyQualifiedName.orElse(null) == targetDecl.qualifiedName }
                        if (targetUnitDecl != null && isNullableBlockEntityCarrier(targetUnitDecl)) {
                            recordCarrier(targetUnitDecl)
                        }
                    }
                }
            }
        }

        // Propagate carriers that call utility methods without having a non-null blockEntity.
        var changed = true
        while (changed) {
            changed = false
            for (u in scopeUnits) {
                for (decl in u.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val fqn = decl.fullyQualifiedName.orElse(null) ?: continue
                    if (fqn in carrierMap || !isNullableBlockEntityCarrier(decl)) continue
                    val callsUtility = decl.methods.any { method ->
                        !method.isStatic && method.findAll(MethodCallExpr::class.java).any { call ->
                            isUtilityCall(call, utilityKeys, types)
                        }
                    }
                    if (callsUtility) {
                        recordCarrier(decl)
                        changed = true
                    }
                }
            }
        }

        val result = utilityKeys to carrierMap
        if (units.isNotEmpty()) cachedGraph = result
        return result
    }

    private fun isDetailCall(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (call.nameAsString !in DETAIL_METHODS || call.arguments.size != 1) return false
        val registry = call.scope.orElse(null) as? FieldAccessExpr ?: return false
        if (registry.nameAsString != "ITEM_STACK") return false
        return runCatching {
            registry.resolve().asField().declaringType().qualifiedName == DETAIL_FIELDS &&
                Neo2612Resolution.method(call, types).declaringType().qualifiedName == DETAIL_REGISTRY
        }.getOrDefault(false)
    }

    private fun isAddProviderCall(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "addProvider" || call.arguments.size != 1) return false
        val registry = call.scope.orElse(null) as? FieldAccessExpr ?: return false
        if (registry.nameAsString != "ITEM_STACK") return false
        return runCatching {
            registry.resolve().asField().declaringType().qualifiedName == DETAIL_FIELDS
        }.getOrDefault(false)
    }

    private fun isUtilityCall(call: MethodCallExpr, utilityKeys: Set<UtilityKey>, types: TypeSolver): Boolean {
        if (utilityKeys.none { it.name == call.nameAsString && it.paramCount == call.arguments.size }) return false
        val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        return UtilityKey(resolved.declaringType().qualifiedName, call.nameAsString, call.arguments.size) in utilityKeys
    }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val ownerFqn = owner.fullyQualifiedName.orElse(null) ?: return emptyList()
        val (utilityKeys, carriers) = detailGraph(types, unit)
        if (utilityKeys.isEmpty() && carriers.isEmpty() &&
            unit.imports.none { it.nameAsString == DETAIL_FIELDS }) return emptyList()

        val calls = unit.findAll(MethodCallExpr::class.java)
        val details = calls.filter { isDetailCall(it, types) }
        val utilities = calls.filter { isUtilityCall(it, utilityKeys, types) }
        val utilityDecls = owner.methods.filter { method ->
            UtilityKey(ownerFqn, method.nameAsString, method.parameters.size) in utilityKeys
        }
        val constructors = unit.findAll(ObjectCreationExpr::class.java).filter { creation ->
            val resolvedFqn = runCatching { creation.resolve().declaringType().qualifiedName }.getOrNull() ?: return@filter false
            val info = carriers[resolvedFqn] ?: return@filter false
            !info.alreadyTakesRegistries
        }
        val providerCalls = calls.filter { isAddProviderCall(it) }
        val carrierInfo = carriers[ownerFqn]

        if (details.isEmpty() && utilities.isEmpty() && utilityDecls.isEmpty() &&
            constructors.isEmpty() && providerCalls.isEmpty() && carrierInfo == null) return emptyList()

        require(bound) { "Source CC:Tweaked item detail API differs from the reviewed 1.116.1 API" }
        val actions = mutableListOf<() -> Unit>()

        fun registriesExpr(node: com.github.javaparser.ast.Node): String {
            val inProvider = node.findAncestor(LambdaExpr::class.java).map { lambda ->
                val parentCall = lambda.parentNode.orElse(null) as? MethodCallExpr
                parentCall != null && isAddProviderCall(parentCall)
            }.orElse(false)
            if (inProvider) return "registries"
            val enclosingMethod = node.findAncestor(MethodDeclaration::class.java).orElse(null)
            if (enclosingMethod != null && UtilityKey(ownerFqn, enclosingMethod.nameAsString, enclosingMethod.parameters.size) in utilityKeys) {
                return "registries"
            }
            if (carrierInfo != null) return "this.registries"
            return LEVEL_REGISTRIES
        }

        details.forEach { call ->
            val expr = registriesExpr(call)
            actions += { call.arguments.addFirst(StaticJavaParser.parseExpression(expr)) }
        }
        utilities.forEach { call ->
            val expr = registriesExpr(call)
            actions += { call.addArgument(StaticJavaParser.parseExpression(expr)) }
        }
        utilityDecls.forEach { method ->
            actions += { method.addParameter(PROVIDER, "registries") }
        }
        constructors.forEach { call ->
            val expr = registriesExpr(call)
            actions += { call.addArgument(StaticJavaParser.parseExpression(expr)) }
        }
        for (registration in providerCalls) {
            val provider = registration.arguments.single() as? LambdaExpr ?: continue
            require(provider.parameters.map { it.nameAsString } == listOf("out", "stack") &&
                provider.parameters.all { it.type.isUnknownType }) {
                "Unexpected CC:Tweaked item detail provider lambda: $registration"
            }
            // The target detail provider receives the same lookup supplied by the caller of getDetails.
            actions += { provider.parameters.add(1, Parameter(UnknownType(), "registries")) }
        }

        if (carrierInfo != null) {
            val constructor = owner.constructors.single()
            require(owner.getFieldByName("registries").isEmpty) {
                "Registry-carrying Lua object $ownerFqn already declares registries"
            }
            actions += {
                val field = StaticJavaParser.parseBodyDeclaration("private final $PROVIDER registries;")
                owner.members.add(owner.members.indexOf(constructor), field)
                if (!carrierInfo.alreadyTakesRegistries) constructor.addParameter(PROVIDER, "registries")
                constructor.body.addStatement(StaticJavaParser.parseStatement("this.registries = registries;"))
            }
            val reads = calls.filter { it.toString() == LEVEL_REGISTRIES }
            // Postbox and Frogport events carry a package with a null edit owner. The producing peripheral still has a level.
            reads.forEach { call -> actions += { check(call.replace(StaticJavaParser.parseExpression("this.registries"))) } }
        }
        return actions
    }

    companion object {
        const val SOURCE_API = "cc.tweaked:cc-tweaked-1.21.1-forge-api"
        const val TARGET_API = "cc.tweaked:cc-tweaked-26.1.2-forge-api:1.120.0"
        private const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        private const val LEVEL_REGISTRIES = "blockEntity.getLevel().registryAccess()"
        private const val DETAIL_REGISTRY = "dan200.computercraft.api.detail.DetailRegistry"
        private const val DETAIL_FIELDS = "dan200.computercraft.api.detail.VanillaDetailRegistries"
        private val DETAIL_METHODS = setOf("getDetails", "getBasicDetails")
    }
}
