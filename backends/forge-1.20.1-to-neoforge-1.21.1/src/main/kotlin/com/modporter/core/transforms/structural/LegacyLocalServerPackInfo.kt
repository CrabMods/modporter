package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.mapping.LegacyMembers
import com.modporter.mapping.TargetMembers

/**
 * Forge 47.2's three-argument Pack.Info has one format for both pack types and no hidden flag.
 * Its only legacy consumer below uses SERVER_DATA. Keep the metadata evaluation in the same local
 * declaration; the following old Pack.create arguments can only load local values, constants and
 * an unevaluated supplier body. No alias, escaped metadata, deferred metadata read or guessed type.
 */
internal object LegacyLocalServerPackInfo {
    private const val PACK = "net.minecraft.server.packs.repository.Pack"
    private const val COMPAT = "net.minecraft.server.packs.repository.PackCompatibility"
    private const val PACK_TYPE = "net.minecraft.server.packs.PackType"
    private const val PACK_SOURCE = "net.minecraft.server.packs.repository.PackSource"
    private const val LOCATION = "net.minecraft.server.packs.PackLocationInfo"
    private const val SELECTION = "net.minecraft.server.packs.PackSelectionConfig"
    private const val CONSTANTS = "net.minecraft.SharedConstants"
    private const val FEATURES = "net.minecraft.world.flag.FeatureFlagSet"
    private const val COMPONENT = "net.minecraft.network.chat.Component"
    private const val RANGE = "net.minecraft.util.InclusiveRange"
    private const val INFO = "$PACK\$Info"
    private const val SUPPLIER = "$PACK\$ResourcesSupplier"
    private const val METADATA = "$PACK\$Metadata"

    private val sourceTypes = listOf(PACK, PACK_TYPE, PACK_SOURCE, CONSTANTS, FEATURES, COMPONENT)
    private val javaEscape = Regex("""\\u+[0-9a-fA-F]{4}""")
    private data class Edit(val from: Int, val until: Int, val text: String)

    fun platformShimsPresent(declarations: ProjectSourceDeclarations, sourcePackage: String): Boolean =
        (sourceTypes + listOf(COMPAT, RANGE, LOCATION, SELECTION, "$PACK.Info", "$PACK.Metadata",
            "net.minecraft.WorldVersion", "java.lang.String", "java.util.List") +
            listOf("net", "java", "String").map { if (sourcePackage.isEmpty()) it else "$sourcePackage.$it" })
            .any(declarations::declares)

    private fun targetHasAbi(): Boolean {
        fun desc(type: String): String = "L" + type.replace('.', '/') + ";"
        fun method(owner: String, name: String, signature: String): Boolean =
            TargetMembers.inheritedMethod(owner,name,signature)?.let { it.owner == owner && it.access == "public" } == true
        val packType = desc(PACK_TYPE)
        return !TargetMembers.hasClass(INFO) &&
            LegacyMembers.declaresMethod(PACK,"create","(Ljava/lang/String;"+desc(COMPONENT)+"Z"+
                desc(SUPPLIER)+desc(INFO)+packType+desc("$PACK\$Position")+"Z"+desc(PACK_SOURCE)+")"+desc(PACK)) &&
            LegacyMembers.declaresMethod(FEATURES,"of","()"+desc(FEATURES)) &&
            method(FEATURES,"of","()"+desc(FEATURES)) &&
            TargetMembers.fieldDescriptor(CONSTANTS,"DATA_PACK_FORMAT") == "I" &&
            TargetMembers.fieldDescriptor(PACK_TYPE,"SERVER_DATA") == packType &&
            method(CONSTANTS,"getCurrentVersion","()Lnet/minecraft/WorldVersion;") &&
            method("net.minecraft.WorldVersion","getPackVersion","($packType)I") &&
            method(RANGE,"<init>","(Ljava/lang/Comparable;)V") &&
            method(COMPAT,"forVersion","("+desc(RANGE)+"I)"+desc(COMPAT)) &&
            method(METADATA,"<init>","("+desc(COMPONENT)+desc(COMPAT)+desc(FEATURES)+"Ljava/util/List;Z)V") &&
            method(PACK,"<init>","("+desc(LOCATION)+desc(SUPPLIER)+desc(METADATA)+desc(SELECTION)+")V")
    }

