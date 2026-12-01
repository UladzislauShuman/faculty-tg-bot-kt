package shuman.bsu.famcs.studio.run.model

/**
 * Что задаёт человек в конструкторе прогона.
 *
 * @property label короткая метка (часть имени папки).
 * @property note заметка: зачем прогон, что проверяем.
 * @property profile профиль моделей бота (`qwen` — облако Alibaba).
 * @property models модели по ролям.
 * @property parallelism сколько вопросов (и ответов у судьи) идёт одновременно.
 * @property fallback разрешить резерв цепочки моделей (когда пакета одной модели не хватает на прогон).
 * @property judge оценивать ли ответы судьёй (без судьи — только ответы).
 * @property overrides переопределения ключей `application.yaml` бота: `bot.knowledge.reranker.top-n` → `5`.
 * @property qaSet набор вопросов относительно папки бота (`eval/qa-set.yaml` — полный, `eval/qa-set-smoke.yaml` — короткий для проверки).
 */
data class RunSettings(
    val label: String,
    val note: String = "",
    val profile: String = "qwen",
    val models: RunModels,
    val parallelism: Int = 4,
    val fallback: Boolean = false,
    val judge: Boolean = true,
    val overrides: Map<String, String> = emptyMap(),
    val qaSet: String = "eval/qa-set.yaml",
)
