// settings.gradle.kts discovers component.json. gradle/backend.gradle supplies
// the Kotlin convention, engine dependency, JUnit platform and generated SPI.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}
