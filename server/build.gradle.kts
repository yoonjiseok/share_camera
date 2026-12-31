plugins {
    java
    id("org.springframework.boot") version "3.5.16"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.sharecamera"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    // Signs and checks our own access JWTs.
    implementation("com.nimbusds:nimbus-jose-jwt:10.11.1")
    // Cloudflare R2 through its S3-compatible API (presigned URLs, HEAD, DELETE).
    implementation(platform("software.amazon.awssdk:bom:2.61.7"))
    implementation("software.amazon.awssdk:s3")
    // The HTTP client s3 already brings, named to set its socket timeout.
    implementation("software.amazon.awssdk:apache5-client")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
}
