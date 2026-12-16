package br.com.softspend.app.scenes

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import br.com.softspend.app.app.SoftSpendApp
import br.com.softspend.app.services.NotaCompartilhada
import br.com.softspend.app.services.NotaFiscal
import br.com.softspend.app.services.TemaSalvo
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.PreferenciaTema
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.tema.coresTema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A porta de entrada do "Compartilhar" (plano "Receber comprovante
 * compartilhado de outro app", docs/comprovante-android.md, "Receber pelo
 * Compartilhar"). Só mostra "Abrindo o comprovante…":
 *
 * 1. valida o intent com [NotaCompartilhada.validar] (um arquivo, `content://`
 *    de outro app);
 * 2. lê o arquivo com [NotaFiscal.abrir] fora da thread principal, enquanto a
 *    permissão temporária do `Uri` vale (ela some quando esta tela termina);
 * 3. guarda o resultado na `NotaRecebida` (só memória) — uma recusa ou um erro
 *    de leitura vira `Arquivo.Erro`, que o "Confirmar gasto" mostra como aviso;
 * 4. abre o app pelo `getLaunchIntentForPackage` (sem extra nem `data`: a
 *    `MainActivity` continua sem ler nada de fora) e termina.
 *
 * Não mostra gasto nenhum, então não passa pela cortina do bloqueio: quem
 * decide quando a nota aparece é a navegação, por baixo do
 * `ConteudoComBloqueio` da `MainActivity`. Recriada (`savedInstanceState`),
 * só termina: o mesmo compartilhamento não vale duas vezes.
 *
 * Nada do `Uri`, do nome ou do conteúdo vai para log.
 */
class ReceberNotaActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        val app = application as SoftSpendApp
        // Só a preferência de tema: a espera não acorda a sessão nem o cofre.
        val tema = TemaSalvo(this).tema
        setContent {
            val preferencia by tema.collectAsState()
            SoftSpendTema(
                escuro = when (preferencia) {
                    PreferenciaTema.claro -> false
                    PreferenciaTema.escuro -> true
                    PreferenciaTema.automatico -> isSystemInDarkTheme()
                },
            ) {
                AbrindoComprovanteView()
            }
        }
        val resultado = NotaCompartilhada.validar(intent?.action, urisDoIntent(intent), packageName)
        lifecycleScope.launch {
            val arquivo = when (resultado) {
                is NotaCompartilhada.Resultado.Aceita ->
                    withContext(Dispatchers.IO) { NotaFiscal.abrir(contentResolver, resultado.uri) }
                is NotaCompartilhada.Resultado.Recusada -> NotaFiscal.Arquivo.Erro(resultado.frase)
            }
            app.notaRecebida.guardar(arquivo)
            packageManager.getLaunchIntentForPackage(packageName)?.let { abrir ->
                runCatching { startActivity(abrir) }
            }
            finish()
        }
    }

    companion object {
        /**
         * Os arquivos do `EXTRA_STREAM`: um `Uri` sozinho (o `SEND` de sempre)
         * ou, se outro app mandou uma lista no `SEND`, a lista inteira — que o
         * [NotaCompartilhada.validar] recusa por ter mais de um.
         */
        internal fun urisDoIntent(intent: Intent?): List<Uri> {
            if (intent == null) return emptyList()
            val um = runCatching {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            }.getOrNull()
            if (um != null) return listOf(um)
            return runCatching {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            }.getOrNull().orEmpty().filterNotNull()
        }
    }
}

/** "Abrindo o comprovante…": a única coisa que a porta de entrada mostra. */
@Composable
fun AbrindoComprovanteView() {
    Box(
        modifier = Modifier.fillMaxSize().background(coresTema.fundo),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Espaco.m),
        ) {
            CircularProgressIndicator(color = coresTema.marca)
            Text(
                text = "Abrindo o comprovante…",
                fontSize = 17.sp,
                color = coresTema.texto,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}
