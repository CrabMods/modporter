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
import com.github.javaparser.ast.type.WildcardType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PlannedChangesAwarePass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * In 1.19.2 ChunkGenerator owns the StructureSet registry and receives the
 * raw seed and RandomState. On 1.20.1 it receives an independent structure
 * state. Transfer the empty start/reference protocol as a pair: no attempt
 * to recreate an opaque state from the seed. Keep every original body.
 */
internal object Forge1192FixedBiomeGenerator : PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 fixed biome generator"
    override val order = 33
    const val ID = "forge1192-fixed-biome-generator"
    override val registeredRuleIds = setOf(ID)

    private const val structureState = "net.minecraft.world.level.chunk.ChunkGeneratorStructureState"
    private const val oldRegistry = "net.minecraft.core.Registry"
    private const val structureSet = "net.minecraft.world.level.levelgen.structure.StructureSet"
    private const val chunkBase = "net.minecraft.world.level.chunk.ChunkGenerator"
    private const val oldRandom = "net.minecraft.world.level.levelgen.RandomState"
    private const val nextRegistry = "net.minecraft.core.registries.Registries"

    private val required = setOf(
        chunkBase, structureState, oldRandom, "com.mojang.serialization.Codec",
        "com.mojang.serialization.codecs.RecordCodecBuilder",
        "net.minecraft.core.Holder", "net.minecraft.core.RegistryAccess",
        "net.minecraft.world.level.biome.Biome", "net.minecraft.world.level.biome.FixedBiomeSource",
        "net.minecraft.world.level.chunk.ChunkAccess", "net.minecraft.world.level.StructureManager",
        "net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager",
        "net.minecraft.world.level.WorldGenLevel"
    )
    private val direct = setOf(oldRegistry, "net.minecraft.core.Holder", "net.minecraft.server.MinecraftServer",
        "net.minecraft.world.level.biome.Biome", "net.minecraft.world.level.biome.Biomes",
        "net.minecraft.world.level.dimension.LevelStem", "net.minecraft.world.level.dimension.DimensionType")
    private val builtins = setOf("java.lang.Override", "java.util.Optional", oldRegistry, structureSet, nextRegistry)
    private val registration = setOf("net.minecraftforge.registries.DeferredRegister", "net.minecraftforge.registries.RegistryObject")
    private val owners = required + direct + builtins + registration
    private val bindingNames = owners.map { it.substringAfterLast('.') }.toSet() + setOf(
        "net", "java", "mpStructures", "mpSeed", "mpAccess"
    )

    private const val beforeType = "ChunkGeneratorStructureState"
    private val affected = setOf("createStructures", "createReferences")
    private val generatorKeys = setOf("CHUNK_GENERATOR", "CHUNK_GENERATOR_REGISTRY")
    private val generated = setOf("mpSeed", "mpAccess", "mpStructures")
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

    private fun potential(text: String): Boolean {
        if (beforeType !in text || "createStructures" !in text) return false
        val unit = runCatching { parse(text) }.getOrNull() ?: return true
        return unit.findAll(MethodDeclaration::class.java).any { method ->
            method.nameAsString == "createStructures" && method.parameters.any {
                it.type.isClassOrInterfaceType && it.type.asClassOrInterfaceType().nameAsString == beforeType
            }
        }
    }

    private data class Span(val offset: Int, val original: String, val next: String, val line: Int, val reason: String)
    private class Plan(val file: Path, val text: String) {
        val edits = mutableListOf<Span>()
        private val lines = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        private fun offset(node: Node): Int {
            val pos = node.begin.orElseThrow()
            return lines[pos.line - 1] + pos.column - 1
        }

        fun replace(node: Node, original: String, next: String, reason: String) {
            val at = offset(node)
            require(original.isNotEmpty() && text.startsWith(original, at))
            edits += Span(at, original, next, node.begin.orElseThrow().line, reason)
        }
        fun newLine(node: Node): String {
            val line = node.begin.orElseThrow().line
            val indent = text.substring(lines[line - 1], offset(node))
            require(indent.all { it == ' ' || it == '\t' })
            return (if (text.substring(0, offset(node)).endsWith("\r\n" + indent)) "\r\n" else "\n") + indent
        }

        fun changes() = edits.sortedBy { it.offset }.map {
            Change(file, it.line, it.reason, it.original, it.next, Confidence.HIGH, ID)
        }
        fun result(): String {
            var prior = text.length
            val out = StringBuilder(text)
            for (edit in edits.sortedByDescending { it.offset }) {
                val end = edit.offset + edit.original.length
                require(end <= prior)
                out.replace(edit.offset, end, edit.next)
                prior = edit.offset
            }
            return out.toString().also { parse(it) }
        }
    }

    private fun checkFile(unit: CompilationUnit, text: String, needs: Set<String>) {
        require("\\u" !in text && unit.packageDeclaration.isPresent)
        require(unit.imports.none { it.isStatic || it.isAsterisk })
        val imports = unit.imports.map { it.nameAsString }
        require(imports.map { it.substringAfterLast('.') }.distinct().size == imports.size)
        require(imports.containsAll(needs) && imports.none { it.substringAfterLast('.') in bindingNames && it !in owners })
        require(unit.findAll(SimpleName::class.java).none { it.identifier in generated })
        require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in bindingNames })
        require(unit.findAll(Parameter::class.java).none { it.nameAsString in bindingNames })
        require(unit.findAll(TypePatternExpr::class.java).none { it.nameAsString in bindingNames })
        require(unit.findAll(TypeParameter::class.java).none { it.nameAsString in bindingNames })
        require(unit.findAll(AnnotationExpr::class.java).none { it.name.identifier == "Mixin" })
    }

    private fun CompilationUnit.onlyClass(): ClassOrInterfaceDeclaration {
        val type = types.single().asClassOrInterfaceDeclaration()
        require(!type.isInterface && type.typeParameters.isEmpty() && type.implementedTypes.isEmpty())
        return type
    }

    private fun MethodCallExpr.check(name: String, size: Int): MethodCallExpr {
        require(nameAsString == name && typeArguments.isEmpty && arguments.size == size)
        return this
    }
    private fun LambdaExpr.simpleParameter(): String {
        val parameter = parameters.single()
        require(parameter.type.isUnknownType && parameter.annotations.isEmpty() && !parameter.isVarArgs)
        return parameter.nameAsString
    }

    private data class Binding(val id: String, val name: String, val codec: String)

    private fun checkOverride(type: ClassOrInterfaceDeclaration, name: String, parameters: List<String>): MethodDeclaration {
        val method = type.getMethodsByName(name).single()
        require(method.isPublic && !method.isStatic && !method.isNative && method.type.isVoidType &&
            method.typeParameters.isEmpty() && method.receiverParameter.isEmpty &&
            method.annotations.single().nameAsString == "Override")
        require(method.parameters.map { it.typeAsString } == parameters)
        require(method.parameters.none { it.isVarArgs || it.annotations.isNotEmpty() })
        require(method.parameters.map { it.nameAsString }.distinct().size == parameters.size)
        require(method.body.orElseThrow().statements.isEmpty())
        return method
    }

    private fun generator(unit: CompilationUnit, plan: Plan): Binding {
        checkFile(unit, plan.text, required)
        val generator = unit.onlyClass()
        val id = generator.nameAsString
        require(generator.isPublic && !generator.isAbstract && generator.extendedTypes.single().asString() == "ChunkGenerator")
        require(unit.findAll(TypeDeclaration::class.java).size == 1 && generator.annotations.isEmpty())
        require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        require(unit.findAll(SimpleName::class.java).none { it.identifier in setOf(
            "commonCodec", "structureSets", "structureOverrides", "StructureSet", "possibleStructureSets", "createState") })
        require(unit.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == beforeType } == 1)
        val stateImport = unit.imports.single { it.nameAsString == structureState }
        require(unit.findAll(SimpleName::class.java).count { it.identifier == beforeType } == 1)

        val create = checkOverride(generator, "createStructures", listOf(
            "RegistryAccess", beforeType, "StructureManager", "ChunkAccess", "StructureTemplateManager"))
        checkOverride(generator, "createReferences", listOf("WorldGenLevel", "StructureManager", "ChunkAccess"))
        val templates = create.parameters.last().name
        plan.replace(stateImport.name, structureState, structureSet, "Carry the native structure-set registry type instead of the modern state")
        plan.replace(create.parameters[1].type, beforeType, "RandomState", "Keep the empty structure-start override on the older virtual slot")
        plan.replace(templates, templates.identifier, templates.identifier + ", long mpSeed", "Accept the native structure seed without consuming it")

        val ctor = generator.constructors.single()
        val parameter = ctor.parameters.single()
        val slot = parameter.nameAsString
        require(ctor.isPublic && ctor.annotations.isEmpty() && ctor.typeParameters.isEmpty() && ctor.receiverParameter.isEmpty)
        require(parameter.typeAsString == "Holder<Biome>" && !parameter.isVarArgs &&
            parameter.annotations.isEmpty() && parameter.modifiers.isEmpty())
        require(ctor.body.statements.size == 2)
        val init = ctor.body.statements.first().asExplicitConstructorInvocationStmt()
        require(!init.isThis && init.expression.isEmpty && init.typeArguments.isEmpty)
        val fixed = init.arguments.single().asObjectCreationExpr()
        require(fixed.type.asString() == "FixedBiomeSource" && fixed.scope.isEmpty && fixed.typeArguments.isEmpty &&
            fixed.arguments.single().asNameExpr().nameAsString == slot)
        val store = ctor.body.statements[1].asExpressionStmt().expression.asAssignExpr()
        require(store.operator == AssignExpr.Operator.ASSIGN && store.value.asNameExpr().nameAsString == slot)
        val field = store.target.asFieldAccessExpr()
        require(field.scope.isThisExpr && field.scope.asThisExpr().typeName.isEmpty)
        val holder = generator.fields.single { f -> f.variables.any { it.nameAsString == field.nameAsString } }
        require(holder.isPrivate && holder.isFinal && !holder.isStatic &&
            holder.variables.single().typeAsString == "Holder<Biome>" && holder.variables.single().initializer.isEmpty)
        plan.replace(parameter.type, "Holder", "$oldRegistry<StructureSet> mpStructures, Holder",
            "Bind the native structure registry to this generator instance")
        plan.replace(fixed, "new", "mpStructures, java.util.Optional.empty(), new",
            "Pass through all available structure sets without a generator override")

        val codec = generator.fields.single { f -> f.variables.any { it.typeAsString == "Codec<$id>" } }
        require(codec.isStatic && codec.isFinal && codec.isPublic)
        val value = codec.variables.single()
        val getter = generator.getMethodsByName("codec").single()
        require(!getter.isStatic && getter.annotations.single().nameAsString == "Override" &&
            getter.parameters.isEmpty() && getter.typeAsString == "Codec<? extends ChunkGenerator>" &&
            getter.body.orElseThrow().statements.single().asReturnStmt().expression.orElseThrow()
                .asNameExpr().nameAsString == value.nameAsString)
        val root = value.initializer.orElseThrow().asMethodCallExpr().check("create", 1)
        require(root.scope.orElseThrow().asNameExpr().nameAsString == "RecordCodecBuilder")
        val lambda = root.arguments.single().asLambdaExpr()
        val row = lambda.simpleParameter()
        val apply = lambda.expressionBody.orElseThrow().asMethodCallExpr().check("apply", 2)
        val reference = apply.arguments[1].asMethodReferenceExpr()
        require(reference.identifier == "new" && reference.typeArguments.isEmpty && reference.scope.toString() == id &&
            apply.arguments[0].asNameExpr().nameAsString == row)
        val group = apply.scope.orElseThrow().asMethodCallExpr().check("group", 1)
        require(group.scope.orElseThrow().asNameExpr().nameAsString == row)
        val forGetter = group.arguments.single().asMethodCallExpr().check("forGetter", 1)
        val access = forGetter.arguments.single().asLambdaExpr()
        val read = access.expressionBody.orElseThrow().asFieldAccessExpr()
        require(read.nameAsString == field.nameAsString && read.scope.asNameExpr().nameAsString == access.simpleParameter())
        val key = forGetter.scope.orElseThrow().asMethodCallExpr().check("fieldOf", 1)
        val owner = key.scope.orElseThrow().asFieldAccessExpr()
        require(owner.scope.asNameExpr().nameAsString == "Biome" && owner.nameAsString == "CODEC" &&
            key.arguments.single().isStringLiteralExpr)
        plan.replace(group, "$row.group", "commonCodec($row).and",
            "Read the structure registry from native RegistryOps without adding any serialized fields")
        return Binding(id, unit.packageDeclaration.orElseThrow().nameAsString + "." + id, value.nameAsString)
    }

    // Explicit Java callers need the same structure registry used by the codec.
    // Capture the existing access exactly once *at* the original biome lookup;
    // do not call registryAccess twice or reach into global server state.
    private fun caller(unit: CompilationUnit, creation: ObjectCreationExpr, binding: Binding, plan: Plan) {
        checkFile(unit, plan.text, direct + binding.name)
        val outer = unit.onlyClass()
        require(outer.isFinal && outer.extendedTypes.isEmpty())
        require(creation.type.asString() == binding.id && creation.typeArguments.isEmpty &&
            creation.scope.isEmpty && creation.anonymousClassBody.isEmpty)
        val arg = creation.arguments.single().asNameExpr()
        val stem = creation.parent() as ObjectCreationExpr
        require(stem.type.asString() == "LevelStem" && stem.typeArguments.isEmpty && stem.scope.isEmpty &&
            stem.anonymousClassBody.isEmpty && stem.arguments.size == 2 && stem.arguments[1] === creation)
        val dimension = stem.arguments[0].asNameExpr().nameAsString
        val assignment = stem.parent() as VariableDeclarator
        require(assignment.typeAsString == "LevelStem" && assignment.initializer.orElse(null) === stem)
        val declaration = assignment.parent() as VariableDeclarationExpr
        require(declaration.variables.single() === assignment)
        val stmt = declaration.parent() as ExpressionStmt
        val body = stmt.parent() as BlockStmt
        val method = body.parent() as MethodDeclaration
        require(method.isStatic && method.typeParameters.isEmpty() && method.parent() === outer)
        val at = body.statements.indexOfFirst { it === stmt }
        require(at > 0)
        val prior = body.statements[at - 1].asExpressionStmt()
        val lookup = prior.expression.asVariableDeclarationExpr()
        val biome = lookup.variables.single()
        require(biome.typeAsString == "Holder<Biome>" && biome.nameAsString == arg.nameAsString &&
            lookup.modifiers.isEmpty() && lookup.annotations.isEmpty())
        val entry = biome.initializer.orElseThrow().asMethodCallExpr().check("getHolderOrThrow", 1)
        require(entry.arguments.single().asFieldAccessExpr().scope.asNameExpr().nameAsString == "Biomes")
        val registry = entry.scope.orElseThrow().asMethodCallExpr().check("registryOrThrow", 1)
        val key = registry.arguments.single().asFieldAccessExpr()
        require(key.nameAsString == "BIOME_REGISTRY" && key.scope.asNameExpr().nameAsString == "Registry")
        val access = registry.scope.orElseThrow().asMethodCallExpr().check("registryAccess", 0)
        val receiver = access.scope.orElseThrow().asNameExpr().nameAsString

        fun bound(name: String, expected: String) {
            val locals = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString == name }
            val params = method.findAll(Parameter::class.java).filter { it.nameAsString == name }
            require(locals.size + params.size == 1)
            require(method.findAll(TypePatternExpr::class.java).none { it.nameAsString == name })
            if (locals.isEmpty()) {
                val p = params.single()
                require(p.parent() === method && p.typeAsString == expected && !p.isVarArgs)
            } else {
                val variable = locals.single()
                val local = variable.parent() as VariableDeclarationExpr
                val index = body.statements.indexOfFirst { it === local.parent() }
                require(index in 0 until (at - 1) && variable.typeAsString == expected &&
                    variable.initializer.isPresent && local.variables.size == 1)
            }
        }
        bound(receiver, "MinecraftServer")
        bound(dimension, "Holder<DimensionType>")
        plan.replace(prior, "Holder", "final var mpAccess = $receiver.registryAccess();" + plan.newLine(prior) + "Holder",
            "Retain access from the existing biome registry lookup")
        plan.replace(access, "$receiver.registryAccess()", "mpAccess", "Use the captured registry view exactly once")
        plan.replace(arg, arg.nameAsString,
            "mpAccess.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY), " + arg.nameAsString,
            "Use the same registry context to construct this level stem")
    }

    private val dispatchMembers = setOf("CODEC", "DIRECT_CODEC", "REGISTRY_CODEC")
    private val dynamicOps = setOf("RegistryOps", "DynamicOps", "JsonOps", "NbtOps", "JavaOps")
    private val codecTypes = setOf("Codec", "MapCodec", "Decoder", "Encoder", "MapDecoder", "MapEncoder")
    private val codecCarriers = setOf("ChunkGenerator", "LevelStem", "WorldDimensions", "WorldPreset", "WorldGenSettings")

    // A registration exposes the supplier through the global polymorphic
    // codec as well as the field and the deferred handle. A caller can ask
    // for ChunkGenerator.CODEC or LevelStem.CODEC without ever spelling its
    // implementation. Those paths do not prove a structure-set registry.
    private fun closeDispatch(
        peer: CompilationUnit, binding: Binding, registered: FieldAccessExpr, declaration: CompilationUnit
    ) {
        val isGenerator = peer.types.any { it.nameAsString == binding.id }
        require(peer.imports.none { it.isStatic && it.name.identifier in dispatchMembers })
        for (ref in peer.findAll(FieldAccessExpr::class.java)) {
            if (ref.nameAsString !in dispatchMembers || ref === registered) continue
            require(isGenerator && ref.nameAsString == "CODEC" &&
                ref.scope.isNameExpr && ref.scope.asNameExpr().nameAsString == "Biome")
        }
        require(peer.findAll(NameExpr::class.java).none {
            it.nameAsString in dispatchMembers && !(isGenerator && it.nameAsString == binding.codec)
        })
        require(peer.findAll(SimpleName::class.java).none { it.identifier in dynamicOps })
        if (peer === declaration) return
        val roles = peer.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString in codecTypes }
        for (role in roles) {
            val owner = role.parent()
            if (isGenerator && role.nameAsString == "Codec" &&
                ((owner is VariableDeclarator && owner.nameAsString == binding.codec) ||
                    (owner is MethodDeclaration && owner.nameAsString == "codec"))) continue
            require(role.typeArguments.isPresent && role.typeArguments.get().isNotEmpty() &&
                role.findAll(WildcardType::class.java).isEmpty() &&
                role.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString in codecCarriers })
        }
    }

    // The target's commonCodec needs RegistryOps. A codec passed to
    // JsonOps, copied to another field, or used by an arbitrary consumer
    // has no proven structure-set lookup. Recognize the Forge registration
    // edge only; the public RegistryObject must not be read in the graph.
    private fun checkRegistration(
        ref: NameExpr, codecArg: ClassOrInterfaceType, unit: CompilationUnit, binding: Binding,
        graph: Collection<CompilationUnit>, text: String
    ) {
        checkFile(unit, text, setOf(binding.name, oldRegistry, chunkBase, "com.mojang.serialization.Codec") + registration)
        val host = unit.onlyClass()
        require(host.isPublic && host.annotations.isEmpty() && host.extendedTypes.isEmpty() &&
            host.members.size == host.fields.size && host.fields.size == 2)
        val fields = host.fields.map { declaration ->
            require(declaration.isPublic && declaration.isStatic && declaration.isFinal && declaration.annotations.isEmpty())
            declaration.variables.single()
        }
        require(fields.none { it.nameAsString == binding.id })
        val owner = fields.first()
        require(owner.type.toString() == "DeferredRegister<Codec<? extends ChunkGenerator>>")
        val deferred = owner.initializer.orElseThrow().asMethodCallExpr().check("create", 2)
        require(deferred.scope.orElseThrow().asNameExpr().nameAsString == "DeferredRegister")
        val key = deferred.arguments.first().asFieldAccessExpr()
        require(key.scope.asNameExpr().nameAsString == "Registry" && key.nameAsString == "CHUNK_GENERATOR_REGISTRY")
        val use = ref.parent() as FieldAccessExpr
        require(use.scope === ref && use.nameAsString == binding.codec)
        val supplier = (use.parent() as ExpressionStmt).parent() as LambdaExpr
        require(supplier.parameters.isEmpty() && supplier.expressionBody.orElseThrow() === use)
        val call = (supplier.parent() as MethodCallExpr).check("register", 2)
        require(call.scope.orElseThrow().asNameExpr().nameAsString == owner.nameAsString &&
            call.arguments.first().isStringLiteralExpr && call.arguments.last() === supplier)
        val holder = call.parent() as VariableDeclarator
        require(fields.drop(1).any { it === holder } && holder.initializer.orElseThrow() === call &&
            holder.type.toString() == "RegistryObject<Codec<${binding.id}>>" &&
            holder.type.findAll(ClassOrInterfaceType::class.java).any { it === codecArg })
        require(graph.sumOf { u -> u.findAll(SimpleName::class.java).count {
            it.identifier == holder.nameAsString
        } } == 1)
        // Closing the RegistryObject alone does not close the supplier: getEntries()
        // also hands out its object. Accept the bus attachment, not a second
        // registration, field capture, method reference or any registry reader.
        val stated = owner.name
        val registrar = call.scope.orElseThrow().asNameExpr().name
        val registry = key.name
        val qualified = unit.packageDeclaration.orElseThrow().nameAsString + "." + host.nameAsString
        for (peer in graph) {
            closeDispatch(peer, binding, use, unit)
            require(peer.findAll(TypeDeclaration::class.java).none {
                it.nameAsString == host.nameAsString && it !== host
            })
            require(peer.imports.none { it.isStatic && (it.nameAsString == qualified ||
                it.nameAsString.startsWith(qualified + ".") || it.name.identifier in generatorKeys) })
            for (name in peer.findAll(SimpleName::class.java)) {
                if (name.identifier in generatorKeys) require(name === registry)
                if (name.identifier != owner.nameAsString || name === stated || name === registrar) continue
                val edge = name.parent() as FieldAccessExpr
                require(edge.name === name && edge.scope.asNameExpr().nameAsString == host.nameAsString)
                require(peer.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == qualified })
                val attach = (edge.parent() as MethodCallExpr).check("register", 1)
                require(attach.scope.orElseThrow() === edge && attach.arguments.single().isNameExpr &&
                    (attach.parent() as ExpressionStmt).expression === attach)
            }
        }
    }

    private fun checkGraph(units: Map<Path, CompilationUnit>, file: Path, binding: Binding,
                           graph: Map<Path, String>, plans: MutableMap<Path, Plan>) {
        val blockedNames = bindingNames + binding.id
        for ((path, unit) in units) {
            // The native protected getter is package-accessible. A peer
            // in the same package can expose it as Object or a method
            // reference, with no CODEC read or codec-typed declaration.
            if (unit.packageDeclaration.orElse(null)?.nameAsString == chunkBase.substringBeforeLast('.')) {
                require(unit.findAll(MethodCallExpr::class.java).none {
                    it.nameAsString == "codec" && it.arguments.isEmpty()
                })
                require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == "codec" })
            }
            require(unit.findAll(TypeDeclaration::class.java).none { peer ->
                peer.nameAsString in blockedNames && !(path == file && peer === unit.types.single())
            })
            require(unit.findAll(AnnotationExpr::class.java).none { mixin ->
                mixin.name.identifier == "Mixin" && (!mixin.isSingleMemberAnnotationExpr ||
                    !mixin.asSingleMemberAnnotationExpr().memberValue.isClassExpr ||
                    mixin.findAll(SimpleName::class.java).any { it.identifier in blockedNames })
            })
            require(unit.findAll(MethodCallExpr::class.java).none { it.nameAsString in affected })
            require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier in affected })
            require(unit.findAll(StringLiteralExpr::class.java).none {
                it.asString() == binding.id || binding.name in it.asString() || it.asString() in affected
            })
            require(unit.imports.none { it.isStatic && (it.nameAsString == binding.name ||
                it.nameAsString.startsWith(binding.name + ".")) })
            require(unit.findAll(FieldAccessExpr::class.java).none { it.nameAsString == binding.id })
            val constructs = unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == binding.id }
            if (path == file) {
                require(constructs.isEmpty() &&
                    unit.findAll(MethodReferenceExpr::class.java).count { it.identifier == "new" } == 1)
                require(unit.findAll(MethodDeclaration::class.java).count { it.nameAsString in affected } == 2)
                require(unit.findAll(ClassExpr::class.java).none {
                    it.type.findAll(ClassOrInterfaceType::class.java).any { t -> t.nameAsString == binding.id }
                })
                require(unit.findAll(NameExpr::class.java).count { it.nameAsString == binding.codec } == 1)
                require(unit.findAll(FieldAccessExpr::class.java).none {
                    it.nameAsString == binding.codec && !(it.nameAsString == "CODEC" && it.scope.toString() == "Biome")
                })
                require(unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == "codec" })
                require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == "codec" })
                continue
            }
            require(unit.findAll(MethodDeclaration::class.java).none { it.nameAsString in affected })
            require(unit.findAll(TypeParameter::class.java).none { it.nameAsString == binding.id })
            val mentions = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == binding.id }
            val fields = unit.findAll(NameExpr::class.java).filter { it.nameAsString == binding.id }
            val extra = mentions.filterNot { ref -> constructs.any { it.type === ref } }
            if (fields.isNotEmpty() || extra.isNotEmpty()) {
                checkRegistration(fields.single(), extra.single(), unit, binding, units.values, graph.getValue(path))
            }
            if (fields.isNotEmpty() || mentions.isNotEmpty()) {
                require(unit.imports.any { it.nameAsString == binding.name && !it.isStatic && !it.isAsterisk })
                require(unit.findAll(MethodReferenceExpr::class.java).none {
                    it.identifier == "new" && binding.id in it.scope.toString()
                })
            }
            if (constructs.isNotEmpty()) {
                val plan = Plan(path, graph.getValue(path))
                caller(unit, constructs.single(), binding, plan)
                plans[path] = plan
            }
        }
    }

    /**
     * Validate only diagnostics rederived by these non-Java planners. In particular,
     * neither a pass name nor a matching error count exempts an arbitrary handoff.
     */
    private fun verifyDiagnostics(root: Path, prior: List<PassResult>, registration: Int) {
        val build = listOf(Forge1192VersionProperties, Forge1192GradlePins)
        prior.forEachIndexed { index, row ->
            require(row.skipped.isEmpty() && row.fallbacks.isEmpty() && row.hiddenRuleChanges.isEmpty())
            if (row.passName != Forge1192RegistryOwners.name) require(row.refusals.isEmpty())
            if (row.errors.isNotEmpty()) {
                val planner = build.single { it.name == row.passName }
                require(index < registration && row.changes.isEmpty() &&
                    prior.count { it.passName == row.passName } == 1)
                val observed = planner.analyze(root, prior.take(index))
                require(row == observed.copy(registeredRuleIds = planner.registeredRuleIds))
            }
        }
    }

    /**
     * Ordinary apply sees the preceding writes in order. Recompute each visible
     * Java plan on exactly that view, not as disjoint afterimages of the same
     * file. No Java byte from an unverified change record enters this graph.
     */
    private fun preview(root: Path, before: Map<Path, String>, prior: List<PassResult>): Map<Path, String> {
        val deferred = Forge1192DeferredGeneratorKey
        val scalars = Forge1192WorldGenScalars
        val owners = Forge1192RegistryOwners
        val levels = Forge1192DragonFightReads
        val ids = setOf(deferred.ID, Forge1192WorldRegistryKeys.ID)
        if (prior.none { result -> result.changes.any { it.ruleId in ids } }) return before
        require(prior.first().passName == Forge1192HistoricalBuildDispatch.name)
        val registration = prior.single { it.passName == deferred.name }
        val registries = prior.single { it.passName == owners.name }
        verifyDiagnostics(root, prior, prior.indexOf(registration))

        val order = listOf(deferred.name, scalars.name, owners.name, levels.name)
        val steps = prior.filter { it.passName in order }
        val sequence = steps.map { it.passName }
        require(sequence == order.filter { it in sequence })
        val java = prior.flatMap { it.changes }.filter { it.file.toString().endsWith(".java") }
        require(java == steps.flatMap { it.changes })
        val main = root.resolve("src/main/java")
        require(java.isNotEmpty() && java.all { change ->
            change.confidence == Confidence.HIGH && change.file in before &&
                change.file.normalize() == change.file && change.file.startsWith(main)
        })

        val projected = before.toMutableMap()
        fun merge(row: PassResult, files: Map<Path, String>) {
            require(files.keys == row.changes.map { it.file }.toSet())
            projected.putAll(files)
        }
        val (observed, files) = deferred.preview(root)
        require(registration == observed.copy(registeredRuleIds = deferred.registeredRuleIds))
        require(registration.changes.all {
            it.ruleId == deferred.ID && it.before == "Registries.CHUNK_GENERATOR" &&
                it.after == "Registry.CHUNK_GENERATOR_REGISTRY"
        })
        merge(registration, files)

        steps.singleOrNull { it.passName == scalars.name }?.let { row ->
            val (plan, edits) = scalars.preview(root, projected)
            require(row == plan.copy(registeredRuleIds = scalars.registeredRuleIds))
            merge(row, edits)
        }
        val staged = owners.replay(root, projected, registries)
        require(registries.changes.all { it.ruleId in owners.registeredRuleIds })
        require(staged.keys.none { it in files })
        require(Forge1192RegistryReadContext.conflict(projected, Forge1192WorldRegistryKeys.owners) == null)
        merge(registries, staged)

        steps.singleOrNull { it.passName == levels.name }?.let { row ->
            val (plan, edits) = levels.preview(root, projected)
            require(row == plan.copy(registeredRuleIds = levels.registeredRuleIds))
            merge(row, edits)
        }
        require(Forge1192JavaSources.snapshotWithPeers(root) == before)
        return projected
    }

    private fun run(root: Path, write: Boolean, prior: List<PassResult> = emptyList()): PassResult {
        val main = Forge1192JavaSources.readSources(root)
        val candidates = main.filterValues(::potential)
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        val file = candidates.keys.first()
        fun hold(message: String) = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, file, 1, message)))
        if (candidates.size != 1) return hold("Need a single closed generator family")
        val graph = Forge1192JavaSources.snapshotWithPeers(root) ?: return hold("Need an unlinked Java source graph")
        if (main.any { (path, text) -> graph[path] != text } ||
            Forge1192NativeOwnerCensus.conflict(root, owners) != null)
            return hold("Unstable files or shadowed generator ABI")
        val plans = linkedMapOf(file to Plan(file, graph.getValue(file)))
        var verifiedInput = false
        val output = runCatching {
            require(!write || prior.isEmpty())
            val view = if (prior.isEmpty()) graph else preview(root, graph, prior)
            require(view.getValue(file) == graph.getValue(file))
            verifiedInput = true
            val units = view.mapValues { parse(it.value) }
            val binding = generator(units.getValue(file), plans.getValue(file))
            checkGraph(units, file, binding, view, plans)
            require(main.keys.containsAll(plans.keys))
            plans.mapValues { it.value.result() }
        }.getOrElse {
            if (!verifiedInput && prior.isNotEmpty())
                return hold("Cannot verify fixed-biome input from preceding passes; check earlier diagnostics and planned registry changes")
            return hold("Unverified fixed-biome codec, structure body, constructor use or generator dispatch")
        }
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, graph, output))
            return hold("Generator sources changed before publication")
        return PassResult(name, plans.values.flatMap { it.changes() })
    }

    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) =
        run(projectDir, false, precedingResults)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
}
