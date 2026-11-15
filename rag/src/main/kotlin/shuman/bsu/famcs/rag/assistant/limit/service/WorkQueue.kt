package shuman.bsu.famcs.rag.assistant.limit.service

import shuman.bsu.famcs.rag.assistant.limit.exception.OverloadedException

/** Ограниченная очередь работы: место либо выдаётся, либо вопрос получает [OverloadedException]. */
interface WorkQueue {
    /**
     * Ждёт свободное место в очереди ограниченное время, выполняет [block] и освобождает место.
     *
     * @param onWait вызывается один раз, если свободного места нет и вопрос встал в очередь; аргумент — сколько вопросов ждут вместе с ним.
     * @param block работа над вопросом.
     * @return результат [block].
     * @throws shuman.bsu.famcs.rag.assistant.limit.exception.OverloadedException если очередь полна или место не освободилось вовремя.
     */
    suspend fun <T> withSlot(
        onWait: suspend (waiting: Int) -> Unit = {},
        block: suspend () -> T,
    ): T
}
