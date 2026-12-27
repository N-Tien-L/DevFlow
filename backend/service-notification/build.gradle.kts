dependencies {
    implementation(project(":auth-api"))
    implementation(project(":board-api"))
    implementation("org.springframework.security:spring-security-core")
    testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.4"))
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.testcontainers:rabbitmq")
}

tasks.test {
    inputs.files(rootProject.fileTree(".") { include("service-notification/src/main/resources/db/migration/*.sql") })
    inputs.files(rootProject.fileTree(".") { include("service-board/src/main/resources/db/migration/*.sql") })
}
