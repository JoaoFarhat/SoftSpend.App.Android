package br.com.softspend.app.models

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class OrdemDosAtalhosTest {
    private data class Candidato(
        val nome: String,
        val papel: String,
        val criadoEm: Instant,
        val inicio: LocalDate,
    )

    private val ordem = ordemDosAtalhos<Candidato>(
        papel = { it.papel },
        criadoEm = { it.criadoEm },
        inicio = { it.inicio },
    )

    private fun candidato(
        nome: String,
        papel: String = PapelNaViagem.DONO,
        criadoEm: Instant = Instant.parse("2026-11-01T12:00:00Z"),
        inicio: LocalDate = LocalDate.of(2026, 11, 10),
    ) = Candidato(nome, papel, criadoEm, inicio)

    @Test fun aSuaVenceADeConvidadoNasDuasOrdensDaLista() {
        val convidado = candidato("grupo", papel = PapelNaViagem.CONVIDADO)
        val sua = candidato("minha", inicio = LocalDate.of(2026, 11, 12))

        assertEquals(sua, listOf(convidado, sua).minWithOrNull(ordem))
        assertEquals(sua, listOf(sua, convidado).minWithOrNull(ordem))
    }

    @Test fun duasDoMesmoTipoEscolhemAQueComecouAntes() {
        val primeira = candidato("primeira")
        val depois = candidato("depois", inicio = LocalDate.of(2026, 11, 12))

        assertEquals(primeira, listOf(depois, primeira).minWithOrNull(ordem))
    }

    @Test fun mesmoInicioEscolheACriadaAntes() {
        val criadaAntes = candidato("criada antes")
        val criadaDepois = candidato(
            "criada depois",
            criadoEm = Instant.parse("2026-11-01T13:00:00Z"),
        )

        assertEquals(criadaAntes, listOf(criadaDepois, criadaAntes).minWithOrNull(ordem))
    }

    @Test fun listaInvertidaDaOMesmoEscolhido() {
        val vencedora = candidato("vencedora")
        val depois = candidato("depois", inicio = LocalDate.of(2026, 11, 12))
        val convidado = candidato("grupo", papel = PapelNaViagem.CONVIDADO)
        val lista = listOf(depois, vencedora, convidado)

        assertEquals(vencedora, lista.minWithOrNull(ordem))
        assertEquals(lista.minWithOrNull(ordem), lista.reversed().minWithOrNull(ordem))
    }

    @Test fun semVencedorOComparadorDevolveZero() {
        val a = candidato("a")
        val b = candidato("b")

        assertEquals(0, ordem.compare(a, b))
        assertEquals(0, ordem.compare(b, a))
    }
}
