package com.modporter.rules.backport

import com.modporter.platforms.PlatformProfile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Pure staged-wrapper plan; merge with other H1 project edits before applying.
 * Configuration pins only: no SDK resolution, wrapper execution or build/availability claim.
 */
internal class NeoBackportWrapperPlan(private val source: PlatformProfile, private val target: PlatformProfile) {
    init {
        require(source.platform == "neoforge@26.1.2" && target.platform == "neoforge@1.21.1")
    }

    data class Edit(val file: Path, val before: String, val after: String)

    fun plan(stagedBuildRoot: Path): Edit {
        require(Files.isDirectory(stagedBuildRoot, LinkOption.NOFOLLOW_LINKS)) { "Not an isolated wrapper root" }
        val parent = stagedBuildRoot.resolve("gradle")
        val directory = parent.resolve("wrapper")
        require(Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS) &&
            Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) { "Missing or linked wrapper directory" }
        require(Files.isRegularFile(directory.resolve("gradle-wrapper.jar"), LinkOption.NOFOLLOW_LINKS)) {
            "Missing or linked Gradle wrapper runtime"
        }
        val file = directory.resolve("gradle-wrapper.properties")
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= 16_384) {
            "Missing, linked or oversized Gradle wrapper properties"
        }
        val before = Files.readString(file)
        return Edit(file, before, NeoBackportGradleWrapper.rewrite(before, pin(source), pin(target)))
    }

    private fun pin(profile: PlatformProfile) = NeoBackportGradleWrapper.Pin(
        requireNotNull(profile.gradleVersion), requireNotNull(profile.gradleDistributionSha256)
    )
}
