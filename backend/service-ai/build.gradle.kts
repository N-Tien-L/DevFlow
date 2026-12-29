dependencies {
    implementation(project(":auth-api"))
    implementation(project(":board-api"))
    implementation(project(":gitci-api"))
    implementation("org.springframework.security:spring-security-core")
    testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.4"))
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.testcontainers:rabbitmq")
}

// The chat test runs the real gateway in front of the real AI owner. Nothing of it reaches the service itself.
sourceSets.test {
    java.srcDir(rootProject.file("gateway/src/main/java"))
    java.srcDir(rootProject.file("split/testing"))
}
