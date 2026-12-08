package br.com.softspend.app.services

import br.com.softspend.app.models.Dia
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.comecouAntes
import br.com.softspend.app.models.intervaloViagem
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.UUID

// `viagemEDia` e `lancar` do `Services/RegistroApplePay.swift` do iOS
// (§10.2/§10.3 de docs/comprovante-android.md): a viagem do dia da compra e a
// gravação do gasto a partir da fila "sem viagem".

/** Erros do "Lançar" da fila "sem viagem" (o `ErroRegistro` do iOS). */
sealed class ErroCompraSemViagem(mensagem: String) : Exception(mensagem) {

    /**
     * O banco abriu só em memória por falta de espaço
     * ([BancoLocal.Abertura.semEspacoNoDisco]): gravar agora perderia o gasto
     * ao fechar o app, e a compra sairia da fila para sempre. A recusa vem
     * **antes** de gravar e sem tirar da fila — com internet ou sem, como no
     * iOS. Liberado o espaço, a compra ainda está lá para lançar.
     */
    class SemEspaco : ErroCompraSemViagem("Sem espaço no celular; libere espaço e lance de novo.")

    /**
     * O gasto foi gravado, mas a fila não conseguiu tirar a compra (falha de
     * leitura/gravação no JSON). A compra fica na lista para a pessoa
     * descartar — e marcada em [ViagemDoDia.lancados] para um segundo "Lançar
     * em …" dela não criar outro gasto.
     */
    class CompraPresaNaFila : ErroCompraSemViagem(
        "O gasto foi lançado, mas a compra continua na lista; descarte-a.",
    )
}

object ViagemDoDia {

    /**
     * Ids das compras que já viraram gasto nesta sessão. Normalmente o item
     * sai da fila e o `contem` resolve; quando a remoção **falha** (fila que
     * não grava) o item continua nela — este conjunto é o que impede um
     * segundo "Lançar em …" da mesma compra de criar outro gasto.
     */
    private val lancados = Collections.synchronizedSet(mutableSetOf<UUID>())

    /** Destino do "Lançar": a viagem do dia da compra e o dia vivo dela. */
    data class Destino(val viagem: Viagem, val dia: Dia)

    /**
     * A viagem cujo intervalo (o mesmo `intervaloViagem` da fase 4) **contém**
     * [data] e o dia vivo daquela data; em sobreposição, a que começou
     * primeiro (`comecouAntes` — primeiro dia mais antigo, empate na
     * `criadoEm`). `null` quando não há onde lançar: a folha "sem viagem"
     * mostra só "Descartar" nesse caso.
     *
     * As [viagens] vêm do **banco**, já vivas e já do usuário logado
     * ([Repositorio.observarViagens] filtra `userId` e `deletadoEm`), e não
     * do estado da tela: a lista da tela pode ainda não ter carregado e a
     * folha diria "Crie a viagem desta data" por engano.
     */
    fun viagemEDia(data: LocalDate, viagens: List<Viagem>, fuso: ZoneId = ZoneId.systemDefault()): Destino? {
        val contendo = viagens.mapNotNull { viagem ->
            val intervalo = intervaloViagem(viagem, fuso) ?: return@mapNotNull null
            if (data < intervalo.first || data > intervalo.second) return@mapNotNull null
            viagem to intervalo.first
        }
        val viagem = contendo.minWithOrNull { a, b ->
            if (comecouAntes(a.first, a.second, b.first, b.second)) -1 else 1
        }?.first ?: return null
        val dia = viagem.dias.firstOrNull { it.data == data } ?: return null
        return Destino(viagem, dia)
    }

    /**
     * "Lançar em …" (§10.3): grava o gasto no [dia] da compra pelo
     * [Repositorio] — título `TituloDoGasto.formatar`, `criadoEm` =
     * `recebidaEm` (a data em que a compra aconteceu, não a de hoje), soma no
     * total da viagem e `pending` — e **só depois de gravar** tira o item da
     * fila: se a gravação falha, o item fica.
     *
     * Confere que o `id` **ainda está na fila** antes de gravar: a lista da
     * folha é uma cópia e um toque duplo em "Lançar" não pode criar o gasto
     * duas vezes (o segundo toque vira no-op).
     *
     * Se a fila **não grava** a remoção depois de o gasto já existir, lança
     * [ErroCompraSemViagem.CompraPresaNaFila]: o gasto está feito e a compra
     * continua na lista para a pessoa descartar. O `id` fica em [lancados] —
     * um segundo "Lançar em …" dela (o item ainda aparece) repete o aviso em
     * vez de criar outro gasto.
     *
     * [semEspaco] espelha `BancoLocal.Abertura.semEspacoNoDisco` e entra por
     * parâmetro para o teste: `true` recusa com [ErroCompraSemViagem.SemEspaco]
     * **antes** de gravar e sem tirar da fila — com o banco só em memória, o
     * gasto e a compra se perderiam ao fechar o app.
     */
    suspend fun lancar(
        compra: CompraAguardandoViagem,
        dia: Dia,
        repositorio: Repositorio,
        fila: ComprasAguardandoViagem,
        semEspaco: () -> Boolean,
    ) {
        if (semEspaco()) throw ErroCompraSemViagem.SemEspaco()
        if (!fila.contem(compra.id)) return
        // Marca antes de gravar: dois "Lançar" na mesma compra (o `add`
        // atômico pega a corrida que o `contem` deixa passar) e gasto que já
        // existe com remoção falha não duplicam.
        if (!lancados.add(compra.id)) throw ErroCompraSemViagem.CompraPresaNaFila()
        try {
            repositorio.criarGasto(
                diaId = dia.id,
                titulo = TituloDoGasto.formatar(compra.estabelecimento),
                valor = compra.valor,
                categoria = compra.categoria,
                criadoEm = compra.recebidaEm,
            )
        } catch (e: Exception) {
            // Nada foi gravado: a compra volta a poder ser lançada.
            lancados.remove(compra.id)
            throw e
        }
        if (!fila.remover(compra.id)) throw ErroCompraSemViagem.CompraPresaNaFila()
    }
}
