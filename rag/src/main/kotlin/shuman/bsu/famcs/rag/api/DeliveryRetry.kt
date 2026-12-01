package shuman.bsu.famcs.rag.api

import java.time.Duration

/** Доставка временно ограничена платформой. Срок сохраняется вместе с заданием. */
class DeliveryRetry(val after: Duration) : RuntimeException()
