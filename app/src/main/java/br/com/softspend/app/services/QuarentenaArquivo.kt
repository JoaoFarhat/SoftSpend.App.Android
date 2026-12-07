package br.com.softspend.app.services

import br.com.softspend.app.models.BancoLocal
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * `Services/QuarentenaArquivo.swift` do iOS: o nome e o teto dos
 * `.corrompido-*` das listas JSON fora do Room (a fila
 * [ComprasAguardandoViagem]) — a cópia do arquivo ilegível fica guardada,
 * recuperável, em vez de sobrescrita.
 */
object QuarentenaArquivo {

    /** Quantas cópias ficam guardadas; a poda apaga as mais velhas. Um arquivo
     *  que corrompe sempre não pode encher o disco. */
    const val MAXIMO_GUARDADAS = 5

    /**
     * Destino único `<arquivo>.corrompido-<yyyyMMdd-HHmmss UTC>-<uuid8>`. Só o
     * carimbo de segundo fazia dois corrompidos no mesmo segundo darem move num
     * destino já existente, e o erro subia para a ação ("lance no app") sem
     * motivo. [agora] entra por parâmetro para o teste provar a unicidade com o
     * carimbo igual.
     */
    fun destino(para: File, agora: Instant): File =
        File("${para.path}.corrompido-${BancoLocal.carimbo.format(agora)}-${uuidCurto()}")

    /**
     * Apaga os `.corrompido-*` de [arquivo] além dos [MAXIMO_GUARDADAS] mais
     * novos — o carimbo no nome já ordena do mais velho para o mais novo.
     * Falha na poda não derruba a quarentena: o pior caso é sobrar cópia velha.
     * Chamada depois do move, sob a trava de quem usa.
     */
    fun podar(de: File) {
        val pasta = de.parentFile ?: return
        val prefixo = "${de.name}.corrompido-"
        pasta.listFiles()
            ?.filter { it.isFile && it.name.startsWith(prefixo) }
            ?.sortedBy { it.name }
            ?.dropLast(MAXIMO_GUARDADAS)
            ?.forEach { it.delete() }
    }

    private fun uuidCurto(): String = UUID.randomUUID().toString().replace("-", "").take(8)
}
