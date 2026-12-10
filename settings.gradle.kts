rootProject.name = "modporter"
include(":backend-neoforge-2612")
project(":backend-neoforge-2612").projectDir = file("backends/neoforge-1.21.1-to-neoforge-26.1.2")

if (providers.gradleProperty("modporter.enableForge1192BiomeRuntime").orNull == "true") {
    include(":runtime-forge1192-biome-occurrence")
    project(":runtime-forge1192-biome-occurrence").projectDir =
        file("backends/forge-1.18.2-to-forge-1.19.2/runtime/biome-occurrence")
}
