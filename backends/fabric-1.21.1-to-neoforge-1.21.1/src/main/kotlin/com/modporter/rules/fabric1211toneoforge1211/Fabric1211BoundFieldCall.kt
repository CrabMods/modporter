package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import java.io.DataInputStream
import java.util.jar.JarFile

/** Resolve parameter.field.method() where the parameter has a class type variable as its type.
 * Java looks the field up on the bound. The method belongs to the field's declared type.
 */
internal object Fabric1211BoundFieldCall {
    const val RULE = "f2n.1211.mapping.bound-field-call"

    sealed interface Decision
    data class Rename(val field: FieldAccessExpr, val fieldName: String, val methodName: String) : Decision
    data class Refuse(val reason: String) : Decision

    fun inspect(
        call: MethodCallExpr,
        tables: FabricToNeoForge1211SdkContext.MappingTables,
        sdk: FabricToNeoForge1211SdkContext,
    ): Decision? {
        val field = call.scope.orElse(null) as? FieldAccessExpr ?: return null
        val receiver = field.scope as? NameExpr ?: return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val param = method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString } ?: return null
        val type = param.type as? ClassOrInterfaceType ?: return null
        if (param.isVarArgs || type.scope.isPresent || type.typeArguments.isPresent) return null
        if (method.typeParameters.any { it.nameAsString == type.nameAsString }) return null
        val variable = owner.typeParameters.singleOrNull { it.nameAsString == type.nameAsString } ?: return null
        val cu = owner.findCompilationUnit().orElse(null) ?: return null
        val bound = variable.typeBound.firstOrNull() ?: return null
        val boundName = if (bound.scope.isPresent) bound.nameWithScope else {
            cu.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == bound.nameAsString }
                ?.nameAsString ?: return null
        }
        val key = boundName to field.nameAsString
        if (tables.resolveClass(boundName) == null || key !in tables.yarnFieldAll) return null
        val label = "$boundName#${field.nameAsString}.${call.nameAsString}"
        if (variable.typeBound.size != 1 || bound.typeArguments.isPresent ||
            cu.findAll(TypeDeclaration::class.java).any { it.nameAsString == bound.nameAsString } ||
            owner.typeParameters.any { it.nameAsString == bound.nameAsString }
        ) return Refuse("Conflicting type bounds for $label")
        val nested = generateSequence(receiver.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .takeWhile { it !== method }.any {
                it is TypeDeclaration<*> || it is ObjectCreationExpr && it.anonymousClassBody.isPresent
            }
        if (nested || runCatching { receiver.resolve().toAst().orElse(null) }.getOrNull() !== param) {
            return Refuse("Cannot prove bounded parameter binding for $label")
        }
        val mappedField = tables.yarnFieldAll.getValue(key).singleOrNull()
            ?: return Refuse("Ambiguous field for $label")
        val fieldType = tables.yarnFieldTypes[key] ?: return Refuse("Missing declared field type for $label")
        val methodName = call.nameAsString
        if (tables.ancestorsOf(fieldType).none { tables.yarnMethodsByOwner[it]?.containsKey(methodName) == true }) {
            return null
        }
        val pair = sdk.sdkPair ?: return Refuse("Missing paired SDK for $label")
        val args = call.arguments.map { argument ->
            val resolved = runCatching { argument.calculateResolvedType() }.getOrNull()
                ?: return Refuse("Unresolved argument for $label")
            if (!resolved.isPrimitive && (!resolved.isReferenceType || resolved.asReferenceType().typeParametersValues().isNotEmpty())) {
                return Refuse("Unsupported argument binding for $label")
            }
            resolved.describe()
        }
        val source = JarFile(pair.source.toFile()).use {
            binding(it, boundName, field.nameAsString, fieldType, methodName, args)
        } ?: return Refuse("Missing or ambiguous source invocation for $label")
        val signature = tables.yarnMethodsByOwner[source.owner]?.get(methodName)
            ?.singleOrNull { it.yarnDesc == source.desc }
            ?: return Refuse("Missing or ambiguous mapping for $label on ${source.owner}${source.desc}")
        val mappedBound = tables.resolveClass(boundName) ?: return Refuse("Missing mapped bound for $label")
        val mappedType = tables.resolveClass(fieldType) ?: return Refuse("Missing mapped field type for $label")
        val target = JarFile(pair.target.toFile()).use {
            binding(it, mappedBound, mappedField, mappedType, signature.mojangName,
                args.map { arg -> tables.resolveClass(arg) ?: arg })
        }
        if (target == null || target.owner != tables.resolveClass(source.owner) ||
            target.desc != tables.remapJvmDescriptor(source.desc)) {
            return Refuse("Missing or changed target invocation for $label")
        }
        return Rename(field, mappedField, signature.mojangName)
    }

    private data class Binding(val owner: String, val desc: String)

    /** Require a fixed-arity exact match across the entire hierarchy. A strict reference
     * widening to Object cannot win against that match. Reject any unproved competition. */
    private fun binding(
        jar: JarFile, bound: String, field: String, fieldType: String, method: String, args: List<String>,
    ): Binding? {
        fun read(owner: String): ClassFile? {
            val entry = jar.getJarEntry(owner.replace('.', '/') + ".class") ?: return null
            return DataInputStream(jar.getInputStream(entry)).use { ClassFile(it) }
        }
        fun publicInstance(flags: Int) = flags and (AccessFlag.PUBLIC or AccessFlag.STATIC) == AccessFlag.PUBLIC
        val declared = read(bound)?.fields?.singleOrNull { it.name == field } ?: return null
        if (!publicInstance(declared.accessFlags) ||
            declared.descriptor != "L" + fieldType.replace('.', '/') + ";") return null
        val pending = ArrayDeque<String>()
        val seen = mutableSetOf<String>()
        pending.add(fieldType)
        var selected: Binding? = null
        while (pending.isNotEmpty()) {
            val owner = pending.removeFirst()
            if (!seen.add(owner)) continue
            if (owner == "java.lang.Object") {
                if (Any::class.java.declaredMethods.any { it.name == method && it.parameterCount == args.size }) return null
                continue
            }
            val type = read(owner) ?: return null
            type.superclass?.let { pending.add(it) }
            pending.addAll(type.interfaces)
            for (candidate in type.methods.filter { it.name == method }) {
                val params = FabricToNeoForge1211SdkContext.parseMethodDescParams(candidate.descriptor)
                if (candidate.accessFlags and AccessFlag.VARARGS != 0 && args.size >= params.size - 1) return null
                if (params.size != args.size) continue
                if (params != args) {
                    // Scan on even if only the less specific overload has a mapping.
                    if (params.indices.all { i -> params[i] == args[i] ||
                            params[i] == "java.lang.Object" && '.' in args[i] }) continue
                    return null
                }
                if (selected != null || !publicInstance(candidate.accessFlags)) return null
                selected = Binding(owner, candidate.descriptor)
            }
        }
        return selected
    }
}
