package com.modporter.core.pipeline

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale

/**
 * Recheck owner-approved physical evidence before any project copy.
 * An observed file is a byte sequence, never proof by itself that its named producer ran.
 * No method here creates a directory, executes project scripts, or authorizes Port.
 */
internal object PreCopyEvidenceReceipt {
    internal const val schema = "modporter.pre-copy-physical-evidence.v1"
    private const val receiptLimit = 65536L
    private const val perFileLimit = 64L * 1024 * 1024
    private const val totalLimit = 512L * 1024 * 1024
    private val hex = Regex("[0-9a-f]{64}")
    private val roleId = Regex("[a-z][a-z0-9.-]{0,63}")
    private val component = Regex("[A-Za-z0-9_.+-]+")
    private val windowsReserved = Regex("(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])")

    /** The verifier's caller supplies these roots and exact ordered roles, not the receipt. */
    internal data class InputRole(
        val id: String,
        val root: Path,
        val maxBytes: Long,
        val requiredFileSha256: String? = null
    )

    /** Digest comes from explicit prior owner/tool approval; never derive it from the just-read receipt. */
    internal data class Authority(val receiptSha256: String, val roles: List<InputRole>)
    internal data class ObservedFile(val id: String, val path: Path, val bytes: Long, val sha256: String)
    internal data class Observed(
        val sourceRoot: Path,
        val unusedOutput: Path,
        val receiptSha256: String,
        val files: List<ObservedFile>,
        internal val identityWitness: IdentityWitness
    )
    internal data class IdentityWitness(
        val receiptPath: Path,
        val receiptIdentity: FileIdentity,
        val roots: List<DirectoryIdentity>,
        val files: List<Pair<Path,FileIdentity>>
    )

    internal data class FileIdentity(val key: Any, val bytes: Long, val modified: java.nio.file.attribute.FileTime)
    internal data class DirectoryIdentity(val key: Any, val path: Path)

    /**
     * Capture a read-only snapshot bound to the intended independent destination.
     * Caller must recheck immediately before staging; this is not an output reservation or atomic move.
     */
    internal fun observe(
        source: Path,
        output: Path,
        receiptPath: Path,
        authority: Authority
    ): Observed {
        val roles=authority.roles.toList()
        require(roles.size in 1..64 && hex.matches(authority.receiptSha256) &&
            roles.all { roleId.matches(it.id) && it.maxBytes in 1..perFileLimit &&
                (it.requiredFileSha256 == null || hex.matches(it.requiredFileSha256)) } &&
            roles.map(InputRole::id).distinct().size == roles.size &&
            roles.sumOf(InputRole::maxBytes) <= totalLimit) { "Invalid independently authorized pre-copy evidence roles" }
        val beforeSource = directory(source)
        val outputParent = validateVacantOutput(source,output)
        val receiptBefore = identity(receiptPath,receiptLimit)
        require(!receiptPath.startsWith(output)) { "The evidence receipt is inside the intended destination" }
        val receipt = Files.newInputStream(receiptPath,NOFOLLOW_LINKS).use { it.readNBytes((receiptLimit+1).toInt()) }
        require(receipt.size.toLong()==receiptBefore.bytes && identity(receiptPath,receiptLimit)==receiptBefore) {
            "Physical pre-copy receipt changed while reading"
        }
        require(sha(receipt)==authority.receiptSha256) { "Pre-copy evidence receipt digest does not match authorization" }
        require(receipt.isNotEmpty() && receipt.last()==10.toByte() &&
            receipt.all { it==10.toByte() || it==9.toByte() || it.toInt() in 32..126 }) {
            "Pre-copy evidence receipt must be canonical LF ASCII"
        }
        val rows = receipt.toString(Charsets.US_ASCII).dropLast(1).split('\n')
        require(rows.first()==schema && rows.size == roles.size+1) {
            "Unknown pre-copy evidence version or incompatible role count"
        }
        val seen = linkedSetOf<Path>()
        val caseSafeNames = linkedSetOf<Pair<Path,String>>()
        val evidence = mutableListOf<ObservedFile>()
        val evidenceKeys = linkedMapOf<Path,Pair<Long,FileIdentity>>()
        val roots = linkedMapOf<Path,DirectoryIdentity>()
        roles.zip(rows.drop(1)).forEach { (spec,line) ->
            val fields = line.split('\t')
            require(fields.size==3 && fields[0]==spec.id && hex.matches(fields[2])) {
                "Pre-copy evidence role not in the authorized order"
            }
            val rootState = roots.getOrPut(spec.root) { directory(spec.root) }
            val components = fields[1].split('/')
            require(components.all(::safeComponent)) { "Noncanonical relative pre-copy evidence path" }
            val path = components.fold(rootState.path) { parent,n -> parent.resolve(n) }
            require(path.startsWith(rootState.path) && !path.startsWith(output) && path!=receiptPath &&
                seen.add(path) && caseSafeNames.add(rootState.path to fields[1].lowercase(Locale.ROOT))) {
                "Aliased pre-copy evidence or an evidence path inside the destination"
            }
            val before = identity(path,spec.maxBytes)
            require(evidenceKeys.values.none { it.second.key==before.key }) {
                "Hard-linked physical evidence may not satisfy two roles"
            }
            val observed = hashFile(path,before.bytes)
            require(observed==fields[2] && (spec.requiredFileSha256==null || observed==spec.requiredFileSha256) &&
                identity(path,spec.maxBytes)==before) { "Evidence bytes do not match the approved ${spec.id} record" }
            evidenceKeys[path]=spec.maxBytes to before
            evidence+=ObservedFile(spec.id,path,before.bytes,observed)
        }
        require(directory(source)==beforeSource && validateVacantOutput(source,output)==outputParent &&
            identity(receiptPath,receiptLimit)==receiptBefore &&
            roots.values.all { directory(it.path)==it } &&
            evidenceKeys.all { (path, expected) -> identity(path,expected.first)==expected.second }) {
            "Pre-copy physical inputs or destination changed during verification"
        }
        val witness=IdentityWitness(receiptPath,receiptBefore,listOf(beforeSource,outputParent)+roots.values,
            evidenceKeys.map { (path, bound) -> path to bound.second })
        return Observed(source,output,authority.receiptSha256,evidence.toList(),witness)
    }

