package br.com.softspend.app.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** `Models/APIErrorResponse.swift`: o corpo de erro da API. */
@Serializable
data class APIErrorResponse(
    val error: String? = null,
    @SerialName("request_id") val requestId: String? = null,
    /** Campos que o 422 de validação recusou (o `loc` de cada erro, sem
     *  repetição — `Python/middlewares.py`). Servidor antigo e os outros
     *  erros não trazem a chave. */
    val campos: List<String>? = null,
)
