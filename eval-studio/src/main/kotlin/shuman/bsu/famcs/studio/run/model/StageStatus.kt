package shuman.bsu.famcs.studio.run.model

/** Состояние этапа прогона. */
enum class StageStatus {
    /** Ещё не начат. */
    PENDING,

    /** Идёт сейчас. */
    RUNNING,

    /** Завершён успешно. */
    DONE,

    /** Завершён ошибкой. */
    FAILED,

    /** Не выполнялся: прогон остановлен или этап выключен в настройках. */
    SKIPPED,
}
