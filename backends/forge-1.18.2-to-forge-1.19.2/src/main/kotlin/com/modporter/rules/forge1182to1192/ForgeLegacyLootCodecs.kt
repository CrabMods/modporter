package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Atomically ports fully understood legacy loot serializers together with their unique native registration. */
internal class ForgeLegacyLootCodecs : Pass {
    override val name = "Forge legacy loot codec registration"
    override val order = 16
    private val serializer = "net.minecraftforge.common.loot.GlobalLootModifierSerializer"
    private val registry = "net.minecraftforge.event.RegistryEvent"
    private val registerEvent = "net.minecraftforge.registries.RegisterEvent"
    private val registryKey = "net.minecraftforge.registries.ForgeRegistries.Keys.GLOBAL_LOOT_MODIFIER_SERIALIZERS"
    private val location = "net.minecraft.resources.ResourceLocation"
    private val codec = "com.mojang.serialization.Codec"
    private val handle = "MODPORTER_LOOT_CODEC"
    private val legacy = "GlobalLootModifierSerializer"
    private val conditions = "LootItemCondition[]"
    private val dataResult = "com.mojang.serialization.DataResult"
    private val codecBuilder = "com.mojang.serialization.codecs.RecordCodecBuilder"
    private val gsonHelper = "net.minecraft.util.GsonHelper"

    private class Refusal : IllegalArgumentException()
    private class OpenSerializer : IllegalArgumentException()
    private fun ensure(ok: Boolean) { if (!ok) throw Refusal() }
    private fun <T> T?.verified(): T = this ?: throw Refusal()