    /** Read-only revalidation, still no guarantee against races after a later caller starts publication. */
    internal fun recheck(previous: Observed, receiptPath: Path, authority: Authority): Observed =
        observe(previous.sourceRoot,previous.unusedOutput,receiptPath,authority).also {
            require(it==previous) { "The pre-copy evidence no longer matches the observed snapshot" }
        }

    private fun safeComponent(s: String): Boolean =
        component.matches(s) && s!="." && s!=".." && !s.endsWith('.') &&
            !windowsReserved.matches(s.substringBefore('.').uppercase(Locale.ROOT))

    private fun validateVacantOutput(source: Path, output: Path):DirectoryIdentity {
        require(output.isAbsolute && output.normalize()==output && output.fileName!=null &&
            safeComponent(output.fileName.toString()) &&
            !output.startsWith(source) && !source.startsWith(output) &&
            Files.notExists(output,NOFOLLOW_LINKS)) {
            "Pre-copy output must be independent, canonical and absent"
        }
        return directory(requireNotNull(output.parent))
    }

    private fun directory(path:Path): DirectoryIdentity {
        require(path.isAbsolute && path.normalize()==path && path.toRealPath()==path) {
            "Nonphysical pre-copy directory"
        }
        val a=Files.readAttributes(path,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
        require(a.isDirectory && !a.isSymbolicLink) { "Expected a physical pre-copy directory" }
        return DirectoryIdentity(requireNotNull(a.fileKey()) { "Cannot anchor pre-copy directory identity" },path)
    }

    private fun identity(path:Path,limit:Long):FileIdentity {
        require(path.isAbsolute && path.normalize()==path && path.toRealPath()==path) {
            "Noncanonical physical pre-copy evidence"
        }
        val a=Files.readAttributes(path,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
        require(a.isRegularFile && !a.isSymbolicLink && a.size() in 1..limit) {
            "Unbounded or nonregular pre-copy evidence"
        }
        return FileIdentity(requireNotNull(a.fileKey()) { "Cannot anchor pre-copy file identity" },a.size(),a.lastModifiedTime())
    }

    private fun hashFile(path:Path,expected:Long):String {
        val digest=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use { input ->
            val buffer=ByteArray(65536)
            var count=0L
            while (true) {
                val n=input.read(buffer)
                if (n<0) break
                count+=n
                require(count<=expected) { "Pre-copy evidence grew while reading" }
                digest.update(buffer,0,n)
            }
            require(count==expected) { "Pre-copy evidence shrank while reading" }
        }
        return HexFormat.of().formatHex(digest.digest())
    }

    private fun sha(data:ByteArray):String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))
}
