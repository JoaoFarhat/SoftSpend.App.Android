package br.com.softspend.app.debug

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.DiaPainel
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.FormatoExportacao
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.network.ExportarAPI
import br.com.softspend.app.network.ListasAPI
import br.com.softspend.app.scenes.CameraComprovanteView
import br.com.softspend.app.scenes.InicioView
import br.com.softspend.app.scenes.LancarGastoView
import br.com.softspend.app.scenes.NewCicloView
import br.com.softspend.app.scenes.SeletoresDeComprovante
import br.com.softspend.app.scenes.TodosGastosView
import br.com.softspend.app.scenes.FecharViagemView
import br.com.softspend.app.services.AvisoDiaria
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.ControladorDeCamera
import br.com.softspend.app.services.EstadoDaCamera
import br.com.softspend.app.services.NotificacoesDoAparelho
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.RepositorioViagens
import br.com.softspend.app.services.SituacaoDaCamera
import br.com.softspend.app.services.fusoDoCelular
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.viewmodels.FecharViagemViewModel
import br.com.softspend.app.viewmodels.InicioViewModel
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import br.com.softspend.app.viewmodels.NovaViagemViewModel
import br.com.softspend.app.viewmodels.TodosGastosViewModel
import br.com.softspend.app.viewmodels.UsuarioMenu
import br.com.softspend.app.widget.AvisadorDoGlance
import br.com.softspend.app.widget.SoftSpendHojeReceiver
import java.io.File
import java.io.InputStream
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Os oito estados do §5.2 de `docs/lancamento-play-store.md`. */
enum class EstadoCaptura(val valor: String) {
    DURANTE("durante"),
    CAMERA("camera"),
    CONFIRMAR("confirmar"),
    TODOS("todos"),
    NOVA_VIAGEM("novaviagem"),
    AVISO("aviso"),
    FECHAR("fechar"),
    WIDGET("widget"),
    ;

    companion object {
        fun de(texto: String?): EstadoCaptura? = entries.firstOrNull { it.valor == texto }
    }
}

/**
 * Modo de capturas da Play Store, compilado só no build de debug. A viagem
 * inventada entra num Room **em memória**; nenhuma conta é criada, nenhum
 * token é gravado e nenhuma chamada de rede sai do aparelho.
 *
 * Abertura:
 * `adb shell am start -n br.com.softspend.app.debug/br.com.softspend.app.app.MainActivity --es demo <estado>`
 */
object ModoDemo {
    private var contexto: ContextoDemo? = null

    /** Prepara o estado pedido; `false` quando o extra não é de captura. */
    fun preparar(activity: ComponentActivity, estadoTexto: String?): Boolean {
        val estado = EstadoCaptura.de(estadoTexto) ?: return false
        // Uma abertura nova não fecha o banco da anterior: na pilha de
        // atividades a tela anterior ainda pode existir. Como tudo é em
        // memória e o modo só serve às capturas, o processo leva o resto.
        contexto = ContextoDemo(activity, estado)
        return true
    }

    @Composable
    fun conteudo() {
        val demo = remember { contexto } ?: return
        SoftSpendTema(escuro = false) {
            when (demo.estado) {
                EstadoCaptura.DURANTE -> InicioDemo(demo)
                EstadoCaptura.CAMERA -> CameraDemo(demo)
                EstadoCaptura.CONFIRMAR -> ConfirmarDemo(demo)
                EstadoCaptura.TODOS -> TodosDemo(demo)
                EstadoCaptura.NOVA_VIAGEM -> NovaViagemDemo(demo)
                EstadoCaptura.AVISO -> InicioDemo(demo)
                EstadoCaptura.FECHAR -> FecharDemo(demo)
                EstadoCaptura.WIDGET -> InicioDemo(demo)
            }
        }
    }
}

