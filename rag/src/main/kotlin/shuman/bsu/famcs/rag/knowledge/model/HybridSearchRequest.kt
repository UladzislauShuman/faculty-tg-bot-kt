package shuman.bsu.famcs.rag.knowledge.model

/**
 * Запрос гибридного поиска: вектор по смыслу и вектор по ключевым словам.
 *
 * @property excludedTypes если не пусто, к двум поискам добавляется третий — по смыслу среди страниц других типов. Так в вопросах
 * «сейчас» основная страница попадает в кандидаты, даже если хроники и перечни заняли все места в обычных поисках.
 * @property expandedDense вектор запроса с раскрытыми сокращениями («ФПМИ (факультет прикладной математики и информатики)»):
 * если есть, идёт ещё одним поиском по смыслу, а исходный остаётся (раскрытие дополняет запрос, а не заменяет).
 */
class HybridSearchRequest(
    val dense: FloatArray,
    val sparse: SparseVector,
    val excludedTypes: Set<PageType> = emptySet(),
    val expandedDense: FloatArray? = null,
)
