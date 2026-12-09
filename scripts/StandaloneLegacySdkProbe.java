import com.modporter.core.transforms.structural.PackagedLegacyPlantGradle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

/** CI entry point. Runs from source-file mode against the actual release JAR. */
class StandaloneLegacySdkProbe {
    public static void main(String[] args) throws Exception {
        Path workspace = Files.createDirectory(Path.of(args[0]));
        Path project = Files.createDirectory(workspace.resolve("project"));
        Files.writeString(project.resolve("gradle.properties"), """
            minecraft_version=1.20.1
            forge_version=47.1.33
            """);
        Files.writeString(project.resolve("settings.gradle"), """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    maven { url = 'https://maven.neoforged.net/releases' }
                }
            }
            rootProject.name = 'cold-legacy-sdk-probe'
            """);
        Files.writeString(project.resolve("build.gradle"), """
            plugins {
                id 'java'
                id 'net.neoforged.moddev.legacyforge' version '2.0.107'
            }
            repositories {
                mavenCentral()
                maven { url = 'https://maven.neoforged.net/releases' }
            }
            legacyForge {
                version = "${minecraft_version}-${forge_version}"
            }
            """);
        var launcher = PackagedLegacyPlantGradle.Companion.prepare(
            workspace, Path.of(System.getProperty("java.home")));
        var command = new ArrayList<String>(launcher.getCommand());
        command.add("-p");
        command.add(project.toString());
        command.add("-I");
        command.add(launcher.getInitScript().toString());
        command.add("modporterLegacyPlantResolve");
        var process = new ProcessBuilder(command).directory(launcher.getRoot().toFile()).inheritIO();
        process.environment().putAll(launcher.getEnvironment());
        process.environment().put("MODPORTER_PLANT_INVENTORY_PHASE", "source");
        process.environment().put("MODPORTER_PLANT_CLASS_RUNTIME_FEATURE", "17");
        Path graph = workspace.resolve("source-sdk.json");
        process.environment().put("MODPORTER_PLANT_INVENTORY_OUTPUT", graph.toString());
        int status = process.start().waitFor();
        if (status != 0 || !Files.isRegularFile(graph)) {
            throw new IllegalStateException("Cold packaged Forge SDK resolution failed (exit " + status + ")");
        }
    }
}
