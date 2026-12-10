package com.modporter.rules.legacy

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** The subset whose new owners were checked in the pinned Forge 1.8.9 userdev JAR. */
internal object Forge1710To189FmlImports {
    private const val oldPrefix = "cpw.mods.fml."
    private const val newPrefix = "net.minecraftforge.fml."
    private val retained = setOf(
        "client.FMLClientHandler",
        "client.registry.ClientRegistry",
        "common.API",
        "common.FMLCommonHandler",
        "common.Loader",
        "common.Mod",
        "common.ModAPIManager",
        "common.SidedProxy",
        "common.event.FMLInitializationEvent",
        "common.event.FMLPostInitializationEvent",
        "common.event.FMLPreInitializationEvent",
        "common.eventhandler.SubscribeEvent",
        "common.network.FMLEventChannel",
        "common.network.FMLNetworkEvent",
        "common.network.IGuiHandler",
        "common.network.NetworkRegistry",
        "common.network.internal.FMLNetworkHandler",
        "common.network.internal.FMLProxyPacket",
        "common.registry.GameRegistry",
        "relauncher.Side",
        "relauncher.SideOnly"
    )
    data class Edit(val line: Int, val oldOwner: String, val newOwner: String)
    data class Result(val source: String, val edits: List<Edit>, val unresolved: Set<String>)

    /** Only rewrites import nodes; removed APIs, wildcards, and static members need separate proof. */
    fun rewrite(source: String): Result {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Cannot parse Java 8 source: " + parsed.problems.joinToString() }
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports.filter { it.nameAsString.startsWith(oldPrefix) }
        val approved = imports.filter {
            !it.isStatic && !it.isAsterisk && it.nameAsString.removePrefix(oldPrefix) in retained
        }
        val unresolved = imports.filter { it !in approved }.map {
            (if (it.isStatic) "static " else "") + it.nameAsString + if (it.isAsterisk) ".*" else ""
        }.toSortedSet()
        if (approved.isEmpty()) return Result(source, emptyList(), unresolved)
        LexicalPreservingPrinter.setup(unit)
        val edits = approved.map { declaration ->
            val old = declaration.nameAsString
            val new = newPrefix + old.removePrefix(oldPrefix)
            val line = declaration.range.orElseThrow().begin.line
            declaration.setName(new)
            Edit(line, old, new)
        }
        val generated = LexicalPreservingPrinter.print(unit)
        val verified = parser.parse(generated)
        require(verified.isSuccessful && verified.result.orElseThrow().imports.none { it.nameAsString in edits.map(Edit::oldOwner) }) {
            "Generated Forge FML imports did not reparse as expected"
        }
        return Result(generated, edits, unresolved)
    }
}

