package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.ObjectCreationExpr

/** Offer the current native format for the root resource type of the audited dynamic pack. */
internal class Neo2612CreateDynamicPacks(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (owner.fullyQualifiedName.orElse("") != "com.simibubi.create.foundation.pack.DynamicPack") return emptyList()
        val metadata = owner.constructors.single().findAll(ObjectCreationExpr::class.java)
            .single { it.type.nameAsString == "PackMetadataSection" }
        require(metadata.arguments.map(Any::toString) ==
            listOf("Component.empty()", "SharedConstants.getCurrentVersion().getPackVersion(packType)"))
        val method = owner.getMethodsByName("getMetadataSection").single()
        require(method.parameters.single().typeAsString == "MetadataSectionSerializer<T>" &&
            method.body.orElseThrow().statements.single().toString() ==
            "return deserializer == PackMetadataSection.TYPE ? (T) metadata : null;")
        val oldType = unit.imports.single { it.nameAsString == "net.minecraft.server.packs.metadata.MetadataSectionSerializer" }
        return listOf({
            val version = metadata.getArgument(1).asMethodCallExpr()
            version.setName("packVersion")
            metadata.setArgument(1, StaticJavaParser.parseExpression("new net.minecraft.util.InclusiveRange<>($version)"))
            oldType.setName("net.minecraft.server.packs.metadata.MetadataSectionType")
            method.getParameter(0).setType("MetadataSectionType<T>")
            method.body.orElseThrow().statements[0] = StaticJavaParser.parseStatement(
                "return deserializer == PackMetadataSection.forPackType(packType) ? (T) metadata : null;")
        })
    }
}
