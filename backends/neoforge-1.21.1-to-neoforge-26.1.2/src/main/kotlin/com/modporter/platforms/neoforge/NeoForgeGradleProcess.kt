package com.modporter.platforms.neoforge

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/** Launches the build's own entry while preserving Gradle argument boundaries across PowerShell. */
internal fun neoForgeGradleProcess(root: Path, arguments: List<String>, javaHome: Path): ProcessBuilder {
    val windows = System.getProperty("os.name").startsWith("Windows")
    val python = root.resolve("scripts/run_gradle.py")
    val powershell = !python.isRegularFile() && root.resolve("mod-build.ps1").isRegularFile()
    val command = when {
        python.isRegularFile() -> listOf(if (windows) "python" else "python3", "-B", python.toAbsolutePath().toString(), "gradle")
        powershell -> listOf("pwsh", "-NoProfile", "-NonInteractive", "-Command",
            "[string[]]\$gradleArgs = ConvertFrom-Json -InputObject \$env:MODPORTER_GRADLE_ARGUMENTS; " +
                "& ./mod-build.ps1 gradle @gradleArgs; exit \$LASTEXITCODE")
        windows -> listOf("cmd.exe", "/d", "/c", root.resolve("gradlew.bat").toAbsolutePath().toString())
        else -> listOf("sh", root.resolve("gradlew").toAbsolutePath().toString())
    }
    // PowerShell's -File binder splits Gradle's -Dproperty=C:\\path arguments at the drive colon.
    return ProcessBuilder(if (powershell) command else command + arguments).directory(root.toFile()).apply {
        if (powershell) environment()["MODPORTER_GRADLE_ARGUMENTS"] = JsonArray(arguments.map(::JsonPrimitive)).toString()
        environment()["JAVA_HOME"] = javaHome.toString()
        environment()["PATH"] = javaHome.resolve("bin").toString() + File.pathSeparator + System.getenv("PATH").orEmpty()
    }
}
