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
val verifyModuleBoundaries by tasks.registering {
    description = "Verifies ARCHITECTURE.md Section 10 module boundaries in Gradle dependencies."
    group = "verification"
    doLast {
        val implPaths = subprojects.filter { it.name.endsWith("-impl") }.map { it.path }.toSet()
        subprojects.filter { it.name != "app" }.forEach { module ->
            module.configurations.forEach { config ->
                config.dependencies.withType(org.gradle.api.artifacts.ProjectDependency::class.java)
                    .forEach { dep ->
                        val target = dep.dependencyProject.path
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
                        require(target !in implPaths) {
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

tasks.register("ciModulesCheck") {
    description = "Runs root and non-app checks for the CI modules shard."
    group = "verification"
    dependsOn(tasks.named("check"), verifyModuleBoundaries)
    dependsOn(subprojects.filter { it.name != "app" }.map { "${it.path}:check" })
}
