package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Move only the nominal type of a closed, existing client MOD-bus callback.
 * The particle engine operation remains public on the target and stays unchanged. */
internal class ForgeParticleFactorySubscriptions private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeParticleFactorySubscriptions? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeParticleFactorySubscriptions(output)
        }
    }

    override val name = "Forge client particle factory subscriptions"
    override val order = 15
    private val rule = "forge-client-particle-factory-event"
    override val registeredRuleIds = setOf(rule)

    private val old = "ParticleFactoryRegisterEvent"
    private val next = "RegisterParticleProvidersEvent"
    private val eventPackage = "net.minecraftforge.client.event"
    private val oldEvent = "$eventPackage.$old"
    private val nextEvent = "$eventPackage.$next"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val dist = "net.minecraftforge.api.distmarker.Dist"
    private val minecraft = "net.minecraft.client.Minecraft"
    private val particleType = "net.minecraft.core.particles.ParticleType"
    private val simpleType = "net.minecraft.core.particles.SimpleParticleType"
    private val engine = "net.minecraft.client.particle.ParticleEngine"
    private val provider = "net.minecraft.client.particle.ParticleProvider"
    private val deferred = "net.minecraftforge.registries.DeferredRegister"
    private val registryObject = "net.minecraftforge.registries.RegistryObject"
    private val registries = "net.minecraftforge.registries.ForgeRegistries"
    private val loadingContext = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext"
    private val identifier = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val modId = Regex("[a-z][a-z0-9_]{1,63}")
    private val resourcePath = Regex("[a-z0-9_./-]+")
    private val callbackInputs = setOf(oldEvent, nextEvent, mod, subscribe, dist, minecraft, particleType,
        simpleType, engine, provider, deferred, registryObject, registries, loadingContext)

    private class Refused : IllegalArgumentException()
    private fun requireProof(condition: Boolean) {
        if (!condition) throw Refused()
    }

    private data class Edit(val start: Int, val end: Int, val change: Change)
    private data class Site(val owner: String, val holder: String, val factory: String)
    private data class Census(val units: List<CompilationUnit>, val owners: Set<String>)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val java = src.resolve("main/java")
        if (listOf(src, java.parent, java).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val scope by lazy { census(project, src, java) }
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        Files.walk(java).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (oldEvent !in text || "SubscribeEvent" !in text) continue
                val edits = try {
                    val parsed = parser.parse(text)
                    requireProof(parsed.isSuccessful && !Regex("\\r(?!\\n)").containsMatchIn(text))
                    val unit = parsed.result.orElseThrow()
                    requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(text, unit))
                    prove(file, text, unit, scope ?: throw Refused())
                } catch (_: Refused) {
                    skipped += "${project.relativize(file)}: unproved client MOD particle factory subscription; event left unchanged"
                    continue
                }
                if (apply) {
                    val out = StringBuilder(text)
                    for (edit in edits.sortedByDescending { it.start })
                        out.replace(edit.start, edit.end, edit.change.after)
                    output.writeString(file, out.toString())
                }
                changes += edits.map { it.change }
            }
        }
        return PassResult(name, changes, skipped = skipped, acceptedMatches = changes.map { it.ruleId })
    }

    private fun census(project: Path, src: Path, java: Path): Census? {
        val generated = src.resolve("generated/java")
        val unknown = try {
            Files.walk(src).use { paths ->
                paths.anyMatch { file ->
                    if (file.startsWith(src.resolve("main/resources")) || file.startsWith(src.resolve("generated/resources")))
                        return@anyMatch false
                    Files.isSymbolicLink(file) || when (file.fileName.toString().substringAfterLast('.', "")) {
                        "java" -> !file.startsWith(java) && !file.startsWith(generated)
                        "kt", "kts", "groovy", "scala", "class" -> true
                        else -> false
                    }
                }
            }
        } catch (_: Exception) {
            return null
        }
        if (unknown) return null
        // Project source topology is not inferred from an executable build script.
        // Keep the initial rule on the default, single Java source layout.
        for (file in listOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts").map(project::resolve)) {
            if (Files.isSymbolicLink(file)) return null
            if (!Files.exists(file, NOFOLLOW_LINKS)) continue
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 262_144 ||
                hasUnknownBuildLayout(Files.readString(file))) return null
        }
        val units = mutableListOf<CompilationUnit>()
        val owners = sourceOwnersWithCallbackUses(project, java, null, mutableSetOf()) { units += it } ?: return null
        return Census(units, owners.mapTo(mutableSetOf()) { it.javaLookupKey() })
    }

    // Match only the two standard MDK source-set uses that do not add Java
    // input roots. Extra Java roots or included projects need separate evidence.
    private fun hasUnknownBuildLayout(text: String): Boolean {
        val runInputs = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
        val generatedResources = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")
        val layout = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
        return text.lineSequence().map { it.trim() }.any { line ->
            !line.startsWith("//") && layout.containsMatchIn(line) &&
                !runInputs.matches(line) && !generatedResources.matches(line)
        }
    }

    private fun prove(file: Path, text: String, unit: CompilationUnit, census: Census): List<Edit> {
        val cls = plainClass(unit)
        val packageName = unit.packageDeclaration.orElseThrow().nameAsString
        val fullListener = "$packageName.${cls.nameAsString}"
        requireProof(census.units.count { u -> fullListener in declared(u) } == 1)
        requireProof(callbackInputs.none { sourceOwnsQualifiedType(census.owners, it) })
        imports(unit, setOf(oldEvent, mod, subscribe, dist, minecraft, simpleType))
        val ns = subscriberNamespace(cls)
        val method = cls.methods.singleOrNull() ?: throw Refused()
        requireProof(cls.members.all { it is FieldDeclaration || it === method ||
            it is ConstructorDeclaration && it.isPrivate && it.parameters.isEmpty() && it.body.statements.isEmpty() })
        requireProof(method.isPublic && method.isStatic && !method.isSynchronized && method.type.isVoidType &&
            !method.isNative && method.typeParameters.isEmpty() && method.receiverParameter.isEmpty)
        val anno = method.annotations.singleOrNull() ?: throw Refused()
        requireProof(anno.nameAsString == "SubscribeEvent" && anno.isNormalAnnotationExpr)
        val flag = anno.asNormalAnnotationExpr().pairs.singleOrNull() ?: throw Refused()
        requireProof(flag.nameAsString == "receiveCanceled" &&
            flag.value.isBooleanLiteralExpr && flag.value.asBooleanLiteralExpr().value)
        val param = method.parameters.singleOrNull() ?: throw Refused()
        requireProof(!param.isVarArgs && param.annotations.isEmpty() && param.type.plain(old))
        val block = method.body.orElseThrow { Refused() }
        requireProof(block.findAll(NameExpr::class.java).none { it.nameAsString.javaLookupKey() == param.nameAsString.javaLookupKey() })
        val methodName = method.nameAsString
        requireProof(identifier.matches(methodName))
        // An unmatched alternate declaration, null call or method reference can
        // still bind to the old signature. Never move only the known declaration.
        requireProof(census.units.sumOf { u -> u.findAll(MethodDeclaration::class.java)
            .count { it.nameAsString.javaLookupKey() == methodName } } == 1)
        requireProof(census.units.none { u ->
            u.findAll(MethodReferenceExpr::class.java).any { it.identifier.javaLookupKey() == methodName } ||
                u.findAll(MethodCallExpr::class.java).any { it.nameAsString.javaLookupKey() == methodName } })
        requireProof(census.units.sumOf { u -> u.imports.count { it.name.identifier.javaLookupKey() == old } } == 1 &&
            census.units.sumOf { u -> u.findAll(SimpleName::class.java).count { it.identifier.javaLookupKey() == old } } == 1)
        requireProof(census.units.none { u -> u.imports.any { it.name.identifier.javaLookupKey() == next } ||
            u.findAll(SimpleName::class.java).any { it.identifier.javaLookupKey() == next } })

        val sites = block.statements.map { st ->
            requireProof(st.isExpressionStmt)
            site(st.asExpressionStmt().expression)
        }
        requireProof(sites.isNotEmpty() && sites.map { it.owner }.toSet().size == 1 &&
            sites.map { it.holder }.toSet().size == sites.size)
        val owner = sites.first().owner
        requireProof(owner != cls.nameAsString && unit.imports.none { it.name.identifier.javaLookupKey() == owner })
        requireProof(cls.fields.flatMap { it.variables }.none { it.nameAsString.javaLookupKey() in setOf(owner, "Minecraft") })
        val registryUnit = census.units.singleOrNull { "$packageName.$owner" in declared(it) } ?: throw Refused()
        val keysByHolder = registryOwner(registryUnit, owner, ns)
        requireProof(census.units.sumOf { u -> u.types.count { declaration ->
            declaration.annotations.any { it.nameAsString == "Mod" || it.nameAsString == mod }
        } } == 1)
        // Own unique keys only. Relative arrival of different mods is not preserved by Forge.
        requireProof(sites.all { it.holder in keysByHolder })
        val selectedHolders = sites.mapTo(mutableSetOf()) { it.holder }
        // A second visible register call consuming a selected holder is an open
        // binding even if its receiver or helper shape is not one we rewrite.
        val registrations = census.units.sumOf { u -> u.findAll(MethodCallExpr::class.java).count { call ->
            call.nameAsString.javaLookupKey() == "register" && call.arguments.size == 2 &&
                call.arguments[0].findAll(SimpleName::class.java).any { it.identifier.javaLookupKey() in selectedHolders }
        } }
        requireProof(registrations == sites.size)
        val factories = cls.fields.associate { f ->
            val v = f.variables.singleOrNull() ?: throw Refused()
            requireProof(f.isPrivate && f.isStatic && f.isFinal && v.initializer.isPresent &&
                v.initializer.orElseThrow().isLambdaExpr)
            val t = v.type as? ClassOrInterfaceType ?: throw Refused()
            val arg = t.typeArguments.orElse(null)?.singleOrNull() ?: throw Refused()
            requireProof(arg.plain("SimpleParticleType"))
            when (t.nameWithScope) {
                "ParticleProvider" -> requireProof(t.scope.isEmpty && provider in importedNames(unit))
                "ParticleEngine.SpriteParticleRegistration" -> requireProof(
                    t.scope.orElseThrow().plain("ParticleEngine") && engine in importedNames(unit))
                else -> throw Refused()
            }
            v.nameAsString to t.nameWithScope
        }
        requireProof(factories.size == cls.fields.size && sites.all { it.factory in factories })
        val oldImport = unit.imports.singleOrNull { it.nameAsString == oldEvent } ?: throw Refused()
        fun edit(node: Node, from: String, to: String): Edit {
            val range = node.range.orElseThrow { Refused() }
            fun at(line: Int, col: Int): Int {
                var start = 0
                repeat(line - 1) { start = text.indexOf('\n', start) + 1 }
                return start + col - 1
            }
            val start = at(range.begin.line, range.begin.column)
            val end = at(range.end.line, range.end.column) + 1
            requireProof(end in start..text.length && text.substring(start, end) == from)
            return Edit(start, end, Change(file, range.begin.line, "Keep the existing client particle factory callback",
                from, to, Confidence.HIGH, rule))
        }
        return listOf(edit(oldImport.name, oldEvent, nextEvent), edit(param.type, old, next))
    }

    private fun declared(unit: CompilationUnit): List<String> {
        val ns = unit.packageDeclaration.orElse(null)?.nameAsString ?: return emptyList()
        return unit.types.map { "$ns.${it.nameAsString}" }
    }

    private fun plainClass(unit: CompilationUnit): ClassOrInterfaceDeclaration {
        requireProof(unit.packageDeclaration.isPresent)
        val cls = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: throw Refused()
        requireProof(cls.isPublic && cls.isFinal && !cls.isInterface && cls.extendedTypes.isEmpty() &&
            cls.implementedTypes.isEmpty() && cls.typeParameters.isEmpty())
        return cls
    }

    private fun importedNames(unit: CompilationUnit): Set<String> = unit.imports.mapTo(mutableSetOf()) { it.nameAsString }

    private fun imports(unit: CompilationUnit, stock: Set<String>) {
        val simple = callbackInputs.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        requireProof(unit.imports.none { it.isStatic || it.isAsterisk })
        val byNames = unit.imports.groupBy { it.name.identifier.javaLookupKey() }
        requireProof(stock.all { type -> byNames[type.substringAfterLast('.')]?.singleOrNull()?.nameAsString == type })
        requireProof(byNames.values.none { it.size != 1 } &&
            unit.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in simple } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in simple })
    }

    private fun subscriberNamespace(clazz: ClassOrInterfaceDeclaration): String {
        val marker = clazz.annotations.singleOrNull() ?: throw Refused()
        requireProof(marker.nameAsString == "Mod.EventBusSubscriber" && marker.isNormalAnnotationExpr)
        val args = marker.asNormalAnnotationExpr().pairs.associate { it.nameAsString to it.value }
        requireProof(args.keys == setOf("modid", "bus", "value") &&
            marker.asNormalAnnotationExpr().pairs.size == args.size &&
            args.getValue("bus").toString() == "Mod.EventBusSubscriber.Bus.MOD")
        val sides = args.getValue("value")
        val side = if (sides.isArrayInitializerExpr) sides.asArrayInitializerExpr().values.singleOrNull() else sides
        requireProof(side?.toString() == "Dist.CLIENT")
        val ns = string(args.getValue("modid"))
        requireProof(modId.matches(ns))
        return ns
    }

    private fun site(expr: Expression): Site {
        val register = expr.call("register", 2)
        val scope = register.scope.orElse(null) as? FieldAccessExpr ?: throw Refused()
        requireProof(scope.nameAsString == "particleEngine")
        val singleton = scope.scope.call("getInstance", 0)
        requireProof(singleton.scope.orElse(null)?.toString() == "Minecraft")
        val retrieval = register.arguments[0].call("get", 0)
        val holder = retrieval.scope.orElse(null) as? FieldAccessExpr ?: throw Refused()
        val owner = holder.scope as? NameExpr ?: throw Refused()
        val factory = register.arguments[1] as? NameExpr ?: throw Refused()
        requireProof(listOf(owner.nameAsString, holder.nameAsString, factory.nameAsString).all(identifier::matches))
        return Site(owner.nameAsString, holder.nameAsString, factory.nameAsString)
    }

    private fun registryOwner(unit: CompilationUnit, expectedName: String, ns: String): Map<String, String> {
        imports(unit, setOf(mod, particleType, simpleType, deferred, registryObject, registries, loadingContext))
        val cls = plainClass(unit)
        val modMarker = cls.annotations.singleOrNull() ?: throw Refused()
        requireProof(cls.nameAsString == expectedName && modMarker.nameAsString == "Mod" && modMarker.isSingleMemberAnnotationExpr)
        requireProof(string(modMarker.asSingleMemberAnnotationExpr().memberValue) == ns)
        val ctor = cls.constructors.singleOrNull() ?: throw Refused()
        requireProof(ctor.isPublic && ctor.parameters.isEmpty() && ctor.annotations.isEmpty() &&
            cls.members.all { it is FieldDeclaration || it === ctor })
        val fields = cls.fields.map { field -> field to (field.variables.singleOrNull() ?: throw Refused()) }
        val stockNames = callbackInputs.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        requireProof(fields.none { (_, v) -> v.nameAsString.javaLookupKey() in stockNames })
        val registry = fields.singleOrNull { (_, v) -> v.type.isClassOrInterfaceType &&
            v.type.asClassOrInterfaceType().nameWithScope == "DeferredRegister" } ?: throw Refused()
        val (regField, reg) = registry
        val generic = reg.type.asClassOrInterfaceType().typeArguments.orElse(null)?.singleOrNull()
            as? ClassOrInterfaceType ?: throw Refused()
        val type = generic.typeArguments.orElse(null)?.singleOrNull() ?: throw Refused()
        requireProof(regField.isPrivate && regField.isStatic && regField.isFinal &&
            generic.nameWithScope == "ParticleType" && type.isWildcardType &&
            type.asWildcardType().extendedType.isEmpty && type.asWildcardType().superType.isEmpty)
        val init = reg.initializer.orElseThrow { Refused() }.call("create", 2)
        requireProof(init.scope.orElse(null)?.toString() == "DeferredRegister" &&
            init.arguments[0].toString() == "ForgeRegistries.PARTICLE_TYPES" && string(init.arguments[1]) == ns)
        val binding = ctor.body.statements.singleOrNull() ?: throw Refused()
        requireProof(binding.isExpressionStmt)
        val attach = binding.asExpressionStmt().expression.call("register", 1)
        val bus = attach.arguments.single().call("getModEventBus", 0)
        val context = bus.scope.orElseThrow { Refused() }.call("get", 0)
        requireProof(attach.scope.orElse(null)?.toString() == reg.nameAsString &&
            context.scope.orElse(null)?.toString() == "FMLJavaModLoadingContext")
        val keys = fields.filterNot { it.second === reg }.map { (decl, v) ->
            val outer = v.type as? ClassOrInterfaceType ?: throw Refused()
            requireProof(decl.isPublic && decl.isStatic && decl.isFinal &&
                outer.nameWithScope == "RegistryObject" &&
                outer.typeArguments.orElse(null)?.singleOrNull()?.plain("SimpleParticleType") == true)
            val write = v.initializer.orElseThrow { Refused() }.call("register", 2)
            requireProof(write.scope.orElse(null)?.toString() == reg.nameAsString)
            val key = string(write.arguments[0])
            val supplier = write.arguments[1]
            requireProof(supplier.isLambdaExpr)
            val lambda = supplier.asLambdaExpr()
            val new = lambda.expressionBody.orElse(null)?.takeIf { it.isObjectCreationExpr }?.asObjectCreationExpr()
                ?: throw Refused()
            requireProof(lambda.parameters.isEmpty() && new.type.plain("SimpleParticleType") &&
                new.scope.isEmpty && new.anonymousClassBody.isEmpty && new.typeArguments.isEmpty &&
                new.arguments.singleOrNull()?.isBooleanLiteralExpr == true)
            v.nameAsString to key
        }
        requireProof(keys.isNotEmpty() && keys.map { it.first }.toSet().size == keys.size &&
            keys.map { it.second }.toSet().size == keys.size)
        return keys.toMap()
    }

    private fun string(v: Expression): String {
        requireProof(v.isStringLiteralExpr)
        val key = v.asStringLiteralExpr().asString()
        requireProof(resourcePath.matches(key) && v.toString() == "\"$key\"")
        return key
    }

    private fun Expression.call(name: String, argc: Int): MethodCallExpr {
        val call = this as? MethodCallExpr ?: throw Refused()
        requireProof(call.nameAsString == name && call.typeArguments.isEmpty && call.arguments.size == argc)
        return call
    }

    private fun Type.plain(name: String): Boolean = this is ClassOrInterfaceType &&
        nameAsString == name && scope.isEmpty && typeArguments.isEmpty && annotations.isEmpty()
}
