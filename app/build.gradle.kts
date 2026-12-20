import br.com.softspend.versao.calcularVersionCode
import org.gradle.api.tasks.testing.Test
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// Chave de envio da Play Store, nunca no Git: variável de ambiente ou entrada
// no `~/.gradle/gradle.properties` (o README explica como gerar a chave). Sem
// as quatro definidas, o release segue com a chave de debug para o CI compilar
// — a loja só aceita o app assinado com a de envio.
val chaveDeEnvio = listOf(
    "SOFTSPEND_UPLOAD_KEYSTORE",
    "SOFTSPEND_UPLOAD_KEYSTORE_SENHA",
    "SOFTSPEND_UPLOAD_KEY_ALIAS",
    "SOFTSPEND_UPLOAD_KEY_SENHA",
).associateWith { (System.getenv(it) ?: findProperty(it)?.toString())?.takeIf(String::isNotBlank) }
val chaveDeEnvioCompleta = chaveDeEnvio.values.all { it != null }
if (!chaveDeEnvioCompleta && chaveDeEnvio.values.any { it != null }) {
    logger.warn("Assinatura do release incompleta, faltam: ${chaveDeEnvio.filterValues { it == null }.keys}. O release sai com a chave de debug.")
}

// Versão da loja (docs/lancamento-play-store.md §3): os quatro números moram
// no `version.properties` da raiz; trocar de versão é um PR que só mexe nele.
// Nada de GITHUB_RUN_NUMBER: o mesmo commit gera sempre o mesmo versionCode.
val arquivoDeVersao = Properties().apply {
    rootProject.file("version.properties").reader().use { load(it) }
}
fun numeroDeVersao(chave: String) = arquivoDeVersao.getProperty(chave)?.trim()?.toIntOrNull()
    ?: throw GradleException("$chave ausente ou inválida em version.properties")
val versaoMajor = numeroDeVersao("MAJOR")
val versaoMinor = numeroDeVersao("MINOR")
val versaoPatch = numeroDeVersao("PATCH")
val versaoRebuild = numeroDeVersao("REBUILD")

android {
    namespace = "br.com.softspend.app"
    compileSdk = 36

    signingConfigs {
        if (chaveDeEnvioCompleta) {
            create("release") {
                storeFile = file(requireNotNull(chaveDeEnvio["SOFTSPEND_UPLOAD_KEYSTORE"]))
                storePassword = chaveDeEnvio["SOFTSPEND_UPLOAD_KEYSTORE_SENHA"]
                keyAlias = chaveDeEnvio["SOFTSPEND_UPLOAD_KEY_ALIAS"]
                keyPassword = chaveDeEnvio["SOFTSPEND_UPLOAD_KEY_SENHA"]
            }
        }
    }

    defaultConfig {
        applicationId = "br.com.softspend.app"
        minSdk = 26
        targetSdk = 36
        versionCode = calcularVersionCode(versaoMajor, versaoMinor, versaoPatch, versaoRebuild)
        versionName = "$versaoMajor.$versaoMinor.$versaoPatch"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    bundle {
        language {
            enableSplit = false
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // Mesmo endereço do iOS em produção (APIEnvironment.production,
            // Models/Enums/APIEnvironmentEnum.swift). Debug e release iguais
            // até existir um staging separado.
            buildConfigField("String", "BASE_URL", "\"https://softspend.com.br\"")
        }
        release {
            buildConfigField("String", "BASE_URL", "\"https://softspend.com.br\"")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Sem as quatro SOFTSPEND_UPLOAD_* definidas, assina com a de debug
            // só para o build sair (CI e desenvolvimento).
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            // Símbolos nativos no AAB (docs/lancamento-play-store.md §4): o ML
            // Kit traz .so próprias; sem eles o Android vitals sai ilegível.
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        // O Robolectric precisa do manifesto mesclado (a atividade do ui-test-manifest) nos testes de tela.
        unitTests.isIncludeAndroidResources = true
    }
    sourceSets {
        named("test") {
            // O VersaoTest exercita a mesma `calcularVersionCode` que este
            // script usa; o arquivo mora no buildSrc, único lugar comum aos dois.
            java.srcDir(rootProject.file("buildSrc/src/main/kotlin"))
        }
    }
}

// Banco no aparelho (fase 3a, docs/sync-android.md §2): o schema de cada versão
// vai para `app/schemas/` e entra no Git. Nunca `fallbackToDestructiveMigration`:
// toda versão nova tem `Migration` escrita e testada.
room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    // Rede e sessão (fase 2a): o mesmo par do Safeel Android.
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    // Banco no aparelho (fase 3a).
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    // Comprovante (fase 5a): leitura no aparelho sem internet (modelo embutido, D3) e o EXIF da foto.
    implementation(libs.mlkit.text.recognition)
    implementation(libs.androidx.exifinterface)
    // Câmera própria do comprovante (fase 5b): a foto fica em memória, nunca vira arquivo (D4).
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    // Widget "hoje" (fase 9c): Glance, sobre o Compose que o app já usa.
    implementation(libs.glance.appwidget)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.work.runtime.ktx)
    // Bloqueio do app (digital, rosto ou senha do celular): o BiometricPrompt
    // vive num fragmento, então a MainActivity é uma FragmentActivity.
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso)
    // MigrationTestHelper do MigracaoTest instrumentado; o plugin do Room já põe
    // `app/schemas` nos assets do androidTest.
    androidTestImplementation(libs.room.testing)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

// O teste de isolamento da fase 10e lê o APK release final; subir os testes de
// debug monta o release antes (na mesma chamada os dois `assemble*` saem já prontos).
// O Robolectric segura recursos de tela no mesmo processo dos testes; 2 GB dão
// folga para a suíte inteira sem reiniciar a JVM a cada classe.
tasks.withType<Test>().configureEach {
    if (name == "testDebugUnitTest") {
        dependsOn("assembleRelease")
        maxHeapSize = "2g"
    }
}
