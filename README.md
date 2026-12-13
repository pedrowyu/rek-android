# REK — Record. Relive. Repeat.

Gravador de tela Android em desenvolvimento, inspirado na experiência do Glip e no motor de áudio do [Poise Android](https://github.com/chabandou/poise-android).

**Estado:** Alpha experimental — código de tela, microfone, DSP e mixer implementado. A compilação e a captura durante chamadas precisam ser validadas. Consulte [Alpha 03–06](docs/ALPHA-03-06.md).

## Prioridade
Samsung Galaxy A54 (SM-A546E), Android 16 / One UI 8.5, fone com fio, Discord e WhatsApp. Compensar a voz baixa do usuário na gravação sem alterar o áudio da chamada. Capturar apenas fontes autorizadas pelo Android e com ciência dos participantes.

## Código
A base original foi importada em `android/`, fixada no commit upstream `2014cd0d06b2effa24b1ab1c95013f785f38dc80`. Preservar avisos, modelos e créditos. O APK de referência do Poise não é REK; o workflow REK alpha build compila o app independente.

## Desenvolvimento
Após a importação: JDK 17, Android SDK 34, NDK e CMake 3.22.1. Execute `cd android && ./gradlew assembleDebug`. A aba Actions disponibilizará artefatos apenas após build bem-sucedido.

Veja [ROADMAP.md](ROADMAP.md), [plano de testes](docs/CALL-TEST.md) e [licença](LICENSE).