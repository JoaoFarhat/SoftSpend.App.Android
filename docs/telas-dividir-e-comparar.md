# Fases 11 e 12: telas "Comparar viagens" e "Dividir com amigos"

Especificação escrita em 11/12/2026. Decisão do usuário (08/12, Q2 de `docs/paridade-android.md`): as duas funções ganham tela
**nos dois apps**. O cálculo já existe no Android (`services/ComparacaoViagens.kt`, `services/AcertoViagem.kt`, PR #33) e no iOS
(`Services/ComparacaoViagens.swift`, `Services/AcertoViagem.swift`). Planos de produto (regras, decisões de 06/12): notas
`SoftSpend — Comparar viagens (plano)` e `SoftSpend — Dividir com amigos (plano)` no Obsidian. Este documento só desenha a tela do
Android e o que ela exige; **as regras de cálculo não mudam**.

Conferido em 11/12 contra o iOS (`C:/Users/joaof/Documents/GitHub/SoftSpend/SoftexVamo`): **o iPhone ainda não faz nenhuma das
duas telas** (só os dois arquivos de cálculo e seus testes; nenhuma `Scene`, nenhum ViewModel os usa) e o servidor não tem os
campos da divisão. Como o Android segue o iOS, a ordem proposta está na §1.

## 1. Ordem e dependências

| Função | Precisa de servidor? | Precisa do iPhone antes? | Proposta |
|---|---|---|---|
| Comparar viagens | Não: usa só os dados locais | Não (o texto e a regra estão fechados aqui) | Android e iPhone **em paralelo**, com os mesmos textos desta especificação |
| Dividir com amigos | **Sim**: tabelas `participantes` e `gasto_partes`, `pago_por` no gasto, rotas e relatório (plano, tarefas 2 e 6) | Sim, pelo menos o formato dos dados | Começa pelo **servidor**; depois iPhone e Android com os mesmos textos. O Android **não** inventa formato antes do servidor (mesmo motivo da moeda, D7 da fase 9) |

Comparar é independente de Dividir. Quando Dividir existir, a Comparação passa a contar **a sua parte** (regra 4 do plano):
isso é uma mudança pequena em `ComparacaoViagens` (tarefa 12g), não bloqueia a fase 11.

## 2. Fase 11: Comparar viagens

### 2.1 Telas e navegação

- **Entrada:** na aba Viagens, ao lado do título, botão de texto "Comparar" (rota nova `comparar_viagens`, empilhada sobre as
  abas, como `viagem/{cicloId}`). Só aparece quando `ComparacaoViagens.comparar(...)` devolve **2 ou mais** viagens; com 0 ou 1
  o botão some (não há o que comparar) e a tela, se aberta por link antigo, mostra o estado vazio abaixo.
- **Tela "Comparar viagens"** (barra superior com voltar):
  1. **Gráfico:** uma barra empilhada por viagem (no máximo 10, da mais recente à esquerda), segmentos por categoria com as cores
     `coresSoftSpend` das categorias (`catAlimentacao`… `catOutros`, nunca `Color(0xFF…)` solto). Desenhado à mão em Compose
     (`Canvas`), no estilo de `componentes/BarrasPorDia.kt`; **nenhuma biblioteca de gráfico nova**. Rótulo da viagem
     embaixo (título curto, mesma regra do `EncurtarViagem` de `ViagensView`).
  2. **Tabela** abaixo, uma linha por viagem: título, "N dias", "Total R$ …", "Média R$ …/dia", "N dias acima da diária"
     (singular "1 dia acima da diária"; "Nenhum dia acima da diária" quando 0).
  3. **Toque numa viagem** (barra ou linha) a destaca (as outras ficam com 40% de opacidade) e mostra abaixo do gráfico
     "Alimentação 42% · Transporte 30% · Lazer 18% …", em ordem decrescente, só categorias com valor, soma exibida sempre 100%
     (arredondar com maior resto). Tocar de novo tira o destaque.
- **Estado vazio** (menos de 2 viagens comparáveis): título "Compare suas viagens", texto "Encerre pelo menos 2 viagens com
  gastos para ver uma ao lado da outra.", botão "Ver viagens" (volta).
- **Sugestão na Nova viagem** (`NewCicloView`, só ao **criar**, nunca ao editar): logo abaixo do campo Diária, uma linha
  "Nas suas últimas viagens: R$ 175 por dia." e o botão "Usar". Aparece só se `sugestaoDiaria(...)` não for `null` **e** o
  campo Diária ainda estiver vazio. "Usar" preenche o campo (o usuário ainda salva); nunca preenche sozinho. Depois de usar, a
  linha some.

### 2.2 Acessibilidade e tema

- Cada barra tem descrição para o TalkBack: "Fortaleza, 7 dias, total R$ 1.400,00, média R$ 200,00 por dia, 2 dias acima da
  diária. Maior categoria: Alimentação, 42%." A tabela é lida linha a linha; o destaque anuncia "selecionada".
- Alvo de toque mínimo 48 dp; a cor nunca é a única informação (a tabela e as porcentagens trazem o mesmo dado).
- Tema claro e escuro pelos tokens existentes; fonte grande sem cortar os rótulos (rolagem horizontal do gráfico acima de 5 viagens).

### 2.3 Privacidade e dados

Só leitura de dados que já estão no aparelho; nada novo no servidor, na rede, no log ou no widget. Títulos e valores das viagens
não vão para log (regra do `AGENTS.md`). Sem "exportar" nesta versão.

### 2.4 Testes

- **ViewModel** (`ComparacaoViagensViewModelTest`, JVM): lista vazia/1/2/11 viagens (corta em 10); destaque liga/desliga;
  porcentagens somam 100 (caso 1/3 cada); singular/plural dos dias; viagem incompleta fora com o aviso; erro de leitura e
  "tentar de novo". O texto da sugestão e o "Usar" ficam com a 11c (`NovaViagemViewModelTest`).
- **Viagem incompleta** (gêmea do iPhone): encerrada cuja soma dos gastos no aparelho não bate com o `gasto_total` fica fora
  da comparação e da sugestão (`viagemIncompletaParaComparacao` em `ComparacaoViagensTest`).
- **Compose** (instrumentado): botão "Comparar" some com 1 viagem e aparece com 2; toque na barra mostra as porcentagens; estado
  vazio; semântica (descrição da barra) presente; tema escuro e fonte 200%.
- **Nova viagem:** sugestão aparece só ao criar, some depois do "Usar", não aparece ao editar nem com a diária preenchida.
- **Regressão do cálculo:** os 11 testes de `ComparacaoViagensTest` continuam; novo teste de desempate (§2.5).

### 2.5 Ajuste no cálculo (comum aos dois apps)

Já anotado nas sugestões do iOS: `comparar` ordenava só por `fim`; duas viagens que terminam no mesmo dia saíam em ordem instável e
mudavam quais entram nas 5 da mediana e nas 10 da lista. Desempatar pelo `cicloId` em minúsculas, **no iOS e no Android**, com um
teste cada. O desempate já entrou; a tarefa 11a fica só com o `ComparacaoViewModel`.

### 2.6 Respostas de 15/12 e o que o iPhone já fez (conferido em 16/12)

Respostas: P1 o Comparar sai junto nos dois apps (paridade); P2 o Dividir começa pelo servidor; P3 "Acertado" só na tela na v1;
P4 textos da §2.1 aprovados. **O iPhone já tem as telas** (#319 "Comparar viagens", #320 sugestão na Nova viagem; o
`AcertoViagem.swift` é igual ao daqui). Como o Android segue o iOS, onde o iPhone ficou diferente desta especificação **vale o
iPhone** (nomes dos arquivos e textos iguais):

- O botão "Comparar" em Viagens fica **sempre visível** (no iPhone, ao lado do "+"); com menos de 2 viagens a tela mostra o
  estado vazio. A frase de "só aparece com 2 ou mais" da §2.1 não vale.
- Nome do ViewModel: `ComparacaoViagensViewModel` (não `ComparacaoViewModel`); título curto = `nomeCidade(titulo)` (ou o título
  inteiro se vazio), não o `EncurtarViagem`.
- A linha da sugestão é "Nas suas últimas viagens: R$ 175 por dia", **sem ponto final**; o botão é "Usar".
- Linha da tabela: "Média R$ 200,00 por dia" (não "…/dia"); no estado de erro, "Não foi possível ler suas viagens agora. Tente
  de novo." com o botão "Tentar de novo".
- Regra que a §2.1 não tinha: viagem encerrada cujos gastos no aparelho não somam o `gastoTotal` gravado fica **fora** da
  comparação e da sugestão, com o aviso "1 viagem ficou de fora porque os dados dela ainda não estão completos neste celular."
  (plural: "N viagens ficaram de fora porque os dados delas ainda não estão completos neste celular."). Evita uma média errada
  quando a viagem veio do servidor sem os dias.

### 2.7 Tarefas [Devin]

- **11a:** `services/ComparacaoViagens.kt` ganha `viagemIncompletaParaComparacao` e `sugestaoDiaria(viagens, hoje)`;
  `viewmodels/ComparacaoViagensViewModel.kt` (modelo e estado puros, sem Compose) com seus testes.
- **11b** (depende de 11a): `scenes/CompararViagensView.kt`, rota `comparar_viagens`, botão "Comparar" em `ViagensView`,
  descrições de acessibilidade, testes de tela.
- **11c** (depende de 11a, paralela à 11b): `viewmodels/SugestaoDiariaNovaViagem.kt` e a linha com "Usar" em `NewCicloView`.
- Gate de cada tarefa: `./gradlew testDebugUnitTest assembleDebug lintDebug` verde; nenhum `Double` nas contas de dinheiro (só
  na altura das barras, no desenho); nenhuma cor solta; PR lista os arquivos tocados e o que ficou sem teste em aparelho.
- O iPhone não precisa de tarefa gêmea: já tem as três peças.

## 3. Fase 12: Dividir com amigos

**Só começa com o servidor pronto e o formato dos dados fechado** (§1). Abaixo, o que a tela do Android faz e diz; os nomes de
campos reais vêm do servidor.

### 3.1 O que o app precisa guardar (para o servidor desenhar)

- `Participante`: id (UUID), nome, ordem, viagem. "Você" é um participante fixo, criado com a viagem, que não pode ser tirado
  nem renomeado.
- No gasto: `pagoPor` (id do participante) e as partes (id → valor), somando o valor do gasto **ao centavo**. Sem grupo, o gasto
  continua como hoje (pago por você, sem partes).
- Banco local: **uma versão nova do Room com migração escrita e testada** (`docs/banco-local.md`); sync pelo mesmo `SyncManager`.

### 3.2 Telas e textos

- **Viagem > "Grupo"** (na tela Detalhe da viagem, linha "Grupo · 3 pessoas"): lista "Você", "Ana", "Beto". "Adicionar pessoa"
  (campo "Nome", 1 a 30 letras, sem repetir, sem "Você"); tocar numa pessoa renomeia; "Tirar" só se a pessoa não tiver gasto
  ("Ana tem gastos nesta viagem e não pode ser tirada."). Sem grupo (só "Você"), o resto do app fica exatamente como hoje.
- **Lançar gasto** (viagem com 2+ pessoas): "Pagou: Você ▾" e "Dividir entre": caixas "Você / Ana / Beto" (partes iguais, ao
  menos uma marcada) ou "Informar valores" (cada pessoa digita; o texto "Falta R$ 12,00" / "Passou R$ 3,00" aparece e o botão
  Salvar só libera quando a soma bate). Ao editar o valor do gasto, partes iguais se refazem; partes manuais voltam para iguais
  com o aviso "Valores refeitos em partes iguais.".
- **Detalhe da viagem > "Acerto"**: "Saldo": "Ana recebe R$ 40,00", "Beto paga R$ 40,00" (sem sinal negativo na tela);
  "Para acertar": "Beto paga R$ 40,00 a Ana", com caixa "Acertado" por linha. Botão "Compartilhar" abre o compartilhar do
  Android com o texto: "Acerto da viagem {título}\nBeto paga R$ 40,00 a Ana\n…". Se o cálculo falhar
  (`ErroAcerto.PartesNaoSomamValor`): "Algum gasto está com a divisão errada. Abra os gastos marcados e corrija." (nunca mostrar
  acerto parcial).
- **Início/diária:** com grupo, "Sua parte hoje R$ 62,00"; o total pago continua no relatório e no Detalhe do gasto ("Total R$
  248,00 · sua parte R$ 62,00"). Avisos de diária e widget contam a sua parte.

### 3.3 Segurança e privacidade

- **Nomes de amigos são dado pessoal de terceiros** e sobem para o servidor: entram na política de privacidade (10c) e na
  exportação/exclusão de dados da conta; apagar a conta apaga os participantes. Nome e valor nunca em log, nem no `Compartilhar`
  sem toque do usuário. Backup continua desligado.
- Nenhum amigo vê nada: sem conta, sem convite (decisão de 06/12). O servidor valida dono da viagem e soma das partes; o app
  também valida, mas não é a única barreira.

### 3.4 Testes

- Unitários: os 12 de `AcertoViagemTest` seguem; novos: ViewModel do lançamento (partes iguais com resto, por valores com soma
  que não bate, edição do valor refaz), Grupo (nome vazio, repetido, "Você", tirar com gasto), Acerto (saldos somam zero, `n−1`
  transferências no máximo, erro de partes), texto do compartilhar.
- Room: migração da versão anterior com dados, e leitura do servidor que não apaga partes locais pendentes.
- Compose/instrumentado: fluxo de 3 pessoas (adicionar, lançar igual e por valores, acertar, compartilhar); TalkBack ("Ana, paga
  R$ 40,00 a Beto"); tema escuro e fonte 200%.
- Teste manual (usuário): viagem de 3 pessoas com gasto em partes iguais e por valor, conferindo o acerto na mão.

### 3.5 Tarefas [Devin] (nenhuma antes do servidor)

- **12a:** Room (versão nova + migração + testes) e DTO/sync de participantes e partes.
- **12b** (12a): `ResumoViagem`, avisos de diária e widget contando a sua parte; testes.
- **12c** (12a): tela Grupo.
- **12d** (12a, 12c): "Pagou" e "Dividir entre" no Lançar gasto e no editar.
- **12e** (12a, 12d): tela Acerto, "Acertado" e Compartilhar.
- **12f** (12e): acessibilidade e testes instrumentados da fase.
- **12g** (12b): `ComparacaoViagens` contando a sua parte (regra 4 do plano) + teste.

## 4. Perguntas para o usuário (respondidas em 15/12: P1 não, saem juntos; P2 sim; P3 só na tela; P4 aprovados, ver §2.6)

- **P1 (fase 11):** o Android pode lançar o "Comparar viagens" **antes** do iPhone (a regra e os textos estão fechados aqui e não
  dependem de servidor)? Recomendo sim; o iPhone copia os mesmos textos depois.
- **P2 (fase 12):** confirma que "Dividir com amigos" começa pelo servidor e só depois iPhone e Android? Recomendo sim.
- **P3 (fase 12):** a marca "Acertado" vale só na tela (some se os gastos mudarem) ou fica gravada e vai ao servidor? Recomendo só
  na tela na v1; o plano de 06/12 diz apenas "é só marcar".
- **P4 (fase 11):** aprovar os textos da §2.1 (estado vazio, "Usar", frases de dias acima da diária).
