package shuman.bsu.famcs.studio.web.dto

import shuman.bsu.famcs.studio.run.model.QuestionResult
import tools.jackson.databind.JsonNode

/**
 * Всё о вопросе прогона: итог, полный ответ бота с трассой (разделы, кандидаты, промпты) и оценка судьи.
 *
 * @property result итог по вопросу.
 * @property answer строка ответа бота из `heavy/answers.jsonl`; `null`, если тяжёлых данных нет (например, после клонирования).
 * @property judged строка оценки судьи; `null`, если нет.
 */
data class QuestionDetail(
    val result: QuestionResult?,
    val answer: JsonNode?,
    val judged: JsonNode?,
)
