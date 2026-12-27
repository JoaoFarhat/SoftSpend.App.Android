package br.com.softspend.app.scenes

import android.content.ActivityNotFoundException
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** O `abrirSeletorSemCair` sozinho: engole a falha do seletor, nunca o sucesso. */
class AbrirSeletorSemCairTest {
    @Test fun abrirQueFalhaChamaAoFalharUmaVez() {
        var falhas = 0

        abrirSeletorSemCair(
            abrir = { throw ActivityNotFoundException() },
            aoFalhar = { falhas++ },
        )

        assertEquals(1, falhas)
    }

    @Test fun abrirQueFuncionaNaoChamaAoFalhar() {
        var aberturas = 0
        var falhas = 0

        abrirSeletorSemCair(
            abrir = { aberturas++ },
            aoFalhar = { falhas++ },
        )

        assertEquals(1, aberturas)
        assertEquals(0, falhas)
    }
}

/** Um registro sem nenhum app do sistema para atender os seletores. */
private class RegistroQueFalha : ActivityResultRegistry() {
    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) {
        throw ActivityNotFoundException()
    }
}

private class DonoDoRegistro(override val activityResultRegistry: ActivityResultRegistry) : ActivityResultRegistryOwner

/** Fotos e arquivos num aparelho sem o seletor do sistema: aviso curto, sem derrubar o app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SeletoresDeComprovanteTest {
    @get:Rule val regra = createComposeRule()

    private fun seletoresComRegistroQueFalha(): SeletoresDeComprovante {
        var seletores: SeletoresDeComprovante? = null
        val dono = DonoDoRegistro(RegistroQueFalha())
        regra.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides dono) {
                seletores = rememberSeletoresDeComprovante { }
            }
        }
        regra.waitForIdle()
        return requireNotNull(seletores)
    }

    @Test fun fotosEArquivosSemSeletorNaoCaemEAvisam() {
        val seletores = seletoresComRegistroQueFalha()

        seletores.abrirArquivos()
        seletores.abrirFotos()
        regra.waitForIdle()

        assertEquals(FALHA_ABRIR_SELETOR, ShadowToast.getTextOfLatestToast())
    }
}
