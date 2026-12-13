package br.com.softspend.app.services

import android.graphics.Bitmap
import android.util.Log
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.GastoExtraidoResponse
import br.com.softspend.app.network.APIError
import java.math.BigDecimal
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** O que a leitura preenche: título, valor e categoria (`null` = não achou). */
typealias AplicarLeitura = (titulo: String?, valor: BigDecimal?, categoria: Categoria?) -> Unit

/**
 * A leitura do comprovante: no aparelho e depois no servidor pelo Claude
 * (Anthropic) — o `LeituraComprovante.ler` do iOS (docs/comprovante-android.md §5.3).
 *
 * Ordem: consentimento (sem `true` não faz nada) → assinatura → cópia de
 * 1280 px → leitura local (aplica já) → `POST /gastos/extrair` (sobrepõe a
 * local, menos o que a pessoa digitou — quem decide é o `aplicar`).
 *
 * `CancellationException` sempre sobe: a leitura cancelada não escreve mais.
 * Nenhum texto lido, valor ou título vai para o log.
 */
class LeituraComprovante(
    private val consentimento: Consentimento,
    /** `POST /gastos/extrair` com o JPEG da leitura (o `extrairGastoDeImagem`). */
    private val extrair: suspend (ByteArray) -> GastoExtraidoResponse,
    private val acesso: AcessoAssinatura = AcessoSemPlanos,
    private val lerLocal: LeitorLocal = ComprovanteOCRLocal,
    private val comprimir: (Bitmap) -> ByteArray? = NotaFiscal::comprimirParaOCR,
    private val registrar: (String) -> Unit = { Log.w(TAG, it) },
) {
    /**
     * Lê [imagem] e chama [aplicar] com cada resultado. Devolve o aviso para
     * a tela (falha, assinatura, limite diário) ou `null` (sucesso ou sem
     * consentimento).
     */
    suspend fun ler(imagem: Bitmap, aplicar: AplicarLeitura): String? {
        if (consentimento.leituraAutomatica != true) return null
        if (!acesso.exigirAcesso()) return AVISO_ASSINATURA
        val dadosOCR = comprimir(imagem) ?: return null

        val local = lerLocal.extrair(imagem)
        val teveLeituraLocal = local.temAlgoUtil
        currentCoroutineContext().ensureActive()
        if (teveLeituraLocal) aplicar(local.titulo, local.valor, local.categoria)

        return try {
            val resultado = extrair(dadosOCR)
            currentCoroutineContext().ensureActive()
            aplicar(resultado.titulo, resultado.valor, resultado.categoriaLida)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            when {
                // 403 `subscription_required`: o aviso de assinatura, não "Erro no servidor".
                acesso.tratarErroDeAcesso(e) -> AVISO_ASSINATURA
                // 429 do teto diário: a leitura do aparelho (se houve) fica nos campos.
                (e as? APIError)?.limiteDiarioIA == true -> AVISO_LIMITE_DIARIO_IA
                else -> {
                    registrar("extrair: falhou (${e::class.simpleName})")
                    if (teveLeituraLocal) AVISO_LEITURA_LOCAL else AVISO_SEM_LEITURA
                }
            }
        }
    }

    companion object {
        private const val TAG = "LeituraComprovante"

        const val AVISO_ASSINATURA =
            "A leitura por IA faz parte da assinatura. Os campos seguem livres para preencher à mão."
        const val AVISO_LIMITE_DIARIO_IA =
            "Você chegou ao limite de leituras por IA de hoje. Preencha os campos à mão."
        const val AVISO_LEITURA_LOCAL = "Leitura feita no aparelho. Confira os valores antes de salvar."
        const val AVISO_SEM_LEITURA = "Não foi possível ler o comprovante. Preencha os campos."
    }
}
