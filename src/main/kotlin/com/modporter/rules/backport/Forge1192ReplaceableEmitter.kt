package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * A non-air, replaceable, non-interacting emitter on a closed native block
 * construction path. 1.19.2 stores the replaceable bit on the material,
 * not on Properties. Keep both collision flags, drops and the light function.
 * Never infer a solid or replaceable property for arbitrary world states.
 */
internal object Forge1192ReplaceableEmitter : Pass {
    override val name = "Forge 1.19.2 collisionless replaceable emitter"
    override val order = 60
    const val ID = "forge1192-replaceable-emitter"
    override val registeredRuleIds = setOf(ID)

    private const val behavior = "net.minecraft.world.level.block.state.BlockBehaviour"
    private const val block = "net.minecraft.world.level.block.Block"
    private const val entity = "net.minecraft.world.level.block.BaseEntityBlock"
    private const val water = "net.minecraft.world.level.block.SimpleWaterloggedBlock"
    private const val registry = "net.minecraftforge.registries.DeferredRegister"
    private const val result = "net.minecraftforge.registries.RegistryObject"
    private const val keys = "net.minecraftforge.registries.ForgeRegistries"
    private const val mat = "net.minecraft.world.level.material."
    // Public Material(color, liquid, solid, blocksMotion, solidBlocking,
    // flammable, replaceable, pushReaction). The builder cannot clear
    // solidBlocking outside its package. Do not reuse Material.AIR identity.
    private const val native = "new net.minecraft.world.level.material.Material(" +
        "net.minecraft.world.level.material.MaterialColor.NONE, false, false, false, " +
        "false, false, true, net.minecraft.world.level.material.PushReaction.NORMAL)"
    private val shape = setOf(
        "net.minecraft.world.level.block.state.BlockState", "net.minecraft.world.level.BlockGetter",
        "net.minecraft.core.BlockPos", "net.minecraft.world.phys.shapes.CollisionContext",
        "net.minecraft.world.phys.shapes.VoxelShape", "net.minecraft.world.phys.shapes.Shapes"
    )
    private val owners = shape + setOf(behavior, block, entity, water, registry, result, keys,
        mat + "Material", mat + "MaterialColor", mat + "PushReaction")
    private val reserved = owners.map { it.substringAfterLast('.') }.toSet() +
        setOf("Properties", "Override", "net")
    private fun Node.parent() = parentNode.orElseThrow()
    private fun parse(text: String): CompilationUnit {
        require(text.none(Character::isIdentifierIgnorable))
        val result = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true)).parse(text)
        require(result.isSuccessful)
        val unit = result.result.orElseThrow()
        require(unit.findAll(SimpleName::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) })
        return unit
    }

    private fun factories(unit: CompilationUnit) =
        unit.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "of" && call.arguments.isEmpty() &&
                call.scope.orElse(null)?.toString() == "BlockBehaviour.Properties"
        }

    private fun candidate(text: String): Boolean {
        if ("BlockBehaviour" !in text || "replaceable" !in text) return false
        val unit = runCatching { parse(text) }.getOrNull() ?: return true
        return factories(unit).isNotEmpty() &&
            (unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == "replaceable" } ||
                unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "replaceable" })
    }

    private fun CompilationUnit.imported(name: String) =
        imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == name }

    private fun type(unit: CompilationUnit, text: String, blocked: Set<String>): ClassOrInterfaceDeclaration {
        require("\\u" !in text && '\r' !in text.replace("\r\n", "") && unit.packageDeclaration.isPresent)
        require(unit.imports.none { it.isStatic || it.isAsterisk })
        val imports = unit.imports.map { it.nameAsString }
        require(imports.map { it.substringAfterLast('.') }.distinct().size == imports.size)
        require(imports.none { it.substringAfterLast('.') in reserved && it !in owners })
        require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in blocked })
        require(unit.findAll(Parameter::class.java).none { it.nameAsString in blocked })
        require(unit.findAll(TypeParameter::class.java).none { it.nameAsString in blocked })
        require(unit.findAll(TypePatternExpr::class.java).none { it.nameAsString in blocked })
        require(unit.findAll(TypeDeclaration::class.java).size == 1)
        require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        val klass = unit.types.single().asClassOrInterfaceDeclaration()
        require(klass.isPublic && !klass.isAbstract && !klass.isInterface && klass.typeParameters.isEmpty())
        require(klass.annotations.isEmpty())
        return klass
    }

    private fun graph(units: Collection<CompilationUnit>, blocked: Set<String>) {
        for (unit in units) {
            require(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in reserved })
            require(unit.findAll(AnnotationExpr::class.java).none { a ->
                a.name.identifier == "Mixin" && (!a.isSingleMemberAnnotationExpr ||
                    !a.asSingleMemberAnnotationExpr().memberValue.isClassExpr ||
                    a.findAll(SimpleName::class.java).any { it.identifier in blocked })
            })
        }
    }

    private fun emptyShape(method: MethodDeclaration) {
        require(method.isPublic && !method.isStatic && !method.isNative && method.typeParameters.isEmpty())
        require(method.annotations.single().nameAsString == "Override" && method.type.asString() == "VoxelShape")
        require(method.parameters.none { it.isVarArgs } &&
            method.parameters.map { it.type.asString() } == listOf("BlockState", "BlockGetter", "BlockPos", "CollisionContext"))
        val returned = method.body.orElseThrow().statements.single().asReturnStmt().expression.orElseThrow()
        val call = returned.asMethodCallExpr()
        require(call.nameAsString == "empty" && call.typeArguments.isEmpty && call.arguments.isEmpty() &&
            call.scope.orElseThrow().asNameExpr().nameAsString == "Shapes")
    }

    private fun custom(
        name: String,
        unit: CompilationUnit,
        units: Map<Path, CompilationUnit>,
        source: Map<Path, String>
    ) {
        val (file, declaration) = units.entries.single { (_, peer) ->
            peer.findAll(TypeDeclaration::class.java).any { it.nameAsString == name }
        }
        val blocked = reserved + name
        val owner = type(declaration, source.getValue(file), blocked)
        require(owner.nameAsString == name && declaration.imported(entity))
        val qualified = declaration.packageDeclaration.orElseThrow().nameAsString + "." + name
        require(unit.imported(qualified) && name !in reserved)
        require(owner.extendedTypes.single().asString() == "BaseEntityBlock")
        if (owner.implementedTypes.isNotEmpty()) {
            require(owner.implementedTypes.single().asString() == "SimpleWaterloggedBlock" &&
                declaration.imported(water))
        }
        require(shape.all { declaration.imported(it) })
        require(owner.members.none { it.isInitializerDeclaration })
        val ctor = owner.constructors.single()
        require(ctor.isPublic && ctor.typeParameters.isEmpty() && ctor.annotations.isEmpty())
        val p = ctor.parameters.single()
        require(!p.isVarArgs && p.annotations.isEmpty() && p.type.asString() == "Properties")
        val init = ctor.body.statements.first().asExplicitConstructorInvocationStmt()
        require(!init.isThis && init.expression.isEmpty && init.typeArguments.isEmpty)
        require(init.arguments.single().asNameExpr().nameAsString == p.nameAsString)
        require(ctor.findAll(NameExpr::class.java).count { it.nameAsString == p.nameAsString } == 1)
        for (n in listOf("getShape", "getCollisionShape")) emptyShape(owner.getMethodsByName(n).single())
        // Only the native defaults may decide this block's material,
        // collision/cache flags and replacement. Other behavior stays in place.
        val reservedMethods = setOf(
            "canBeReplaced", "getMaterial", "isAir", "isSolid", "isSolidRender", "isSolidBlocking",
            "isCollisionShapeFullBlock", "getPistonPushReaction", "getMapColor", "isFlammable",
            "getLightBlock", "getLightEmission", "getDrops", "getLootTable", "getOcclusionShape",
            "isViewBlocking", "isSuffocating", "isRedstoneConductor", "isValidSpawn", "blocksMotion"
        )
        require(owner.methods.none { it.nameAsString in reservedMethods })
        require(declaration.findAll(ClassOrInterfaceType::class.java).none {
            it.nameAsString in setOf("Material", "MaterialColor", "PushReaction")
        })
        graph(units.values, blocked)
    }

    private fun register(
        field: FieldDeclaration,
        producer: ClassOrInterfaceDeclaration,
        name: String,
        unit: CompilationUnit,
        creation: ObjectCreationExpr
    ) {
        require(unit.imported(block) && unit.imported(registry) && unit.imported(result) && unit.imported(keys))
        require(field.isStatic && field.isFinal && field.annotations.isEmpty())
        val member = field.variables.single()
        require(member.type.asString() == "RegistryObject<$name>")
        val call = member.initializer.orElseThrow().asMethodCallExpr()
        require(call.nameAsString == "register" && call.typeArguments.isEmpty && call.arguments.size == 2)
        require(call.arguments.first().isStringLiteralExpr)
        val supplier = call.arguments.last().asLambdaExpr()
        require(supplier.parameters.isEmpty() && supplier.expressionBody.orElseThrow() === creation)
        val deferred = call.scope.orElseThrow().asNameExpr().nameAsString
        val declaration = producer.fields.single { f -> f.variables.any { it.nameAsString == deferred } }
        require(declaration.isStatic && declaration.isFinal && declaration.annotations.isEmpty())
        require(declaration.end.orElseThrow().isBefore(field.begin.orElseThrow()))
        val bus = declaration.variables.single()
        require(bus.type.asString() == "DeferredRegister<Block>")
        val make = bus.initializer.orElseThrow().asMethodCallExpr()
        require(make.nameAsString == "create" && make.typeArguments.isEmpty && make.arguments.size == 2)
        require(make.scope.orElseThrow().asNameExpr().nameAsString == "DeferredRegister")
        val key = make.arguments.first().asFieldAccessExpr()
        require(key.scope.asNameExpr().nameAsString == "ForgeRegistries" && key.nameAsString == "BLOCKS")
        require(make.arguments.last().let { it.isStringLiteralExpr || it.isFieldAccessExpr })
    }

    private fun verifyFactory(
        creation: ObjectCreationExpr,
        producer: ClassOrInterfaceDeclaration,
        unit: CompilationUnit,
        units: Map<Path, CompilationUnit>,
        source: Map<Path, String>
    ) {
        val name = creation.type.nameAsString
        require(creation.type.asString() == name && creation.arguments.size == 1 && creation.scope.isEmpty &&
            creation.typeArguments.isEmpty && creation.anonymousClassBody.isEmpty)
        if (name == "Block") {
            require(unit.imported(block))
        } else {
            require(producer.typeParameters.isEmpty())
            require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString == name })
            require(unit.findAll(TypeParameter::class.java).none { it.nameAsString == name })
            custom(name, unit, units, source)
        }
        when (val outer = creation.parent()) {
            is ReturnStmt -> {
                val body = outer.parent() as BlockStmt
                require(body.statements.single() === outer)
                val factory = body.parent() as MethodDeclaration
                require(factory.parent() === producer && factory.isPublic && factory.isStatic &&
                    factory.annotations.isEmpty() && factory.typeParameters.isEmpty() &&
                    factory.parameters.isEmpty() && factory.type.asString() == name)
            }
            is ExpressionStmt -> {
                val field = creation.findAncestor(FieldDeclaration::class.java).orElseThrow()
                require(field.parent() === producer)
                register(field, producer, name, unit, creation)
            }
            else -> error("Unproved construction site")
        }
    }

    private fun MethodCallExpr.advance(method: String, size: Int): MethodCallExpr {
        val chain = parent() as MethodCallExpr
        require(chain.nameAsString == method && chain.scope.orElseThrow() === this &&
            chain.arguments.size == size && chain.typeArguments.isEmpty)
        return chain
    }

    private data class Edit(val text: String, val change: Change)

    private fun plan(
        path: Path,
        text: String,
        units: Map<Path, CompilationUnit>,
        source: Map<Path, String>
    ): Edit {
        val unit = units.getValue(path)
        val producer = type(unit, text, reserved)
        require(producer.extendedTypes.isEmpty() && producer.implementedTypes.isEmpty() && unit.imported(behavior))
        require(unit.findAll(MethodReferenceExpr::class.java).none {
            it.identifier in setOf("replaceable", "of") && it.scope.toString().contains("Properties")
        })
        val seed = factories(unit).single()
        require(seed.typeArguments.isEmpty)
        val owner = seed.scope.orElseThrow().asFieldAccessExpr()
        require(owner.nameAsString == "Properties" && owner.scope.asNameExpr().nameAsString == "BlockBehaviour")
        val marker = seed.advance("noCollission", 0).advance("noOcclusion", 0).advance("replaceable", 0)
        val light = marker.advance("noLootTable", 0).advance("lightLevel", 1)
        val argument = light.arguments.single().asLambdaExpr()
        val parameter = argument.parameters.single()
        require(parameter.type.isUnknownType && !parameter.isVarArgs && parameter.annotations.isEmpty())
        val value = argument.expressionBody.orElseThrow().asIntegerLiteralExpr()
        require(value.value in (0..15).map { it.toString() })
        val creation = light.parent() as ObjectCreationExpr
        require(creation.arguments.single() === light)
        verifyFactory(creation, producer, unit, units, source)
        require(unit.findAll(MethodCallExpr::class.java).count { it.nameAsString == "replaceable" } == 1)
        val lines = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        val pos = seed.name.begin.orElseThrow()
        val start = lines[pos.line - 1] + pos.column - 1
        val limit = marker.end.orElseThrow().let { lines[it.line - 1] + it.column }
        val old = text.substring(start, limit)
        // The whole span moves one property into Material; no comment,
        // user expression, getter, optional guard or other flag can disappear.
        require(Regex("""of\(\)\s*\.noCollission\(\)\s*\.noOcclusion\(\)\s*\.replaceable\(\)""").matches(old))
        val next = "of($native)" + old.removePrefix("of()").removeSuffix(".replaceable()").trimEnd()
        val out = text.replaceRange(start, limit, next)
        val reread = parse(out)
        require(factories(reread).isEmpty())
        val proof = reread.findAll(ObjectCreationExpr::class.java).single { it.type.nameWithScope == mat + "Material" }
        require(proof.toString() == native)
        val parent = proof.parent() as MethodCallExpr
        require(parent.arguments.single() === proof && parent.nameAsString == "of" &&
            parent.scope.orElseThrow().toString() == owner.toString())
        val glow = parent.advance("noCollission", 0).advance("noOcclusion", 0)
            .advance("noLootTable", 0).advance("lightLevel", 1)
        require(glow.arguments.single().toString() == argument.toString())
        return Edit(out, Change(path, pos.line,
            "Use an explicit non-air, non-solid, replaceable material; retain collision flags, no drops and light",
            old, next, Confidence.HIGH, ID))
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val main = Forge1192JavaSources.readSources(root)
        val entries = main.filterValues(::candidate)
        if (entries.isEmpty()) return PassResult(name, emptyList())
        fun hold(message: String) = PassResult(name, emptyList(), refusals =
            listOf(RuleRefusal(ID, entries.keys.first(), 1, message)))
        val peers = Forge1192JavaSources.snapshotWithPeers(root) ?: return hold("Unlinked emitter sources required")
        if (main.any { (path, text) -> peers[path] != text } ||
            Forge1192NativeOwnerCensus.conflict(root, owners) != null)
            return hold("Shadowed material, block, registry or unstable emitter graph")
        val plans = runCatching {
            val units = peers.mapValues { parse(it.value) }
            graph(units.values, reserved)
            entries.mapValues { (path, text) -> plan(path, text, units, peers) }
        }.getOrElse { return hold("Unproved collision shape, replaceability, emitter flags or registration path") }
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, peers, plans.mapValues { it.value.text }))
            return hold("Emitter graph changed before publication")
        return PassResult(name, plans.values.map { it.change })
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
}
