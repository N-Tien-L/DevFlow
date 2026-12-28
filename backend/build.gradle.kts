plugins {
    java
    id("org.springframework.boot") version "3.4.5" apply false
}

allprojects {
    group = "io.devflow"
    version = "0.0.1-SNAPSHOT"
}

subprojects {
    apply(plugin = "java")
    apply(plugin = "java-library")

    repositories {
        mavenCentral()
    }

    extensions.configure<JavaPluginExtension> {
        toolchain {
            // Java 21 LTS: virtual threads and current language features; Spring Boot 3.4 supports it fully.
            languageVersion.set(JavaLanguageVersion.of(21))
        }
    }

    // Spring 6.1+ resolves unnamed @PathVariable/@RequestParam arguments only from -parameters
    // metadata. The Boot plugin adds it for :app alone, so every module needs it explicitly.
    tasks.withType<JavaCompile> {
        options.encoding = "UTF-8"
        options.compilerArgs.add("-parameters")
    }

    dependencies {
        "testImplementation"(platform("org.springframework.boot:spring-boot-dependencies:3.4.5"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<Test> {
        useJUnitPlatform()
        // CI keeps no test reports, so the log must carry the failure message, not only its line.
        testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        // The service shards of CI divide the classes of one service over their two workers.
        if (project.name.startsWith("service-")) {
            providers.gradleProperty("ciServiceForks").orNull?.let { maxParallelForks = it.toInt() }
        }

        // Keep Docker Desktop context overrides available to Testcontainers in the test JVM,
        // even when a user-level .testcontainers.properties forces another strategy.
        providers.environmentVariable("DOCKER_HOST").orNull?.let { systemProperty("docker.host", it) }
        providers.environmentVariable("TESTCONTAINERS_DOCKER_CLIENT_STRATEGY").orNull
            ?.let { systemProperty("docker.client.strategy", it) }
    }
}

/**
 * Build-time enforcement of the module boundary rule (ARCHITECTURE.md Section 10):
 * no module may depend on another module's -impl project. Allowed dependencies are:
 *   :common            -> nothing
 *   :X-api             -> :common only
 *   :X-impl            -> :common, :X-api, and other modules' -api projects
 *   :app               -> everything (it is the bootstrap/deployable)
 * Fails the build if anyone adds an impl -> impl dependency line.
 */
val deployables = subprojects.filter { it.name.startsWith("service-") || it.name == "gateway" }
configure(deployables) {
    apply(plugin = "org.springframework.boot")
    extensions.configure<SourceSetContainer> {
        named("main") {
            java.srcDir(rootProject.file("split/contract"))
            java.srcDir(rootProject.file("split/web"))
            if (project.name != "gateway") {
                java.srcDir(rootProject.file("split/database"))
                java.srcDir(rootProject.file("split/transport"))
            }
        }
    }
    dependencies {
        "implementation"(platform("org.springframework.boot:spring-boot-dependencies:3.4.5"))
        "implementation"("org.springframework.boot:spring-boot-starter-web")
        "implementation"("org.springframework.boot:spring-boot-starter-actuator")
        "implementation"("io.micrometer:micrometer-registry-prometheus")
        "testImplementation"("org.springframework.boot:spring-boot-starter-test")
        if (project.name != "gateway") {
            val owner = project.name.removePrefix("service-")
            "implementation"(project(":common"))
            "implementation"(project(":${owner}-api"))
            "implementation"(project(":${owner}-impl"))
            "implementation"("org.springframework.boot:spring-boot-starter-jdbc")
            "implementation"("org.flywaydb:flyway-core")
            "implementation"("org.flywaydb:flyway-database-postgresql")
            "implementation"("com.rabbitmq:amqp-client")
            "runtimeOnly"("org.postgresql:postgresql")
        }
    }
    // The same metrics tests run on the classpath of every deployable.
    extensions.configure<SourceSetContainer> {
        named("test") {
            java.srcDir(rootProject.file("split/metrics-test"))
            if (project.name != "gateway") {
                java.srcDir(rootProject.file("split/metrics-test-database"))
            }
        }
    }
    tasks.withType<Test> {
        systemProperty("devflow.test.owner", project.name.removePrefix("service-").replace("gateway", ""))
    }
    tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
        archiveFileName.set("boot.jar")
    }
}

tasks.register("splitBootJars") {
    dependsOn(deployables.map { "${it.path}:bootJar" }, ":verifyModuleBoundaries")
}

val verifyModuleBoundaries by tasks.registering {
    description = "Verifies ARCHITECTURE.md Section 10 module boundaries in Gradle dependencies."
    group = "verification"
    doLast {
        deployables.forEach { module ->
            val owner = module.name.removePrefix("service-")
            val databaseLibrary = Regex(
                "(?i)(postgresql|h2|mysql|mariadb|flyway|spring-jdbc|sqlite-jdbc|ojdbc|mssql-jdbc|" +
                    "hikaricp|r2dbc|spring-.*r2dbc|hibernate-core|spring-data-jpa|jakarta[.]persistence|" +
                    "spring-boot-starter-(jdbc|data-jpa)|liquibase|jooq)([-.0-9].*)?"
            )
            for (name in listOf("compileClasspath", "runtimeClasspath")) {
                val classpath = module.configurations.getByName(name)
                val components = classpath.incoming.resolutionResult.allComponents
                val paths = components.mapNotNull {
                    (it.id as? org.gradle.api.artifacts.component.ProjectComponentIdentifier)?.projectPath
                }.toSet() - module.path
                if (module.name == "gateway") {
                    require(paths.isEmpty()) { "Gateway must not depend on $paths" }
                    val forbidden = components.mapNotNull {
                        it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier
                    }.filter { it.group == "io.devflow" || databaseLibrary.matches(it.module) }
                    require(forbidden.isEmpty() && classpath.files.none { databaseLibrary.matches(it.name) }) {
                        "Gateway cannot include database libraries on $name: $forbidden"
                    }
                } else {
                    require(paths.all { it == ":common" || it.endsWith("-api") || it == ":${owner}-impl" } &&
                        ":${owner}-impl" in paths) {
                        "Invalid runtime dependencies for ${module.path} ($name): $paths"
                    }
                }
            }
        }
        subprojects.filter { it.name != "app" }.forEach { module ->
            module.configurations.forEach { config ->
                config.dependencies.withType(org.gradle.api.artifacts.ProjectDependency::class.java)
                    .forEach { dep ->
                        val target = dep.path
                        if (module.path == ":common") {
                            throw IllegalArgumentException(
                                "Module boundary violation: ':common' must not depend on '$target' " +
                                    "(ARCHITECTURE.md Section 10)."
                            )
                        }
                        if (module.name.endsWith("-api")) {
                            require(target == ":common") {
                                "Module boundary violation: '${module.path}' may only depend on ':common', " +
                                    "but depends on '$target' (ARCHITECTURE.md Section 10)."
                            }
                        }
                        val ownImpl = module.name.startsWith("service-") &&
                            target == ":${module.name.removePrefix("service-")}-impl"
                        require(module.name != "gateway" &&
                            (target == ":common" || target.endsWith("-api") || ownImpl)) {
                            "Module boundary violation: '${module.path}' depends on '$target'. " +
                                "Depend on its -api project instead (ARCHITECTURE.md Section 10)."
                        }
                    }
            }
        }
    }
}

subprojects {
    tasks.named("check") {
        dependsOn(verifyModuleBoundaries)
    }
}

// scripts/ci/backend_shards.py has the same list and fails when a shard misses a report.
val ciServiceShards = mapOf(
    "services-a" to setOf("service-board"),
    "services-b" to setOf("service-auth", "service-notification"),
    "services-c" to setOf("service-ai", "service-gitci"),
)

tasks.register("ciModulesCheck") {
    description = "Runs root and non-app checks that no service shard runs."
    group = "verification"
    dependsOn(tasks.named("check"), verifyModuleBoundaries)
    val services = ciServiceShards.values.flatten() + "app"
    dependsOn(subprojects.filter { it.name !in services }.map { "${it.path}:check" })
}

ciServiceShards.forEach { (shard, services) ->
    tasks.register("ci-$shard-check") {
        description = "Runs the checks of the split services in the CI shard $shard."
        group = "verification"
        dependsOn(services.map { ":$it:check" })
    }
}
