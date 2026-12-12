package com.modporter.rules.forge1165to1182

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

internal class Forge1165NamespaceWriteback(
    private val move: (Path, Path) -> Unit = { from, to ->
        Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
    },
) {
    data class Plan(val path: Path, val before: String, val after: String)
    data class Outcome(val written: Set<Path>, val errors: List<String>)
    private data class Prepared(val plan: Plan, val backup: Path, val post: Path, val originalKey: Any, val postKey: Any)

    private fun physical(path: Path): BasicFileAttributes {
        require(path.isAbsolute && path.toRealPath()==path && Files.isRegularFile(path,NOFOLLOW_LINKS)) {
            "Path no longer names a physical input file: $path"
        }
        return Files.readAttributes(path,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
    }
    private fun matches(path: Path,key: Any,text: String): Boolean =
        try { physical(path).fileKey()==key && Files.readString(path)==text }
        catch (_: IOException) { false }
        catch (_: IllegalArgumentException) { false }

    fun publish(plans: List<Plan>, verifyWholeCohort: () -> Unit): Outcome =
        publishChecked(plans) { _, installed -> if (!installed) verifyWholeCohort() }

    /** Check the paired postimage while every backup is still owned and rollback is possible. */
    fun publishChecked(plans: List<Plan>, verify: (owned: Set<Path>, installed: Boolean) -> Unit): Outcome {
        if (plans.isEmpty()) return Outcome(emptySet(),emptyList())
        require(plans.map { it.path }.toSet().size==plans.size)
        val errors=mutableListOf<String>()
        val owned=mutableListOf<Path>()
        val retain=linkedSetOf<Path>()
        val prepared=mutableListOf<Prepared>()
        val attempted=mutableListOf<Prepared>()
        fun temp(p:Path,suffix:String):Path {
            require(p.parent.toRealPath()==p.parent)
            val t=Files.createTempFile(p.parent,".modporter-namespace-",suffix)
            owned.add(t)
            return t
        }
        try {
            for (plan in plans) {
                val key=requireNotNull(physical(plan.path).fileKey()) { "No native file identity for ${plan.path}" }
                require(matches(plan.path,key,plan.before)) { "Source preimage changed before staging: ${plan.path}" }
                val backup=temp(plan.path,".backup")
                Files.copy(plan.path,backup,REPLACE_EXISTING,COPY_ATTRIBUTES,NOFOLLOW_LINKS)
                physical(backup)
                require(Files.readString(backup)==plan.before) { "Cannot seal namespace backup: ${plan.path}" }
                val post=temp(plan.path,".post")
                Files.copy(plan.path,post,REPLACE_EXISTING,COPY_ATTRIBUTES,NOFOLLOW_LINKS)
                physical(post)
                Files.writeString(post,plan.after,NOFOLLOW_LINKS,WRITE,TRUNCATE_EXISTING)
                val postKey=requireNotNull(physical(post).fileKey()) { "No identity for staged namespace file" }
                require(matches(post,postKey,plan.after)) { "Cannot seal namespace postimage: ${plan.path}" }
                prepared.add(Prepared(plan,backup,post,key,postKey))
            }
            val staging = owned.toSet()
            verify(staging, false)
            for (item in prepared) {
                val p=item.plan
                require(matches(p.path,item.originalKey,p.before)) { "Source preimage changed at namespace write: ${p.path}" }
                require(matches(item.post,item.postKey,p.after)) { "Namespace staged bytes drifted" }
                attempted.add(item)
                move(item.post,p.path)
                require(matches(p.path,item.postKey,p.after)) { "Namespace replacement not verified: ${p.path}" }
            }
            verify(staging, true)
            for (item in prepared) {
                require(matches(item.plan.path,item.postKey,item.plan.after)) {
                    "Namespace postimage changed before commit: ${item.plan.path}"
                }
            }
        } catch (e: Exception) {
            errors.add(e.message ?: "Namespace write failed: ${e.javaClass.simpleName}")
            for (item in attempted.asReversed()) {
                val p=item.plan
                if (matches(p.path,item.originalKey,p.before)) continue
                if (!matches(p.path,item.postKey,p.after)) {
                    retain.add(item.backup)
                    errors.add("Not rolling back changed source ${p.path}; exact original backup ${item.backup}")
                    continue
                }
                try {
                    val key=physical(item.backup).fileKey() ?: error("Backup has no identity")
                    require(matches(item.backup,key,p.before)) { "Namespace backup changed" }
                    move(item.backup,p.path)
                    require(matches(p.path,key,p.before)) { "Namespace rollback not verified" }
                } catch (rollback: Exception) {
                    retain.add(item.backup)
                    errors.add("Rollback failed for ${p.path}; original backup is ${item.backup}: ${rollback.message}")
                }
            }
        } finally {
            for (path in owned.asReversed()) if (path !in retain) {
                try {
                    if (path.parent.toRealPath()==path.parent) Files.deleteIfExists(path)
                    else errors.add("Kept namespace staging file after path redirection: $path")
                } catch (e: IOException) {
                    errors.add("Could not clean namespace staging file $path: ${e.message}")
                }
            }
        }
        return Outcome(attempted.filter { matches(it.plan.path,it.postKey,it.plan.after) }.map { it.plan.path }.toSet(),errors)
    }
}
