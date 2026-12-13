# REK — Record. Relive. Repeat.

Gravador de tela Android em desenvolvimento, inspirado na experiência do Glip e no motor de áudio do [Poise Android](https://github.com/chabandou/poise-android).

**Estado:** fase 1 — importação e compilação de referência. Ainda não é um gravador funcional. A captura de chamadas de terceiros não foi validada.

## Prioridade
Samsung Galaxy A54 (SM-A546E), Android 16 / One UI 8.5, fone com fio, Discord e WhatsApp. Compensar a voz baixa do usuário na gravação sem alterar o áudio da chamada. Capturar apenas fontes autorizadas pelo Android e com ciência dos participantes.

## Código
A base original ficará em `android/`, fixada no commit upstream `2014cd0d06b2effa24b1ab1c95013f785f38dc80`. Preservar avisos, modelos e créditos. O primeiro APK de referência, quando compilado, é Poise original, não REK; não o confundir com um APK do gravador.

## Desenvolvimento
Após a importação: JDK 17, Android SDK 34, NDK e CMake 3.22.1. Execute `cd android && ./gradlew assembleDebug`. A aba Actions disponibilizará artefatos apenas após build bem-sucedido.

Veja [ROADMAP.md](ROADMAP.md), [plano de testes](docs/CALL-TEST.md) e [licença](LICENSE).