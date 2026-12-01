package shuman.bsu.famcs.studio.cost

import org.junit.jupiter.api.Test
import shuman.bsu.famcs.studio.configuration.properties.StudioProperties
import shuman.bsu.famcs.studio.cost.service.RunEstimator
import shuman.bsu.famcs.studio.run.model.RunCost
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.model.RunModels
import shuman.bsu.famcs.studio.run.model.RunSettings
import shuman.bsu.famcs.studio.run.model.RunStatus
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RunEstimatorTest {
    private val estimates = StudioProperties.Estimates(
        questions = 100,
        tokensInPerQuestion = 5000,
        tokensOutPerQuestion = 100,
        judgeTokensInPerAnswer = 6000,
        judgeTokensOutPerAnswer = 200,
        sectionsAtDefault = 10,
        stageSeconds = mapOf("COLLECT" to 600L),
    )
    private val prices = mapOf("flash" to StudioProperties.Price(0.15, 0.47), "max" to StudioProperties.Price(1.2, 6.0))
    private val estimator = RunEstimator(estimates, prices)
    private val settings = RunSettings(label = "x", models = RunModels("flash", "flash", "max"))

    @Test
    fun `без прошлых прогонов — допущения из настроек, судья по своей цене`() {
        val e = estimator.estimate(settings, mapOf("bot.knowledge.reranker.top-n" to "10"), emptyList())

        // бот: 100 × 5000 × 0,15 + 100 × 100 × 0,47; судья: 100 × 6000 × 1,2 + 100 × 200 × 6 (за миллион)
        assertEquals(0.075 + 0.0047 + 0.72 + 0.12, e.usd!!, 1e-9)
        assertEquals(600L, e.stageSeconds["COLLECT"])
    }

    @Test
    fun `токены пересчитываются на число разделов, если прогона с таким числом не было`() {
        val past = RunManifest(
            id = "past",
            createdAt = Instant.EPOCH,
            status = RunStatus.FINISHED,
            settings = settings,
            snapshot = mapOf("bot.knowledge.reranker.top-n" to "10"),
            questions = 10,
            cost = RunCost(tokensIn = 60_000, tokensOut = 1_000),
        )

        val e = estimator.estimate(settings.copy(judge = false), mapOf("bot.knowledge.reranker.top-n" to "5"), listOf(past))

        assertEquals(100L * 3000, e.tokensIn)
    }

    @Test
    fun `неизвестная цена — стоимость неизвестна, локальная модель бесплатна`() {
        assertNull(estimator.estimate(settings.copy(models = RunModels("new-model", "flash", "max")), emptyMap(), emptyList()).usd)
        assertEquals(0.0, estimator.cost("qwen2.5:14b-instruct-q4_K_M", 1_000_000, 1_000))
    }
}
