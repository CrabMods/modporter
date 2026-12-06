package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** Carry the first port's holder identity paths across NeoForge's client recipe-map event. */
internal class Neo2612CreateRecipeIdentity(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled || unit.packageDeclaration.map { it.nameAsString }.orElse("") != GENERATED) return emptyList()
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        return when (type.nameAsString) {
            "LegacyRecipeIds" -> listOf({ migrateIdentityOwners(type) })
            "LegacyRecipeCodecs" -> listOf({ migrateCodecAssignment(type) })
            "LegacyRecipeIdentityClientEvents" -> listOf({ migrateClientEvent(unit, type, true) })
            "LegacyRecipeIdClientEvents" -> listOf({ migrateClientEvent(unit, type, false) })
            else -> emptyList()
        }
    }

    private fun migrateIdentityOwners(type: ClassOrInterfaceDeclaration) {
        // The server retains its manager. A client recipe generation now belongs to its connection.
        type.getFieldByName("COLLECTED_MANAGERS").orElseThrow().getVariable(0).setType("ReferenceQueue<Object>")
        val identity = type.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "ManagerIdentity" }
        identity.extendedTypes.single().setTypeArguments(StaticJavaParser.parseType("Object"))
        val constructor = identity.constructors.single()
        constructor.getParameter(0).setType("Object")
        constructor.getParameter(2).setType("ReferenceQueue<Object>")
        identity.getMethodsByName("equals").single().findAll(VariableDeclarator::class.java)
            .single { it.nameAsString == "manager" }.setType("Object")

        val assign = type.getMethodsByName("assignIds").single()
        assign.getParameter(1).setType("Object")
        assign.addParameter(HOLDERS, "holders")
        assign.findAll(ForEachStmt::class.java).single { it.iterable.toString() == "manager.getRecipes()" }
            .setIterable(NameExpr("holders"))
        type.getMethodsByName("assignServerIds").single().findAll(MethodCallExpr::class.java)
            .single { it.nameAsString == "assignIds" }.addArgument("manager.getRecipes()")

        val client = type.getMethodsByName("assignClientIds").single()
        client.getParameter(0).setType("Object").setName("connection")
        client.addParameter(HOLDERS, "holders")
        client.findAll(MethodCallExpr::class.java).single { it.nameAsString == "assignIds" }
            .setArgument(1, NameExpr("connection")).addArgument("holders")
    }

    private fun migrateCodecAssignment(type: ClassOrInterfaceDeclaration) {
        val managerAssignment = type.getMethodsByName("assignIds").single()
        val holderAssignment = managerAssignment.clone()
        holderAssignment.removeComment()
        holderAssignment.getParameter(0).setType(HOLDERS).setName("holders")
        holderAssignment.findAll(ForEachStmt::class.java).single().setIterable(NameExpr("holders"))
        managerAssignment.setBody(StaticJavaParser.parseBlock("{ assignIds(manager.getRecipes()); }"))
        val parsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
            .parseMethodDeclaration(holderAssignment.toString())
        check(parsed.isSuccessful) { "Cannot print the recipe holder assignment: ${parsed.problems}" }
        type.addMember(LexicalPreservingPrinter.setup(parsed.result.orElseThrow()))
    }

    private fun migrateClientEvent(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, identity: Boolean) {
        val imported = unit.imports.single { it.nameAsString == "net.neoforged.neoforge.client.event.RecipesUpdatedEvent" }
        imported.setName("net.neoforged.neoforge.client.event.RecipesReceivedEvent")
        val handler = type.getMethodsByName("onRecipesUpdated").single()
        handler.getParameter(0).setType("RecipesReceivedEvent")
        val body = handler.body.orElseThrow()
        val assignment = handler.findAll(MethodCallExpr::class.java).single { it.nameAsString in setOf("assignClientIds", "assignIds") }
        if (identity) {
            body.addStatement(0, StaticJavaParser.parseStatement("var connection = net.minecraft.client.Minecraft.getInstance().getConnection();"))
            body.addStatement(1, StaticJavaParser.parseStatement("if (connection == null) return;"))
            assignment.setArgument(0, NameExpr("connection")).addArgument("event.getRecipeMap().values()")
        } else assignment.setArgument(0, StaticJavaParser.parseExpression("event.getRecipeMap().values()"))
    }

    private companion object {
        const val GENERATED = "com.modporter.generated.create.compat"
        const val HOLDERS = "java.util.Collection<RecipeHolder<?>>"
    }
}
