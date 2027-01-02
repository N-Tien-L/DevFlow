dependencies {
    api(platform("org.springframework.boot:spring-boot-dependencies:3.4.5"))
    // Spring AI BOM — pins the MCP Java SDK and model starters (ARCHITECTURE.md Section 9).
    api(platform("org.springframework.ai:spring-ai-bom:1.0.0"))
    api(project(":common"))
    api(project(":ai-api"))
    // Other modules' -api projects only, for synchronous read-only queries. NEVER another module's -impl.
    // Project Q&A (T-033) reads tasks through BoardApi and assignee display names through AuthApi.
    implementation(project(":board-api"))
    implementation(project(":auth-api"))
    implementation(project(":gitci-api"))

    api("org.springframework.boot:spring-boot-starter-web")
    api("org.springframework.boot:spring-boot-starter-websocket")
    api("org.springframework.boot:spring-boot-starter-data-jpa")

    // LLM client — provider-agnostic ChatClient. The OpenAI ChatModel is built by
    // AiChatClientConfig (not the starter's auto-config) so timeouts, retries and the
    // deterministic fallback stay under DevFlow's control (T-030).
    api("org.springframework.ai:spring-ai-starter-model-openai")

    // MCP server (SSE transport) exposing AI service capabilities to AI coding agents
    // (Cursor, Claude Code) — PRODUCT_SPEC.md Section 5.2c, ARCHITECTURE.md Sections 5 & 9.
    api("org.springframework.ai:spring-ai-starter-mcp-server-webmvc")
    // The SDK runs sync tools on Reactor's boundedElastic pool; this carries the caller's SecurityContext there
    // (T-035, design D1). Version managed by the Spring Boot BOM.
    implementation("io.micrometer:context-propagation")

    // Resilience, metrics and health for outbound LLM calls (ARCHITECTURE.md Section 9.2).
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-actuator")
    implementation("io.github.resilience4j:resilience4j-spring-boot3:2.2.0")
    implementation("io.micrometer:micrometer-core")
    // Authenticated principal (AuthenticatedActor) and per-user AI rate limiting (T-032).
    implementation("org.springframework.security:spring-security-core")
    implementation("com.bucket4j:bucket4j-core:8.10.1")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.awaitility:awaitility")
    testImplementation("com.h2database:h2")
    // Resilience4j's Boot auto-config references actuator auto-config once spring-boot-actuator is present.
    testImplementation("org.springframework.boot:spring-boot-starter-actuator")
}

// The labelled project questions against the real model. It costs money, so it is not part of test or check, and it has
// its own source set because CI requires every test under src/test to run.
val askEval: SourceSet = sourceSets.create("askEval") {
    compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output
    runtimeClasspath += sourceSets.main.get().output + sourceSets.test.get().output
}
configurations[askEval.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[askEval.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

tasks.register<Test>("askModelEval") {
    description = "Measures the model on ask-questions.jsonl. Needs -PaskEval and a provider API key."
    group = "verification"
    testClassesDirs = askEval.output.classesDirs
    classpath = askEval.runtimeClasspath
    useJUnitPlatform()
    outputs.upToDateWhen { false }
    systemProperty("devflow.askEval.report",
        layout.buildDirectory.file("ai-eval/ask-accuracy.json").get().asFile.absolutePath)
    val allowed = providers.gradleProperty("askEval")
    doFirst {
        require(allowed.isPresent) {
            "askModelEval makes paid AI calls. Run it with -PaskEval, AI_PROVIDER and that provider's API key."
        }
    }
}