    fun migrate(source: String, platformShadowed: (String) -> Boolean = { false }): String {
        if (!source.contains("Pack.Info") || !source.contains("DATA_PACK_FORMAT") ||
            !source.contains("Pack.create") || javaEscape.containsMatchIn(source) ||
            !targetHasAbi()) return source

        val parser = JavaParser(ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
            .setPreprocessUnicodeEscapes(false)
            .setTabSize(1))
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) return source
        val unit = parsed.result.orElse(null) ?: return source
        if (unit.imports.any { it.isStatic } || platformShadowed(unit.packageDeclaration.map { it.nameAsString }.orElse(""))) return source
        val semantics = ExactJavaSemantics(unit)
        val declaredTypes = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        val exactNames = sourceTypes.map { it.substringAfterLast('.') } + listOf("net","java","String")
        if (exactNames.any { it in declaredTypes || semantics.hasValueDeclaration(it) }) return source
        if (unit.imports.any { !it.isAsterisk && it.name.identifier in listOf("net","java","String") &&
            it.nameAsString != "java.lang.String" }) return source
        if (sourceTypes.any { fqn ->
            unit.imports.filter { !it.isAsterisk && it.name.identifier == fqn.substringAfterLast('.') }
                .singleOrNull()?.nameAsString != fqn
        }) return source

        fun ancestors(node: Node) = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
        fun nativeType(node: Node?, name: String, scoped: Boolean = false): Boolean {
            val type = node as? ClassOrInterfaceType ?: return false
            return !type.typeArguments.isPresent && type.annotations.isEmpty() &&
                if (scoped) type.nameWithScope == name && type.scope.orElse(null)
                    ?.let { !it.typeArguments.isPresent && it.annotations.isEmpty() } == true
                else !type.scope.isPresent && type.nameAsString == name
        }

        fun const(expr: Node, owner: String, field: String): Boolean =
            expr is FieldAccessExpr && expr.nameAsString == field &&
                (expr.scope as? NameExpr)?.nameAsString == owner

        fun localRead(expr: Node, expected: String): Boolean {
            val name = expr as? NameExpr ?: return false
            return when (val declaration = semantics.declarationOf(name)) {
                is Parameter -> nativeType(declaration.type,expected)
                is VariableDeclarator -> declaration.parentNode.orElse(null) is VariableDeclarationExpr &&
                    nativeType(declaration.type,expected)
                else -> false
            }
        }

