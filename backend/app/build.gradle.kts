plugins {
    id("org.springframework.boot")
}

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:3.4.5"))

    // The only project assembling all implementations: it wires the modular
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

val ciAppShard = providers.gradleProperty("ciAppShard")
val ciAppPlan = providers.gradleProperty("ciAppPlan")

// Compile the split policy in the comparison harness tests without loading any split deployable.
tasks.named<JavaCompile>("compileTestJava") {
    source(rootProject.fileTree("split/contract") { include("io/devflow/split/contract/route/*.java") })
    source(rootProject.fileTree("split/web") { include("io/devflow/split/route/*.java") })
    // One fixture for both readers of planning facts.
    source(rootProject.fileTree("split/planning-test"))
}

tasks.named<Test>("test") {
    // :app:test caches up to 32 Spring Boot integration contexts; Gradle's 512m default heap OOMs on CI.
    maxHeapSize = "1536m"
    // T-050: VirtualThreadPinningExtension reads JFR stacks; the default depth (64) can cut off DevFlow frames that
    // sit below deep Spring/Hibernate call chains.
    jvmArgs("-XX:FlightRecorderOptions:stackdepth=256")

    ciAppShard.orNull?.let { shard ->
        val pgShards = listOf("app-pg-a", "app-pg-b", "app-pg-c")
        require(shard == "app-h2" || shard in pgShards) { "Unknown app CI shard" }
        val planDirectory = file(ciAppPlan.get())
        val selectedParts = if (shard == "app-h2") pgShards else listOf(shard)
        val classes = selectedParts.flatMap { part ->
            planDirectory.resolve(part).readLines().also { names ->
                require(names.isNotEmpty() && names.all { it.matches(Regex("[\\w.]+")) }) {
                    "Invalid app CI shard plan"
                }
            }
        }
        require(classes.toSet().size == classes.size) { "Duplicate app CI shard class" }
        filter {
            classes.flatMap { name -> listOf(name, "$name\$*") }.forEach { pattern ->
                if (shard == "app-h2") {
                    excludeTestsMatching(pattern)
                } else {
                    includeTestsMatching(pattern)
                }
            }
        }
    }
}

tasks.register<JavaExec>("ciTestInventory") {
    description = "Discovers the complete app test inventory without executing tests."
    group = "verification"
    val tests = sourceSets.test.get()
    val script = rootProject.file("../scripts/ci/AppTestInventory.java")
    val inventory = layout.buildDirectory.file("ci-app-test-inventory.txt").get().asFile
    inputs.file(script)
    outputs.file(inventory)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    mainClass.set(script.absolutePath)
    classpath = tests.runtimeClasspath
    args(listOf(inventory.absolutePath) + tests.output.classesDirs.map { it.absolutePath })
}
