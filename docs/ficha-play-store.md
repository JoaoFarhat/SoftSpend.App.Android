# Ficha da Play Store — textos prontos

Tarefa 10f. Textos do §6 de `docs/lancamento-play-store.md`, com a contagem de caracteres **feita por programa**
(`python`, `len()` sobre a string exata, contando quebras de linha na descrição completa). Estado: 08/12/2026.
Itens marcados com **(só se estiver na versão enviada)** dependem do que entrar na v1 e saem do texto se a fase não estiver nela.

## Campos da ficha

| Campo | Valor | Caracteres | Limite da Play |
| --- | --- | --- | --- |
| Nome do app | SoftSpend: gastos de viagem | 27 | 30 |
| Descrição curta | ver § "Descrição curta" abaixo — a do §6 tem 92 e **estoura** | 92 | 80 |
| Descrição completa | ver § "Descrição completa" abaixo | 1.385 | 4.000 |
| Categoria | Finanças | — | — |
| Etiquetas | Finanças pessoais; controle de despesas | — | até 5 etiquetas |
| E-mail de contato | suporte@softspend.com.br | 24 | obrigatório |
| Site | https://softspend.com.br | 24 | opcional |
| Países | Brasil | — | — |
| Preço | Grátis (com assinatura no app) **(só se estiver na versão enviada)** | — | — |
| Idioma | Português (Brasil) | — | — |

## Descrição curta

O texto do §6 tem **92 caracteres e passa do limite de 80**:

> Veja quanto ainda pode gastar hoje na viagem. Fotografe a nota e leve a prestação de contas.

**Proposta encurtada (79 caracteres, recomendada):**

> Veja quanto ainda pode gastar hoje na viagem. Fotografe a nota e preste contas.

**Alternativa (74 caracteres)**, se preferir manter a frase "prestação de contas" e abrir mão do gancho da foto:

> Veja quanto ainda pode gastar hoje na viagem e leve a prestação de contas.

## Descrição completa (1.385 caracteres; limite 4.000)

> Viajou a trabalho e precisa controlar quanto gastou da diária? O SoftSpend mostra, dia a dia, quanto você ainda pode gastar.
>
> Crie uma viagem com as datas e o valor da diária. O app divide o orçamento pelos dias e avisa quando você chega perto do limite do
> dia ou passa dele. O que sobra de um dia entra no saldo do seguinte.
>
> LANCE O GASTO DO JEITO MAIS RÁPIDO
> • Fotografe o comprovante: a leitura automática preenche valor, local, data e categoria. Você confere antes de salvar.
> • Lance à mão, em poucos toques.
> • Registre compras pelo atalho "Registrar gasto", sem abrir o app. **(só se estiver na versão enviada)**
> • Importe a fatura do cartão (PDF, OFX ou CSV) e veja quais compras já estão lançadas e quais faltam.
>
> TUDO ORGANIZADO PARA A PRESTAÇÃO DE CONTAS
> • Gastos por dia, por categoria e com a foto da nota guardada.
> • Exporte a viagem para enviar ao financeiro.
> • Funciona sem internet: você lança no modo avião e o app sincroniza quando a conexão volta.
> • Widget na tela inicial com o que ainda pode gastar hoje. **(só se estiver na versão enviada)**
>
> SEUS DADOS, SOB SEU CONTROLE
> • A foto da nota fica cifrada no seu celular.
> • A leitura por IA (Claude (Anthropic)) só acontece se você autorizar; você pode recusar e lançar à mão.
> • Sem anúncios e sem rastreamento.
> • Apague a conta quando quiser, no próprio app (Perfil > Apagar conta).
>
> Termos de Uso: https://softspend.com.br/termos
> Política de Privacidade: https://softspend.com.br/privacidade

As linhas "Registrar gasto" (fase 6b) e "Widget" (fase 9c) **saem** do texto se a fase não estiver na versão enviada (conferir no
dia). Se a fase 8 (assinatura) entrar, acrescentar o bloco "Assinatura" da `loja.md` do iPhone — adaptado ao Android — também com a
marca **(só se estiver na versão enviada)**; sem ela na v1, o bloco não entra e o texto acima já está coerente (não promete
assinatura).

## Acesso ao app (Console → Conteúdo do app → Acesso ao app)

Selecionar **"Partes do app são restritas"** e informar a conta de demonstração (a mesma do iPhone, `criar_conta_demo`, id em
`ACESSO_LIBERADO_USUARIOS`). Texto para o campo de instruções de acesso:

> Para avaliar o app, entrem com a conta de demonstração abaixo na tela de login:
> E-mail: `<e-mail da conta de demonstração>`
> Senha: `<senha — preencher só no Console; nunca neste repositório>`
> Depois de entrar, a tela Início mostra a viagem de exemplo. Os dados desta conta podem ser apagados a qualquer momento.

O texto acima tem **311 caracteres** já com os marcadores `<e-mail …>` e `<senha …>` incluídos (a contagem final depende do
tamanho real do e-mail e da senha, preenchidos só no Console).

A senha da conta de demonstração fica **só no Console e no gerenciador de senhas** — nunca neste repositório nem em nenhum arquivo
do Git.

## Como a contagem foi feita

```bash
python - <<'EOF'
nome = "SoftSpend: gastos de viagem"
curta = "Veja quanto ainda pode gastar hoje na viagem. Fotografe a nota e leve a prestação de contas."
curta_nova = "Veja quanto ainda pode gastar hoje na viagem. Fotografe a nota e preste contas."
# descrição completa: texto do bloco acima, unido por \n, com as marcações "(só se estiver na versão enviada)" removidas
print(len(nome), len(curta), len(curta_nova))
EOF
```

Resultados: nome 27/30; descrição curta original 92/80 (**estoura** → usar a proposta de 79 ou a alternativa de 74); descrição
completa 1.385/4.000 (contando `\n`; sem as quebras, 1.361 — em ambos os casos dentro do limite).
