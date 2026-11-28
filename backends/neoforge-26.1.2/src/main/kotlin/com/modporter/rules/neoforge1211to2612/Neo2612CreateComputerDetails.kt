package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.resolution.TypeSolver
import com.modporter.platforms.neoforge.ResolvedSourceModule

/** Keep CC:Tweaked's item detail registry and give it the registry access of the originating level. */
internal class Neo2612CreateComputerDetails(
    private val enabled: Boolean,
    sourceModules: () -> List<ResolvedSourceModule>
) {
    private val bound by lazy {
        val modules = sourceModules()
        Neo2612CreateSourceSnapshot.matchesSourceClass(modules, SOURCE_API, "1.116.1", DETAIL_REGISTRY,
            "e1170738b5c3a628e9497ab29391b13c50eb212d3591d4d74520f14b1f419ff4") &&
            Neo2612CreateSourceSnapshot.matchesSourceClass(modules, SOURCE_API, "1.116.1", DETAIL_FIELDS,
                "cf875c2c0954d7f16046f7f831c4da6a3fb497126fb40030ddfaf15e85527f65")
    }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val name = owner.fullyQualifiedName.orElse("").removePrefix(IMPLEMENTATION)
        val sites = SITES[name] ?: return emptyList()
        require(bound) { "Create's source CC:Tweaked item detail API differs from the reviewed 1.116.1 API" }

        val actions = mutableListOf<() -> Unit>()
        val calls = unit.findAll(MethodCallExpr::class.java)
        val details = calls.filter { call ->
            val registry = call.scope.orElse(null) as? FieldAccessExpr
            call.nameAsString in DETAIL_METHODS && call.arguments.size == 1 && registry?.nameAsString == "ITEM_STACK" &&
                registry.resolve().asField().declaringType().qualifiedName == DETAIL_FIELDS &&
                Neo2612Resolution.method(call, types).declaringType().qualifiedName == DETAIL_REGISTRY
        }
        require(details.size == sites.details) { "Create's CC:Tweaked item detail calls changed in $name" }
        val registries = when {
            name in setOf("ComputerUtil", "ComputerBehaviour") -> "registries"
            name.startsWith("luaObjects.") -> "this.registries"
            else -> LEVEL_REGISTRIES
        }
        details.forEach { call ->
            actions += { call.arguments.addFirst(StaticJavaParser.parseExpression(registries)) }
        }

        val utilities = calls.filter { call ->
            call.nameAsString in UTILITIES && call.scope.orElse(null)?.toString() == "ComputerUtil" &&
                Neo2612Resolution.method(call, types).declaringType().qualifiedName == IMPLEMENTATION + "ComputerUtil"
        }
        require(utilities.size == sites.utilities) { "Create's item detail utility calls changed in $name" }
        utilities.forEach { call -> actions += { call.addArgument(StaticJavaParser.parseExpression(registries)) } }
        if (name == "ComputerUtil") {
            val declarations = owner.methods.filter { it.nameAsString in UTILITIES }
            require(declarations.size == 4 && declarations.all { it.isPublic && it.isStatic })
            declarations.forEach { method -> actions += { method.addParameter(PROVIDER, "registries") } }
        }

        val constructors = unit.findAll(ObjectCreationExpr::class.java).filter { call ->
            val target = call.type.nameAsString
            if (target !in CARRIERS || target == "PackageOrderLuaObject") return@filter false
            call.resolve().declaringType().qualifiedName == IMPLEMENTATION + "luaObjects." + target
        }
        require(constructors.size == sites.constructors) { "Create's registry-carrying Lua objects changed in $name" }
        constructors.forEach { call -> actions += { call.addArgument(StaticJavaParser.parseExpression(registries)) } }

        if (name == "ComputerBehaviour") {
            val provider = constructors.single().findAncestor(LambdaExpr::class.java).orElseThrow()
            val registration = provider.parentNode.orElseThrow() as MethodCallExpr
            val registry = registration.scope.orElseThrow().asFieldAccessExpr()
            require(registration.nameAsString == "addProvider" && registration.arguments.single() === provider &&
                registry.nameAsString == "ITEM_STACK" && registry.resolve().asField().declaringType().qualifiedName == DETAIL_FIELDS &&
                provider.parameters.map { it.nameAsString } == listOf("out", "stack") &&
                provider.parameters.all { it.type.isUnknownType })
            // The target detail provider receives the same lookup supplied by the caller of getDetails.
            actions += { provider.parameters.add(1, Parameter(UnknownType(), "registries")) }
        }

        if (owner.nameAsString in CARRIERS) {
            val constructor = owner.constructors.single()
            val existing = owner.nameAsString == "PackageOrderLuaObject"
            require(owner.getFieldByName("registries").isEmpty &&
                (!existing || constructor.parameters.last().nameAsString == "registries" &&
                    constructor.parameters.last().type.resolve().describe() == PROVIDER))
            actions += {
                val field = StaticJavaParser.parseBodyDeclaration("private final $PROVIDER registries;")
                owner.members.add(owner.members.indexOf(constructor), field)
                if (!existing) constructor.addParameter(PROVIDER, "registries")
                constructor.body.addStatement(StaticJavaParser.parseStatement("this.registries = registries;"))
            }
        }

        if (name == "luaObjects.PackageLuaObject") {
            val reads = calls.filter { it.toString() == LEVEL_REGISTRIES }
            require(reads.size == 4) { "Create's package registry access changed" }
            // Postbox and Frogport events carry a package with a null edit owner. The producing peripheral still has a level.
            reads.forEach { call -> actions += { check(call.replace(StaticJavaParser.parseExpression("this.registries"))) } }
        }
        return actions
    }

    private data class Sites(val details: Int = 0, val utilities: Int = 0, val constructors: Int = 0)

    companion object {
        const val SOURCE_API = "cc.tweaked:cc-tweaked-1.21.1-forge-api"
        const val TARGET_API = "cc.tweaked:cc-tweaked-26.1.2-forge-api:1.120.0"
        private const val IMPLEMENTATION = "com.simibubi.create.compat.computercraft.implementation."
        private const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        private const val LEVEL_REGISTRIES = "blockEntity.getLevel().registryAccess()"
        private const val DETAIL_REGISTRY = "dan200.computercraft.api.detail.DetailRegistry"
        private const val DETAIL_FIELDS = "dan200.computercraft.api.detail.VanillaDetailRegistries"
        private val DETAIL_METHODS = setOf("getDetails", "getBasicDetails")
        private val UTILITIES = setOf("list", "getItemDetail", "bigItemStackToLuaTableFilter")
        private val CARRIERS = setOf("PackageLuaObject", "PackageOrderLuaObject", "LuaItemStack", "LuaBigItemStack")
        private val SITES = mapOf(
            "ComputerUtil" to Sites(details = 4),
            "ComputerBehaviour" to Sites(constructors = 1),
            "luaObjects.LuaItemStack" to Sites(details = 1),
            "luaObjects.LuaBigItemStack" to Sites(details = 1),
            "luaObjects.PackageLuaObject" to Sites(utilities = 2, constructors = 1),
            "luaObjects.PackageOrderLuaObject" to Sites(details = 3, constructors = 1),
            "peripherals.FrogportPeripheral" to Sites(utilities = 2, constructors = 1),
            "peripherals.PackagerPeripheral" to Sites(utilities = 2, constructors = 2),
            "peripherals.PostboxPeripheral" to Sites(utilities = 2, constructors = 1),
            "peripherals.RepackagerPeripheral" to Sites(utilities = 2, constructors = 3),
            "peripherals.RedstoneRequesterPeripheral" to Sites(details = 1),
            "peripherals.StockTickerPeripheral" to Sites(details = 2, utilities = 4),
            "peripherals.TableClothShopPeripheral" to Sites(details = 2)
        )
    }
}
