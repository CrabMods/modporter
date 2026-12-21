package com.modporter.rules.forge1122to1165

import java.util.Locale
import java.util.regex.Pattern

/** Original config command verb semantics. A selected native owner must authorize registration, exact permission and field hooks. */
internal class Forge1122ConfigCommandRouting private constructor(
    private val index: Map<String, Holder>,
    private val translationPrefix: String = "config.command",
) {
    data class Reply(val translation: String, val arguments: List<Any?> = emptyList())
    sealed interface Response {
        data class Completed(val replies: List<Reply>) : Response
        data class Rejected(val reply: Reply) : Response
    }

    data class Property(
        val category: String, val name: String, val comment: String, val originalType: String, val isList: Boolean,
        val defaultText: List<String>,
        val commandShadow: () -> List<String>,
        val edit: (Array<String>) -> Forge1122LegacyConfigCommand.Result,
    )

    data class Holder(
        val id: String, val properties: List<Property>,
        val saveIfDirtyAndFile: () -> String,
    )

    /** Construct only from a proved original conversion failure, not arbitrary IllegalArgumentException. */
    class InvalidOriginalToken(cause: Exception) : RuntimeException(cause)

    fun executeGreedyTail(tail: String): Response = execute(SPACE.split(trimTail(tail)).toList())

    fun execute(args: List<String>): Response {
        if (args.size < 2) return error("no_enough_args")
        val verb = args[0]
        if (verb !in VERBS) return error("invalid_command",verb)
        val owner = index[fold(args[1])] ?: return error("unknown_modid")
        if (verb == "save") return done(Reply("$translationPrefix.saved",listOf(owner.saveIfDirtyAndFile())))
        if (args.size < 4) return error("no_enough_args")
        val category=fold(args[2]); val name=fold(args[3])
        val selected = owner.properties.singleOrNull {fold(it.category)==category && fold(it.name)==name}
            ?: return error("unknown_value")
        if (verb=="help") return done(Reply("%s.%s.%s: %s (%s)",
            listOf(owner.id,selected.category,selected.name,selected.comment,selected.originalType)))
        if (verb=="get") return done(value(owner,selected))
        if (verb=="clear" && !selected.isList) return error("not_multiple")
        if (verb=="clear") return change(owner,selected,emptyList())
        if (verb=="default") return change(owner,selected,selected.defaultText)
        if (args.size<5) return error("no_enough_args")
        val tail=args.drop(4)
        if (verb=="set") return change(owner,selected,tail)
        if (!selected.isList) return error("not_multiple")
        val shadow=selected.commandShadow()
        if (verb=="append") return change(owner,selected,shadow+tail)
        if (verb=="remove") {
            val remaining=tail.groupingBy {it}.eachCount().toMutableMap()
            return change(owner,selected,shadow.filter { item ->
                val prior=remaining[item] ?: 0
                if (prior>0) remaining[item]=prior-1
                prior==0
            })
        }
        return error("no_enough_args")
    }

    /** Empty final token must be supplied by the native suggestion cursor. */
    fun suggestions(args: List<String>): List<String> {
        if (args.isEmpty()) return VERBS
        if (args.size==1) return prefixed(args[0],VERBS)
        if (args.size==2) return prefixed(args[1],index.keys)
        if (args[0]=="save") return emptyList()
        val owner=index[fold(args[1])] ?: return emptyList()
        if (args.size==3) return prefixed(args[2],owner.properties.map {fold(it.category)}.distinct())
        if (args.size==4) return prefixed(args[3],owner.properties.filter {fold(it.category)==fold(args[2])}.map {fold(it.name)})
        return emptyList()
    }

    private fun change(owner: Holder, p: Property, proposed: List<String>): Response =
        try {
            val changed=p.edit(proposed.toTypedArray())
            val translation=when(changed) {
                Forge1122LegacyConfigCommand.Result.ONLINE -> "online_change"
                Forge1122LegacyConfigCommand.Result.OFFLINE -> "offline_change"
                Forge1122LegacyConfigCommand.Result.CANCELLED -> "cancelled"
            }
            done(Reply("$translationPrefix.$translation"),value(owner,p))
        } catch (_: InvalidOriginalToken) {
            error("invalid_type",proposed.toString(),p.originalType)
        } catch (e: Exception) {
            error("unknown_error",e.message)
        }

    private fun value(owner: Holder,p: Property): Reply {
        val text=p.commandShadow()
        return Reply("%s.%s.%s = %s (%s)",listOf(owner.id,p.category,p.name,
            if(p.isList)text.toString() else text.single(),p.originalType))
    }

    private fun prefixed(prefix: String, words: Iterable<String>) = words.filter {fold(it).startsWith(fold(prefix))}
    private fun done(vararg replies: Reply)=Response.Completed(replies.toList())
    private fun error(code: String,vararg args: Any?)=Response.Rejected(Reply("$translationPrefix.$code",args.toList()))

    companion object {
        private val VERBS=listOf("save","help","get","clear","set","append","remove","default")
        private val SPACE=Pattern.compile(" ")
        private fun trimTail(tail: String)=tail.trimEnd {it<=' '}
        private fun fold(text: String)=text.lowercase(Locale.ENGLISH)
        fun bind(holders: List<Holder>, translationPrefix: String = "config.command"): Forge1122ConfigCommandRouting {
            require(holders.isNotEmpty())
            val owners=linkedMapOf<String,Holder>()
            for (holder in holders) {
                val id=fold(holder.id)
                require(id.isNotBlank() && id !in owners && holder.properties.isNotEmpty()) { "Missing or duplicate authorized command holder" }
                val keys=mutableSetOf<Pair<String,String>>()
                val copy=holder.properties.map { p ->
                    require(p.category.isNotBlank() && p.name.isNotBlank() &&
                        keys.add(fold(p.category) to fold(p.name)) &&
                        (p.isList || p.defaultText.size==1)) { "Missing or ambiguous original command property schema" }
                    p.copy(defaultText=p.defaultText.toList())
                }
                owners[id]=holder.copy(properties=copy)
            }
            return Forge1122ConfigCommandRouting(owners.toMap(), translationPrefix)
        }
    }
}
