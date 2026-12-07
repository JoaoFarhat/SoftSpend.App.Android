package br.com.softspend.app.services

import android.content.Context
import androidx.core.content.edit
import br.com.softspend.app.network.Cofre
import java.io.File

// Espelho de `Services/ApagarDadosLocais.swift` do iOS. Limpeza local ao
// excluir a conta (a §2 de `docs/publicacao.md` de lá, "Exclusão de conta
// pelo app" — a Play Store tem a mesma exigência): depois do
// `DELETE /auth/conta` dar certo, o aparelho não pode continuar guardando
// os dados dela.

/**
 * O ponto único que apaga os dados locais de um `userId`. Chamado pelo
 * `AuthService.deleteAccount` só depois do `DELETE /auth/conta` dar certo —
 * falhou no servidor, nada local sai.
 *
 * O iOS apaga por `userId` porque o banco dele guarda várias contas; o
 * Android ainda não tem banco (fase 3) e as SharedPreferences e o cofre só
 * guardam a conta logada, então a limpeza é por arquivo, não por filtro.
 * Quando o banco chegar, as tabelas por `userId` entram aqui — quem chama
 * não muda.
 */
object ApagarDadosLocais {

    /**
     * Tira do aparelho tudo que é do [userId]:
     *
     * - as SharedPreferences do app (hoje só `usuario`, com o `user_data`);
     * - todos os segredos do [cofre] (hoje os dois tokens da sessão).
     *
     * Como a conta já não existe no servidor, não há o que sincronizar.
     * Falha num arquivo ou segredo não impede a dos outros — quem decide o
     * que fazer com o erro é o chamador (no `deleteAccount` ela só sai no
     * log, porque a conta já não existe no servidor e não há o que desfazer).
     */
    fun apagar(userId: String, contexto: Context, cofre: Cofre) {
        apagarPreferencias(contexto)
        apagarCofre(cofre)
    }

    /** Todas as SharedPreferences do app, em commit síncrono: exclusão de
     *  conta não pode ficar valendo a batida do `apply`. */
    private fun apagarPreferencias(contexto: Context) {
        File(contexto.applicationInfo.dataDir, "shared_prefs")
            .listFiles()
            ?.filter { it.isFile && it.extension == "xml" }
            ?.forEach { arquivo ->
                contexto.getSharedPreferences(arquivo.nameWithoutExtension, Context.MODE_PRIVATE)
                    .edit(commit = true) { clear() }
            }
    }

    /** Todo segredo do cofre, um `apagar` por nome (o `nomes()` existe para
     *  isto: segredos que entrarem depois saem junto, sem editar aqui). */
    private fun apagarCofre(cofre: Cofre) {
        cofre.nomes().forEach { nome -> runCatching { cofre.apagar(nome) } }
    }
}
