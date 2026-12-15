package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import java.nio.file.Path

/** Advance only the reviewed vanilla static-registry tag provider constructor/callback and Forge registration pair. */
internal object Forge1192BuiltinTagsDatagen : Forge1192DatagenSourcePass {
    override val name = "Forge 1.19.2 native built-in entity/fluid/sound tag provider ownership"
    override val order = 26
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val event = "net.minecraftforge.data.event.GatherDataEvent"
    private val owners = setOf("net.minecraft.data.tags.EntityTypeTagsProvider", "net.minecraft.data.tags.FluidTagsProvider")
    private const val vanillaEntityTagOwner = "net.minecraft.tags.EntityTypeTags"
    // This pair is new engine behavior, not just resource JSON. Forge 43.5 has no corresponding native tag constants.
    private val unsupportedVanillaEntityTags = setOf("FALL_DAMAGE_IMMUNE", "DISMOUNTS_UNDERWATER")
    private const val genericTags = "net.minecraft.data.tags.TagsProvider"
    private const val soundType = "net.minecraft.sounds.SoundEvent"
    private const val registryKeys = "net.minecraft.core.registries.Registries"
    private const val nativeRegistry = "net.minecraft.core.Registry"
    private const val holder = "net.minecraft.core.HolderLookup"
    private const val future = "java.util.concurrent.CompletableFuture"
    private const val helper = "net.minecraftforge.common.data.ExistingFileHelper"

    private data class Unit(val path: Path, val text: String, val ast: CompilationUnit, val owner: ClassOrInterfaceDeclaration) {
        val pkg get() = ast.packageDeclaration.orElseThrow().nameAsString
        val name get() = owner.nameAsString
        val fqn get() = "$pkg.$name"
        fun import(fqn: String) = ast.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
    }
    private data class Edit(val first: Int, val last: Int, val after: String)
    private data class Binding(val unit: Unit, val output: VariableDeclarator, val lookup: VariableDeclarator, val argument: NameExpr, val lookupArgument: NameExpr, val generator: NameExpr)

