package br.com.softspend.app.services

import br.com.softspend.app.network.jsonDaAPI
import java.math.BigDecimal
import java.util.UUID
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Montagem do acerto da viagem a partir do JSON de participantes/divisão do
 * servidor (`DivisaoDoGastoTests.swift` do iOS): ordem do grupo nos centavos,
 * saldos que somam zero, pendências fora do acerto e texto do compartilhar.
 *
 * Dinheiro se compara por `compareTo` ([assertValor]), nunca por `equals`: no
 * iOS `10` e `10.00` são o mesmo `Decimal`; no [BigDecimal] o `equals` olha a
 * escala.
 */
class DivisaoDoGastoTest {

    // MARK: apoio

    private fun dec(texto: String) = BigDecimal(texto)

    private fun grupo() = listOf(
        Participante(id = "ana", nome = "Ana"),
        Participante(id = "beto", nome = "Beto"),
    )

    private fun gasto(
        valor: String,
        divisao: DivisaoDoGasto?,
        titulo: String = "Jantar",
        id: UUID = UUID.randomUUID(),
    ) = AcertoDaViagem.Gasto(id = id, titulo = titulo, valor = dec(valor), divisao = divisao)

    private fun soma(partes: Collection<BigDecimal>): BigDecimal =
        partes.fold(BigDecimal.ZERO) { acc, parte -> acc.add(parte) }

    private fun assertValor(esperado: String, atual: BigDecimal?) {
        assertNotNull("esperava $esperado, veio null", atual)
        assertEquals("esperava $esperado, veio $atual", 0, dec(esperado).compareTo(atual))
    }

    private data class SaldoEsperado(val id: String, val nome: String, val saldo: String)

    private fun s(id: String, nome: String, saldo: String) = SaldoEsperado(id, nome, saldo)

    private fun assertSaldos(esperado: List<SaldoEsperado>, atual: List<AcertoDaViagem.Saldo>) {
        assertEquals("saldos diferentes: $atual", esperado.size, atual.size)
        for ((e, a) in esperado.zip(atual)) {
            assertEquals(e.id, a.id)
            assertEquals(e.nome, a.nome)
            assertValor(e.saldo, a.saldo)
        }
    }

    private data class TransEsperada(val de: String, val para: String, val valor: String)

    private fun t(de: String, para: String, valor: String) = TransEsperada(de, para, valor)

    private fun assertTransferencias(
        esperado: List<TransEsperada>,
        atual: List<AcertoViagem.Transferencia>,
    ) {
        assertEquals("transferências diferentes: $atual", esperado.size, atual.size)
        for ((e, a) in esperado.zip(atual)) {
            assertEquals(e.de, a.de)
            assertEquals(e.para, a.para)
            assertValor(e.valor, a.valor)
        }
    }

    private fun divisaoValidaDoPasseio() = DivisaoDoGasto(
        pagoPor = "ana", modo = DivisaoDoGasto.Modo.IGUAL,
        entre = listOf("ana", "beto"), partes = null,
    )

    // MARK: montar

    /** 100 ÷ 3 não fecha em centavos. Mesmo com `entre` fora de ordem no JSON,
     *  o centavo a mais é de "eu", o primeiro **na ordem do grupo**: 33,34 /
     *  33,33 / 33,33 para Você, Ana e Beto. */
    @Test fun cemReaisEntreTresSegueAOrdemDoGrupo() {
        val divisao = DivisaoDoGasto(
            pagoPor = "beto", modo = DivisaoDoGasto.Modo.IGUAL,
            entre = listOf("beto", "ana", "eu"), partes = null,
        )
        val jantar = gasto("100.00", divisao = divisao)

        val resultado = AcertoDaViagem.montar(participantes = grupo(), gastos = listOf(jantar))

        assertValor("33.34", resultado.suaPartePorGasto[jantar.id])
        assertSaldos(
            listOf(
                s("eu", "Você", "-33.34"),
                s("ana", "Ana", "-33.33"),
                s("beto", "Beto", "66.67"),
            ),
            resultado.saldos,
        )
    }

    /** Tudo que entra por `pagoPor` sai pelas partes; por isso a soma dos
     *  saldos do grupo zera, mesmo misturando divisão igual, por valores e
     *  gasto sem divisão. */
    @Test fun saldosDoGrupoSomamZero() {
        val gastos = listOf(
            gasto("20.00", divisao = null, titulo = "Café"),
            gasto("100.00", divisao = DivisaoDoGasto(
                pagoPor = "ana", modo = DivisaoDoGasto.Modo.IGUAL,
                entre = listOf("eu", "ana", "beto"), partes = null,
            ), titulo = "Jantar"),
            gasto("30.00", divisao = DivisaoDoGasto(
                pagoPor = "beto", modo = DivisaoDoGasto.Modo.VALORES,
                entre = listOf("eu", "ana"),
                partes = mapOf("eu" to dec("10.00"), "ana" to dec("20.00")),
            ), titulo = "Táxi"),
        )

        val resultado = AcertoDaViagem.montar(participantes = grupo(), gastos = gastos)

        assertValor("0", soma(resultado.saldos.map { it.saldo }))
    }

