package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Stages only an exact, original owner-gated On save receiver. Never chooses a GUI or a storage file. */
internal class Forge1165ConfigOnSaveStage(
    private val targetAbi: Path,
    private val output: Path,
    private val sourceAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
) : ProjectScopedPass {
    override val name = "Forge config On save source staging"
    override val order = 0
    override val migratesBuildRoot = true
    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun execute(projectDir: Path, produce: Boolean): PassResult = try {
        val source = projectDir.toRealPath()
        val out = output
        require(out.isAbsolute && out.normalize() == out && out.parent.toRealPath() == out.parent &&
            !out.startsWith(source) && !Files.exists(out, NOFOLLOW_LINKS)) {
            "Config save stage requires a new external directory with a canonical existing parent"
        }
        val guard = Forge1165ConfigOwnerBootstrapSource.generate(targetAbi)
        val original = Forge1122LegacyPreInitConfigFlow(requireNotNull(sourceAbi) {
            "Missing exact legacy source ABI"
        }).observe(source).singleOrNull()
        val evidence = requireNotNull(original?.onSave) {
            "No single exact owner-gated native On save listener was proved"
        }
        val owner = requireNotNull(original).modId
        require(owner.matches(Regex("[a-z][a-z0-9_]{0,63}"))) { "Unsupported source owner literal" }
        val key = "com/modporter/compat/forge1165/config/OwnedConfigOnSave.java"
        val text = """
            package com.modporter.compat.forge1165.config;

            import com.electronwill.nightconfig.core.CommentedConfig;
            import com.electronwill.nightconfig.core.io.WritingException;
            import com.electronwill.nightconfig.core.io.WritingMode;
            import com.electronwill.nightconfig.toml.TomlFormat;
            import java.nio.file.Files;
            import java.nio.file.LinkOption;
            import java.nio.file.Path;
            import java.io.IOException;
            import org.apache.logging.log4j.LogManager;
            import org.apache.logging.log4j.Logger;
            import net.minecraftforge.fml.ModContainer;
            import net.minecraftforge.fml.ModLoadingContext;
            import net.minecraftforge.fml.ModLoadingStage;

            public final class OwnedConfigOnSave {
                private static final Logger LOG = LogManager.getLogger();
                private final Path imported;
                private final CommentedConfig storage;
                private OwnedConfigOnSave(Path imported, CommentedConfig storage) {
                    this.imported = imported;
                    this.storage = storage;
                }

                public static OwnedConfigOnSave open(ModContainer owner, Path imported) throws IOException {
                    ModLoadingContext context = ModLoadingContext.get();
                    if (owner == null || context.getActiveContainer() != owner ||
                            owner.getCurrentState() != ModLoadingStage.CONSTRUCT ||
                            context.extension() == null || !"$owner".equals(owner.getModId()))
                        throw new IllegalStateException("Config save receiver outside its exact owner construction");
                    if (imported == null || !imported.isAbsolute() ||
                            !Files.isRegularFile(imported, LinkOption.NOFOLLOW_LINKS) ||
                            !imported.equals(imported.toRealPath()))
                        throw new IllegalArgumentException("An existing canonical imported configuration is required");
                    try (java.io.Reader reader = Files.newBufferedReader(imported)) {
                        return new OwnedConfigOnSave(imported, TomlFormat.instance().createParser().parse(reader));
                    }
                }

                public CommentedConfig storage() { return storage; }

                // Legacy On listener gates on owner, not on the nullable GUI configuration id.
                // Use the supplied existing storage; do not clear, enumerate or recreate values.
                public void onConfigChanged(String eventOwner, String nullableLegacyConfigId) {
                    if (!"$owner".equals(eventOwner)) return;
                    try {
                        if (Files.isSymbolicLink(imported) || !imported.getParent().toRealPath().equals(imported.getParent()))
                            throw new IOException("Imported configuration path changed");
                        // Call the same synchronous native TOML writer without leaving the
                        // WriteSyncFileConfig currentlyWriting flag set on IO failure.
                        TomlFormat.instance().createWriter().write(storage, imported, WritingMode.REPLACE);
                    } catch (WritingException failure) {
                        if (!(failure.getCause() instanceof IOException)) throw failure;
                        LOG.error("Error while saving config {}.", imported, failure.getCause());
                    } catch (IOException failure) {
                        LOG.error("Error while saving config {}.", imported, failure);
                    }
                }
            }
        """.trimIndent() + "\n"
        fun sha(s: String) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)))
        val receipt = "CONFIG_ON_SAVE_RECEIVER_V1\n" +
            "mod_owner\t$owner\nsource_owner_sha256\t${original.sha256}\n" +
            "source_listener_sha256\t${evidence.sha256}\n" +
            "target_forge_runtime_abi_sha256\t${guard.targetAbiSha256}\n" +
            "generated_source_sha256\t${sha(text)}\noriginal_gui_binding\tHELD\n"
        val unit = out.resolve(key)
        if (produce) {
            val writes = ConfigBootstrapOwnedWrites()
            try {
                writes.createDirectory(out)
                var parent = out
                for (component in out.relativize(unit.parent)) {
                    parent = parent.resolve(component)
                    writes.createDirectory(parent)
                }
                writes.createText(unit, text)
                writes.createText(out.resolve("ON-SAVE.tsv"), receipt)
            } catch (failure: Exception) {
                writes.rollback(failure)
                throw failure
            }
        }
        PassResult(name, listOf(Change(unit, 1, "Source-proved owner-gated On save receiver", "",
            "SHA-256 ${sha(text)}", Confidence.HIGH, "forge1122-1165.config-on-save-receiver")),
            notes = listOf(ReportNote("Config On save", "original_gui_binding=HELD. Exact owner $owner and " +
                "listener ${evidence.file} proved; storage import, explicit GUI selection, Post and complete GUI remain separate.")))
    } catch (failure: Exception) {
        PassResult(name, emptyList(), errors = listOf(failure.message ?: failure.javaClass.simpleName))
    }
}