    private data class Edit(val from: Int, val until: Int, val value: String)
    private data class Source(val file: Path, val text: String, val ast: CompilationUnit) {
        fun lineStart(p: Position): Int {
            var at = 0
            repeat(p.line - 1) { at = text.indexOf('\n', at) + 1 }
            return at
        }
        fun offset(p: Position) = lineStart(p) + p.column - 1
        fun locationOf(node: Node) = node.begin.orElseThrow()
        fun code(node: Node): String = node.range.orElseThrow().let { text.substring(offset(it.begin), offset(it.end) + 1) }
        fun edit(node: Node, value: String) = node.range.orElseThrow().let { Edit(offset(it.begin), offset(it.end) + 1, value) }
        fun explicit(qualified: String) =
            ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == qualified.substringAfterLast('.') }
                .singleOrNull()?.takeIf { it.nameAsString == qualified }
        fun safeNamespaces(): Boolean {
            val names = setOf("com", "net")
            return ast.findAll(TypeDeclaration::class.java).none { it.nameAsString in names } &&
                ast.findAll(TypeParameter::class.java).none { it.nameAsString in names } &&
                ast.findAll(Parameter::class.java).none { it.nameAsString in names } &&
                ast.findAll(VariableDeclarator::class.java).none { it.nameAsString in names }
        }
    }
    private data class Field(val name: String, val key: String)
    private data class Candidate(val source: Source, val owner: String, val qualified: String,
                                 val nested: ClassOrInterfaceDeclaration, val field: Field?)
    private data class Plan(val source: Source, val edits: List<Edit>, val changes: List<Change>)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parents = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = parents.last()
        if (parents.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val input = Files.walk(java).use { files -> files.sorted().filter {
            it.fileName.toString().endsWith(".java") && Files.isRegularFile(it, NOFOLLOW_LINKS)
        }.toList().associateWith(Files::readString) }
        val anchored = input.filterValues { serializer in it }
        if (anchored.isEmpty()) return PassResult(name, emptyList())
        val plan = try {
            val sources = anchored.map { (file, text) ->
                ensure(!Regex("\\r(?!\\n)").containsMatchIn(text))
                val parsed = parser.parse(text)
                ensure(parsed.isSuccessful)
                Source(file, text, parsed.result.orElseThrow())
            }.filter { it.explicit(serializer) != null }
            if (sources.isEmpty()) return PassResult(name, emptyList())
            val serializerSources = sources.filterNot { it.ast.findAll(MethodDeclaration::class.java).any(::isSubscriber) }
            val candidates = serializerSources.map(::candidate)
            ensure(candidates.isNotEmpty() && candidates.map { it.qualified }.distinct().size == candidates.size)
            val seen = mutableSetOf<String>()
            val registrations = sources.filter { it !in serializerSources }.map { subscriber(it, candidates, seen) }
            ensure(seen == candidates.map { it.qualified }.toSet())
            // An original nested serializer that escapes this atomic registration group is unsupported.
            for (candidate in candidates) {
                val handleUse = Regex("\\b" + Regex.escape(candidate.owner) + "\\s*\\.\\s*" +
                    Regex.escape(candidate.nested.nameAsString) + "\\b")
                ensure(input.values.sumOf { handleUse.findAll(it).count() } == 1)
            }
            candidates.map(::codecs) + registrations
        } catch (_: OpenSerializer) {
            return PassResult(name, emptyList(), skipped = listOf("Legacy loot serializer has externally visible Java ABI; codec conversion withheld"))
        } catch (_: Refusal) {
            return PassResult(name, emptyList(), skipped = listOf("Legacy loot serializer and registry sites do not form a proven closed codec conversion"))
        }
        if (apply) for (p in plan) {
            val out = p.edits.sortedByDescending(Edit::from).fold(p.source.text) { text, edit ->
                text.replaceRange(edit.from, edit.until, edit.value)
            }
            Files.writeString(p.source.file, out)
        }
        return PassResult(name, plan.flatMap(Plan::changes))
    }

    private fun isSubscriber(method: MethodDeclaration): Boolean =
        method.parameters.singleOrNull()?.typeAsString == "RegistryEvent.Register<$legacy<?>>"

    private fun candidate(src: Source): Candidate {
        ensure(src.safeNamespaces() && src.explicit("net.minecraftforge.common.loot.LootModifier") != null &&
            src.explicit("com.google.gson.JsonObject") != null && src.explicit(location) != null &&
            src.explicit("net.minecraft.world.level.storage.loot.predicates.LootItemCondition") != null &&
            src.ast.findAll(SimpleName::class.java).none { it.identifier == handle || it.identifier == "modporterLootLocation" })
        val owner = src.ast.types.filterIsInstance<ClassOrInterfaceDeclaration>()
            .singleOrNull { it.extendedTypes.singleOrNull()?.nameWithScope == "LootModifier" }.verified()
        val simple = owner.nameAsString
        val parentPackage = src.ast.packageDeclaration.orElse(null).verified().nameAsString
        val nested = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>()
            .singleOrNull { it.extendedTypes.singleOrNull()?.asString() == "$legacy<$simple>" }.verified()
        if (!nested.isPrivate) throw OpenSerializer()
        ensure(nested.isStatic && nested.members.size == 2 && owner.fields.none { it.isStatic } &&
            owner.members.filterIsInstance<InitializerDeclaration>().none { it.isStatic } &&
            owner.methods.none { it.nameAsString == "codec" } && !src.code(nested).contains("/*") && !src.code(nested).contains("//"))
        val read = nested.methods.singleOrNull { it.nameAsString == "read" && it.typeAsString == simple &&
            it.parameters.map { p -> p.typeAsString } == listOf("ResourceLocation", "JsonObject", conditions) }.verified()
        val write = nested.methods.singleOrNull { it.nameAsString == "write" && it.typeAsString == "JsonObject" &&
            it.parameters.singleOrNull()?.typeAsString == simple }.verified()
        val constructor = owner.constructors.singleOrNull().verified()
        val readRoot = read.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: throw Refusal()
        val created = readRoot.expression.orElse(null) as? ObjectCreationExpr ?: throw Refusal()
        ensure(created.type.nameWithScope == simple && created.anonymousClassBody.isEmpty &&
            (created.arguments.firstOrNull() as? NameExpr)?.nameAsString == read.parameters.last().nameAsString)
        val writerBody = write.body.orElse(null).verified()
        val field = when (created.arguments.size) {
            1 -> {
                ensure(constructor.parameters.singleOrNull()?.typeAsString == conditions &&
                    (writerBody.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.isNullLiteralExpr == true)
                null
            }
            2 -> {
                ensure(src.explicit(gsonHelper) != null &&
                    constructor.parameters.map { it.typeAsString } == listOf(conditions, "ResourceLocation"))
                val decode = created.arguments[1] as? ObjectCreationExpr ?: throw Refusal()
                ensure(decode.type.nameWithScope == "ResourceLocation" && decode.anonymousClassBody.isEmpty)
                val asString = decode.arguments.singleOrNull() as? MethodCallExpr ?: throw Refusal()
                val key = asString.arguments.getOrNull(1) as? StringLiteralExpr ?: throw Refusal()
                ensure(asString.nameAsString == "getAsString" && asString.scope.orElse(null)?.toString() == "GsonHelper" &&
                    asString.arguments.size == 2 && (asString.arguments[0] as? NameExpr)?.nameAsString == read.parameters[1].nameAsString)
                ensure(writerBody.statements.size == 3)
                val first = writerBody.statements[0] as? ExpressionStmt ?: throw Refusal()
                val variable = (first.expression as? VariableDeclarationExpr)?.variables?.singleOrNull().verified()
                val instance = write.parameters.single().nameAsString
                val json = variable.nameAsString
                fun normalized(t: String) = t.replace(Regex("\\s+"), "")
                ensure(variable.typeAsString == "JsonObject" &&
                    normalized(variable.initializer.orElse(null).verified().toString()) == "this.makeConditions($instance.conditions)")
                val call = (writerBody.statements[1] as? ExpressionStmt)?.expression as? MethodCallExpr ?: throw Refusal()
                val writeKey = call.arguments.firstOrNull() as? StringLiteralExpr ?: throw Refusal()
                ensure(call.nameAsString == "addProperty" && call.arguments.size == 2 &&
                    call.scope.orElse(null)?.toString() == json && writeKey.asString() == key.asString())
                val produce = call.arguments[1] as? MethodCallExpr ?: throw Refusal()
                val value = (produce.scope.orElse(null) as? FieldAccessExpr).verified()
                ensure(produce.nameAsString == "toString" && produce.arguments.isEmpty() && value.scope.toString() == instance &&
                    (writerBody.statements[2] as? ReturnStmt)?.expression?.orElse(null)?.toString() == json)
                val fieldName = value.nameAsString
                ensure(owner.fields.filter { it.isFinal && !it.isStatic }.flatMap { it.variables }.any {
                    it.nameAsString == fieldName && it.typeAsString == "ResourceLocation"
                })
                val ctorField = constructor.parameters[1].nameAsString
                ensure(constructor.body.statements.map { normalized(it.toString()) }.contains("this.$fieldName=$ctorField;"))
                Field(fieldName, key.toString())
            }
            else -> throw Refusal()
        }
        ensure(legacyNamesCovered(src, listOf(src.edit(nested, ""), src.edit(src.explicit(serializer).verified(), "")), legacy))
        ensure(legacyNamesCovered(src, listOf(src.edit(nested, "")), nested.nameAsString))
        return Candidate(src, simple, "$parentPackage.$simple", nested, field)
    }

    private fun legacyNamesCovered(source: Source, edits: List<Edit>, old: String) =
        source.ast.findAll(SimpleName::class.java).filter { it.identifier == old }.all { name ->
            val at = source.offset(name.begin.orElseThrow())
            edits.any { at in it.from until it.until }
        }

    private fun subscriber(source: Source, candidates: List<Candidate>, seen: MutableSet<String>): Plan {
        ensure(source.safeNamespaces() && source.explicit("net.minecraftforge.eventbus.api.SubscribeEvent") != null)
        val imports = source.ast.imports.filter { !it.isStatic && !it.isAsterisk }
        val importsBySimple = imports.groupBy { it.name.identifier }
        val old = source.explicit(serializer).verified()
        val oldRegistry = source.explicit(registry).verified()
        val packageName = source.ast.packageDeclaration.orElse(null).verified().nameAsString
        val methods = source.ast.findAll(MethodDeclaration::class.java).filter(::isSubscriber)
        ensure(methods.size == 1)
        val callback = methods.single()
        ensure(callback.isPublic && !callback.isSynchronized && callback.type.isVoidType &&
            callback.annotations.any { it.nameAsString == "SubscribeEvent" })
        val parameter = callback.parameters.single()
        val event = parameter.nameAsString
        val body = callback.body.orElse(null).verified()
        ensure(!parameter.isVarArgs && body.statements.isNotEmpty())
        val edits = mutableListOf(source.edit(old, ""), source.edit(oldRegistry, ""), source.edit(parameter.type, registerEvent))
        for (statement in body.statements) {
            val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: throw Refusal()
            val getRegistry = call.scope.orElse(null) as? MethodCallExpr ?: throw Refusal()
            val assignName = call.arguments.singleOrNull() as? MethodCallExpr ?: throw Refusal()
            val instance = assignName.scope.orElse(null) as? ObjectCreationExpr ?: throw Refusal()
            val type = instance.type.nameWithScope.split('.')
            ensure(type.size == 2 && call.nameAsString == "register" && getRegistry.nameAsString == "getRegistry" &&
                getRegistry.scope.orElse(null)?.toString() == event && getRegistry.arguments.isEmpty() &&
                assignName.nameAsString == "setRegistryName" && assignName.arguments.size == 2 &&
                instance.arguments.isEmpty() && instance.anonymousClassBody.isEmpty &&
                !source.code(call).contains("//") && !source.code(call).contains("/*"))
            val owner = type.first()
            val matchingImports = importsBySimple[owner].orEmpty()
            ensure(matchingImports.size <= 1 &&
                source.ast.findAll(TypeDeclaration::class.java).none { it.nameAsString == owner } &&
                source.ast.findAll(TypeParameter::class.java).none { it.nameAsString == owner })
            val resolved = matchingImports.singleOrNull()?.nameAsString ?: "$packageName.$owner"
            val candidate = candidates.singleOrNull { it.qualified == resolved && it.nested.nameAsString == type.last() }.verified()
            // A private nested serializer cannot be constructed from another compilation unit.
            // Do not let a merely parseable, but unattributed, cross-unit access authorize edits.
            ensure(source.file == candidate.source.file)
            ensure(seen.add(candidate.qualified))
            val first = source.code(assignName.arguments[0])
            val second = source.code(assignName.arguments[1])
            edits += source.edit(call, "$event.register($registryKey, new $location($first, $second), () -> $owner.$handle)")
        }
        ensure(legacyNamesCovered(source, edits, legacy) && legacyNamesCovered(source, edits, "RegistryEvent"))
        val before = source.locationOf(body)
        val first = source.locationOf(body.statements.first())
        val indent = source.text.substring(source.lineStart(first), source.offset(first))
        val eol = if ("\r\n" in source.text) "\r\n" else "\n"
        val separator = if (before.line < first.line && indent.all { it == ' ' || it == '\t' }) eol + indent else " "
        val at = source.offset(before) + 1
        edits += Edit(at, at, "${separator}if ($event.getRegistryKey() != $registryKey) return;")
        return Plan(source, edits, listOf(Change(source.file, before.line, "Register the codecs once under the original loot modifier ids",
            "Legacy Forge loot serializer registration", "Keyed Forge loot codec registration", Confidence.MEDIUM, "forge-loot-codec-register")))
    }

    private fun codecs(candidate: Candidate): Plan {
        val (src, owner, _, nested, field) = candidate
        val eol = if ("\r\n" in src.text) "\r\n" else "\n"
        val begin = src.locationOf(nested)
        val indent = src.text.substring(src.lineStart(begin), src.offset(begin))
        ensure(indent.all { it == ' ' || it == '\t' })
        val base = if (field == null) {
            """
            public static final $codec<$owner> $handle = $codec.of(
                new com.mojang.serialization.Encoder<$owner>() {
                    @Override
                    public <T> $dataResult<T> encode($owner value, com.mojang.serialization.DynamicOps<T> ops, T prefix) {
                        return $dataResult.error("Original loot modifier serializer has no encoder");
                    }
                },
                $codecBuilder.create(instance -> codecStart(instance).apply(instance, $owner::new))
            );
            """.trimIndent()
        } else {
            """
            private static final $codec<$location> modporterLootLocation = $codec.PASSTHROUGH.flatXmap(
                dynamic -> {
                    try {
                        String value = $gsonHelper.convertToString(dynamic.convert(com.mojang.serialization.JsonOps.INSTANCE).getValue(), ${field.key});
                        $location decoded = $location.tryParse(value);
                        return decoded == null ? $dataResult.error("Invalid resource location: " + value) : $dataResult.success(decoded);
                    } catch (com.google.gson.JsonSyntaxException failure) {
                        return $dataResult.error(failure.getMessage());
                    }
                },
                value -> $dataResult.success(new com.mojang.serialization.Dynamic<>(
                    com.mojang.serialization.JsonOps.INSTANCE, new com.google.gson.JsonPrimitive(value.toString())))
            );

            public static final $codec<$owner> $handle = $codecBuilder.create(instance -> codecStart(instance)
                .and(modporterLootLocation.fieldOf(${field.key}).forGetter(value -> value.${field.name}))
                .apply(instance, $owner::new));
            """.trimIndent()
        }
        val template = """
            @Override
            public $codec<? extends net.minecraftforge.common.loot.IGlobalLootModifier> codec() {
                return $handle;
            }
        """.trimIndent()
        val output = (base + "\n\n" + template).lines().joinToString(eol + indent)
        return Plan(src, listOf(src.edit(src.explicit(serializer).verified(), ""), src.edit(nested, output)), listOf(
            Change(src.file, begin.line, "Preserve the original loot modifier data format",
                "Legacy JSON serializer", if (field == null) "Decode-only native codec" else "Native conditions/resource-ID codec",
                Confidence.MEDIUM, "forge-loot-native-codec")))
    }
}
