// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Relocates `@Mixin` accessor/invoker interfaces out of active `*.mixins.json` `"package"` prefixes
 * once those interfaces are detached from Mixin.
 *
 * SpongePowered Mixin (`MixinProcessor.applyMixins`) throws `IllegalClassLoadError` whenever the JVM
 * loads any non-accessor/non-plugin class whose name falls inside a registered `*.mixins.json` `"package"`
 * prefix. Moving retired detached interfaces into `com.modporter.relocated.<modId>.v2612`
 * (or `.loader` for loader-module-only types in multi-module builds) and rewriting all project
 * and generated-mixin references eliminates `IllegalClassLoadError` without reflection while keeping
 * original mod-authored interfaces separate from Apache-2.0 `com.modporter.generated` support files.
 */
internal class Neo2612DetachedMixinInterfaces(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val mixins: Neo2612GeneratedMixins,
    private val extraResourceRoots: List<Path> = emptyList()
) {
    data class Relocation(
        val unit: CompilationUnit,
        val oldPkg: String,
        val simpleName: String,
        val oldFqn: String,
        val newPkg: String,
        val newFqn: String,
        val loaderOnly: Boolean
    )

    private val modId by lazy { Neo2612Datagen().modId(project) }
    private val hasSharedModule by lazy {
        val root = project.toAbsolutePath().normalize()
        units.any { u ->
            val path = u.storage.orElse(null)?.path?.toAbsolutePath()?.normalize()
            path != null && !path.startsWith(root)
        }
    }
    private val activePackages by lazy { mixins.activeMixinPackages(project, extraResourceRoots) }
    private val relocations = linkedMapOf<String, Relocation>()
    private val byUnit = IdentityHashMap<CompilationUnit, Relocation>()
    private val editedUnits = IdentityHashMap<CompilationUnit, Boolean>()
    private val canonicalUnits = IdentityHashMap<CompilationUnit, Boolean>()

    fun isLoaderOnlyUnit(unit: CompilationUnit): Boolean {
        if (!hasSharedModule) return false
        val path = unit.storage.orElse(null)?.path?.toAbsolutePath()?.normalize() ?: return false
        val loaderMain = project.toAbsolutePath().normalize().resolve("src/main/java").normalize()
        return path.startsWith(loaderMain)
    }

    /**
     * Retires [type] from its `*.mixins.json` config and, if its package lies inside any active
     * mixin package prefix, registers it for relocation outside the mixin package. Returns the
     * effective qualified name (`newFqn` if relocated, otherwise its original qualified name).
     */
    fun register(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): String {
        val oldFqn = requireNotNull(type.fullyQualifiedName.orElse(null)) {
            "Detached mixin interface ${type.nameAsString} must have a qualified name"
        }
        relocations[oldFqn]?.let { return it.newFqn }

        mixins.retireMainRegistration(project, oldFqn, extraResourceRoots)
        val oldPkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val mixinPkg = activePackages
            .filter { oldPkg == it || oldPkg.startsWith("$it.") }
            .maxByOrNull { it.length }
            ?: return oldFqn

        require(type.isInterface && type.isPublic && unit.types.singleOrNull() === type) {
            "Cannot relocate non-public or multi-type detached mixin interface out of mixin package: $oldFqn"
        }

        val loaderOnly = isLoaderOnlyUnit(unit)
        val subPkg = oldPkg.removePrefix(mixinPkg).removePrefix(".")
        val basePkg = if (loaderOnly) {
            "com.modporter.relocated.$modId.v2612.loader"
        } else {
            "com.modporter.relocated.$modId.v2612"
        }
        val newPkg = if (subPkg.isEmpty()) basePkg else "$basePkg.$subPkg"
        val newFqn = "$newPkg.${type.nameAsString}"
        val reloc = Relocation(unit, oldPkg, type.nameAsString, oldFqn, newPkg, newFqn, loaderOnly)
        relocations[oldFqn] = reloc
        byUnit[unit] = reloc
        return newFqn
    }

    fun applyLate(unit: CompilationUnit) {
        if (relocations.isEmpty()) return
        val selfReloc = byUnit[unit]
        val unitPkg = selfReloc?.oldPkg ?: unit.packageDeclaration.map { it.nameAsString }.orElse("")

        if (selfReloc != null) {
            val siblingsByName = topLevelTypesInPackage(selfReloc.oldPkg)
                .filterKeys { it != selfReloc.simpleName }
            if (siblingsByName.isNotEmpty()) {
                val explicitImportNames = unit.imports
                    .filter { !it.isStatic && !it.isAsterisk }
                    .map { it.nameAsString.substringAfterLast('.') }
                    .toSet()
                val importedSiblings = linkedSetOf<String>()
                for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                    if (!t.scope.isPresent && t.nameAsString in siblingsByName && t.nameAsString !in explicitImportNames &&
                        !isTypeParameterInScope(t, t.nameAsString)
                    ) {
                        importedSiblings += t.nameAsString
                    }
                }
                for (n in unit.findAll(NameExpr::class.java)) {
                    val parent = n.parentNode.orElse(null)
                    val isTypeOrReceiver = (parent is MethodCallExpr && parent.scope.orElse(null) === n) ||
                        (parent is FieldAccessExpr && parent.scope === n)
                    if (isTypeOrReceiver && n.nameAsString in siblingsByName && n.nameAsString !in explicitImportNames &&
                        !isShadowedValueName(n, n.nameAsString)
                    ) {
                        importedSiblings += n.nameAsString
                    }
                }
                for (sibName in importedSiblings) {
                    val sibOldFqn = "${selfReloc.oldPkg}.$sibName"
                    val sibReloc = relocations[sibOldFqn]
                    if (sibReloc != null) {
                        if (sibReloc.newPkg != selfReloc.newPkg &&
                            unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == sibReloc.newFqn }
                        ) {
                            unit.addImport(sibReloc.newFqn)
                        }
                    } else {
                        val sibDecl = siblingsByName.getValue(sibName)
                        require(sibDecl.isPublic) {
                            "Cannot relocate detached mixin interface ${selfReloc.oldFqn} because it references package-private sibling $sibOldFqn"
                        }
                        if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == sibOldFqn }) {
                            unit.addImport(sibOldFqn)
                        }
                    }
                }
            }
            unit.setPackageDeclaration(selfReloc.newPkg)
            editedUnits[unit] = true
            canonicalUnits[unit] = true
        }

        for (reloc in relocations.values) {
            if (selfReloc === reloc) continue
            var touched = false

            for (imp in unit.imports.toList()) {
                when {
                    !imp.isStatic && !imp.isAsterisk && imp.nameAsString == reloc.oldFqn -> {
                        val already = unit.imports.any {
                            it !== imp && !it.isStatic && !it.isAsterisk && it.nameAsString == reloc.newFqn
                        }
                        if (already) imp.remove() else imp.setName(reloc.newFqn)
                        touched = true
                    }
                    imp.isStatic && imp.isAsterisk && imp.nameAsString == reloc.oldFqn -> {
                        imp.setName(reloc.newFqn)
                        touched = true
                    }
                    imp.isStatic && !imp.isAsterisk && imp.nameAsString.startsWith("${reloc.oldFqn}.") -> {
                        imp.setName(reloc.newFqn + imp.nameAsString.removePrefix(reloc.oldFqn))
                        touched = true
                    }
                }
            }

            if (reloc.oldPkg.isNotEmpty()) {
                for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.nameAsString == reloc.simpleName && t.scope.isPresent && t.scope.get().asString() == reloc.oldPkg) {
                        t.setScope(StaticJavaParser.parseClassOrInterfaceType(reloc.newPkg))
                        touched = true
                    }
                }
                for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                    if (fa.nameAsString == reloc.simpleName && fa.scope.toString() == reloc.oldPkg) {
                        fa.setScope(StaticJavaParser.parseExpression(reloc.newPkg))
                        touched = true
                    }
                }

                val sameSourcePkgNeedsImport = unitPkg == reloc.oldPkg && selfReloc?.newPkg != reloc.newPkg
                val hasWildcardImport = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == reloc.oldPkg }
                if ((sameSourcePkgNeedsImport || hasWildcardImport) &&
                    unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".${reloc.simpleName}") } &&
                    unit.findAll(TypeDeclaration::class.java).none { it.nameAsString == reloc.simpleName }
                ) {
                    val mentionsType = unit.findAll(ClassOrInterfaceType::class.java).any {
                        !it.scope.isPresent && it.nameAsString == reloc.simpleName
                    } || unit.findAll(NameExpr::class.java).any { n ->
                        if (n.nameAsString != reloc.simpleName) return@any false
                        val p = n.parentNode.orElse(null)
                        ((p is MethodCallExpr && p.scope.orElse(null) === n) ||
                            (p is FieldAccessExpr && p.scope === n) ||
                            (p is MethodReferenceExpr && p.scope === n)) &&
                            !isShadowedValueName(n, reloc.simpleName)
                    }
                    if (mentionsType && unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == reloc.newFqn }) {
                        unit.addImport(reloc.newFqn)
                        canonicalUnits[unit] = true
                        touched = true
                    }
                }
            }

            if (touched) {
                editedUnits[unit] = true
            }
        }
    }

    fun hasRelocations(): Boolean = relocations.isNotEmpty()

    fun relocations(): Collection<Relocation> = relocations.values

    fun hasEdit(unit: CompilationUnit): Boolean = editedUnits[unit] == true

    fun needsCanonicalPrint(unit: CompilationUnit): Boolean = canonicalUnits[unit] == true

    fun relocatedPath(unit: CompilationUnit, sourceRoot: Path?): Path? {
        val reloc = byUnit[unit] ?: return null
        return requireNotNull(sourceRoot) {
            "Missing source root for relocated detached mixin interface ${reloc.oldFqn}"
        }.resolve(reloc.newFqn.replace('.', '/') + ".java").normalize()
    }

    private fun topLevelTypesInPackage(pkg: String): Map<String, TypeDeclaration<*>> {
        if (pkg.isEmpty()) return emptyMap()
        val out = linkedMapOf<String, TypeDeclaration<*>>()
        for (u in units) {
            if (u.packageDeclaration.map { it.nameAsString }.orElse("") != pkg) continue
            for (t in u.types) {
                out.putIfAbsent(t.nameAsString, t)
            }
        }
        return out
    }

    private fun isTypeParameterInScope(node: com.github.javaparser.ast.Node, name: String): Boolean {
        var cur: com.github.javaparser.ast.Node? = node
        while (cur != null) {
            if (cur is com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters<*> &&
                cur.typeParameters.any { it.nameAsString == name }
            ) {
                return true
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isShadowedValueName(node: NameExpr, name: String): Boolean {
        var cur: com.github.javaparser.ast.Node? = node
        while (cur != null) {
            when (cur) {
                is com.github.javaparser.ast.nodeTypes.NodeWithParameters<*> ->
                    if (cur.parameters.any { p: Parameter -> p.nameAsString == name }) return true
                is com.github.javaparser.ast.stmt.BlockStmt ->
                    if (cur.findAll(VariableDeclarator::class.java).any { it.nameAsString == name }) return true
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }
}
