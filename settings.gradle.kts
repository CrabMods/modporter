import groovy.json.JsonSlurper

rootProject.name = "modporter"
include(":engine")
file("backends").listFiles().orEmpty().sortedBy { it.name }.forEach { folder ->
    val spec = folder.resolve("component.json")
    if (spec.isFile) {
        val module = (JsonSlurper().parse(spec) as Map<*, *>)["module"] as String
        require(module.matches(Regex("backend-[a-z0-9-]+")) && findProject(":$module") == null)
        include(":$module")
        project(":$module").projectDir = folder
    } else {
        require(!folder.resolve("src/main").isDirectory) { "Missing $spec" }
    }
}
file("shared").listFiles().orEmpty().filter { it.isDirectory && it.resolve("src/main").isDirectory }.forEach {
    include(":shared-" + it.name)
    project(":shared-" + it.name).projectDir = it
}