        val starts = buildList {
            add(0)
            source.forEachIndexed { i,c ->
                if (c == '\n' || c == '\r' && source.getOrNull(i+1) != '\n') add(i+1)
            }
        }
        fun offset(pos: Position): Int? {
            val first = starts.getOrNull(pos.line-1) ?: return null
            val end = starts.getOrNull(pos.line) ?: source.length
            return (first+pos.column-1).takeIf { it in first until end }
        }
        fun span(node: Node): Pair<Int,Int>? {
            val rng = node.range.orElse(null) ?: return null
            return (offset(rng.begin) ?: return null) to ((offset(rng.end) ?: return null)+1)
        }
        fun rangeText(pos: Pair<Int,Int>) = source.substring(pos.first,pos.second)
        val edits = mutableListOf<Edit>()
        for (decl in unit.findAll(VariableDeclarator::class.java)) {
            val type = decl.type as? ClassOrInterfaceType ?: continue
            if (!nativeType(type,"Pack.Info",true)) continue
            val expression = decl.parentNode.orElse(null) as? VariableDeclarationExpr ?: continue
            if (expression.variables.singleOrNull() !== decl) continue
            val statement = expression.parentNode.orElse(null) as? ExpressionStmt ?: continue
            val block = statement.parentNode.orElse(null) as? BlockStmt ?: continue
            val owners = ancestors(block).filterIsInstance<TypeDeclaration<*>>().toList()
            val owner = owners.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            if (owner.isInterface || owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty() ||
                ancestors(block).any { it is IfStmt || it is SwitchEntry || it is ConditionalExpr } ||
                owner.findAll(InstanceOfExpr::class.java).any { it.pattern.isPresent } ||
                owner.parentNode.orElse(null) !== unit ||
                ancestors(block).any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) continue
            val init = decl.initializer.orElse(null) as? ObjectCreationExpr ?: continue
            if (!nativeType(init.type,"Pack.Info",true) || init.scope.isPresent || init.typeArguments.isPresent ||
                init.anonymousClassBody.isPresent || init.arguments.size != 3 || !localRead(init.arguments[0],"Component")) continue
            val format = init.arguments[1]
            if (!const(format,"SharedConstants","DATA_PACK_FORMAT")) continue
            val flags = init.arguments[2] as? MethodCallExpr ?: continue
            if (flags.nameAsString != "of" || flags.typeArguments.isPresent || flags.arguments.isNotEmpty() ||
                (flags.scope.orElse(null) as? NameExpr)?.nameAsString != "FeatureFlagSet") continue

            val pos = block.statements.indexOfFirst { it === statement }
            if (pos < 0) continue
            val next = block.statements.getOrNull(pos+1) as? ExpressionStmt ?: continue
            val target = (next.expression as? VariableDeclarationExpr)?.variables?.singleOrNull() ?: continue
            if (!nativeType(target.type,"Pack")) continue
            val call = target.initializer.orElse(null) as? MethodCallExpr ?: continue
            if ((call.scope.orElse(null) as? NameExpr)?.nameAsString != "Pack" ||
                call.nameAsString != "create" || call.arguments.size != 9 || call.typeArguments.isPresent ||
                !localRead(call.arguments[0],"String") || !localRead(call.arguments[1],"Component") ||
                call.arguments[2] !is BooleanLiteralExpr || call.arguments[3] !is LambdaExpr ||
                !const(call.arguments[5],"PackType","SERVER_DATA") ||
                call.arguments[7] !is BooleanLiteralExpr ||
                !const(call.arguments[8],"PackSource","DEFAULT")) continue
            val position = call.arguments[6] as? FieldAccessExpr ?: continue
            if (position.nameAsString !in setOf("TOP","BOTTOM") ||
                !const(position.scope,"Pack","Position")) continue
            val use = call.arguments[4] as? NameExpr ?: continue
            if (semantics.declarationOf(use) !== decl ||
                block.findAll(NameExpr::class.java).filter { it.nameAsString == decl.nameAsString }.singleOrNull() !== use)
                continue

            val callSpan = span(call) ?: continue
            if (!source.startsWith("Pack.create(",callSpan.first) ||
                rangeText(callSpan).indexOf("Pack.create(", "Pack.create(".length) >= 0) continue
            val declName = span(type.name) ?: continue
            val ctorName = span(init.type.name) ?: continue
            val formatSpan = span(format) ?: continue
            val flagEnd = span(flags)?.second ?: continue
            if (rangeText(declName) != "Info" || rangeText(ctorName) != "Info" || source.getOrNull(flagEnd-1) != ')') continue
            val compatibility = "net.minecraft.server.packs.repository.PackCompatibility.forVersion(" +
                "new net.minecraft.util.InclusiveRange<>(" + rangeText(formatSpan) + "), " +
                "SharedConstants.getCurrentVersion().getPackVersion(PackType.SERVER_DATA))"
            edits += Edit(declName.first,declName.second,"Metadata")
            edits += Edit(ctorName.first,ctorName.second,"Metadata")
            edits += Edit(formatSpan.first,formatSpan.second,compatibility)
            edits += Edit(flagEnd,flagEnd,", java.util.List.of(), false")
        }
        if (edits.isEmpty()) return source
        val ordered = edits.sortedBy(Edit::from)
        if (ordered.zipWithNext().any { (a,b) -> a.until > b.from || a.from == b.from }) return source
        var result = source
        ordered.asReversed().forEach { result = result.replaceRange(it.from,it.until,it.text) }
        return if (parser.parse(result).isSuccessful) result else source
    }
}
