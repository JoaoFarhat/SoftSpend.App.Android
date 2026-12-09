#!/usr/bin/env bash
set -euo pipefail

falha() {
  echo "Erro: $*" >&2
  exit 1
}

exigir_variavel() {
  local nome="$1"
  if [ -z "${!nome:-}" ]; then
    falha "a variável de ambiente $nome é obrigatória"
  fi
}

exigir_variavel SOFTSPEND_AAB
exigir_variavel SOFTSPEND_UPLOAD_KEYSTORE
exigir_variavel SOFTSPEND_UPLOAD_KEYSTORE_SENHA
exigir_variavel SOFTSPEND_UPLOAD_KEY_ALIAS

[ -f "$SOFTSPEND_AAB" ] || falha "AAB não encontrado: $SOFTSPEND_AAB"
[ -f "$SOFTSPEND_UPLOAD_KEYSTORE" ] || falha "keystore não encontrado: $SOFTSPEND_UPLOAD_KEYSTORE"
command -v keytool >/dev/null 2>&1 || falha "keytool não está no PATH"
command -v jarsigner >/dev/null 2>&1 || falha "jarsigner não está no PATH"

extrair_sha256() {
  printf '%s\n' "$1" |
    sed -n 's/^[[:space:]]*SHA256:[[:space:]]*//p' |
    head -n 1 |
    tr -d '[:space:]' |
    tr '[:lower:]' '[:upper:]'
}

if ! saida_jarsigner="$(jarsigner -verify "$SOFTSPEND_AAB" 2>&1)"; then
  printf '%s\n' "$saida_jarsigner" >&2
  falha "jarsigner não conseguiu verificar o AAB"
fi

if printf '%s\n' "$saida_jarsigner" | grep -qi 'unsigned'; then
  falha "o AAB não está assinado (a saída do jarsigner contém 'unsigned')"
fi

if ! saida_aab="$(keytool -printcert -jarfile "$SOFTSPEND_AAB" 2>&1)"; then
  printf '%s\n' "$saida_aab" >&2
  falha "keytool não conseguiu ler o certificado do AAB"
fi

sha256_aab="$(extrair_sha256 "$saida_aab")"
[ -n "$sha256_aab" ] || falha "não foi possível extrair o SHA-256 do certificado do AAB"

if ! saida_keystore="$(
  printf '%s\n' "$SOFTSPEND_UPLOAD_KEYSTORE_SENHA" |
    keytool -list -v \
      -keystore "$SOFTSPEND_UPLOAD_KEYSTORE" \
      -alias "$SOFTSPEND_UPLOAD_KEY_ALIAS" 2>&1
)"; then
  printf '%s\n' "$saida_keystore" >&2
  falha "keytool não conseguiu ler a chave de envio no keystore"
fi

sha256_keystore="$(extrair_sha256 "$saida_keystore")"
[ -n "$sha256_keystore" ] || falha "não foi possível extrair o SHA-256 do certificado da chave de envio"

if [ "$sha256_aab" != "$sha256_keystore" ]; then
  echo "Erro: o certificado do AAB não é o da chave de envio" >&2
  echo "SHA-256 do AAB: $sha256_aab" >&2
  echo "SHA-256 da chave de envio: $sha256_keystore" >&2
  exit 1
fi

echo "Assinatura do AAB confere com a chave de envio"
echo "SHA-256 do certificado: $sha256_aab"
