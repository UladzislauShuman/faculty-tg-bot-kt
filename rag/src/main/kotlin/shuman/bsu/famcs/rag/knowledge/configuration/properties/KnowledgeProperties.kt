package shuman.bsu.famcs.rag.knowledge.configuration.properties

import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.io.Resource
import org.springframework.validation.annotation.Validated
import shuman.bsu.famcs.rag.knowledge.model.PageType
import shuman.bsu.famcs.rag.knowledge.rerank.Reranker
import java.nio.file.Path
import java.time.Duration

/**
 * Настройки модуля знаний (`bot.knowledge` в application.yaml): нарезка, модели, поиск, Qdrant, краулер, индексация.
 * Каждое значение объяснено в application.yaml рядом с числом.
 */
@Validated
@ConfigurationProperties("bot.knowledge")
data class KnowledgeProperties(
    @field:Valid val chunking: Chunking,
    @field:Valid val embedding: Embedding,
    @field:Valid val sparse: Sparse,
    @field:Valid val search: Search,
    @field:Valid val reranker: Reranker,
    @field:Valid val ranking: Ranking,
    @field:Valid val qdrant: Qdrant,
    @field:Valid val crawler: Crawler,
    @field:Valid val indexing: Indexing,
    @field:Valid val glossary: Glossary = Glossary(enabled = false, location = "", sparseWeight = 0.0f),
) {
    /** Словарь сокращений для раскрытия в запросе. */
    data class Glossary(
        val enabled: Boolean,
        /** Файл словаря: `classpath:glossary.yaml` или путь на диске. */
        val location: String,
        /** Вес слов полной формы в поиске по словам; исходные слова весят 1. 0 — только второй поиск по смыслу. */
        @field:DecimalMin("0.0") @field:DecimalMax("1.0") val sparseWeight: Float,
    )

    data class Chunking(
        /** Размер дочернего фрагмента для поиска, символы. */
        @field:Positive val childSize: Int,
        /** Перекрытие соседних дочерних фрагментов, символы. */
        @field:Min(0) val childOverlap: Int,
        /** Разделители от крупного к мелкому. Пустая строка в конце — резать по символам. */
        @field:NotEmpty val childSeparators: List<String>,
        /** Заголовки до какого уровня делят страницу на родительские разделы (3 — `#`, `##`, `###`). */
        @field:Min(1) @field:Max(6) val headerLevels: Int,
        /**
         * Предельный размер родительского раздела, символы. Длиннее — делится на окна по абзацам. 0 — без ограничения (как в Python,
         * где аналогичная настройка `parent_chunk_size` не работает). Реранкер читает около 1500–2000 знаков, и родитель до 1500
         * на тестовом наборе не ухудшил поиск, но сократил промпт втрое.
         */
        @field:Min(0) val parentMaxChars: Int,
        /**
         * Приписывать к тексту фрагмента перед расчётом векторов название страницы и заголовок раздела («История 1997. Раздел: Хроника»).
         * Фрагмент в 300 знаков иначе не знает, из какой он страницы. В ответ идёт чистый текст. Смена значения требует полной переиндексации.
         */
        val contextInSearchText: Boolean,
        /** Превращать таблицы в строки «колонка: значение; колонка: значение», чтобы каждая строка была самостоятельным фрагментом. */
        val tablesAsRows: Boolean,
        /**
         * Страница, весь текст которой не длиннее этого значения, становится одним родителем (в промпт идёт вся страница, а не раздел).
         * Страницы факультета короткие (3–4 тыс. знаков), и общий вопрос отвечается ими полнее. 0 — отключено.
         */
        @field:Min(0) val wholePageMaxChars: Int,
        /** CSS-селекторы блока с основным содержимым страницы по порядку приоритета. */
        @field:NotEmpty val contentSelectors: List<String>,
        /** Теги, которые вырезаются из блока: скрипты, формы, навигация, шапка, подвал. */
        val removedTags: List<String>,
        val escapeAsterisks: Boolean,
        val escapeUnderscores: Boolean,
        /** Маркеры вложенных списков по уровням. */
        @field:NotBlank val bullets: String,
        /** Приводить относительные ссылки к абсолютным, чтобы ответ мог ссылаться на документ. */
        val absolutizeLinks: Boolean,
    )

    data class Embedding(
        /** Файл модели ONNX (BAAI/bge-m3). */
        val modelPath: Path,
        val tokenizerPath: Path,
        /** Размер вектора модели. У bge-m3 — 1024. */
        @field:Positive val dimension: Int,
        /** Длина входа в токенах. Что длиннее, обрезается. Дочерние фрагменты короче. */
        @field:Positive val maxTokens: Int,
        /** Сколько текстов считается за один проход модели. */
        @field:Positive val batchSize: Int,
        /** Потоки внутри одной операции модели. */
        @field:Positive val intraOpThreads: Int,
        /** Название выхода модели с вектором предложения. */
        @field:NotBlank val outputName: String,
    )

    enum class AnalyzerType {
        /** Как в Python-baseline: английские стоп-слова и стеммер, русские слова остаются как есть. */
        FASTEMBED_COMPATIBLE,

        /** Русский стеммер Snowball и русские стоп-слова. Эксперимент, не входит в паритет. */
        RUSSIAN,
    }

    data class Sparse(
        val analyzer: AnalyzerType,
        /** Параметр k BM25 (насыщение частоты терма). */
        @field:DecimalMin("0.1") val k: Double,
        /** Параметр b BM25 (влияние длины документа), от 0 до 1. */
        @field:DecimalMin("0.0") @field:DecimalMax("1.0") val b: Double,
        /** Средняя длина документа в термах (константа, как у FastEmbed). */
        @field:Positive val averageLength: Double,
        /** Термы длиннее этого пропускаются. */
        @field:Positive val maxTokenLength: Int,
        /** Включить модификатор IDF у sparse-вектора новых коллекций. В baseline был выключен. */
        val idfModifier: Boolean,
    )

    enum class FusionMode {
        /** Слияние результатов по рангу (RRF) без весов, как в baseline. */
        RRF,

        /** RRF с весами dense и sparse. Нужен Qdrant 1.17 и новее. Эксперимент. */
        WEIGHTED_RRF,

        /**
         * Два шага: поиски по смыслу сливаются между собой (RRF), затем общий список — с поиском по словам по весам dense и sparse.
         * Доля слов не зависит от числа поисков по смыслу. Эксперимент.
         */
        TWO_STAGE_RRF,
    }

    data class Search(
        /** Сколько кандидатов берёт каждый из двух поисков (по смыслу и по словам) до слияния. */
        @field:Positive val candidatesPerLeg: Int,
        /** Сколько кандидатов остаётся после слияния. */
        @field:Positive val resultLimit: Int,
        val fusion: FusionMode,
        /** Константа сглаживания RRF. Используется при WEIGHTED_RRF. */
        @field:Positive val rrfK: Int,
        /** Вес поиска по смыслу при WEIGHTED_RRF. */
        @field:DecimalMin("0.0") val denseWeight: Float,
        /** Вес поиска по словам при WEIGHTED_RRF. */
        @field:DecimalMin("0.0") val sparseWeight: Float,
        /** Ширина поиска в графе HNSW. Больше — точнее и медленнее. */
        @field:Positive val hnswEf: Int,
        /** Сколько запросов хранит кэш результатов поиска; 0 — кэш выключен. */
        @field:Min(0) val cacheEntries: Int = 0,
        /** Сколько живёт запись кэша поиска. Кэш сбрасывается и после каждой успешной индексации. */
        val cacheTtl: Duration = Duration.ofHours(1),
    )

    data class Reranker(
        val enabled: Boolean,
        /** Где считается переранжирование: `ONNX` — кросс-энкодер на процессоре сервера, `QWEN` — API Alibaba (`remote`). */
        val provider: RerankerProvider = RerankerProvider.ONNX,
        /** Внешний реранкер (провайдер `QWEN`). */
        @field:Valid val remote: RemoteReranker = RemoteReranker(),
        val modelPath: Path,
        val tokenizerPath: Path,
        @field:Positive val maxTokens: Int,
        @field:Positive val batchSize: Int,
        @field:Positive val intraOpThreads: Int,
        @field:NotBlank val outputName: String,
        /** Сколько лучших фрагментов остаётся после реранкера и уходит в контекст. */
        @field:Positive val topN: Int,
    )

    /** Где считается переранжирование. */
    enum class RerankerProvider {
        /** Кросс-энкодер DiTy в ONNX на процессоре сервера. */
        ONNX,

        /** API Alibaba Model Studio (`qwen3-rerank`). Запасного локального нет: недоступен — «сервис недоступен». */
        QWEN,
    }

    /** Внешний реранкер через HTTP. */
    data class RemoteReranker(
        /** Адрес метода переранжирования (родной формат DashScope). */
        @field:NotBlank val url: String = "https://dashscope-intl.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank",
        @field:NotBlank val model: String = "qwen3-rerank",
        /** Ключ API; берётся из окружения. */
        val apiKey: String = "",
        /** Таймаут одного вызова. */
        val timeout: Duration = Duration.ofSeconds(15),
        /** Повторов при сетевой ошибке, таймауте, 429 и 5xx. */
        @field:Min(0) val retries: Int = 1,
        /** Пауза перед повтором. */
        val retryBackoff: Duration = Duration.ofSeconds(1),
        /** Предел длины одного раздела в знаках: у провайдера до 4 000 токенов на документ. */
        @field:Positive val maxDocumentChars: Int = 8000,
    )

    data class Ranking(
        /**
         * Множители оценки реранкера по типу страницы (`LIST`, `HISTORY`, `NEWS`, `EVENT`…). Не указанный тип — 1. Основные разделы
         * не должны уступать перечням и хроникам: перечень заголовков новостей даёт совпадение слов, но не ответ.
         */
        val typeWeights: Map<PageType, Double> = emptyMap(),
        /** Во сколько раз повышается оценка страницы, год которой назван в вопросе («кто был деканом в 2010»). 1 — без повышения. */
        @field:DecimalMin("1.0") val yearBoost: Double,
        /** Подавать реранкеру название страницы и заголовок раздела вместе с текстом раздела. */
        val rerankWithContext: Boolean,
        /**
         * Множитель для страниц-«сирот»: найдены перебором номеров (`/node/N`), а не по ссылкам. На них не ведёт меню,
         * часть может быть устаревшей, поэтому они немного уступают связанным страницам. 1 — без понижения.
         */
        @field:DecimalMin("0.0") val orphanWeight: Double = 1.0,
        /** Учитывать ли время вопроса («сейчас», «в 2024», «история»): поправки порядка по режиму и третий поиск. */
        val temporalEnabled: Boolean = false,
        /** Множитель хроники года в вопросах «сейчас». */
        @field:DecimalMin("0.0") val currentHistoryWeight: Double = 1.0,
        /** За сколько дней вес новости и мероприятия в вопросах «сейчас» падает вдвое; 0 — возраст не учитывается. */
        @field:Min(0) val recencyHalfLifeDays: Int = 0,
        /** Ниже какого множителя возраст не опускает новость. */
        @field:DecimalMin("0.0") @field:DecimalMax("1.0") val recencyFloor: Double = 1.0,
        /** Типы страниц, без которых идёт третий поиск по смыслу в вопросах «сейчас»; пусто — третьего поиска нет. */
        val currentExcludedTypes: Set<PageType> = emptySet(),
    )

    data class Qdrant(
        @field:NotBlank val host: String,
        /** Порт gRPC (не REST). У Qdrant по умолчанию 6334. */
        @field:Positive val grpcPort: Int,
        val useTls: Boolean,
        val apiKey: String?,
        /** Имя, по которому ищет бот. За ним стоит физическая коллекция; при полной пересборке указатель переключается. */
        @field:NotBlank val collectionAlias: String,
        @field:NotBlank val denseVectorName: String,
        @field:NotBlank val sparseVectorName: String,
        /** Сколько точек отправляется в Qdrant одним запросом при записи. */
        @field:Positive val upsertBatchSize: Int,
        val requestTimeout: Duration,
        /** Число связей на узел графа HNSW. Больше — точнее и больше памяти. */
        @field:Positive val hnswM: Int,
        /** Ширина поиска при построении графа HNSW. */
        @field:Positive val hnswEfConstruct: Int,
        /** Сколько прежних коллекций хранить после переключения, чтобы можно было откатиться. */
        @field:Min(0) val keepOldCollections: Int,
    ) {
        /** Ключ Qdrant в журнал и сообщения об ошибках не попадает. */
        override fun toString() = "Qdrant(host=$host, grpcPort=$grpcPort, collectionAlias=$collectionAlias, apiKey=***)"
    }

    data class Crawler(
        /** Адрес, с которого начинается обход. Сайт определяется по домену этого адреса. */
        @field:NotBlank val startUrl: String,
        /** Максимальная глубина переходов по ссылкам. */
        @field:Min(0) val maxDepth: Int,
        /** Пауза между запросами к сайту. Вежливый обход: не чаще одного запроса в секунду. */
        val delayBetweenRequests: Duration,
        /** Представление краулера. Только ASCII: заголовки HTTP не допускают другие символы. */
        @field:Pattern(regexp = "\\p{ASCII}+", message = "User-Agent должен состоять из символов ASCII") val userAgent: String,
        val requestTimeout: Duration,
        /** Сколько раз повторять запрос при временном сбое. */
        @field:Min(0) val maxRetries: Int,
        val retryBackoff: Duration,
        /** Расширения файлов, которые не скачиваются как страницы. */
        val excludedExtensions: List<String>,
        /** Части пути, по которым ссылки пропускаются. */
        val excludedPathParts: List<String>,
        /** Читать `robots.txt` и не заходить в запрещённые разделы. */
        val respectRobotsTxt: Boolean,
        /**
         * Имя параметра запроса, которым сайт листает списки (у сайта факультета `page`: `/announcement?page=3`). Такие адреса
         * обходятся ради ссылок на новости, но сами как документы не сохраняются. Пустая строка — параметры запроса отбрасываются.
         */
        val paginationParameter: String,
        /**
         * Склеивать страницы, доступные по нескольким адресам, по каноническому адресу страницы (`<link rel="canonical">`):
         * в базу идёт одна копия, а адресом источника становится канонический. Без этого `/enrollee` и `/Admissions-campaign`
         * (одна и та же страница) попадали в выдачу двумя копиями.
         */
        val useCanonicalUrl: Boolean,
        /** Дополнительные доверенные сертификаты (PEM), `classpath:` или `file:`. Нужны, если сайт отдаёт неполную цепочку сертификатов. */
        val extraCertificates: List<Resource>,
        /** Перебор номеров страниц после обхода по ссылкам: находит страницы, на которые не ведёт ни одна ссылка. */
        val nodeScan: NodeScan = NodeScan(),
    )

    /**
     * Перебор страниц по номеру (`/node/1`, `/node/2`, …). У Drupal каждая страница открывается по номеру, адрес-псевдоним получается
     * перенаправлением. Так находятся страницы-«сироты»: на сайте факультета правила приёма в магистратуру 2026 года лежат на страницах,
     * на которые не ссылается ни меню, ни раздел «Магистранту». Номера уже обойдённых страниц берутся из `<link rel="shortlink">`
     * и повторно не скачиваются.
     */
    data class NodeScan(
        /** Включить перебор. */
        val enabled: Boolean = false,
        /** Путь перед номером страницы. */
        @field:NotBlank val pathPrefix: String = "/node/",
        /** Первый номер. */
        @field:Positive val firstId: Int = 1,
        /** Перебор останавливается после стольких подряд несуществующих номеров (404, 403 у неопубликованных). */
        @field:Positive val maxConsecutiveMissing: Int = 100,
        /** Предохранитель: номер, дальше которого перебор не идёт. */
        @field:Positive val maxId: Int = 20000,
    )

    data class Indexing(
        /** Расписание ночной индексации (Spring cron: секунда минута час день месяц день_недели). */
        @field:NotBlank val cron: String,
        /** Запустить индексацию при старте, если база знаний пуста. Нужно при первом запуске и после очистки хранилища. */
        val indexOnEmptyStart: Boolean,
        /** Сколько страниц обрабатывается параллельно. Эмбеддинги на процессоре, поэтому немного. */
        @field:Positive val parallelPages: Int,
        /** Если ошибок больше этой доли страниц, обновление не применяется и остаётся прежняя версия. */
        @field:DecimalMin("0.0") @field:DecimalMax("1.0") val maxFailedShare: Double,
        /** Если страниц найдено меньше этой доли от прошлого раза, обновление не применяется (сайт мог упасть). */
        @field:DecimalMin("0.0") @field:DecimalMax("1.0") val minPagesShareOfPrevious: Double,
        /**
         * Версия схемы индекса: входит в хеш страницы. Изменили то, что не видно в тексте страницы (модель эмбеддингов, контекст
         * фрагмента, набор полей), — поменяйте строку, и все страницы пересчитаются при ближайшей индексации.
         */
        val schemaVersion: String,
    )
}
