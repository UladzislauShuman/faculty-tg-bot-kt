package shuman.bsu.famcs.studio.web.dto

import shuman.bsu.famcs.studio.configuration.properties.StudioProperties

/**
 * Что нужно конструктору прогонов при открытии: значения по умолчанию, модели для выбора, цены, идущий прогон.
 *
 * @property defaults значения по умолчанию.
 * @property prices цены моделей за миллион токенов.
 * @property running прогон, который идёт сейчас.
 */
data class StudioDefaults(
    val defaults: StudioProperties.Defaults,
    val prices: Map<String, StudioProperties.Price>,
    val running: String?,
)