    /** Sem o campo `divisao` o gasto não é repartido com o grupo: a parte de
     *  "eu" é o valor inteiro e ninguém mais entra na conta. */
    @Test fun gastoSemDivisaoContaSoParaEu() {
        val almoco = gasto("42.50", divisao = null, titulo = "Almoço")

        val resultado = AcertoDaViagem.montar(participantes = grupo(), gastos = listOf(almoco))

        assertValor("42.50", resultado.suaPartePorGasto[almoco.id])
        assertTrue(resultado.saldos.all { it.saldo.compareTo(BigDecimal.ZERO) == 0 })
        assertTrue(resultado.transferencias.isEmpty())
        assertTrue(resultado.aRefazer.isEmpty())
    }

    /** No modo "valores", 30 + 30 não é 100: o gasto vira pendência e fica
     *  fora do acerto. O gasto válido continua fechando normalmente. */
    @Test fun valoresQueNaoSomamViramPendenciaENaoEntramNoAcerto() {
        val valido = gasto("80.00", divisao = divisaoValidaDoPasseio(), titulo = "Passeio")
        val invalido = gasto("100.00", divisao = DivisaoDoGasto(
            pagoPor = "eu", modo = DivisaoDoGasto.Modo.VALORES,
            entre = listOf("eu", "ana"),
            partes = mapOf("eu" to dec("30.00"), "ana" to dec("30.00")),
        ), titulo = "Mercado")

        val resultado = AcertoDaViagem.montar(participantes = grupo(), gastos = listOf(valido, invalido))

        assertEquals(listOf(invalido), resultado.aRefazer)
        assertNull(resultado.suaPartePorGasto[invalido.id])
        assertSaldos(
            listOf(
                s("eu", "Você", "0"),
                s("ana", "Ana", "40"),
                s("beto", "Beto", "-40"),
            ),
            resultado.saldos,
        )
        assertTransferencias(listOf(t("beto", "ana", "40")), resultado.transferencias)
    }

    /** 10,005 tem sub-centavo: `dividirIgual` arredonda antes de dividir e a
     *  soma das partes deixa de ser o valor do gasto. Ele vira pendência sem
     *  zerar o acerto do gasto válido. */
    @Test fun subCentavoNoModoIgualViraPendenciaSemZerarOutros() {
        val valido = gasto("80.00", divisao = divisaoValidaDoPasseio(), titulo = "Passeio")
        val subCentavo = gasto("10.005", divisao = DivisaoDoGasto(
            pagoPor = "eu", modo = DivisaoDoGasto.Modo.IGUAL,
            entre = listOf("eu", "ana"), partes = null,
        ), titulo = "Medição errada")

        val resultado = AcertoDaViagem.montar(participantes = grupo(), gastos = listOf(valido, subCentavo))

        assertEquals(listOf(subCentavo), resultado.aRefazer)
        assertSaldos(
            listOf(
                s("eu", "Você", "0"),
                s("ana", "Ana", "40"),
                s("beto", "Beto", "-40"),
            ),
            resultado.saldos,
        )
        assertTransferencias(listOf(t("beto", "ana", "40")), resultado.transferencias)
    }

    /** Em "valores", as chaves de `partes` precisam ser exatamente os ids de
     *  `entre`; sobrando ou faltando alguém, o gasto é pendência. */
    @Test fun partesDiferentesDeEntreViramPendencia() {
        val furado = gasto("30.00", divisao = DivisaoDoGasto(
            pagoPor = "ana", modo = DivisaoDoGasto.Modo.VALORES,
            entre = listOf("eu", "ana"),
            partes = mapOf("eu" to dec("15.00"), "beto" to dec("15.00")),
        ), titulo = "Táxi")

        val resultado = AcertoDaViagem.montar(participantes = grupo(), gastos = listOf(furado))

        assertEquals(listOf(furado), resultado.aRefazer)
        assertTrue(resultado.saldos.all { it.saldo.compareTo(BigDecimal.ZERO) == 0 })
        assertTrue(resultado.transferencias.isEmpty())
    }

