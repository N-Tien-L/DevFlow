dependencies {
    implementation(project(":auth-api"))
    implementation("org.springframework.security:spring-security-core")
    testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.4"))
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.testcontainers:rabbitmq")
    testImplementation("com.github.librepdf:openpdf:2.0.3")
}

sourceSets.test {
    java.srcDir(rootProject.file("split/testing"))
    java.srcDir(rootProject.file("split/planning-test"))
}

tasks.test {
    inputs.files(rootProject.fileTree(".") { include("service-board/src/main/resources/db/migration/*.sql") })
}
