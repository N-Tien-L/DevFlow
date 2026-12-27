// Exercise the five SQL locations from disk, without linking foreign implementations.
dependencies {
    testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.4"))
    testImplementation("org.testcontainers:postgresql")
}

tasks.test {
    environment("FIXTURE_GITHUB_OWNER_ID", "910004921001")
    environment("FIXTURE_GITHUB_MEMBER_ID", "910004921002")
    inputs.files(rootProject.fileTree(".") { include("service-*/src/main/resources/db/migration/*.sql") })
    inputs.file(rootProject.file("../scripts/split/provision.sh"))
    inputs.file(rootProject.file("app/src/main/resources/application.yml"))
}
