import org.gradle.language.jvm.tasks.ProcessResources

// The root applies gradle/backend.gradle before evaluating this component.
// Keep the compiler API helper at the engine's Java level and fail on duplicate services.
tasks.named<JavaCompile>("compileJava") {
    options.release.set(17)
}
tasks.named<ProcessResources>("processResources") {
    duplicatesStrategy = DuplicatesStrategy.FAIL
}
