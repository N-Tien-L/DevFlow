// Exercise the five SQL locations from disk, without linking foreign implementations.
dependencies {
    testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.4"))
    testImplementation("org.testcontainers:postgresql")
}

tasks.test {
    inputs.files(rootProject.fileTree(".") { include("service-*/src/main/resources/db/migration/*.sql") })
    inputs.file(rootProject.file("../scripts/split/provision.sh"))
}
