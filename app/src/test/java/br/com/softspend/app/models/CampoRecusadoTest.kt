package br.com.softspend.app.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CampoRecusadoTest {
    @Test fun umCampo() = assertEquals(
        "O servidor não aceitou o valor. Edite ou apague este item.",
        CampoRecusado.mensagem(listOf("valor")),
    )

    @Test fun variosCamposSemRepetir() = assertEquals(
        "O servidor não aceitou a data, o valor e a categoria. Edite ou apague este item.",
        CampoRecusado.mensagem(listOf("data", "valor", "valor_total", "categoria")),
    )

    @Test fun campoDesconhecido() = assertEquals(
        "O servidor não aceitou um dos dados. Edite ou apague este item.",
        CampoRecusado.mensagem(listOf("xyz")),
    )

    @Test fun semCamposDevolveNull() {
        assertNull(CampoRecusado.mensagem(null))
        assertNull(CampoRecusado.mensagem(emptyList()))
    }

    @Test fun mensagemConta() {
        assertEquals("Confira os dados digitados.", CampoRecusado.mensagemConta(null))
        assertEquals("Confira os dados digitados.", CampoRecusado.mensagemConta(listOf("xyz")))
        assertEquals("Confira o e-mail digitado.", CampoRecusado.mensagemConta(listOf("email", "username")))
        assertEquals(
            "O nome pode ter até 100 caracteres. Confira o e-mail digitado.",
            CampoRecusado.mensagemConta(listOf("nome", "xyz", "email")),
        )
    }
}
