package br.com.softspend.app.network

import br.com.softspend.app.BuildConfig

/** `APIConfig.swift` do iOS: endereço da API. Hoje debug e release usam a
 *  produção (`https://softspend.com.br`, `APIEnvironment.production`). */
object APIConfig {
    val baseUrl: String = BuildConfig.BASE_URL
}
