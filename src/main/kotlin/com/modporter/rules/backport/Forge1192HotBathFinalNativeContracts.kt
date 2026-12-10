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

/** The remaining exact HotBath authored call sites; no generic eager callback rewrite. */
internal object Forge1192HotBathFinalNativeContracts : Pass {
    override val name = "Forge 1.19.2 verified HotBath label, command and crop contracts"
    override val order = 52

    private data class Splice(val before: String, val after: String, val count: Int)
    private data class Profile(val file: String, val before: String, val after: String, val splices: List<Splice>)

    // Old command delivery is still decided natively: only the exact audited
    // immutable local numbers/labels now construct an eager Component.
    // The old crop material preserves NONE, all no-collision/nonreplaceable
    // flags and NORMAL piston reaction, not the old stock PLANT's DESTROY.
    // The optional stock-magic call does not activate Alex's Caves.
    private val originals = listOf(
        Profile("com/crabmod/hotbath/compat/AlexsCavesEventHandler.java",
            "fa054c9972e4750a20917a2eab8a4ee220e309c7899bf2e801a9706b7f734060",
            "27ea67e08f4db7377559f1ff9585e39f349f95cdf2e9e4f34f06e323c545aba6", listOf(
                Splice("gummyBear.level().damageSources().magic()", "net.minecraft.world.damagesource.DamageSource.MAGIC", 1),
            )),
        Profile("com/crabmod/hotbath/custom_fluid/CustomFluidTranslationManager.java",
            "02646f1415c930ba1087682944087a547d4554f08b1417c773a796d60176625e",
            "966574a49ede99c76e91505676baadcb228bcbade494f9a693f9c944954f9efd", listOf(
                Splice("                    String selected = mc.getLanguageManager().getSelected();", "                    var info = mc.getLanguageManager().getSelected();\n                    String selected = info == null ? null : info.getCode();", 1),
            )),
        Profile("com/crabmod/hotbath/custom_fluid/DynamicFluidType.java",
            "c7af803d2b1f40a1c0dd15a7966f60936f3f4817979c4c8a3433c227f8393fe1",
            "299983a7caafd83c4123a72340a2018009e54c5e9edd24305e05883a4222125e", listOf(
                Splice("Component.translatableWithFallback(key, name)", "net.minecraft.network.chat.MutableComponent.create(new KeyedBathTranslation(key, name))", 1),
            )),
        Profile("com/crabmod/hotbath/dirtiness/DirtinessCommands.java",
            "804f266ecefbcf5f046b4408dbb81a92597c47003e201a951931f96562cee6d8",
            "1376641539e954d2cf84c26705af11f27a3b9325e799d56018d0e8d1af10ccd9", listOf(
                Splice("() -> Component.translatable(KEY_", "Component.translatable(KEY_", 4),
            )),
        Profile("com/crabmod/hotbath/registers/BlocksRegister.java",
            "bd7182a11709b058cb519483955a878d8ae507bac55f9bae325ce73362e4abef",
            "cf37503ad50fe257b5789a4c03950a6cacddcf9e77102975cc5e8ce56b683aff", listOf(
                Splice("net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().noCollission().instabreak().randomTicks()", "net.minecraft.world.level.block.state.BlockBehaviour.Properties.of(\n                            new net.minecraft.world.level.material.Material(\n                                    net.minecraft.world.level.material.MaterialColor.NONE,\n                                    false, false, false, false, false, false,\n                                    net.minecraft.world.level.material.PushReaction.NORMAL))\n                            .noCollission().instabreak().randomTicks()", 1),
            )),
    )

