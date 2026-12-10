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

/** Exact local adapters proved against the real older game and Forge ABI. */
internal object Forge1192HotBathSmallNativeContracts : Pass {
    override val name = "Forge 1.19.2 verified HotBath native contracts"
    override val order = 48

    private data class Contract(
        val path: String, val input: String, val output: String, val before: String, val after: String, val description: String,
    )

    // The old crop callback exposes the same queried BlockState; its reader is
    // unused. Forge's old block reach has exactly the same formula, including
    // the 0-reach case and +0.5 in creative. The old stack.copy handles EMPTY
    // by returning the shared singleton; never set its count.
    private val contracts = listOf(
        Contract("com/crabmod/hotbath/blocks/BathHerbCropBlock.java",
            "7849f40329663375dae6a0758dbdda29c266d509709a212ded9813f43b0ac82f",
            "cd39cdda56ba87491b48932faff4d12b7fa53852abc247140ee5c458345c9b35",
            "isValidBonemealTarget(LevelReader level,",
            "isValidBonemealTarget(BlockGetter level,",
            "Restore exact old BonemealableBlock reader callback"),
        Contract("com/crabmod/hotbath/events/BathWaterBottleEvents.java",
            "885a1f5f47918fa5b049e3cd6ab590490c612bea6c6b9e6c5f10eaf49f8426eb",
            "dd819144eaae1d36d1cc979a0e6a563195a1109eb5bae9bd43ee331b7b335ade",
            "double d0 = player.getBlockReach();",
            "double d0 = player.getReachDistance();",
            "Restore equivalent native Forge block reach"),
        Contract("com/crabmod/hotbath/mixin/create/GenericItemFillingMixin.java",
            "81dbe501242d2b0d89ff8894061879d1c1829292d5785f432dc5e9f70aff126e",
            "4456973fe5dbdc9990e6a49472578c179b5faec711dea6789920002bb39dce6d",
            "        var handler = stack.copyWithCount(1).getCapability(ForgeCapabilities.FLUID_HANDLER_ITEM).orElse(null);",
            "        ItemStack single = stack.copy();\n        if (single != ItemStack.EMPTY) single.setCount(1);\n        var handler = single.getCapability(ForgeCapabilities.FLUID_HANDLER_ITEM).orElse(null);",
            "Preserve one-item capability and never mutate shared EMPTY"),
    )

    private fun hash(text: String) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val source = projectDir.resolve("src/main/java")
        val changes = mutableListOf<Change>()
        val pending = linkedMapOf<Path, String>()
        fun fail(path: Path) = PassResult(name, emptyList(),
            errors = listOf("Unproved HotBath old native body or linked source path: $path"))
        if (!Files.isDirectory(source, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        for (contract in contracts) {
            val path = source.resolve(contract.path)
            if (!Files.exists(path, NOFOLLOW_LINKS)) continue
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return fail(path)
            var current = path.parent
            while (current != source) {
                if (Files.isSymbolicLink(current)) return fail(current)
                current = current.parent ?: return fail(path)
            }
            val original = Files.readString(path)
            val inputHash = hash(original)
            if (inputHash == contract.output) continue
            val start = original.indexOf(contract.before)
            if (inputHash != contract.input || start == -1 || start != original.lastIndexOf(contract.before)) return fail(path)
            val updated = original.replaceRange(start, start + contract.before.length, contract.after)
            if (hash(updated) != contract.output) return fail(path)
            changes += Change(path, 1 + original.take(start).count { it == '\n' }, contract.description,
                contract.before.trim(), contract.after.trim(), Confidence.HIGH, "forge1192-hotbath-small-native-contracts")
            pending[path] = updated
        }
        if (write) pending.forEach { (path, output) -> Files.writeString(path, output) }
        return PassResult(name, changes)
    }
}
