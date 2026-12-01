package shuman.bsu.famcs.llmstub

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

/**
 * Заглушка модели для нагрузочного теста (ADR-014).
 * Отвечает как OpenAI-совместимый API Qwen, но без сети и денег: бот проходит весь свой путь вызова модели,
 * а время и лимиты провайдера задаются конфигом.
 */
@SpringBootApplication
class LlmStubApplication

/** Точка входа заглушки. */
fun main(args: Array<String>) {
    runApplication<LlmStubApplication>(*args)
}
