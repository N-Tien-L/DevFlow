dependencies {
    implementation(project(":board-api"))
    implementation("org.springframework.security:spring-security-core")
    testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.4"))
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.testcontainers:rabbitmq")
}
