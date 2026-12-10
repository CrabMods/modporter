package com.modporter.rules.forge1122to1165

import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.Locale

/**
 * Verified typed field binding for a single already-authorized legacy owner scope.
 * Attribute extraction, target-native owner startup and copy-only old storage remain
 * distinct prerequisites. This code never inspects an arbitrary annotation by name,
 * edits input storage, invents an owner, or registers UI.
 */
internal class Forge1122ReflectedConfigScope private constructor(
    private val owner: Forge1122DynamicConfigSession.Scope,
    private val entries: Map<Forge1122DynamicConfigSession.Key, Value>,
) {
    private enum class Codec(val clazz: Class<*>, val tag: String, val array: Boolean) {
        INT(Int::class.javaPrimitiveType!!, "INTEGER", false),
        BOOL(Boolean::class.javaPrimitiveType!!, "BOOLEAN", false),
        STRING_LIST(Array<String>::class.java, "STRING", true);

        fun parse(tokens: Array<String>): Any {
            require(array || tokens.size==1) { "This parameter has only one value" }
            return when(this) {
            INT -> Integer.parseInt(tokens.single())
            BOOL -> when {
                tokens.single().equals("true",ignoreCase=true) -> true
                tokens.single().equals("false",ignoreCase=true) -> false
                else -> throw IllegalArgumentException("Expected legacy Boolean token")
            }
            STRING_LIST -> tokens.map { token ->
                token.trim { Character.isWhitespace(it) }.trim('"')
            }.toTypedArray()
            }
        }

        fun defaults(v: Any): List<String> = when(this) {
            INT, BOOL -> listOf(v.toString())
            STRING_LIST -> (v as Array<*>).map { item -> "\""+requireNotNull(item)+"\"" }
        }
    }

    data class Declared(
        val field: Field,
        val category: String,
        val property: String,
        val online: Boolean,
    )
    data class Raw(val nativeTag: String, val array: Boolean, val tokens: List<String>, val wasRead: Boolean)
    data class NativeHooks(
        val pre: (Forge1122DynamicConfigSession.Key, Array<String>) -> Forge1122LegacyConfigCommand.Pre,
        val post: (Forge1122DynamicConfigSession.Key) -> Unit,
        val writeProperty: (Forge1122DynamicConfigSession.Key, List<String>) -> Unit,
    )

    private class Value(val spec: Declared, val declaredCodec: Codec, var raw: List<String>, var text: Array<String>) {
        val key = Forge1122DynamicConfigSession.Key(spec.category,spec.property)
        fun slot(hooks: NativeHooks): Forge1122DynamicConfigSession.Slot {
            val command=Forge1122LegacyConfigCommand(spec.online,
                { hooks.pre(key,it) },
                declaredCodec::parse,
                { spec.field.set(null,it) },
                { hooks.post(key) },
                {
                    hooks.writeProperty(key,it.toList())
                    raw = it.toList()
                },
                { text = it })
            return Forge1122DynamicConfigSession.Slot(key,{raw},command)
        }
    }

    fun keyForLookup(scope: Forge1122DynamicConfigSession.Scope, category: String, property: String):
        Forge1122DynamicConfigSession.Key? {
        if (scope!=owner) return null
        val folded=category.lowercase(Locale.ENGLISH) to property.lowercase(Locale.ENGLISH)
        return entries.keys.singleOrNull {
            it.category.lowercase(Locale.ENGLISH) to it.name.lowercase(Locale.ENGLISH) == folded
        }
    }

    fun slots(hooks: NativeHooks): List<Forge1122DynamicConfigSession.Slot> = entries.values.map {it.slot(hooks)}
    fun raw(scope: Forge1122DynamicConfigSession.Scope,key: Forge1122DynamicConfigSession.Key): List<String>? =
        if (scope==owner) entries[key]?.raw?.toList() else null
    fun text(scope: Forge1122DynamicConfigSession.Scope,key: Forge1122DynamicConfigSession.Key): List<String>? =
        if (scope==owner) entries[key]?.text?.toList() else null

    companion object {
        fun initialize(owner: Forge1122DynamicConfigSession.Scope, configType: Class<*>,
                       approved: List<Declared>, archived: Map<Forge1122DynamicConfigSession.Key, Raw>,
                       malformed: (Forge1122DynamicConfigSession.Key) -> Unit): Forge1122ReflectedConfigScope {
            require(owner.modId.isNotBlank() && approved.isNotEmpty()) { "No authorized config field scope" }
            val logical=mutableMapOf<Pair<String,String>,Value>()
            val fields=mutableSetOf<Field>()
            val ready=mutableListOf<Pair<Field,Any>>()
            for (spec in approved) {
                require(spec.field.declaringClass==configType && Modifier.isPublic(configType.modifiers) &&
                    Modifier.isPublic(spec.field.modifiers) && Modifier.isStatic(spec.field.modifiers) &&
                    !Modifier.isFinal(spec.field.modifiers) && fields.add(spec.field)) { "Invalid or repeated config field declaration" }
                val codec=Codec.entries.singleOrNull { it.clazz==spec.field.type }
                    ?: error("Unsupported native field codec ${spec.field.type.name}")
                val folded=spec.category.lowercase(Locale.ENGLISH) to spec.property.lowercase(Locale.ENGLISH)
                require(folded !in logical && folded.first.isNotBlank() && folded.second.isNotBlank()) {
                    "Config holder has ambiguous or invalid category/property"
                }
                val key=Forge1122DynamicConfigSession.Key(spec.category,spec.property)
                val old=archived[key]
                require(old==null || (old.nativeTag==codec.tag && old.array==codec.array &&
                    (codec.array || old.tokens.size==1))) { "Original native Property storage does not match the exact field codec" }
                val fallback=requireNotNull(spec.field.get(null)) { "Legacy config field has no default" }
                val values=(old?.tokens ?: codec.defaults(fallback)).toList()
                if (old?.wasRead==true || codec.array) {
                    try { ready += spec.field to codec.parse(values.toTypedArray()) }
                    catch (_: IllegalArgumentException) { malformed(key) }
                }
                logical[folded]=Value(spec,codec,values,values.toTypedArray())
            }
            for ((field,value) in ready) field.set(null,value)
            return Forge1122ReflectedConfigScope(owner,logical.values.associateBy { it.key })
        }
    }
}
