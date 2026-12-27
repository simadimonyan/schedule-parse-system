plugins {
    id("java")
    id("org.springframework.boot") version("3.5.6")
    id("io.spring.dependency-management") version("1.1.7")
}

group = "app"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {

    // HTML parser
    implementation("org.jsoup:jsoup:1.22.1")
    implementation("org.apache.pdfbox:pdfbox:3.0.8") {
        exclude(group = "commons-logging", module = "commons-logging")
    }
    runtimeOnly("com.github.jai-imageio:jai-imageio-jpeg2000:1.4.0")
    implementation("org.openpnp:opencv:4.9.0-0")

    // JUnit
    testImplementation(platform("org.junit:junit-bom:5.9.1"))
    testImplementation("org.junit.jupiter:junit-jupiter")

    // Spring (Boot, Web, Data, Security, Web Flux)
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-security")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.security:spring-security-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // Excel (Apache POI)
    implementation("org.apache.poi:poi:5.4.1")
    implementation("org.apache.poi:poi-ooxml:5.4.1")

    // Lombok
    compileOnly("org.projectlombok:lombok:1.18.38")
    annotationProcessor("org.projectlombok:lombok:1.18.38")
    testCompileOnly("org.projectlombok:lombok:1.18.38")
    testAnnotationProcessor("org.projectlombok:lombok:1.18.38")

    // PostgreSQL
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    runtimeOnly("org.postgresql:postgresql")

    // Redis
    implementation("org.springframework.boot:spring-boot-starter-data-redis")

    // S3
    implementation("io.minio:minio:8.5.17")

    // Swagger
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.7.0")

    // OTLP Logs & Traces
    implementation("io.opentelemetry.instrumentation:opentelemetry-spring-boot-starter:2.14.0")
    runtimeOnly("io.opentelemetry.instrumentation:opentelemetry-logback-appender-1.0:2.14.0-alpha")

    // OLTP Metrics
    implementation(platform("io.micrometer:micrometer-bom:1.15.4"))
    implementation("io.micrometer:micrometer-registry-otlp")

}

tasks.test {
    useJUnitPlatform()
}