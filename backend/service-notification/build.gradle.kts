dependencies {
    implementation(project(":auth-api"))
    implementation(project(":board-api"))
    implementation("org.springframework.security:spring-security-core")
    testImplementation("org.apache.httpcomponents.client5:httpclient5")
    testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.4"))
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.testcontainers:rabbitmq")
}

sourceSets.test {
    java.srcDir(rootProject.file("split/testing"))
}

tasks.test {
    inputs.files(rootProject.fileTree(".") { include("service-notification/src/main/resources/db/migration/*.sql") })
    inputs.files(rootProject.fileTree(".") { include("service-board/src/main/resources/db/migration/*.sql") })
}
