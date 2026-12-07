package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.network.CofreEmMemoria
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `ApagarDadosLocaisTests.swift` do iOS, na versão sem banco (a fase 3
 * acrescenta as tabelas por `userId`): hoje o ponto único limpa as
 * SharedPreferences do app e todos os segredos do cofre.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ApagarDadosLocaisTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()

    @Test fun apagaAsPreferenciasEOsSegredosDoCofre() {
        val cofre = CofreEmMemoria()
        cofre.gravar("refresh_token", "r".encodeToByteArray())
        cofre.gravar("access_token", "a".encodeToByteArray())
        contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
            .edit().putString(GuardaUsuarioSalvo.CHAVE, """{"id":"u1"}""").commit()
        // Uma preferência qualquer, de outra tela: sai junto.
        contexto.getSharedPreferences("avisos", Context.MODE_PRIVATE)
            .edit().putBoolean("ativos", true).commit()

        ApagarDadosLocais.apagar("u1", contexto, cofre)

        assertNull(
            contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
                .getString(GuardaUsuarioSalvo.CHAVE, null),
        )
        assertEquals(
            emptyMap<String, Any>(),
            contexto.getSharedPreferences("avisos", Context.MODE_PRIVATE).all,
        )
        assertEquals(emptyList<String>(), cofre.nomes())
    }
}
