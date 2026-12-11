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

internal class Forge1165ConfigCommandStage(
    private val targetAbi: Path, private val output: Path,
    private val oldAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
) : ProjectScopedPass {
    override val name = "Original server config command registration staging"
    override val order = 0
    override val migratesBuildRoot = true
    override fun analyze(projectDir: Path) = execute(projectDir,false)
    override fun apply(projectDir: Path) = execute(projectDir,true)
    override fun finishProject(projectDir: Path) = Unit

    private fun execute(projectDir: Path, produce: Boolean): PassResult = try {
        val root=projectDir.toRealPath()
        val out=output
        require(out.isAbsolute && out.normalize()==out && out.parent.toRealPath()==out.parent &&
            !out.startsWith(root) && !Files.exists(out,NOFOLLOW_LINKS)) {
            "Server command stage requires a new external output directory"
        }
        val old=requireNotNull(oldAbi) { "Expected exact legacy Forge source ABI" }
        val target=Forge1165ConfigOwnerBootstrapSource.generate(targetAbi)
        val scope=requireNotNull(Forge1122LegacyPreInitConfigFlow(old).observe(root).singleOrNull()) {
            "No single exact legacy configuration owner"
        }
        val evidence=requireNotNull(Forge1122CommandRegistrationSource(root,old).observe(scope)) {
            "No exact original owner server config command and permission were proved"
        }
        val owner=evidence.owner.also {require(it.matches(Regex("[a-z][a-z0-9_]{0,63}")))}
        val java="""
            package com.modporter.compat.forge1165.config.owner_$owner;

            import com.mojang.brigadier.arguments.StringArgumentType;
            import java.util.Collections;
            import java.util.Objects;
            import java.util.Set;
            import java.util.WeakHashMap;
            import net.minecraft.command.CommandSource;
            import net.minecraft.command.Commands;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.event.RegisterCommandsEvent;
            import net.minecraftforge.eventbus.api.EventPriority;
            import net.minecraftforge.fml.ModContainer;
            import net.minecraftforge.fml.ModLoadingContext;
            import net.minecraftforge.fml.ModLoadingStage;

            public final class OwnedServerConfigCommand {
                private static final Set<ModContainer> INSTALLED =
                    Collections.newSetFromMap(new WeakHashMap<ModContainer,Boolean>());
                private static final String OWNER = "$owner";
                private static final String COMMAND = "${evidence.name}";
                private static final int LEVEL = ${evidence.permission};

                @FunctionalInterface
                public interface BoundCommand {
                    int execute(CommandSource source, String legacyTail);
                }

                public static void install(BoundCommand handler) {
                    Objects.requireNonNull(handler);
                    ModLoadingContext context=ModLoadingContext.get();
                    ModContainer owner=context.getActiveContainer();
                    if (owner==null || !OWNER.equals(owner.getModId()) || context.extension()==null ||
                            owner.getCurrentState()!=ModLoadingStage.CONSTRUCT)
                        throw new IllegalStateException("Server config command outside exact Forge owner construction");
                    synchronized (INSTALLED) {
                        if (!INSTALLED.add(owner)) throw new IllegalStateException("Duplicate owner config command installer");
                        try {
                            MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,false,RegisterCommandsEvent.class,event -> register(event,handler));
                        } catch (RuntimeException | Error failure) {
                            INSTALLED.remove(owner);
                            throw failure;
                        }
                    }
                }

                private static void register(RegisterCommandsEvent event, BoundCommand handler) {
                    if (event.getDispatcher().getRoot().getChild(COMMAND)!=null)
                        throw new IllegalStateException("Existing native server command must not be overwritten: "+COMMAND);
                    event.getDispatcher().register(Commands.literal(COMMAND)
                        .requires(source -> source.hasPermissionLevel(LEVEL))
                        .executes(c -> handler.execute(c.getSource(),""))
                        .then(Commands.argument("legacy_tail",StringArgumentType.greedyString())
                            .executes(c -> handler.execute(c.getSource(),StringArgumentType.getString(c,"legacy_tail")))));
                }
                private OwnedServerConfigCommand() {}
            }
        """.trimIndent()+"\n"
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(java.toByteArray(Charsets.UTF_8)))
        val unit=out.resolve("com/modporter/compat/forge1165/config/owner_$owner/OwnedServerConfigCommand.java")
        val receipt=buildString {
            append("SOURCE_SERVER_CONFIG_COMMAND_V1\nowner\t$owner\ncommand\t${evidence.name}\nminimum_permission\t${evidence.permission}\n")
            append("target_forge_runtime_abi_sha256\t${target.targetAbiSha256}\ngenerated_source_sha256\t$digest\n")
            for ((p,sha) in evidence.sourceSha.toSortedMap()) {
                require(p.none {it=='\n' || it=='\r' || it=='\t'})
                append("legacy_source\t$p\t$sha\n")
            }
            append("original_command_handler\tHELD\nclient_command\tHELD\nauthored_command_completion\tHELD\n")
        }
        if (produce) {
            val writes=ConfigBootstrapOwnedWrites()
            try {
                writes.createDirectory(out)
                var parent=out
                for (component in out.relativize(unit.parent)) {
                    parent=parent.resolve(component)
                    writes.createDirectory(parent)
                }
                writes.createText(unit,java)
                writes.createText(out.resolve("SERVER-COMMAND.tsv"),receipt)
            } catch (failure: Exception) {
                writes.rollback(failure)
                throw failure
            }
        }
        PassResult(name,listOf(Change(unit,1,"Verified native server config command registration","",
            "SHA-256 $digest",Confidence.HIGH,"forge1122-1165.server-command-registry-fragment")),
            notes=listOf(ReportNote("Server config command","The staged command preserves the exact declared owner, command name and server permission. " +
                "original_command_handler=HELD; client_command=HELD; authored_command_completion=HELD.")))
    } catch (failure: Exception) {
        PassResult(name,emptyList(),errors=listOf(failure.message ?: failure.javaClass.simpleName))
    }
}
