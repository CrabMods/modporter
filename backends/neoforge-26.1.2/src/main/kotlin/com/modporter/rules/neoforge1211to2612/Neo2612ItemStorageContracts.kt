package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt
import java.nio.file.Path

/** Keep the SDK storage ABI; add journaling only to source-owned construction. */
class Neo2612ItemStorageContracts {
    private var used = false
    private val storage = "net.neoforged.neoforge.items.ItemStackHandler"

    fun plan(project: Path, unit: CompilationUnit, reprints: MutableList<Expression>): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val helper = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer.LegacyItemStackHandler"
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "new" }) {
            val type = (reference.scope as? TypeExpr)?.type ?: continue
            require(!type.resolve().let { it.isReferenceType && it.asReferenceType().qualifiedName == storage }) {
                "Item storage constructor reference needs source-bound journal construction: $reference"
            }
        }
        for (type in unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            require(type.extendedTypes.none { it.resolve().asReferenceType().qualifiedName == storage }) {
                "Named item storage subclasses need source-bound journal inheritance: ${type.nameAsString}"
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "ItemStackHandler" || creation.type.resolve().asReferenceType().qualifiedName != storage) continue
            val constructor = creation.resolve()
            require(constructor.numberOfParams == 0 || constructor.numberOfParams == 1 && constructor.getParam(0).type.describe() == "int") {
                "Aliased item storage construction needs external-list journal ownership: $creation"
            }
            val members = creation.anonymousClassBody.orElseGet { com.github.javaparser.ast.NodeList() }
            for (member in members) {
                val method = member as? MethodDeclaration
                    ?: throw IllegalArgumentException("Item storage state needs an explicit transaction journal: $member")
                require(method.nameAsString in setOf("onContentsChanged", "getSlotLimit") && method.parameters.size == 1 &&
                    method.getParameter(0).type.resolve().describe() == "int" && !method.isStatic && method.body.isPresent) {
                    "Item storage override needs explicit journal transport: $method"
                }
                if (method.nameAsString == "getSlotLimit") {
                    val value = (method.body.orElseThrow().statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                    require(value is IntegerLiteralExpr) { "Item storage slot limit needs source-bound purity: $method" }
                } else {
                    require(method.type.isVoidType) { "Item storage notification signature changed: $method" }
                    for (call in method.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr }) {
                        require(call.nameAsString == "onContentsChanged" && call.arguments.size == 1 &&
                            call.resolve().declaringType().qualifiedName == storage) { "Item storage super call needs journal transport: $call" }
                        actions += { call.setName("onCommittedContentsChanged") }
                    }
                    actions += { method.setName("onCommittedContentsChanged") }
                }
            }
            // Protected backing-list writes bypass every mutation override.
            require(creation.findAll(NameExpr::class.java).none {
                it.nameAsString == "stacks" && it.resolve().let { field -> field.isField && field.asField().declaringType().qualifiedName == storage }
            } && creation.findAll(FieldAccessExpr::class.java).none {
                it.nameAsString == "stacks" && it.resolve().let { field -> field.isField && field.asField().declaringType().qualifiedName == storage }
            }) { "Direct item storage access needs explicit snapshot ownership: $creation" }
            actions += { creation.setType(StaticJavaParser.parseClassOrInterfaceType(helper)) }
            reprints += creation
            used = true
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("serializeNBT", "deserializeNBT")) continue
            val method = call.resolve()
            val scope = call.scope.orElse(null) ?: continue
            val receiver = scope.calculateResolvedType()
            if (!receiver.isReferenceType || receiver.asReferenceType().let { it.qualifiedName != storage && it.allAncestors.none { ancestor -> ancestor.qualifiedName == storage } }) continue
            require(method.declaringType().qualifiedName in setOf(storage, "net.neoforged.neoforge.common.util.INBTSerializable") &&
                call.arguments.size == (if (call.nameAsString == "serializeNBT") 1 else 2)) {
                "Item storage serialization override needs a source contract: $call"
            }
            val target = call.nameAsString
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), target).addArgument(scope.clone())
                call.arguments.forEach { replacement.addArgument(it.clone()) }
                call.replace(replacement)
            }
            used = true
        }
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer"
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemStackHandler.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemStackHandler.java") to source)
    }
}