    private fun missingEntityTypeTagBehavior(main: Path, files: Set<Path>, u: Unit): List<String> {
        if (u.owner.extendedTypes.singleOrNull()?.asString() != "EntityTypeTagsProvider" ||
            u.import("net.minecraft.data.tags.EntityTypeTagsProvider") == null || u.owner.implementedTypes.isNotEmpty() ||
            main.resolve("net/minecraft/tags/EntityTypeTags.java") in files) return emptyList()
        val named = "EntityTypeTags"
        val ambiguous = setOf(named, "net")
        // Do not diagnose an author alias or a value-qualified access as the native constants.
        if (u.ast.findAll(VariableDeclarator::class.java).any { it.nameAsString in ambiguous } ||
            u.ast.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString in ambiguous } ||
            u.ast.findAll(TypePatternExpr::class.java).any { it.nameAsString in ambiguous } ||
            u.ast.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString in ambiguous } ||
            u.ast.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { it.nameAsString in ambiguous })
            return emptyList()
        return u.ast.findAll(FieldAccessExpr::class.java).filter { field ->
            field.nameAsString in unsupportedVanillaEntityTags &&
                (field.scope.toString() == vanillaEntityTagOwner ||
                    (field.scope.toString() == named && u.import(vanillaEntityTagOwner) != null))
        }.map { it.nameAsString }.distinct().sorted()
    }

    override fun stage(root: Path, content: Map<Path, String>, publish: (Map<Path, String>) -> kotlin.Unit): PassResult {
        val main = root.resolve("src/main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val units = linkedMapOf<Path, Unit>()
        val edits = linkedMapOf<Path, MutableList<Edit>>()
        val changes = mutableListOf<Change>()
        fun reject(file: Path, why: String) = PassResult(name, emptyList(), errors = listOf("Unproved native built-in tag datagen ($why): $file"))
        fun parse(path: Path, source: String): Unit? {
            val result = parser.parse(source)
            val ast = result.result.orElse(null) ?: return null
            if (!result.isSuccessful || ast.packageDeclaration.isEmpty) return null
            val cls = ast.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
            val entry = Unit(path, source, ast, cls)
            return entry.takeIf { main.relativize(path).toString().replace('\\', '/') == entry.fqn.replace('.', '/') + ".java" }
        }
        fun position(u: Unit, node: Node): Pair<Int,Int>? {
            val range = node.range.orElse(null) ?: return null
            val lines = u.text.split('\n')
            val from = lines.take(range.begin.line - 1).sumOf { it.length + 1 } + range.begin.column - 1
            val to = lines.take(range.end.line - 1).sumOf { it.length + 1 } + range.end.column
            return (from to to).takeIf { from in 0 until to && to <= u.text.length }
        }
        fun edit(u: Unit, node: Node, after: String, expected: String): Boolean {
            val (from,to) = position(u,node) ?: return false
            if (u.text.substring(from,to).replace("\r\n","\n") != expected) return false
            edits.getOrPut(u.path) { mutableListOf() } += Edit(from,to,after)
            return true
        }
        fun drop(u: Unit, kept: Node, removed: Node): Boolean {
            val (_,anchor) = position(u,kept) ?: return false
            val (start,end) = position(u,removed) ?: return false
            if (anchor > start || !u.text.substring(anchor,start).matches(Regex("""\s*,\s*"""))) return false
            edits.getOrPut(u.path) { mutableListOf() } += Edit(anchor,end,"")
            return true
        }
        fun isSound(u: Unit)=u.import(genericTags)!=null && u.import(soundType)!=null &&
            u.owner.extendedTypes.singleOrNull()?.asString()=="TagsProvider<SoundEvent>"
        val providers = mutableListOf<Unit>()
        for ((file, text) in content) {
            if (owners.none { it in text } && !(genericTags in text && soundType in text) || pack !in text) continue
            val src = parse(file,text) ?: return reject(file,"owned Java file")
            val sound=isSound(src)
            if(!sound && owners.none { src.import(it)!=null && src.owner.extendedTypes.singleOrNull()?.asString()==it.substringAfterLast('.') }) continue
            if(listOf(pack,holder,future,helper).any { src.import(it)==null } || (sound && src.import(registryKeys)==null))
                return reject(file,"actual vanilla/Forge owners")
            providers += src
            units[file] = src
        }
        if (providers.isEmpty()) return PassResult(name, emptyList())
        if (providers.groupBy { it.name }.values.any { it.size != 1 }) return reject(main, "ambiguous provider names")
        val sourcePackages = content.keys.map { main.relativize(it.parent).toString().replace('\\', '/').replace('/', '.') }.toSet()
        fun resolves(u: Unit, p: Unit, creation: ObjectCreationExpr): Boolean {
            val type = creation.type.nameWithScope
            if (type == p.fqn) return true
            if (type != p.name) return false
            val explicit = u.ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == p.name }
            if (explicit.isNotEmpty()) return explicit.singleOrNull()?.nameAsString == p.fqn
            if (u.pkg == p.pkg) return true
            val wildcard = u.ast.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
            return p.pkg in wildcard && wildcard.all { it in sourcePackages } &&
                content.keys.count { it.fileName.toString() == "${p.name}.java" } == 1
        }
        val bindings = mutableListOf<Binding>()
        for (p in providers) {
            val missingBehavior = missingEntityTypeTagBehavior(main,content.keys,p)
            if (missingBehavior.isNotEmpty()) return reject(p.path,
                "Forge 1.19.2 has no native consumer for " +
                    missingBehavior.joinToString(", ") { "EntityTypeTags.$it" } +
                    "; emitting the tag alone would change gameplay")
            if(p.ast.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString==p.name } ||
                p.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                    it.identifier=="new" && it.scope.toString().substringAfterLast('.')==p.name
                }) return reject(p.path,"provider cannot construct an unverified instance of itself")
            val ctor = p.owner.constructors.singleOrNull() ?: return reject(p.path, "one constructor")
            if(ctor.parameters.map { it.type.asString() }!=listOf("PackOutput","CompletableFuture<HolderLookup.Provider>","ExistingFileHelper"))
                return reject(p.path,"exact native tag constructor")
            val (arg,ctx,helperArg)=ctor.parameters
            val callback=p.owner.getMethodsByName("addTags").singleOrNull() ?: return reject(p.path,"one native addTags callback")
            val cbParam=callback.parameters.singleOrNull()?.takeIf { it.type.asString()=="HolderLookup.Provider" }
                ?: return reject(p.path,"one native lookup callback argument")
            if(callback.isStatic || !callback.type.isVoidType || callback.annotations.none { it.nameAsString=="Override" } ||
                callback.body.isEmpty || !Forge1192DatagenOutputBinding.onlyPlainReads(callback, cbParam.nameAsString, 0))
                return reject(p.path,"native callback does not consume its lookup")
            val superCall = ctor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt ?: return reject(p.path, "only a native super forward")
            val sound=isSound(p)
            val lookupIndex=if(sound) 2 else 1
            if (superCall.isThis || superCall.expression.isPresent || superCall.arguments.size!=(if(sound)5 else 4) ||
                superCall.arguments[0].toString()!=arg.nameAsString || superCall.arguments[lookupIndex].toString()!=ctx.nameAsString ||
                superCall.arguments.last().toString()!=helperArg.nameAsString ||
                p.ast.findAll(NameExpr::class.java).count { it.nameAsString==ctx.nameAsString }!=1 ||
                p.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString=="HolderLookup" }!=2 ||
                p.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString=="CompletableFuture" }!=1 ||
                p.ast.findAll(NameExpr::class.java).count { it.nameAsString == arg.nameAsString } != 1 ||
                p.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "PackOutput" } != 1 ||
                p.ast.imports.any { it.name.identifier == "DataGenerator" }) return reject(p.path, "closed native owner")
            if (!Forge1192DatagenOutputBinding.introducesGeneratorSafely(p.ast, p.text))
                return reject(p.path, "preserve existing DataGenerator bindings")
            val localBindings = mutableListOf<Binding>()
            for ((file, text) in content) {
                if (p.name !in text || file == p.path) continue
                val u = units[file] ?: (parse(file, text) ?: return reject(file, "prove provider references")).also { units[file] = it }
                if (u.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                        it.identifier == "new" && it.scope.toString().substringAfterLast('.') == p.name
                    }) return reject(file, "unknown constructor reference")
                for (creation in u.ast.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == p.name }) {
                    if (!resolves(u, p, creation)) return reject(file, "actual provider class owner")
                    if (listOf(pack,generator,event,holder,future,helper).any { u.import(it)==null } ||
                        creation.anonymousClassBody.isPresent) return reject(file, "actual launcher owners")
                    val contained = creation.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        ?: return reject(file, "one event handler")
                    val eventParameter = contained.parameters.singleOrNull()?.takeIf { it.type.asString() == "GatherDataEvent" }
                        ?: return reject(file, "actual Forge event")
                    val register = creation.parentNode.orElse(null) as? MethodCallExpr ?: return reject(file, "registered directly")
                    val gen = register.scope.orElse(null) as? NameExpr ?: return reject(file, "actual DataGenerator receiver")
                    val flag = register.arguments.firstOrNull()
                    val guard = flag is BooleanLiteralExpr || (flag as? MethodCallExpr)?.let {
                        it.scope.orElse(null)?.toString() == eventParameter.nameAsString && it.arguments.isEmpty() &&
                            it.nameAsString in setOf("includeClient", "includeServer")
                    } == true
                    if (!guard || register.nameAsString != "addProvider" || register.arguments.size != 2 ||
                        register.arguments[1] !== creation || (register.parentNode.orElse(null) !is ExpressionStmt))
                        return reject(file, "preserve native include gate")
                    val args=creation.arguments.map { it as? NameExpr ?: return reject(file,"three owned native constructor variables") }
                    if(args.size!=3) return reject(file,"three native input variables")
                    val (argUse,lookupUse,helperUse)=args
                    val body = contained.body.orElse(null) ?: return reject(file, "event handler body")
                    val local = body.statements.filterIsInstance<ExpressionStmt>().map { it.expression }
                        .filter { it.isVariableDeclarationExpr }.flatMap { it.asVariableDeclarationExpr().variables }
                    val generatorDecl = local.singleOrNull { it.nameAsString == gen.nameAsString && it.type.asString() == "DataGenerator" }
                    val output = local.singleOrNull { it.nameAsString == argUse.nameAsString && it.type.asString() == "PackOutput" }
                    val lookup=local.singleOrNull { it.nameAsString==lookupUse.nameAsString && it.type.asString()=="CompletableFuture<HolderLookup.Provider>" }
                    val helperVariable=local.singleOrNull { it.nameAsString==helperUse.nameAsString && it.type.asString()=="ExistingFileHelper" }
                    val e=eventParameter.nameAsString
                    if (generatorDecl?.initializer?.orElse(null)?.toString()!="$e.getGenerator()" ||
                        output?.initializer?.orElse(null)?.toString()!="${gen.nameAsString}.getPackOutput()" ||
                        lookup?.initializer?.orElse(null)?.toString()!="$e.getLookupProvider()" ||
                        helperVariable?.initializer?.orElse(null)?.toString()!="$e.getExistingFileHelper()")
                        return reject(file,"exact Forge lookup and file helper provenance")
                    if (!Forge1192DatagenOutputBinding.stable(contained, creation, generatorDecl, output, lookup, helperVariable))
                        return Forge1192DatagenOutputBinding.refuse(name, "forge1192-builtin-tags", file, creation)
                    if (Forge1192DatagenOutputBinding.referencesOutputGetter(contained, gen, importedGenerator = true))
                        return reject(file, "unmigrated getPackOutput method reference")
                    if (Forge1192DatagenOutputBinding.extraOutputInvocation(
                            contained, requireNotNull(generatorDecl), requireNotNull(output)))
                        return reject(file, "unmigrated getPackOutput invocation")
                    localBindings += Binding(u,requireNotNull(output),requireNotNull(lookup),argUse,lookupUse,gen)
                }
            }
            if (localBindings.size != 1) return reject(p.path, "unique incoming provider construction")
            bindings += localBindings
            if(sound) {
                val reg=superCall.arguments[1]
                val owned=reg as? com.github.javaparser.ast.expr.FieldAccessExpr
                if(owned?.nameAsString!="SOUND_EVENT" || owned.scope.toString()!="Registries" ||
                    p.ast.findAll(NameExpr::class.java).count { it.nameAsString=="Registries" }!=1 ||
                    p.ast.findAll(NameExpr::class.java).any { it.nameAsString=="Registry" } ||
                    p.ast.findAll(VariableDeclarator::class.java).any { it.nameAsString in setOf("Registry","Registries") } ||
                    p.ast.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString in setOf("Registry","Registries") } ||
                    p.ast.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString in setOf("Registry","Registries") } ||
                    p.ast.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { it.nameAsString in setOf("Registry","Registries") } ||
                    p.ast.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString in setOf("Registry","Registries") } ||
                    p.ast.imports.any { (it.isStatic && it.isAsterisk) || it.name.identifier=="Registry" } ||
                    !edit(p,reg,"Registry.SOUND_EVENT","Registries.SOUND_EVENT") ||
                    !edit(p,p.import(registryKeys)!!.name,nativeRegistry,registryKeys))
                    return reject(p.path,"native static sound registry and no unrelated dynamic lookup")
            }
            if (!edit(p,p.import(pack)!!.name,generator,pack) || !edit(p,arg.type,"DataGenerator","PackOutput") ||
                !drop(p,arg,ctx) || !drop(p,superCall.arguments[lookupIndex-1],superCall.arguments[lookupIndex]) ||
                !edit(p,cbParam,"",cbParam.toString()) || !edit(p,p.import(holder)!!,"","import $holder;") ||
                !edit(p,p.import(future)!!,"","import $future;")) return reject(p.path,"exact closed constructor and callback edits")
            changes += Change(p.path,arg.range.orElseThrow().begin.line,"Use the actual native built-in registry and tag callback without changing tag contents",
                "PackOutput + per-provider HolderLookup", "DataGenerator + native static registry", Confidence.HIGH, "forge1192-builtin-tags")
        }
        for ((u, grouped) in bindings.groupBy { it.unit }) {
            for ((_,out,_,argument,lookupArg,gen) in grouped) {
                if (!edit(u,argument,gen.nameAsString,out.nameAsString) || !drop(u,argument,lookupArg)) return reject(u.path,"exact closed caller argument")
                changes += Change(u.path,argument.range.orElseThrow().begin.line,"Retain exact Forge addProvider gate and unrelated lookup consumers",
                    out.nameAsString,gen.nameAsString,Confidence.HIGH,"forge1192-builtin-tags")
            }
            val localLookups=grouped.groupBy { it.lookup }
            if(localLookups.size==1) {
                val (lookup,uses)=localLookups.entries.single()
                if (Forge1192DatagenOutputBinding.onlyPlainReads(u.ast, lookup.nameAsString, uses.size) &&
                    u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString=="HolderLookup" }==1 &&
                    u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString=="CompletableFuture" }==1) {
                    val declaration=lookup.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                        ?: return reject(u.path,"exact standalone lookup binding")
                    if(!edit(u,declaration,"",declaration.toString()) ||
                        !edit(u,u.import(holder)!!,"","import $holder;") || !edit(u,u.import(future)!!,"","import $future;"))
                        return reject(u.path,"exact otherwise-unused lookup edits")
                }
            }
            val localOutputs = grouped.groupBy { it.output }
            if (localOutputs.size == 1) {
                val (out, uses) = localOutputs.entries.single()
                if (Forge1192DatagenOutputBinding.onlyPlainReads(u.ast, out.nameAsString, uses.size) &&
                    u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "PackOutput" } == 1) {
                    val declaration = out.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                        ?: return reject(u.path, "exact PackOutput declaration")
                    val import = u.import(pack) ?: return reject(u.path, "one PackOutput import")
                    if (!edit(u, declaration, "", declaration.toString()) ||
                        !edit(u, import, "", "import $pack;")) return reject(u.path, "exact unused output edits")
                }
            }
        }
        val output = linkedMapOf<Path, String>()
        for ((file, replacements) in edits) {
            val before = content.getValue(file)
            val ordered = replacements.sortedByDescending { it.first }
            if (ordered.zipWithNext().any { (a, b) -> b.last > a.first }) return reject(file, "overlapping owner edits")
            var updated = before
            for ((from, to, value) in ordered) updated = updated.replaceRange(from, to, value)
            if (parse(file, updated) == null) return reject(file, "generated Java parse")
            output[file] = updated
        }
        publish(output)
        return PassResult(name, changes)
    }
}
