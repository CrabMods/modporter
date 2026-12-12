package com.modporter.rules.legacy

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** Forge resource domains are lower-case, but FML indexes the original case of a mod ID.
 * Only bridge lookups originating in the item registry. Never rename resources or registrations.
 */
internal object LegacyRegistryOwners {
    fun rewrite(source: String): String {
        if ("findUniqueIdentifierFor" !in source || "findContainerFor" !in source || "modporterRegistryOwner" in source)
            return source
        val cu = StaticJavaParser.parse(source)
        val imports = cu.imports.map { it.nameAsString }.toSet()
        val fml = "net.minecraftforge.fml.common"
        if (!imports.containsAll(setOf("$fml.FMLCommonHandler", "$fml.ModContainer", "$fml.registry.GameRegistry"))) return source
        val hits = mutableListOf<MethodCallExpr>()
        for (method in cu.findAll(MethodDeclaration::class.java)) {
            val body = method.body.orElse(null) ?: continue
            val loops = body.statements.filterIsInstance<ForEachStmt>()
            val scan = loops.singleOrNull { it.iterable.toString().endsWith("Item.itemRegistry") } ?: continue
            val key = scan.findAll(VariableDeclarator::class.java).singleOrNull {
                it.typeAsString == "String" && it.initializer.orElse(null)?.toString() ==
                    "GameRegistry.findUniqueIdentifierFor(" + scan.variable.variables.single().nameAsString + ").modId"
            } ?: continue
            for (group in loops) {
                val entries = group.iterable as? MethodCallExpr ?: continue
                if (entries.nameAsString != "entrySet" || !entries.scope.isPresent || !entries.scope.get().isNameExpr) continue
                val map = entries.scope.get().toString()
                val local = body.statements.filter { it.isExpressionStmt }.flatMap { it.findAll(VariableDeclarator::class.java) }
                    .singleOrNull { it.nameAsString == map && it.typeAsString.startsWith("HashMap<String,") } ?: continue
                if (local.initializer.orElse(null)?.isObjectCreationExpr != true) continue
                val writes = body.findAll(MethodCallExpr::class.java).filter {
                    it.scope.orElse(null)?.toString() == map && it.nameAsString !in setOf("entrySet", "get", "remove")
                }
                val put = writes.singleOrNull() ?: continue
                if (put.nameAsString != "put" || put.arguments.size != 2 || put.arguments[0].toString() != key.nameAsString ||
                    !scan.isAncestorOf(put)) continue
                val entry = group.variable.variables.single().nameAsString
                group.findAll(MethodCallExpr::class.java).filterTo(hits) {
                    it.toString() == "FMLCommonHandler.instance().findContainerFor($entry.getKey())"
                }
            }
        }
        val call = hits.singleOrNull() ?: return source
        val owner = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
            ?: return source
        if (owner.isInterface || owner.isNestedType) return source
        LexicalPreservingPrinter.setup(cu)
        call.removeScope()
        call.setName("modporterRegistryOwner")
        owner.addMember(StaticJavaParser.parseBodyDeclaration("""
            private static ModContainer modporterRegistryOwner(String domain) {
                ModContainer exact = FMLCommonHandler.instance().findContainerFor(domain);
                if (exact != null || domain == null) return exact;
                ModContainer result = null;
                for (ModContainer container : net.minecraftforge.fml.common.Loader.instance().getModList()) {
                    if (!container.getModId().toLowerCase(java.util.Locale.ROOT).equals(domain)) continue;
                    if (result != null) return null;
                    result = container;
                }
                return result;
            }
        """))
        val result = LexicalPreservingPrinter.print(cu)
        StaticJavaParser.parse(result)
        return result
    }

    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 2)
        val input = Files.readString(Path.of(args[0]))
        val result = rewrite(input)
        require(result != input && rewrite(result) == result) { "No unambiguous registry owner lookup" }
        Files.writeString(Path.of(args[1]), result, StandardOpenOption.CREATE_NEW)
    }
}
