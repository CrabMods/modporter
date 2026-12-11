package com.modporter.rules.forge1182to1192

import java.nio.file.Path

internal class TypedEntitySerializerOptIn(private val evidence: String) {
    data class Plan(val original: List<Path>, val target: List<Path>, val review: TypedEntitySerializerReview.Plan)

    private fun admit(): Pair<List<Path>, List<Path>> {
        val fields = evidence.split('\t')
        require(fields.size == 4 && fields[0].matches(Regex("[a-f0-9]{64}")) && fields[2].matches(Regex("[a-f0-9]{64}"))) {
            "Invalid explicit private entity serializer compiler evidence"
        }
        return HistoricRegistryAndTickClasspath.admitEntitySerializer(Path.of(fields[1]),fields[0],true) to
            HistoricRegistryAndTickClasspath.admitEntitySerializer(Path.of(fields[3]),fields[2],false)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old,target)=admit()
        val result=HistoricJavaAttribution.compile(root,old,graph,true,
            "Historical private native entity serializer source failed on verified Forge compiler graph") { units ->
            TypedEntitySerializerReview.inspect(units,false)
        }
        require(admit()==(old to target)&&HistoricJavaAttribution.freezeAnchored(root)==graph) {
            "Entity serializer source or compiler operands changed during original attribution"
        }
        return Plan(old,target,result)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>) {
        require(plan.review.holds().isEmpty()&&plan.review.identities().isNotEmpty()&&plan.review.edits().isNotEmpty())
        require(admit()==(plan.original to plan.target)) {"Entity serializer compiler operands changed before target attribution"}
        val result=HistoricJavaAttribution.compilePostimage(root,plan.target,graph,post,
            "Published target private entity serializer source failed on verified Forge compiler graph") { units ->
            TypedEntitySerializerReview.inspect(units,true)
        }
        require(result.holds().isEmpty()&&result.edits().isEmpty()&&result.identities()==plan.review.identities()) {
            "Target did not preserve the complete private entity serializer enrollment identities and order"
        }
        require(admit()==(plan.original to plan.target)&&HistoricJavaAttribution.freezeAnchored(root)==graph) {
            "Entity serializer source or compiler operands changed after target attribution"
        }
    }
}
