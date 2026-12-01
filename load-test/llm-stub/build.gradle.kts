import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Заглушка модели для нагрузочного теста (ADR-014): OpenAI-совместимый /v1/chat/completions с задержкой и длиной ответа
// из конфига и имитацией лимитов Alibaba (RPM и TPM на модель, ответ 429). Бот ходит на неё через QWEN_BASE_URL.
plugins {
    kotlin("jvm")
    kotlin("plugin.spring") version "2.3.21"
    id("org.springframework.boot") version "4.1.0"
    id("io.spring.dependency-management") version "1.1.7"
    id("org.jlleitschuh.gradle.ktlint")
}

group = "shuman.bsu.famcs"
version = "0.1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_25
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
        allWarningsAsErrors = true
    }
}

ktlint {
    version.set("1.8.0")
    android.set(false)
    ignoreFailures.set(false)
}

tasks.test {
    useJUnitPlatform()
}
