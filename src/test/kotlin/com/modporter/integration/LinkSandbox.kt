package com.modporter.integration

import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path

/** Keep all link and content assertions on Windows accounts without link privileges. */
internal fun withLinkSandbox(prefix: String, verify: (Path) -> Unit) {
    val dir = Files.createTempDirectory(prefix)
    if (System.getProperty("os.name").startsWith("Windows")) {
        val probe = dir.resolve("link-probe")
        try {
            Files.createSymbolicLink(probe, dir.resolve("probe-target"))
        } catch (denied: FileSystemException) {
            // Probe the host first. A failure in the actual migration always fails the test.
            println("Host link creation unavailable (${denied.reason}). Checking links with Jimfs.")
            Jimfs.newFileSystem(Configuration.windows()).use { fs ->
                verify(Files.createTempDirectory(fs.rootDirectories.first(), prefix))
            }
            return
        }
        Files.delete(probe)
    }
    verify(dir)
}
