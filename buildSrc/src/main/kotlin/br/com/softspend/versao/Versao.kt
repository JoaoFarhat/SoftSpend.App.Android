package br.com.softspend.versao

/**
 * `versionCode = MAJOR*1_000_000 + MINOR*10_000 + PATCH*100 + REBUILD`
 * (docs/lancamento-play-store.md §3): um número só, sempre crescente — a Play
 * recusa repetido. MINOR e PATCH vão de 0 a 99; REBUILD de 1 a 99 (o reenvio
 * da mesma versão). O mesmo arquivo alimenta o `app/build.gradle.kts` e o
 * `VersaoTest` (o diretório entra no sourceSet de teste do app).
 */
fun calcularVersionCode(major: Int, minor: Int, patch: Int, rebuild: Int): Int {
    require(major in 1..2000) { "MAJOR fora de 1..2000: $major; o limite evita estouro do Int no versionCode" }
    require(minor in 0..99) { "MINOR fora de 0..99: $minor" }
    require(patch in 0..99) { "PATCH fora de 0..99: $patch" }
    require(rebuild in 1..99) { "REBUILD fora de 1..99: $rebuild" }
    return major * 1_000_000 + minor * 10_000 + patch * 100 + rebuild
}
