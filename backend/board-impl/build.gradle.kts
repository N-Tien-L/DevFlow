dependencies {
    api(platform("org.springframework.boot:spring-boot-dependencies:3.4.5"))
    api(project(":common"))
    api(project(":board-api"))
    // Mention validation rechecks current workspace membership through Auth's read-only API (T-056).
    implementation(project(":auth-api"))
    // Other modules' -api projects may be added here when a synchronous call is truly
    // needed. NEVER depend on another module's -impl (verified by :verifyModuleBoundaries).
    implementation(project(":auth-api"))

    api("org.springframework.boot:spring-boot-starter-web")
    api("org.springframework.boot:spring-boot-starter-validation")
    api("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework.security:spring-security-core")
    implementation("org.springframework:spring-messaging")
    implementation("org.springframework:spring-websocket")
    implementation("org.jsoup:jsoup:1.23.2")
    implementation("com.bucket4j:bucket4j-core:8.10.1")
    implementation("io.micrometer:micrometer-core")
    implementation("io.github.resilience4j:resilience4j-spring-boot3:2.2.0")
    implementation("com.github.librepdf:openpdf:2.0.3")
    implementation("com.github.librepdf:openpdf-fonts-extra:2.0.3")

    // S3-compatible object storage client for task attachments (T-067: local MinIO & production Cloudflare R2).
    // Exclude Netty/Apache HTTP clients and use url-connection-client so it stays lightweight and virtual-thread safe.
    implementation(platform("software.amazon.awssdk:bom:2.29.52"))
    implementation("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
        exclude(group = "software.amazon.awssdk", module = "apache-client")
    }
    implementation("software.amazon.awssdk:url-connection-client")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.flywaydb:flyway-core")
    testImplementation("org.flywaydb:flyway-database-postgresql")
    testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.4"))
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("org.postgresql:postgresql")
}

tasks.withType<Test>().configureEach {
    systemProperty(
        "devflow.test.migration-location",
        rootProject.file("app/src/main/resources/db/migration").absolutePath
    )
}
