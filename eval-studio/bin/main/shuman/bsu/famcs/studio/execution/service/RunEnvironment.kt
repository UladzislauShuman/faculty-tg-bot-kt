package shuman.bsu.famcs.studio.execution.service

import shuman.bsu.famcs.studio.run.model.RunSettings

/**
 * Переменные, которые студия передаёт скриптам бота. Скрипт `eval-env.sh` сначала читает `.env`, затем ставит эти значения
 * поверх: так модели прогона не перебиваются моделями из `.env`.
 */
object RunEnvironment {
    /**
     * Переменные для настроек прогона.
     *
     * @param settings настройки из конструктора.
     */
    fun of(settings: RunSettings): Map<String, String> = mapOf(
        "STUDIO_PROFILES" to "docker,${settings.profile}",
        "STUDIO_QWEN_MODEL" to settings.models.answer,
        "STUDIO_QWEN_FAST_MODEL" to settings.models.fast,
        "STUDIO_QWEN_JUDGE_MODEL" to settings.models.judge,
        "STUDIO_FALLBACK" to settings.fallback.toString(),
    )

    /**
     * Те же значения так, как их видит бот: для подстановки `${…}` в снимке настроек.
     *
     * @param settings настройки из конструктора.
     */
    fun asBotSees(settings: RunSettings): Map<String, String> = mapOf(
        "QWEN_MODEL" to settings.models.answer,
        "QWEN_FAST_MODEL" to settings.models.fast,
        "QWEN_JUDGE_MODEL" to settings.models.judge,
        "BOT_LLM_RESILIENCE_FALLBACK_ENABLED" to settings.fallback.toString(),
        "BOT_PROMPTS_PROFILE" to "base",
    )
}
