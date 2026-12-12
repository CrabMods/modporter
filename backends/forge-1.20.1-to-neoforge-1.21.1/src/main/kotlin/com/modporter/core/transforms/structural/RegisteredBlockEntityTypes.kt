package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Path
import kotlin.io.path.*

/**
 * 1.21.1 BlockEntity validates the initial state through the virtual getType().
 * A vanilla two-argument constructor supplies the vanilla type. Bind a mod's
 * distinct type only when a unique public registration directly owns this factory.
 */
internal fun StructuralRefactorPass.bindRegisteredBlockEntityTypes(project: Path, dryRun: Boolean): List<Change> {
    val root = project.resolve("src/main/java")
    if (!root.isDirectory()) return emptyList()
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
    val vanilla = "net.minecraft.world.level.block.entity."
    val candidates = setOf("FurnaceBlockEntity", "SmokerBlockEntity", "BlastFurnaceBlockEntity", "BarrelBlockEntity",
        "ChestBlockEntity", "TrappedChestBlockEntity", "DispenserBlockEntity", "DropperBlockEntity", "SkullBlockEntity",
        "SignBlockEntity", "HangingSignBlockEntity", "BrewingStandBlockEntity", "LecternBlockEntity")
    val units = linkedMapOf<Path, CompilationUnit>()
    val factories = mutableListOf<Pair<CompilationUnit, Pair<String, String>>>()
    val classes = linkedMapOf<String, Pair<Path, ClassOrInterfaceDeclaration>>()
    for (file in walkJavaSourceRoots(root).use { files -> files.filter { it.extension == "java" }.sorted().toList() }) {
        val source = file.readText()
        if ("BlockEntity" !in source || ("::" !in source && "extends" !in source)) continue
        val unit = parser.parse(source).result.orElse(null) ?: continue
        val imports = unit.imports.filterNot { it.isStatic || it.isAsterisk }.map { it.nameAsString }
        for (type in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
            val fqn = type.fullyQualifiedName.orElse(null) ?: continue
            val parent = type.extendedTypes.singleOrNull()
            if (parent != null && parent.nameAsString in candidates &&
                (parent.nameWithScope == vanilla + parent.nameAsString || vanilla + parent.nameAsString in imports) &&
                type.getMethodsByName("getType").none { it.parameters.isEmpty() } &&
                type.constructors.any { constructor ->
                    val first = constructor.body.statements.firstOrNull()
                    first?.isExplicitConstructorInvocationStmt == true &&
                        !first.asExplicitConstructorInvocationStmt().isThis &&
                        first.asExplicitConstructorInvocationStmt().arguments.size == 2
                }) {
                units[file] = unit
                classes[fqn] = file to type
            }
            if (!type.isPublic || vanilla + "BlockEntityType" !in imports ||
                "net.neoforged.neoforge.registries.DeferredHolder" !in imports) continue
            for (field in type.fields.filter { it.isStatic && it.isPublic && it.isFinal }) {
                val holder = field.variables.singleOrNull() ?: continue
                val holderType = holder.type.asString().replace(" ", "")
                val call = holder.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (call.nameAsString != "register" || call.arguments.size != 2 || !call.getArgument(1).isLambdaExpr) continue
                val receiver = call.scope.orElse(null) as? NameExpr ?: continue
                val registry = type.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == receiver.nameAsString } ?: continue
                if (registry.type.asString().replace(" ", "") != "DeferredRegister<BlockEntityType<?>>" ||
                    "net.neoforged.neoforge.registries.DeferredRegister" !in imports) continue
                val factory = call.getArgument(1).findAll(MethodCallExpr::class.java).singleOrNull { factory ->
                    factory.nameAsString == "of" && factory.scope.orElse(null)?.toString() == "BlockEntityType.Builder" &&
                        factory.arguments.size >= 2
                } ?: continue
                val ref = factory.getArgument(0) as? MethodReferenceExpr ?: continue
                if (ref.identifier != "new") continue
                val refName = ref.scope.toString()
                if (holderType != "DeferredHolder<BlockEntityType<?>,BlockEntityType<$refName>>") continue
                factories += unit to (refName to ("$fqn." + holder.nameAsString))
            }
        }
    }
    val bound = mutableMapOf<String, MutableSet<String>>()
    for ((unit, record) in factories) {
        val (ref, field) = record
        val direct = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == ref }
        val names = when {
            '.' in ref -> setOf(ref)
            direct != null -> setOf(direct.nameAsString)
            else -> unit.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString + "." + ref }.toSet() +
                (unit.packageDeclaration.map { it.nameAsString + "." }.orElse("") + ref)
        }
        val owner = names.intersect(classes.keys).singleOrNull() ?: continue
        bound.getOrPut(owner) { mutableSetOf() }.add(field)
    }
    val changes = mutableListOf<Change>()
    for ((file, unit) in units) {
        val targets = classes.filterValues { it.first == file }.filterKeys { bound[it]?.size == 1 }
        if (targets.isEmpty()) continue
        LexicalPreservingPrinter.setup(unit)
        for ((owner, pair) in targets) {
            val field = bound.getValue(owner).single()
            val method = parser.parseMethodDeclaration(
                "@Override public net.minecraft.world.level.block.entity.BlockEntityType<?> getType() { return $field.get(); }"
            ).result.orElseThrow()
            pair.second.addMember(method)
            changes += Change(file, pair.second.begin.map { it.line }.orElse(1),
                "Bind the registered block entity type before the vanilla constructor validates the block state",
                "inherited getType() on $owner", method.toString(), Confidence.HIGH, "struct-registered-block-entity-type")
        }
        if (!dryRun) file.writeText(LexicalPreservingPrinter.print(unit))
    }
    return changes
}
