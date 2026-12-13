plugins {
    id("org.springframework.boot")
}

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:3.4.5"))

    // The ONLY project allowed to depend on -impl modules: it wires the modular
    // monolith into one deployable (ARCHITECTURE.md Sections 1 and 7).
    implementation(project(":common"))
    implementation(project(":auth-impl"))
    implementation(project(":board-impl"))
    implementation(project(":gitci-impl"))
    implementation(project(":ai-impl"))
    implementation(project(":notification-impl"))

    // API-layer infrastructure owned by the bootstrap: observability (ARCHITECTURE.md
    // Section 9 — Actuator + Prometheus) and the shared WebSocket broker (Section 5).
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("org.springframework.boot:spring-boot-starter-websocket")

    // Database migrations (T-001: Flyway)
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")

    runtimeOnly("org.postgresql:postgresql")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // Lets API tests stub the auth module's JavaMailSender (jakarta.mail types are not exported by auth-impl).
    testImplementation("org.springframework.boot:spring-boot-starter-mail")
    // Lets MinIO Testcontainers integration tests create buckets and verify real object deletion in MinIO (T-067).
    testImplementation(platform("software.amazon.awssdk:bom:2.29.52"))
    testImplementation("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
        exclude(group = "software.amazon.awssdk", module = "apache-client")
    }
    testImplementation("software.amazon.awssdk:url-connection-client")
    // Lets PDF export integration tests parse and verify generated OpenPDF documents (T-076).
    testImplementation("com.github.librepdf:openpdf:2.0.3")
    testImplementation("com.h2database:h2")
    testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.4"))
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("app.jar")
}

tasks.named<Test>("test") {
    // :app:test caches up to 32 Spring Boot integration contexts; Gradle's 512m default heap OOMs on CI.
    maxHeapSize = "1536m"
    // T-050: VirtualThreadPinningExtension reads JFR stacks; the default depth (64) can cut off DevFlow frames that
    // sit below deep Spring/Hibernate call chains.
    jvmArgs("-XX:FlightRecorderOptions:stackdepth=256")
}