/** O banco, o relógio e o repositório de uma abertura de captura. */
private class ContextoDemo(activity: ComponentActivity, val estado: EstadoCaptura) {
    val banco = BancoLocal.construirEmMemoria(activity.applicationContext)
    val relogio = relogioFixo(if (estado == EstadoCaptura.FECHAR) DadosExemplo.HOJE_FECHAR else DadosExemplo.HOJE)
    val repositorio = RepositorioViagens(
        banco = banco,
        api = ListasVazias,
        usuarioAtual = { DadosExemplo.USER_ID },
        estaConectado = { false },
        semEspaco = { false },
    )
    val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        runBlocking { DadosExemplo.carregar(banco) }
        when (estado) {
            EstadoCaptura.AVISO -> publicarAvisos(activity)
            EstadoCaptura.WIDGET -> gravarPainelDoWidget(activity)
            else -> Unit
        }
    }

    private fun publicarAvisos(activity: ComponentActivity) {
        val notificacoes = NotificacoesDoAparelho(activity.applicationContext)
        notificacoes.criarCanal()
        val oitenta = AvisoDiaria.OitentaPorCento(
            livre = BigDecimal("90.00"), cicloId = DadosExemplo.CICLO_CUIABA, data = DadosExemplo.HOJE,
        )
        val passou = AvisoDiaria.Passou(
            valor = BigDecimal("38.00"), cicloId = DadosExemplo.CICLO_CUIABA, data = LocalDate.of(2026, 7, 21),
        )
        notificacoes.notificar(oitenta.chave, oitenta.conteudo("Cuiabá", DadosExemplo.DIARIA_CUIABA))
        notificacoes.notificar(passou.chave, passou.conteudo("Cuiabá", DadosExemplo.DIARIA_CUIABA))
    }

    /** O widget calcula a situação na data real do aparelho; o resumo acompanha essa data. */
    private fun gravarPainelDoWidget(activity: ComponentActivity) {
        val hoje = LocalDate.now()
        val primeiro = hoje.minusDays(3)
        val gastos = listOf("430.00", "488.00", "412.00", "147.70", "0.00", "0.00")
        val painel = PainelHoje(
            userId = DadosExemplo.USER_ID,
            cicloId = DadosExemplo.CICLO_CUIABA,
            cidade = "Cuiabá, MT",
            diaria = DadosExemplo.DIARIA_CUIABA,
            total = DadosExemplo.TOTAL_CUIABA,
            dias = gastos.mapIndexed { i, valor -> DiaPainel(primeiro.plusDays(i.toLong()), BigDecimal(valor)) },
        )
        PainelHoje.gravar(painel, PainelHoje.arquivo(activity.applicationContext))
        escopo.launch { AvisadorDoGlance(activity.applicationContext).avisar() }

        // Pede a inclusão na tela inicial pelo fluxo do próprio Android: a
        // captura só precisa confirmar o diálogo "Adicionar" uma vez.
        val gerente = AppWidgetManager.getInstance(activity.applicationContext)
        if (gerente.isRequestPinAppWidgetSupported) {
            gerente.requestPinAppWidget(
                ComponentName(activity.applicationContext, SoftSpendHojeReceiver::class.java),
                null,
                null,
            )
        }
    }
}

private fun relogioFixo(dia: LocalDate): RelogioDoDia {
    val instante = dia.atTime(LocalTime.NOON).toInstant(ZoneOffset.UTC)
    return RelogioDoDia(relogio = Clock.fixed(instante, ZoneOffset.UTC), fuso = ::fusoDoCelular)
}

/** Nenhuma leitura do servidor sai no modo de captura: estas funções nunca devem ser chamadas. */
private object ListasVazias : ListasAPI {
    override suspend fun getCiclosResumo(antesDe: Long?, skip: Int, limit: Int): List<CicloResponse> =
        erroSemRede()

    override suspend fun getDias(cicloId: Long, skip: Int, limit: Int): List<DiaSoftexResponse> =
        erroSemRede()

    override suspend fun getCiclo(cicloId: Long): CicloResponse = erroSemRede()

    private fun erroSemRede(): Nothing = throw IllegalStateException("O modo de capturas não usa rede")
}

/** O relatório não é gerado durante a captura; a tela só mostra o resumo. */
private object ExportacaoImpossivel : ExportarAPI {
    override suspend fun exportarCiclo(
        cicloId: Long,
        formato: FormatoExportacao,
        gravar: suspend (entrada: InputStream, tamanhoAnunciado: Long) -> File,
    ): File = throw IllegalStateException("O modo de capturas não usa rede")
}

private enum class AbaDemo(val titulo: String) {
    INICIO("Início"),
    VIAGENS("Viagens"),
    GASTOS("Gastos"),
}

