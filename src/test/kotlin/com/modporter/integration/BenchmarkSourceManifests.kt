package com.modporter.integration

import com.modporter.integration.RealModBenchmarkTest.BenchmarkCase
import java.nio.file.Path
import kotlin.io.path.readLines

internal object BenchmarkSourceManifests {
    private val caseId = Regex("[a-z0-9][a-z0-9_-]{0,63}")
    private val gitCommit = Regex("[0-9a-fA-F]{40}")
    private val sha256 = Regex("[0-9a-f]{64}")

    fun publicTracking(publicCases: List<BenchmarkCase>, manifest: Path): Map<String, String> {
        val byId = publicCases.associateBy { it.id }
        val branches = linkedMapOf<String, String>()
        for ((line, columns) in rows(manifest)) {
            require(columns.size == 2) { "Expected case ID and branch on public tracking row ${line + 1}" }
            val (id, branch) = columns
            require(byId[id]?.provider == "git" && branch.isNotBlank() && branches.putIfAbsent(id, branch) == null) {
                "Unknown, untrackable, or duplicate public benchmark case on row ${line + 1}"
            }
        }
        require(branches.isNotEmpty()) { "Public tracking requires at least one case" }
        return branches
    }

    fun privateCases(manifest: Path, publicRepo: Path): List<BenchmarkCase> {
        val ids = mutableSetOf<String>()
        val cases = rows(manifest).map { (line, columns) ->
            val row = "private benchmark row ${line + 1}"
            require(columns.size == 8 && columns.none { it.isBlank() }) { "Expected eight columns in $row" }
            val (id, displayName, provider, rawLocation, ref) = columns
            val subdir = columns[5]
            val required = columns[6]
            val dependencies = if (columns[7] == "-") emptyList() else columns[7].split(',').map { it.trim() }
            require(caseId.matches(id) && ids.add(id)) { "Invalid or duplicate ID in $row" }
            require(required == "true" && dependencies.all(caseId::matches)) {
                "Private cases must be required and dependencies must be case IDs in $row"
            }
            val module = Path.of(subdir)
            require(!module.isAbsolute && module.root == null && module.none { it.toString() == ".." }) {
                "Expected a repository-relative subdirectory in $row"
            }
            val location = when (provider) {
                "git", "git-branch" -> {
                    require(if (provider == "git") gitCommit.matches(ref) else ref != "-") {
                        "Expected a complete Git commit or a branch for the chosen provider in $row"
                    }
                    if (rawLocation.startsWith("https://") || rawLocation.startsWith("ssh://") ||
                        rawLocation.startsWith("git@")) rawLocation
                    else privateLocalPath(manifest, publicRepo, rawLocation)
                }
                "snapshot", "snapshot-latest" -> {
                    require(subdir == "." && (if (provider == "snapshot") sha256.matches(ref) else ref == "-")) {
                        "Expected a source tree at '.' and a SHA-256 for snapshot or '-' for snapshot-latest in $row"
                    }
                    privateLocalPath(manifest, publicRepo, rawLocation)
                }
                else -> error("Unknown source provider in $row")
            }
            BenchmarkCase(id, displayName, provider, location, ref, subdir, true, dependencies)
        }
        require(cases.isNotEmpty()) { "The private benchmark manifest has no cases" }
        return cases
    }

    private fun privateLocalPath(manifest: Path, publicRepo: Path, value: String): String {
        val path = manifest.parent.resolve(value).normalize()
        require(!path.startsWith(publicRepo)) { "Private benchmark inputs must be outside the public checkout" }
        if (java.nio.file.Files.exists(path)) {
            require(!path.toRealPath().startsWith(publicRepo)) {
                "Private benchmark inputs must resolve outside the public checkout"
            }
        }
        return path.toString()
    }

    private fun rows(manifest: Path): List<Pair<Int, List<String>>> =
        manifest.readLines().mapIndexedNotNull { index, line ->
            val content = line.removePrefix("﻿").trim()
            if (content.isEmpty() || content.startsWith('#')) null
            else index to content.split('	').map { it.trim() }
        }
}
