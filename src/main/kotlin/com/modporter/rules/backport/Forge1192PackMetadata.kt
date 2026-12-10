package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Retarget only a closed, typed native pack metadata registrar, not other PackOutput consumers. */
internal object Forge1192PackMetadata : Pass {
    override val name = "Forge 1.19.2 native pack metadata provider"
    override val order = 29
    private const val writerName = "modporterWritePackMetadata1192"
    private const val modern = "net.minecraft.data.metadata.PackMetadataGenerator"
    private val owners = setOf(modern, "net.minecraft.SharedConstants", "net.minecraft.data.DataGenerator",
        "net.minecraft.data.PackOutput", "net.minecraft.network.chat.Component", "net.minecraft.server.packs.PackType",
        "net.minecraft.server.packs.metadata.pack.PackMetadataSection", "net.minecraftforge.data.event.GatherDataEvent", "java.util.Map")

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(root: Path, write: Boolean): PassResult {
        val java = root.resolve("src/main/java")
        if (!Files.isDirectory(java)) return PassResult(name, emptyList())
        val files = Files.walk(java).use { paths ->
            paths.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted().toList()
        }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val outputs = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        for (file in files) {
            val source = file.readText()
            if (modern !in source) continue
            fun reject(detail: String) = PassResult(name, emptyList(), errors = listOf("Unproved native pack metadata ($detail): $file"))
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return reject("Java parse")
            val unit = parsed.result.get()
            if (owners.any { owner -> unit.imports.count {
                    !it.isStatic && !it.isAsterisk && it.nameAsString == owner
                } != 1 }) return reject("known native types")
            val cls = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return reject("one owned class")
            if (cls.findAll(VariableDeclarator::class.java).any { it.nameAsString in setOf("net", "com", "java", "SharedConstants", "PackType", "Map", "Component") } ||
                cls.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString in setOf("net", "com", "java", "SharedConstants", "PackType", "Map", "Component") })
                return reject("native owners are shadowed")
            if (cls.methods.any { it.nameAsString == writerName }) return reject("metadata writer name is already owned")
            val method = cls.methods.singleOrNull { it.isStatic && it.parameters.singleOrNull()?.type?.asString() == "GatherDataEvent" }
                ?: return reject("one real Forge event handler")
            val stmt = method.body.orElse(null)?.statements ?: return reject("one method body")
            val declarations = method.findAll(VariableDeclarator::class.java)
            val gen = declarations.singleOrNull { it.type.asString() == "DataGenerator" } ?: return reject("owned DataGenerator")
            val output = declarations.singleOrNull { it.type.asString() == "PackOutput" } ?: return reject("owned PackOutput")
            val meta = declarations.singleOrNull { it.type.asString() == "PackMetadataGenerator" } ?: return reject("one metadata provider")
            val event = method.parameters.single().nameAsString
            if (gen.initializer.orElse(null)?.toString() != "$event.getGenerator()" ||
                output.initializer.orElse(null)?.toString() != "${gen.nameAsString}.getPackOutput()" ||
                meta.initializer.orElse(null)?.toString() != "new PackMetadataGenerator(${output.nameAsString})")
                return reject("exact handler sources")
            val providerStatement = meta.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt ?: return reject("local declaration")
            val index = stmt.indexOf(providerStatement)
            if (index < 0 || stmt.size != index + 4) return reject("metadata must be the last contiguous registration")
            val formats = ((stmt[index+1] as? ExpressionStmt)?.expression)?.let {
                if (it.isVariableDeclarationExpr) it.asVariableDeclarationExpr().variables.singleOrNull() else null
            } ?: return reject("pack format declaration")
            if (formats.type.asString().replace(" ", "") != "Map<PackType,Integer>" ||
                formats.initializer.orElse(null)?.toString() != "Map.of(PackType.SERVER_DATA, SharedConstants.getCurrentVersion().getPackVersion(PackType.SERVER_DATA))")
                return reject("preserve exact independent client and server versions")
            val add = (stmt[index+2] as? ExpressionStmt)?.expression as? MethodCallExpr ?: return reject("one metadata section add")
            if (add.nameAsString != "add" || add.scope.orElse(null)?.toString() != meta.nameAsString ||
               add.arguments.size != 2 || add.arguments[0].toString() != "PackMetadataSection.TYPE") return reject("one Forge pack section")
            val section = add.arguments[1] as? ObjectCreationExpr ?: return reject("native section creation")
            if (section.type.asString() != "PackMetadataSection" || section.arguments.size != 3 ||
                section.arguments[1].toString() != "SharedConstants.getCurrentVersion().getPackVersion(PackType.CLIENT_RESOURCES)" ||
                (section.arguments[2] as? NameExpr)?.nameAsString != formats.nameAsString ||
                section.anonymousClassBody.isPresent) return reject("exact native section constructor")
            val desc = section.arguments[0] as? MethodCallExpr ?: return reject("literal component constructor")
            if (desc.nameAsString !in setOf("literal", "translatable") || desc.scope.orElse(null)?.toString() != "Component" ||
                desc.arguments.singleOrNull()?.isStringLiteralExpr != true) return reject("literal component constructor")
            val register = (stmt.last() as? ExpressionStmt)?.expression as? MethodCallExpr ?: return reject("one Forge registration")
            if (register.nameAsString != "addProvider" || register.scope.orElse(null)?.toString() != gen.nameAsString ||
                register.arguments.size != 2 || (register.arguments[1] as? NameExpr)?.nameAsString != meta.nameAsString)
                return reject("one Forge registration")
            val flag = register.arguments[0]
            val condition = flag.isBooleanLiteralExpr || (flag as? MethodCallExpr)?.let {
                it.scope.orElse(null)?.toString() == event && it.arguments.isEmpty() && it.nameAsString in setOf("includeClient", "includeServer")
            } == true
            if (!condition || unit.findAll(NameExpr::class.java).count { it.nameAsString == meta.nameAsString } != 2 ||
                unit.findAll(NameExpr::class.java).count { it.nameAsString == formats.nameAsString } != 1)
                return reject("closed metadata owner and real Forge inclusion gate")
            val from = providerStatement.range.orElseThrow().begin.line
            val to = stmt.last().range.orElseThrow().end.line
            val importLine = unit.imports.single { it.nameAsString == modern }.range.orElseThrow().begin.line
            val lines = source.split('\n')
            if (lines[importLine - 1].trim() != "import $modern;" || from <= importLine ||
                lines[from - 1].trimStart().substringBefore(' ').trim() != "PackMetadataGenerator" ||
                lines[to - 1].trimEnd().lastOrNull() != ';' ||
                !lines[to - 1].trimStart().startsWith("${gen.nameAsString}.addProvider("))
                return reject("exact statement boundaries")
            val indent = lines[from - 1].takeWhile(Char::isWhitespace)
            val replacement = writer(gen.nameAsString, meta.nameAsString, flag.toString(), desc.toString()).prependIndent(indent)
            val removed = linkedSetOf(importLine)
            // A standalone launcher has no remaining PackOutput.  A mixed launcher retains
            // the original declaration and import for the separate provider provenance gate.
            if (unit.findAll(NameExpr::class.java).count { it.nameAsString == output.nameAsString } == 1 &&
                unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).count { it.nameAsString == "PackOutput" } == 1) {
                val declaration = output.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                    ?: return reject("exact unused output declaration")
                val declarationLine = declaration.range.orElseThrow().begin.line
                val outputImportLine = unit.imports.single { it.nameAsString == "net.minecraft.data.PackOutput" }.range.orElseThrow().begin.line
                if (declarationLine >= from || lines[declarationLine - 1].trim() != declaration.toString() ||
                    lines[outputImportLine - 1].trim() != "import net.minecraft.data.PackOutput;")
                    return reject("exact unused output statement boundaries")
                removed += declarationLine
                removed += outputImportLine
            }
            val close = cls.range.orElseThrow().end.line
            if (close <= to || lines[close-1].trim() != "}") return reject("exact class boundary")
            val helper = nativeWriter().prependIndent("    ")
            val result = (lines.take(from-1).filterIndexed { i, _ -> i+1 !in removed } + replacement.lines() +
                lines.subList(to, close-1) + listOf("") + helper.lines() + lines.drop(close-1)).joinToString("\n")
            if (result.contains("PackMetadataGenerator")) return reject("untranslated metadata owner")
            outputs[file] = result
            changes += Change(file, from, "Restore one native Forge pack metadata provider and its exact registration gate",
                "PackMetadataGenerator", "DataProvider.saveStable + native PackMetadataSection round trip", Confidence.HIGH, "forge1192-native-pack-metadata")
        }
        if (write) outputs.forEach { (file, source) -> file.writeText(source) }
        return PassResult(name, changes)
    }

    private fun writer(gen: String, name: String, flag: String, description: String): String = """
        net.minecraft.data.DataProvider $name = new net.minecraft.data.DataProvider() {
            private final java.nio.file.Path metadataFile = $gen.getOutputFolder().resolve("pack.mcmeta");
            private final net.minecraft.network.chat.Component packDescription = $description;
            private final int resourceFormat = net.minecraft.SharedConstants.getCurrentVersion().getPackVersion(com.mojang.bridge.game.PackType.RESOURCE);
            private final int dataFormat = net.minecraft.SharedConstants.getCurrentVersion().getPackVersion(com.mojang.bridge.game.PackType.DATA);

            @Override public String getName() { return "Pack Metadata"; }

            @Override public void run(net.minecraft.data.CachedOutput output) throws java.io.IOException {
                $writerName(output, metadataFile, packDescription, resourceFormat, dataFormat);
            }
        };
        $gen.addProvider($flag, $name);
    """.trimIndent()

    private fun nativeWriter(): String = """
        private static void $writerName(net.minecraft.data.CachedOutput output, java.nio.file.Path metadataFile,
                net.minecraft.network.chat.Component packDescription, int resourceFormat, int dataFormat) throws java.io.IOException {
        var pack = new com.google.gson.JsonObject();
        pack.add("description", net.minecraft.network.chat.Component.Serializer.toJsonTree(packDescription));
        pack.addProperty("pack_format", resourceFormat);
        pack.addProperty("forge:data_pack_format", dataFormat);
        var format = net.minecraft.server.packs.metadata.pack.PackMetadataSection.SERIALIZER.fromJson(pack);
        if (!net.minecraft.network.chat.Component.Serializer.toJsonTree(format.getDescription())
                .equals(net.minecraft.network.chat.Component.Serializer.toJsonTree(packDescription))
                || format.getPackFormat(net.minecraft.server.packs.PackType.CLIENT_RESOURCES) != resourceFormat
                || format.getPackFormat(net.minecraft.server.packs.PackType.SERVER_DATA) != dataFormat) {
            throw new java.io.IOException("Native Forge pack metadata did not round-trip");
        }
        var contents = new com.google.gson.JsonObject();
        contents.add(net.minecraft.server.packs.metadata.pack.PackMetadataSection.SERIALIZER.getMetadataSectionName(), pack);
        net.minecraft.data.DataProvider.saveStable(output, contents, metadataFile);
        }
    """.trimIndent()
}
