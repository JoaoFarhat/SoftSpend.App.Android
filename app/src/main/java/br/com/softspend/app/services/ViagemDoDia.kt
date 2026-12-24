package br.com.softspend.app.services

import br.com.softspend.app.models.Dia
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.diasValidos
import br.com.softspend.app.models.intervaloViagem
import br.com.softspend.app.models.vencePrimeiro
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
    class SemEspaco(
        mensagem: String = "Sem espaço no celular; libere espaço e lance de novo.",
    ) : ErroCompraSemViagem(mensagem)

    /**
     * A fila existe mas não pôde ser lida antes do lançamento. Nada foi
     * gravado; resolvida a leitura, a compra continua lá para tentar de novo.
     */
    class FilaIlegivel : ErroCompraSemViagem(
        "Não foi possível ler esta compra agora. Tente de novo.",
    )

    /**
     * A fila não conseguiu tirar a compra antes do lançamento. Nada foi
     * gravado; quando a gravação da fila voltar, a compra continua lá.
     */
    class FilaNaoGravou : ErroCompraSemViagem(
        "Não foi possível lançar esta compra agora. Tente de novo.",
    )
}

object ViagemDoDia {

    /**
     * Ids com um "Lançar" em voo: um segundo toque na mesma compra enquanto o
     * primeiro grava é no-op (como era o toque duplo antes).
     */
    private val emAndamento = Collections.synchronizedSet(mutableSetOf<UUID>())

    /** Destino do "Lançar": a viagem do dia da compra e o dia vivo dela. */
    data class Destino(val viagem: Viagem, val dia: Dia)

    /**
     * A viagem cujo intervalo (o mesmo `intervaloViagem` da fase 4) **contém**
     * [data] e o dia válido daquela data — o mesmo `diasValidos` do
     * formulário: com uma duplicata antiga no aparelho, o que já está no
     * servidor (ou o que tem mais gastos). Em sobreposição, a que não é de
     * convidado vence a de convidado; entre duas do mesmo tipo, a que começou
     * primeiro (`vencePrimeiro`). `null` quando não há onde lançar: a folha
     * "sem viagem" mostra só "Descartar" nesse caso.
     *
     * As [viagens] vêm do **banco**, já vivas e já do usuário logado
     * ([Repositorio.observarViagens] filtra `userId` e `deletadoEm`), e não
     * do estado da tela: a lista da tela pode ainda não ter carregado e a
     * folha diria "Crie a viagem desta data" por engano.
     *
     * [data] já é a data de calendário da compra; o [fuso] (sem padrão) só
     * serve ao ano do `periodo` de viagem sem dias (`intervaloViagem`).
     */
    fun viagemEDia(data: LocalDate, viagens: List<Viagem>, fuso: ZoneId): Destino? {
        val contendo = viagens.mapNotNull { viagem ->
            val intervalo = intervaloViagem(viagem, fuso) ?: return@mapNotNull null
            if (data < intervalo.first || data > intervalo.second) return@mapNotNull null
            viagem to intervalo.first
        }
        val viagem = contendo.minWithOrNull { a, b ->
            when {
                vencePrimeiro(a.first.papel, a.first.criadoEm, a.second, b.first.papel, b.first.criadoEm, b.second) -> -1
                vencePrimeiro(b.first.papel, b.first.criadoEm, b.second, a.first.papel, a.first.criadoEm, a.second) -> 1
                else -> 0
            }
        }?.first ?: return null
        val dia = diasValidos(viagem).firstOrNull { it.data == data } ?: return null
        return Destino(viagem, dia)
    }

    /**
     * "Lançar em …" (§10.3): tira a compra da fila **antes** de gravar e só
     * então grava o gasto no [dia] pelo [Repositorio] — título
     * `TituloDoGasto.formatar`, `criadoEm` = `recebidaEm` (a data em que a
     * compra aconteceu, não a de hoje), soma no total da viagem e `pending`.
     * Se a compra não sai da fila, nada é gravado; se a gravação falha
     * depois, ela volta para a fila.
     *
     * Confere que o `id` **ainda está na fila** antes de remover: a lista da
     * folha é uma cópia e um toque depois de o lançamento terminar vira
     * no-op. A entrada em [emAndamento] vem **antes** dessa leitura e cobre
     * tudo até a gravação: um toque com o lançamento em voo vira no-op
     * silencioso. Se essa leitura falha, lança
     * [ErroCompraSemViagem.FilaIlegivel] antes de gravar qualquer coisa —
     * sem gasto e sem mexer na fila. Se a remoção não regrava a fila, lança
     * [ErroCompraSemViagem.FilaNaoGravou], também sem gasto.
     *
     * [semEspaco] espelha `BancoLocal.Abertura.semEspacoNoDisco` e entra por
     * parâmetro para o teste: `true` recusa com [ErroCompraSemViagem.SemEspaco]
     * **antes** de gravar e sem tirar da fila — com o banco só em memória, o
     * gasto e a compra se perderiam ao fechar o app. [bancoPassageiro] diz
     * se o "só em memória" é por erro passageiro: só muda a frase.
     */
    suspend fun lancar(
        compra: CompraAguardandoViagem,
        dia: Dia,
        repositorio: Repositorio,
        fila: FilaDeComprasAguardandoViagem,
        // Antes do [semEspaco], que segue sendo o último (os chamadores passam como lambda final).
        bancoPassageiro: () -> Boolean = { false },
        semEspaco: () -> Boolean,
    ) {
        if (semEspaco()) {
            throw if (bancoPassageiro()) {
                ErroCompraSemViagem.SemEspaco(BANCO_PASSAGEIRO_MENSAGEM)
            } else {
                ErroCompraSemViagem.SemEspaco()
            }
        }
        // O `add` atômico cerca toda a operação, inclusive a leitura da fila:
        // um "Lançar" que chega com outro da mesma compra em voo é no-op.
        if (!emAndamento.add(compra.id)) return
        try {
            val aindaEstaNaFila = try {
                fila.contem(compra.id)
            } catch (e: Exception) {
                throw ErroCompraSemViagem.FilaIlegivel()
            }
            if (!aindaEstaNaFila) return
            val saiuDaFila = try {
                fila.remover(compra.id)
            } catch (e: Exception) {
                throw ErroCompraSemViagem.FilaNaoGravou()
            }
            if (!saiuDaFila) throw ErroCompraSemViagem.FilaNaoGravou()
            try {
                repositorio.criarGasto(
                    diaId = dia.id,
                    titulo = TituloDoGasto.formatar(compra.estabelecimento),
                    valor = compra.valor,
                    categoria = compra.categoria,
                    criadoEm = compra.recebidaEm,
                )
            } catch (e: Exception) {
                try {
                    fila.adicionar(compra)
                } catch (falhaAoDevolver: Exception) {
                    e.addSuppressed(falhaAoDevolver)
                }
                throw e
            }
        } finally {
            emAndamento.remove(compra.id)
        }
    }
}
