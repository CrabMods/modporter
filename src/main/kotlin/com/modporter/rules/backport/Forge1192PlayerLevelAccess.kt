package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Reviewed Forge backport of Player.level() to inherited Entity.getLevel().
 * Deliberately confined to the three byte-exact pinned source files: the receiver
 * of each call was validated on Mojang's actual 1.19.2 mappings and compiler.
 * Do not generalize to other level() methods or guesses about receiver types.
 */
internal object Forge1192PlayerLevelAccess : Pass {
    override val name = "Forge 1.19.2 exact Player level access"
    override val order = 35
    private const val OLD = "player.level()"
    private const val NEW = "player.getLevel()"
    private const val root = "src/main/java/thetadev/constructionwand"
    private val pins = linkedMapOf(
        "basics/CommonEvents.java" to ("f63fc726b8b4920fdd5a36990dab1fb558e4439630bd274d07e44178a0f8e3d6" to
            "755b8d76785ecc07b09bcef31cea60f762b9da2097eb1770800003666ae54a3b"),
        "client/RenderBlockPreview.java" to ("4a8889521bdd9347f095ca37c0a10f1eb3f5ca66928dd433b3df7f8e78893898" to
            "f0f817734054eebfb091a2ab883a21566c9624f2de50054804192b5ba7c5d497"),
        "wand/undo/UndoHistory.java" to ("1e1404754c38edd1b4a70a37ace95e522450d2ca168c2a2b6390db683205ade8" to
            "5441cb0bd2c4afcfe2c43f79d8959d42353d22a9b95c4092f3cb6d20a2fbd319"),
    )

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun sha(bytes: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun run(project: Path, write: Boolean): PassResult {
        val sources = project.resolve(root)
        if (!Files.exists(sources, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        fun failure(path: Path): PassResult =
            PassResult(name, emptyList(), errors = listOf("Unproved pinned Player level access at $path"))
        val pending = linkedMapOf<Path, ByteArray>()
        val changes = mutableListOf<Change>()
        for ((rel, pin) in pins) {
            val file = sources.resolve(rel)
            var base = file.parent
            while (base != project && base.startsWith(project)) {
                if (Files.isSymbolicLink(base)) return failure(base)
                base = base.parent ?: break
            }
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return failure(file)
            val bytes = Files.readAllBytes(file)
            when (sha(bytes)) {
                pin.second -> continue
                pin.first -> Unit
                else -> return failure(file)
            }
            val text = bytes.toString(Charsets.UTF_8)
            val pos = text.indexOf(OLD)
            if (pos < 0 || pos != text.lastIndexOf(OLD)) return failure(file)
            val output = text.replaceRange(pos, pos + OLD.length, NEW).toByteArray(Charsets.UTF_8)
            if (sha(output) != pin.second) return failure(file)
            pending[file] = output
            changes += Change(file, 1 + text.substring(0, pos).count { it == '\n' },
                "Retarget the reviewed Forge 1.19.2 Player world accessor", OLD, NEW,
                Confidence.HIGH, "forge1192-exact-player-level")
        }
        if (write) pending.forEach { (path, bytes) -> Files.write(path, bytes) }
        return PassResult(name, changes)
    }
}