    /** Tanto quem pagou quanto qualquer id de `entre` precisam ser do grupo;
     *  uma pessoa de fora tira só aquele gasto do acerto. */
    @Test fun pessoaForaDoGrupoViraPendenciaSemDerrubarOutros() {
        val valido = gasto("80.00", divisao = divisaoValidaDoPasseio(), titulo = "Passeio")
        val paganteDeFora = gasto("20.00", divisao = DivisaoDoGasto(
            pagoPor = "carlos", modo = DivisaoDoGasto.Modo.IGUAL,
            entre = listOf("eu", "ana"), partes = null,
        ), titulo = "Pagante de fora")
        val participanteDeFora = gasto("30.00", divisao = DivisaoDoGasto(
            pagoPor = "ana", modo = DivisaoDoGasto.Modo.IGUAL,
            entre = listOf("eu", "carlos"), partes = null,
        ), titulo = "Participante de fora")

        val resultado = AcertoDaViagem.montar(
            participantes = grupo(),
            gastos = listOf(valido, paganteDeFora, participanteDeFora),
        )

        assertEquals(listOf(paganteDeFora.id, participanteDeFora.id), resultado.aRefazer.map { it.id })
        assertTransferencias(listOf(t("beto", "ana", "40")), resultado.transferencias)
    }

    /** `entre` vazio não tem como repartir o gasto: pendência, não divisão
     *  inteira para quem pagou. */
    @Test fun entreVazioViraPendencia() {
        val furado = gasto("30.00", divisao = DivisaoDoGasto(
            pagoPor = "ana", modo = DivisaoDoGasto.Modo.IGUAL,
            entre = emptyList(), partes = null,
        ), titulo = "Táxi")

        val resultado = AcertoDaViagem.montar(participantes = grupo(), gastos = listOf(furado))

        assertEquals(listOf(furado), resultado.aRefazer)
        assertTrue(resultado.transferencias.isEmpty())
    }

    /** `partes` no modo "igual" — ou faltando no modo "valores" — é divisão
     *  mal formada e vira pendência. */
    @Test fun partesNoModoErradoViramPendencia() {
        val igualComPartes = gasto("80.00", divisao = DivisaoDoGasto(
            pagoPor = "ana", modo = DivisaoDoGasto.Modo.IGUAL,
            entre = listOf("ana", "beto"),
            partes = mapOf("ana" to dec("40.00"), "beto" to dec("40.00")),
        ), titulo = "Igual com partes")
        val valoresSemPartes = gasto("30.00", divisao = DivisaoDoGasto(
            pagoPor = "ana", modo = DivisaoDoGasto.Modo.VALORES,
            entre = listOf("eu", "ana"), partes = null,
        ), titulo = "Valores sem partes")

        val resultado = AcertoDaViagem.montar(
            participantes = grupo(),
            gastos = listOf(igualComPartes, valoresSemPartes),
        )

        assertEquals(listOf(igualComPartes.id, valoresSemPartes.id), resultado.aRefazer.map { it.id })
        assertTrue(resultado.transferencias.isEmpty())
    }

    /** Parte negativa fecha a soma no papel (40 − 10 = 30), mas não é uma
     *  divisão válida: ninguém consome valor negativo. */
    @Test fun parteNegativaViraPendencia() {
        val furado = gasto("30.00", divisao = DivisaoDoGasto(
            pagoPor = "ana", modo = DivisaoDoGasto.Modo.VALORES,
            entre = listOf("eu", "ana"),
            partes = mapOf("eu" to dec("40.00"), "ana" to dec("-10.00")),
        ), titulo = "Táxi")

        val resultado = AcertoDaViagem.montar(participantes = grupo(), gastos = listOf(furado))

        assertEquals(listOf(furado), resultado.aRefazer)
        assertTrue(resultado.transferencias.isEmpty())
    }

    /** O texto do "Compartilhar" usa nomes (não ids), valores em pt-BR e uma
     *  transferência por linha, como combinado na tela de acerto. */
    @Test fun textoDoCompartilhar() {
        val passeio = gasto("80.00", divisao = divisaoValidaDoPasseio(), titulo = "Passeio")

        val resultado = AcertoDaViagem.montar(participantes = grupo(), gastos = listOf(passeio))

        assertEquals(
            "Acerto da viagem Praia\nBeto paga R$ 40,00 a Ana",
            resultado.textoCompartilhar(titulo = "Praia"),
        )
    }

    // MARK: JSON do servidor

