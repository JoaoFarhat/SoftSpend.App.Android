package br.com.softspend.app.componentes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinksLegaisTest {
    @Test fun enderecosSaoExatamenteOsDoIphone() {
        assertEquals("https://softspend.com.br/termos", LinksLegais.termos)
        assertEquals("https://softspend.com.br/privacidade", LinksLegais.privacidade)
        assertEquals("https://softspend.com.br/suporte", LinksLegais.suporte)
    }

    @Test fun enderecosUsamHttps() {
        listOf(LinksLegais.termos, LinksLegais.privacidade, LinksLegais.suporte).forEach { endereco ->
            assertTrue(endereco.startsWith("https://"))
        }
    }
}
