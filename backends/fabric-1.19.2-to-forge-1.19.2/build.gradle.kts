// settings.gradle.kts discovers component.json. gradle/backend.gradle installs the
// JVM toolchain, parser, JUnit and the generated RulePackProvider service entry.
dependencies {
    // Streaming JSON reads let the metadata pass reject duplicate object keys.
    add("implementation", "com.google.code.gson:gson:2.10.1")
}

// The pass uses the JDK compiler tree API for attribution only.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}
