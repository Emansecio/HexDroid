# HexDroid

Aplicativo Android nativo de ditado Push-to-Talk 100% offline (Kotlin + Jetpack Compose + Rust ARM64 SIMD JNI com TinyASR, Silero VAD, TinyLID e TinyPar).

Mantém uma bolha flutuante leve sobre qualquer aplicativo, digita em tempo real enquanto você fala sem roubar o foco do teclado e cola diretamente no campo aberto via `AccessibilityService` (com fallback automático para a área de transferência).

## Recursos principais

- **100% offline em ARM64**: modelos quantizados integrados (`en-es-it-pt`, Silero VAD, TinyLID e TinyPar) com execução nativa em big cores.
- **Baixo consumo em standby (~13 MB PSS)**: bolha flutuante em `View` nativa sem contexto Vulkan/Compose residente, hibernação automática dos pesos nativos e liberação imediata do `TinyLID` após a detecção do idioma.
- **Digitação ao vivo e capitalização contextual**: começa a transcrever enquanto você segura a bolha, aplica maiúscula no início de frase/parágrafo e continua em minúscula no meio de frases já digitadas.
- **Vocabulário pessoal e aprendizado automático**: reforça palavras salvas e correções (`errado = Certo`) direto na busca em feixe do TinyASR (fusão rasa Aho-Corasick em BPE) e memoriza termos frequentes automaticamente.
- **Gestos Push-to-Talk**: segure para falar, deslize para o lado interno para cancelar, deslize para cima para travar ou toque para alternar o modo travado.

## Download do APK

Baixe o APK Release ARM64 pronto (alinhado em páginas de 16 KB, Android 9+ / API 28+) na aba [Releases](https://github.com/Emansecio/HexDroid/releases/latest).

### Instalação via ADB

```bash
adb install -r HexDroid-v1.0.0-arm64.apk
```

### Permissão de Acessibilidade no Android 13+ / Samsung OneUI

Por ser instalado fora da Play Store, o Android restringe inicialmente o serviço de Acessibilidade:

1. Abra o **Hex** e conceda **Microfone** e **Sobrepor a outros apps**.
2. Toque em **Infos do App**, abra o menu `⋮` no canto superior direito e selecione **Permitir configurações restritas**.
3. Volte ao app e ative **Hex · Ditado Push-to-Talk** em **Acessibilidade → Aplicativos instalados**.

## Compilação a partir do código-fonte

### Pré-requisitos

- JDK 21
- Android SDK (API 36) + NDK 28.2.13676358
- Rust toolchain com alvo `aarch64-linux-android`

### 1. Clonar com submódulo nativo

```bash
git clone --recurse-submodules https://github.com/Emansecio/HexDroid.git
cd HexDroid
```

### 2. Compilar a biblioteca estática Rust (`libtinyasr.a`)

```bash
cd native/tinyasr
rustup target add aarch64-linux-android
cargo build --release --target aarch64-linux-android --features std
cd ../..
```

### 3. Executar testes, lint e gerar APK Release

```bash
./gradlew testDebugUnitTest lintDebug assembleRelease
```

O APK final será gerado em `app/build/outputs/apk/release/app-release.apk`.