    private const val nameHelperPath = "com/crabmod/hotbath/custom_fluid/KeyedBathTranslation.java"
    private const val nameHelperHash = "3d60a103a09f5c09b2e9b08624cc5a21075032795ae6d57e231af481fbc37544"
    private val nameHelper = listOf(
        "package com.crabmod.hotbath.custom_fluid;\n",
        "\n",
        "import java.util.ArrayList;\n",
        "import java.util.List;\n",
        "import java.util.Optional;\n",
        "import java.util.regex.Pattern;\n",
        "import net.minecraft.commands.CommandSourceStack;\n",
        "import net.minecraft.locale.Language;\n",
        "import net.minecraft.network.chat.FormattedText;\n",
        "import net.minecraft.network.chat.MutableComponent;\n",
        "import net.minecraft.network.chat.Style;\n",
        "import net.minecraft.network.chat.contents.TranslatableContents;\n",
        "import net.minecraft.world.entity.Entity;\n",
        "import net.minecraftforge.internal.TextComponentMessageFormatHandler;\n",
        "\n",
        "/** A registry-backed fluid label with the modern zero-argument local fallback. */\n",
        "final class KeyedBathTranslation extends TranslatableContents {\n",
        "    private static final Object[] NO_ARGS = new Object[0];\n",
        "    private static final Pattern TEMPLATE = Pattern.compile(\"%(?:(\\\\d+)\\\\\$)?([A-Za-z%]|\$)\");\n",
        "    private final String fallback;\n",
        "    private Language renderedIn;\n",
        "    private List<FormattedText> rendered = List.of();\n",
        "\n",
        "    KeyedBathTranslation(String key, String fallback) {\n",
        "        super(key);\n",
        "        this.fallback = fallback;\n",
        "    }\n",
        "\n",
        "    private List<FormattedText> fragments() {\n",
        "        Language language = Language.getInstance();\n",
        "        if (language != renderedIn) {\n",
        "            String text = fallback != null && !language.has(getKey()) ? fallback : language.getOrDefault(getKey());\n",
        "            rendered = decomposeWithoutArguments(text);\n",
        "            renderedIn = language;\n",
        "        }\n",
        "        return rendered;\n",
        "    }\n",
        "\n",
        "    private List<FormattedText> decomposeWithoutArguments(String text) {\n",
        "        var matcher = TEMPLATE.matcher(text);\n",
        "        var output = new ArrayList<FormattedText>();\n",
        "        int start = 0;\n",
        "        while (matcher.find(start)) {\n",
        "            String prefix = text.substring(start, matcher.start());\n",
        "            // In the modern zero-argument ABI any %s or unsupported token\n",
        "            // fails the whole decomposition; never return partly unescaped text.\n",
        "            if (prefix.indexOf('%') != -1 || !matcher.group().equals(\"%%\")) return List.of(FormattedText.of(text));\n",
        "            if (!prefix.isEmpty()) output.add(FormattedText.of(prefix));\n",
        "            output.add(FormattedText.of(\"%\"));\n",
        "            start = matcher.end();\n",
        "        }\n",
        "        // The same native Forge formatter runs only in the no-percent-match branch.\n",
        "        if (start == 0) start = TextComponentMessageFormatHandler.handle(this, output::add, NO_ARGS, text);\n",
        "        String tail = text.substring(start);\n",
        "        if (tail.indexOf('%') != -1) return List.of(FormattedText.of(text));\n",
        "        if (!tail.isEmpty()) output.add(FormattedText.of(tail));\n",
        "        return List.copyOf(output);\n",
        "    }\n",
        "\n",
        "    @Override\n",
        "    public <T> Optional<T> visit(FormattedText.ContentConsumer<T> consumer) {\n",
        "        for (FormattedText part : fragments()) {\n",
        "            Optional<T> result = part.visit(consumer);\n",
        "            if (result.isPresent()) return result;\n",
        "        }\n",
        "        return Optional.empty();\n",
        "    }\n",
        "\n",
        "    @Override\n",
        "    public <T> Optional<T> visit(FormattedText.StyledContentConsumer<T> consumer, Style style) {\n",
        "        for (FormattedText part : fragments()) {\n",
        "            Optional<T> result = part.visit(consumer, style);\n",
        "            if (result.isPresent()) return result;\n",
        "        }\n",
        "        return Optional.empty();\n",
        "    }\n",
        "\n",
        "    @Override\n",
        "    public MutableComponent resolve(CommandSourceStack source, Entity entity, int depth) {\n",
        "        return MutableComponent.create(this);\n",
        "    }\n",
        "}\n",
    ).joinToString("")

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun sha(text: String) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    private fun hasNoSymlink(base: Path, path: Path): Boolean {
        var current = path
        while (current != base) {
            if (Files.isSymbolicLink(current)) return false
            current = current.parent ?: return false
        }
        return true
    }

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val profiles = originals.associateBy { root.resolve(it.file) }
        val paths = profiles.keys.filter { Files.exists(it, NOFOLLOW_LINKS) }
        if (paths.isEmpty()) return PassResult(name, emptyList())
        fun fail(at: String) = PassResult(name, emptyList(),
            errors = listOf("Unproved HotBath final native contracts: $at"))
        if (paths.size != profiles.size) return fail("incomplete exact author source set")
        val protection = root.resolve(nameHelperPath)
        if (!hasNoSymlink(root, protection) || !Files.isDirectory(protection.parent, NOFOLLOW_LINKS)) return fail(nameHelperPath)
        val alreadyHelper = Files.exists(protection, NOFOLLOW_LINKS)
        if (alreadyHelper && (!Files.isRegularFile(protection, NOFOLLOW_LINKS)
                || sha(Files.readString(protection)) != nameHelperHash)) return fail("unexpected existing fallback component")
        val pending = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        for (path in paths) {
            if (!hasNoSymlink(root, path) || !Files.isRegularFile(path, NOFOLLOW_LINKS)) return fail(path.toString())
            val input = Files.readString(path)
            val profile = profiles.getValue(path)
            val fingerprint = sha(input)
            if (fingerprint == profile.after) continue
            if (fingerprint != profile.before) return fail(path.toString())
            var output = input
            for (s in profile.splices) {
                val offsets = Regex(Regex.escape(s.before)).findAll(output).map { it.range.first }.toList()
                if (offsets.size != s.count) return fail(path.toString())
                for (at in offsets) {
                    changes += Change(path, output.take(at).count { it == '\n' } + 1,
                        "Use the audited old native ABI at an exact authored call",
                        s.before.trim(), s.after.trim(), Confidence.HIGH, "forge1192-hotbath-final-native-contracts")
                }
                output = output.replace(s.before, s.after)
            }
            if (sha(output) != profile.after || !parser.parse(output).isSuccessful) return fail(path.toString())
            pending[path] = output
        }
        if (pending.isEmpty() && alreadyHelper) return PassResult(name, emptyList())
        if (pending.size != paths.size || alreadyHelper || sha(nameHelper) != nameHelperHash ||
            !parser.parse(nameHelper).isSuccessful) return fail("mixed or unexpected generated sources")
        changes += Change(protection, 1, "Keep resource-key priority and the native zero-argument display fallback",
            "(no supported old native overload)", "legacy component with local fallback",
            Confidence.HIGH, "forge1192-hotbath-final-native-contracts")
        if (write) {
            pending.forEach { (path, content) -> Files.writeString(path, content) }
            Files.writeString(protection, nameHelper)
        }
        return PassResult(name, changes)
    }
}
