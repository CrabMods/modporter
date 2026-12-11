package com.modporter.rules.forge1182to1192

import java.nio.file.Path

internal class TypedFluidVolumeOptIn(private val evidence: String) {
    data class Plan(val original: List<Path>, val target: List<Path>, val review: TypedFluidVolumeReview.Plan)

    private fun admit(): Pair<List<Path>, List<Path>> {
        val fields = evidence.split('\t')
        require(fields.size == 4 && fields[0].matches(Regex("[a-f0-9]{64}")) && fields[2].matches(Regex("[a-f0-9]{64}"))) {
            "Invalid explicit native bucket volume compiler evidence"
        }
        return HistoricRegistryAndTickClasspath.admitFluidVolume(Path.of(fields[1]),fields[0],true) to
            HistoricRegistryAndTickClasspath.admitFluidVolume(Path.of(fields[3]),fields[2],false)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old,target)=admit()
        val result=HistoricJavaAttribution.compile(root,old,graph,true,
            "Historical native bucket volume source did not compile on the verified Forge operands") { units ->
            TypedFluidVolumeReview.inspect(units,false)
        }
        require(admit()==(old to target) && HistoricJavaAttribution.freezeAnchored(root)==graph) {
            "Native bucket volume source or compiler operands changed during original attribution"
        }
        return Plan(old,target,result)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>,
               expected: List<TypedFluidVolumeReview.Site>) {
        require(plan.review.holds().isEmpty()&&expected.isNotEmpty()&&expected.size==plan.review.sites().size)
        require(admit()==(plan.original to plan.target)) {"Native bucket volume compiler operands changed before target attribution"}
        val result=HistoricJavaAttribution.compilePostimage(root,plan.target,graph,post,
            "Published target native bucket volume source failed the verified Forge compiler graph") { units ->
            TypedFluidVolumeReview.inspect(units,true)
        }
        require(result.holds().isEmpty()&&result.sites().toSet()==expected.toSet()&&result.sites().size==expected.size) {
            "Target did not preserve each exact native FluidType.BUCKET_VOLUME constant site"
        }
        require(admit()==(plan.original to plan.target)&&HistoricJavaAttribution.freezeAnchored(root)==graph) {
            "Native bucket volume source or compiler operands changed after target attribution"
        }
    }
}
