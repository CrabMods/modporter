package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** The verified HotBath optional Alex's Mobs calls; does not activate the dependency. */
internal object Forge1192HotBathAlexMobsNativeCalls : Pass {
    override val name = "Forge 1.19.2 verified HotBath Alex's Mobs calls"
    override val order = 51

    private data class TokenEdit(val before: String, val after: String, val occurrences: Int)
    private data class Profile(val file: String, val before: String, val after: String, val edits: List<TokenEdit>)

    // The actual old publisher 1.21.1 Capuchin and Raccoon extend
    // TamableAnimal. 1.20 ItemEntity.getOwner resolves its UUID in only the
    // item's own ServerLevel. Reproduce every source lookup, not just presence
    // of an owner UUID or a server-wide player-list lookup.
    private val exact = listOf(
        Profile("com/crabmod/hotbath/compat/AlexsMobsEventHandler.java",
            "6f4bfe0eb9c9fa4b09e4f6c4bdcd16b5aee50402d3870fbd7fc3047a418e15cc",
            "474eb6a80bbff008500ef1b48bb929ad18adeed05aacdde31466be5a8df7d0e2", listOf(
                TokenEdit("monkey.level()", "monkey.getLevel()", 4),
            )),
        Profile("com/crabmod/hotbath/mixin/alexsmobs/CapuchinTamingMixin.java",
            "a7ced596d48f7d124f12e1a86f8a7c0191a2a7f02fbc60e457b755de1f92157b",
            "a1aba353fc3122a058218a06e72cf4c9d05965c73b87442727b2af9f1cdf1ad3", listOf(
                TokenEdit("self.level()", "self.getLevel()", 2),
                TokenEdit("monkey.level()", "monkey.getLevel()", 1),
                TokenEdit("itemEntity.getOwner()", "hotbath\$resolveItemOwner(itemEntity)", 3),
                TokenEdit("    /**\n     * Check if the monkey is currently in a hot spring fluid block.\n", "    @Unique\n    private static net.minecraft.world.entity.Entity hotbath\$resolveItemOwner(ItemEntity item) {\n        java.util.UUID uuid = item.getOwner();\n        if (uuid == null || !(item.getLevel() instanceof net.minecraft.server.level.ServerLevel serverLevel)) {\n            return null;\n        }\n        return serverLevel.getEntity(uuid);\n    }\n\n    /**\n     * Check if the monkey is currently in a hot spring fluid block.\n", 1),
            )),
        Profile("com/crabmod/hotbath/mixin/alexsmobs/RaccoonAIWashMixin.java",
            "b285e67e29e630468f774d8a969b773221d6b4bba6c30f5b1998ab6bdeb822a4",
            "f2954045a1b4000e23dda2e25d933d2b69724bae5ff113cd733442af59009802", listOf(
                TokenEdit("raccoon.level()", "raccoon.getLevel()", 1),
            )),
        Profile("com/crabmod/hotbath/mixin/alexsmobs/RaccoonTamingMixin.java",
            "5b9419a61a05036cdb4281a5eca4c54aaa16f0d2328d47fd170036c82fab555b",
            "14efb280230bdeb89fc02a3398617e6fe22ceb273dc903ba0723fb5ac3494fcd", listOf(
                TokenEdit("self.level()", "self.getLevel()", 3),
            )),
    )

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun hash(text: String) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val source = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(source, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val profiles = exact.associateBy { source.resolve(it.file) }
        val work = profiles.keys.filter { Files.exists(it, NOFOLLOW_LINKS) }
        if (work.isEmpty()) return PassResult(name, emptyList())
        fun fail(detail: String) = PassResult(name, emptyList(),
            errors = listOf("Unproved HotBath optional Alex's Mobs source: $detail"))
        if (work.size != profiles.size) return fail("incomplete audited author source set")
        val pending = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        for (path in work) {
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return fail(path.toString())
            var p = path.parent
            while (p != source) {
                if (Files.isSymbolicLink(p)) return fail(p.toString())
                p = p.parent ?: return fail(path.toString())
            }
            val profile = profiles.getValue(path)
            val before = Files.readString(path)
            val digest = hash(before)
            if (digest == profile.after) continue
            if (digest != profile.before) return fail(path.toString())
            var after = before
            for (edit in profile.edits) {
                if (Regex(Regex.escape(edit.before)).findAll(after).count() != edit.occurrences) return fail(path.toString())
                after = after.replace(edit.before, edit.after)
            }
            if (hash(after) != profile.after || !parser.parse(after).isSuccessful) return fail(path.toString())
            changes += Change(path, 1, "Preserve old native world access and same-world nullable item owner",
                "1.20 entity world/owner access", "1.19.2 native getter and item-world UUID lookup",
                Confidence.HIGH, "forge1192-hotbath-alexmobs-native-calls")
            pending[path] = after
        }
        if (pending.isNotEmpty() && pending.size != work.size) return fail("mixed source and native cohort")
        if (write) pending.forEach { (path, native) -> Files.writeString(path, native) }
        return PassResult(name, changes)
    }
}
