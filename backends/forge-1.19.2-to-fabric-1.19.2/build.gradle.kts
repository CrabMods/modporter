// The root applies gradle/backend.gradle and includes this module from component.json.
// Keep the compiler tree API used by the attributed source pass at Java 17.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

dependencies {
    add("implementation", "com.google.code.gson:gson:2.10.1")
}