    /** `participantes` é a lista ordenada de `{id, nome}`: ida e volta sem
     *  trocar chaves, nem perder a ordem. */
    @Test fun participantesFazemIdaEVoltaComOJsonDoServidor() {
        val json = """
        [
          {"id": "ana", "nome": "Ana"},
          {"id": "beto", "nome": "Beto"}
        ]
        """.trimIndent()
        val listaSerializer = ListSerializer(Participante.serializer())

        val participantes = jsonDaAPI.decodeFromString(listaSerializer, json)
        val codificado = jsonDaAPI.encodeToString(listaSerializer, participantes)

        assertEquals(grupo(), participantes)
        assertEquals(jsonDaAPI.parseToJsonElement(json), jsonDaAPI.parseToJsonElement(codificado))
    }

    /** No modo "valores" as partes são números JSON e o JSON volta no mesmo
     *  formato do servidor (`pago_por` em snake_case). */
    @Test fun divisaoPorValoresFazIdaEVoltaComOJsonDoServidor() {
        val json = """
        {
          "pago_por": "ana",
          "modo": "valores",
          "entre": ["eu", "ana", "beto"],
          "partes": {"eu": 10.0, "ana": 10.0, "beto": 10.0}
        }
        """.trimIndent()

        val divisao = jsonDaAPI.decodeFromString(DivisaoDoGasto.serializer(), json)
        val codificado = jsonDaAPI.encodeToString(DivisaoDoGasto.serializer(), divisao)
        val objeto = jsonDaAPI.parseToJsonElement(codificado).jsonObject
        val partes = objeto.getValue("partes").jsonObject

        assertEquals("ana", divisao.pagoPor)
        assertEquals(DivisaoDoGasto.Modo.VALORES, divisao.modo)
        assertValor("10.00", divisao.partes?.get("eu"))
        assertEquals(setOf("pago_por", "modo", "entre", "partes"), objeto.keys)
        assertEquals(jsonDaAPI.parseToJsonElement(json), jsonDaAPI.parseToJsonElement(codificado))
        assertFalse(partes.getValue("eu").jsonPrimitive.isString)
        assertFalse(partes.getValue("ana").jsonPrimitive.isString)
        assertFalse(partes.getValue("beto").jsonPrimitive.isString)
    }

    /** O servidor pode serializar decimal como texto. Os valores de `partes`
     *  são lidos como número ou texto, sem derrubar o gasto inteiro. */
    @Test fun partesEmTextoNoJsonSaoLidas() {
        val json = """
        {
          "pago_por": "ana",
          "modo": "valores",
          "entre": ["eu", "ana"],
          "partes": {"eu": "10.00", "ana": "20.00"}
        }
        """.trimIndent()

        val divisao = jsonDaAPI.decodeFromString(DivisaoDoGasto.serializer(), json)

        assertEquals(setOf("eu", "ana"), divisao.partes?.keys)
        assertValor("10.00", divisao.partes?.get("eu"))
        assertValor("20.00", divisao.partes?.get("ana"))
    }

    /** No modo "igual" o servidor não aceita nem devolve `partes`; o JSON de
     *  ida e volta segue sem a chave. */
    @Test fun divisaoIgualFazIdaEVoltaSemPartes() {
        val json = """
        {
          "pago_por": "eu",
          "modo": "igual",
          "entre": ["eu", "ana", "beto"]
        }
        """.trimIndent()

        val divisao = jsonDaAPI.decodeFromString(DivisaoDoGasto.serializer(), json)
        val codificado = jsonDaAPI.encodeToString(DivisaoDoGasto.serializer(), divisao)
        val objeto = jsonDaAPI.parseToJsonElement(codificado).jsonObject

        assertEquals("eu", divisao.pagoPor)
        assertEquals(DivisaoDoGasto.Modo.IGUAL, divisao.modo)
        assertEquals(listOf("eu", "ana", "beto"), divisao.entre)
        assertNull(divisao.partes)
        assertEquals(setOf("pago_por", "modo", "entre"), objeto.keys)
        assertFalse(objeto.containsKey("partes"))
        assertEquals(jsonDaAPI.parseToJsonElement(json), jsonDaAPI.parseToJsonElement(codificado))
    }

    /** Mesmo um objeto montado à mão com `partes` não manda a chave no modo
     *  "igual": a conta é refeita na leitura, na ordem do grupo. */
    @Test fun partesMontadasNoModoIgualNaoVaoAoJson() {
        val divisao = DivisaoDoGasto(
            pagoPor = "eu", modo = DivisaoDoGasto.Modo.IGUAL,
            entre = listOf("eu", "ana"),
            partes = mapOf("eu" to dec("20.00"), "ana" to dec("20.00")),
        )

        val codificado = jsonDaAPI.encodeToString(DivisaoDoGasto.serializer(), divisao)
        val objeto = jsonDaAPI.parseToJsonElement(codificado).jsonObject

        assertEquals(setOf("pago_por", "modo", "entre"), objeto.keys)
    }
}
