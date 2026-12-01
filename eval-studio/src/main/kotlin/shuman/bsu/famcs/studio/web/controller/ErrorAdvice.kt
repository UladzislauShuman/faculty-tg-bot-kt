package shuman.bsu.famcs.studio.web.controller

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/** Неверный запрос (пустая метка, недопустимый идентификатор) — ответ 400 с причиной, а не 500. */
@RestControllerAdvice
class ErrorAdvice {
    /** Ошибка проверки входа. */
    @ExceptionHandler(IllegalArgumentException::class)
    fun badRequest(e: IllegalArgumentException): ResponseEntity<Map<String, String?>> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(mapOf("error" to e.message))
}
