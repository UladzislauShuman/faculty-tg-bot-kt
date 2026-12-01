import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Нагрузочный тест бота (ADR-014). Отдельный проект, а не модуль бота: работает на хосте и нагружает бота в Docker.
// Логика без Gatling (вопросы, запись запросов, сбор метрик, сводка) — в src/main и покрыта тестами;
// сценарии Gatling — в src/gatling. Запуск: ./gradlew gatlingRun --simulation <класс>, обычно через scripts/run-load.sh.
plugins {
    kotlin("jvm") version "2.3.21"
    id("io.gatling.gradle") version "3.16.0"
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0"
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

val jacksonVersion = "2.22.3"

dependencies {
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:$jacksonVersion")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:$jacksonVersion")
    // Плагин Gatling кладёт в classpath сценариев классы src/main, но не их зависимости: добавляем их явно.
    gatlingImplementation("com.fasterxml.jackson.module:jackson-module-kotlin:$jacksonVersion")
    gatlingImplementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:$jacksonVersion")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_25
        freeCompilerArgs.addAll("-Xjsr305=strict")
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

// Параметры прогона: файл load-test.yaml в корне проекта, любое значение можно переопределить свойством Gradle
// -Pload.<путь>=<значение> (например, -Pload.scenarios.repeats.repeat-share=0.5). Ключ доступа к боту — из окружения (LOAD_API_KEY).
gatling {
    // Свой список заменяет умолчания плагина, поэтому --add-opens (нужен Gatling) повторён здесь.
    // JDK 25: Netty в Gatling использует sun.misc.Unsafe и нативный доступ; без разрешения печатает ошибки при старте.
    jvmArgs = listOf(
        "-Xms512m",
        "-Xmx2g",
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED",
        "--sun-misc-unsafe-memory-access=allow",
    )
    systemProperties = buildMap {
        put(
            "load.config",
            layout.projectDirectory
                .file("load-test.yaml")
                .asFile.absolutePath,
        )
        put("load.project-dir", layout.projectDirectory.asFile.absolutePath)
        project.properties.filterKeys { it.startsWith("load.") }.forEach { (key, value) -> put(key, value.toString()) }
    }
}

// Сводные графики нескольких прогонов: ./gradlew compareRuns -Pcompare="<файл.html>;<подпись>=<папка прогона>;…"
tasks.register<JavaExec>("compareRuns") {
    group = "load test"
    description = "Сводные графики нескольких прогонов (p95 и пропускная способность от нагрузки)"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("shuman.bsu.famcs.loadtest.report.CompareRunsKt")
    args = (project.findProperty("compare") as String?)?.split(';').orEmpty()
}
