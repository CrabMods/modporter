dependencies {
    add("implementation", "com.google.code.gson:gson:2.10.1")
    add("testImplementation", "org.junit.jupiter:junit-jupiter:5.10.1")
}

tasks.withType<Test>().configureEach { useJUnitPlatform() }