/** A barra de abas real das telas raiz, parada (as capturas não dependem de toque). */
@Composable
private fun ComAbas(selecionada: AbaDemo, conteudo: @Composable () -> Unit) {
    Scaffold(
        containerColor = coresTema.fundo,
        bottomBar = {
            NavigationBar(containerColor = coresTema.superficie) {
                for (aba in AbaDemo.entries) {
                    val icone = when (aba) {
                        AbaDemo.INICIO -> Icons.Filled.Home
                        AbaDemo.VIAGENS -> Icons.Filled.Flight
                        AbaDemo.GASTOS -> Icons.Filled.ReceiptLong
                    }
                    NavigationBarItem(
                        selected = aba == selecionada,
                        onClick = {},
                        icon = { Icon(icone, contentDescription = null) },
                        label = { Text(aba.titulo) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.larguraLegivel()) { conteudo() }
        }
    }
}

@Composable
private fun InicioDemo(demo: ContextoDemo) {
    val vm = remember(demo) {
        InicioViewModel(
            repositorio = demo.repositorio,
            relogio = demo.relogio,
            usuarioId = { DadosExemplo.USER_ID },
            sincronizar = {},
        )
    }
    ComAbas(AbaDemo.INICIO) {
        InicioView(
            vm = vm,
            usuario = UsuarioMenu(DadosExemplo.NOME_USUARIO, DadosExemplo.EMAIL_USUARIO),
            sincronizando = false,
        )
    }
}

@Composable
private fun TodosDemo(demo: ContextoDemo) {
    val vm = remember(demo) {
        TodosGastosViewModel(
            repositorio = demo.repositorio,
            relogio = demo.relogio,
            salvo = SavedStateHandle(),
        )
    }
    ComAbas(AbaDemo.GASTOS) {
        TodosGastosView(vm = vm, raiz = true)
    }
}

@Composable
private fun NovaViagemDemo(demo: ContextoDemo) {
    val vm = remember(demo) {
        NovaViagemViewModel(
            repositorio = demo.repositorio,
            relogio = demo.relogio,
            salvo = SavedStateHandle(),
        ).apply {
            mudarDestino("Cuiabá, MT")
            mudarIda(DadosExemplo.IDA_CUIABA)
            mudarVolta(DadosExemplo.VOLTA_CUIABA)
            editarDiaria("450")
            formatarCampos()
        }
    }
    NewCicloView(vm = vm, aoVoltar = {})
}

@Composable
private fun ConfirmarDemo(demo: ContextoDemo) {
    val imagem = remember { comprovanteExemplo() }
    val vm = remember(demo) {
        LancarGastoViewModel(
            repositorio = demo.repositorio,
            relogio = demo.relogio,
            salvo = SavedStateHandle(
                mapOf(
                    LancarGastoViewModel.ARG_CICLO_ID to DadosExemplo.CICLO_CUIABA.toString(),
                    LancarGastoViewModel.ARG_COM_FOTO to true,
                ),
            ),
            consentimento = ConsentimentoEmMemoria(leituraAutomatica = true),
            lerComprovante = { _, aplicar ->
                aplicar("Spoleto", DadosExemplo.VALOR_SPOLETO, Categoria.ALIMENTACAO)
                null
            },
        ).also { vmCriado ->
            vmCriado.receberDaCamera(br.com.softspend.app.models.ResultadoComprovante.Foto(imagem))
        }
    }
    LancarGastoView(vm = vm, aoVoltar = {})
}

@Composable
private fun CameraDemo(demo: ContextoDemo) {
    val imagem = remember { comprovanteExemplo() }
    val controlador = remember { ControladorCameraDemo(imagem) }
    val seletores = remember { SeletoresVazios }
    SoftSpendTema(escuro = true) {
        CameraComprovanteView(
            controlador = controlador,
            seletores = seletores,
            aoFechar = {},
            aoEscolher = {},
            aoAbrirConfiguracoes = {},
            previa = { modifier ->
                Image(
                    bitmap = imagem.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = modifier,
                )
            },
        )
    }
}

@Composable
private fun FecharDemo(demo: ContextoDemo) {
    val vm = remember(demo) {
        FecharViagemViewModel(
            repositorio = demo.repositorio,
            hoje = demo.relogio.hoje,
            api = ExportacaoImpossivel,
            sincronizar = { Job().apply { complete() } },
            pastaCache = File(""),
            salvo = SavedStateHandle(mapOf(FecharViagemViewModel.ARG_CICLO_ID to DadosExemplo.CICLO_CUIABA.toString())),
        )
    }
    ComAbas(AbaDemo.INICIO) {
        FecharViagemView(vm = vm, aoVoltar = {})
    }
}

/** A câmera falsa do estado `camera`: pronta, sem flash e devolvendo o comprovante inventado. */
private class ControladorCameraDemo(private val imagem: Bitmap) : ControladorDeCamera {
    private val _situacao = MutableStateFlow(SituacaoDaCamera(estado = EstadoDaCamera.Pronta, temFlash = false))
    override val situacao: StateFlow<SituacaoDaCamera> = _situacao.asStateFlow()

    override fun alternarFlash() = Unit

    override suspend fun fotografar(): Bitmap = imagem
}

private object SeletoresVazios : SeletoresDeComprovante {
    override val temCamera: Boolean = true
    override fun abrirFotos() = Unit
    override fun abrirArquivos() = Unit
    override fun tirarFotoComCameraDoSistema() = Unit
}

/** O papel pautado do comprovante de exemplo do iOS, desenhado em memória. */
private fun comprovanteExemplo(): Bitmap {
    val bitmap = Bitmap.createBitmap(480, 720, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(250, 248, 239))

    val pauta = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(190, 205, 220)
        strokeWidth = 2f
    }
    for (y in 90..690 step 48) canvas.drawLine(24f, y.toFloat(), 456f, y.toFloat(), pauta)
    val margem = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(220, 120, 120)
        strokeWidth = 3f
    }
    canvas.drawLine(66f, 20f, 66f, 700f, margem)

    val texto = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(45, 45, 48)
        textSize = 23f
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.NORMAL)
    }
    val forte = Paint(texto).apply {
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
        textSize = 26f
    }
    canvas.drawText("SPOLETO CUIABÁ", 92f, 92f, forte)
    canvas.drawText("23/07/2026  13:42", 92f, 148f, texto)
    canvas.drawText("PRATO DO DIA   38,90", 92f, 280f, texto)
    canvas.drawText("SUCO            4,20", 92f, 330f, texto)
    canvas.drawText("TOTAL     R$   43,10", 92f, 430f, forte)
    canvas.drawText("OBRIGADO!", 92f, 540f, texto)
    return bitmap
}
