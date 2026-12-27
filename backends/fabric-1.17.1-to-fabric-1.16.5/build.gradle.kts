// The root backend convention supplies the engine, Kotlin, JUnit 5 and the
// generated META-INF/services/com.modporter.rules.RulePackProvider entry.
plugins { kotlin("jvm") }

dependencies {
    implementation("com.google.code.gson:gson:2.10.1")
}
