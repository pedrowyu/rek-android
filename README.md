# REK — Record. Relive. Repeat.

Gravador de tela Android feito para gameplay e chamadas: grava o jogo, a call e a sua voz
em trilhas separadas, com mixer ao vivo e limpeza de ruído por IA — tudo no aparelho.

> **Versão 4.0:** Smart Mic automático, modo híbrido opcional e orientação de gravação selecionável.
> Captura híbrida de voz validada pelo usuário no Roblox em um Galaxy A54 (Android 16); Discord funciona no modo normal. Em outros aparelhos o comportamento pode variar — veja [Limitações](#limitações-honestas).
>
> Site oficial: https://rek.pages.dev/

## Baixar e instalar

1. Baixe o APK na página de **Releases** deste repositório.
2. Abra o arquivo no celular e permita instalar de fontes desconhecidas quando o Android pedir.
3. Abra o REK e conceda as permissões que ele pedir (microfone, notificações, sobreposição
   para o painel flutuante).

Requer **Android 10 ou mais novo** e processador **arm64** (a maioria dos celulares atuais).

> Atualize sobre a versão oficial anterior (mesma assinatura). Betas assinadas com outra chave podem exigir reinstalação; faça backup antes.

## Recursos

- **Gravação de tela + áudio interno + microfone** em trilhas separadas, MP4 direto na galeria.
- **Call + jogo juntos**: com Shizuku, separa sua voz, a call (amigos) e o jogo em canais próprios.
- **Mixer ao vivo estilo OBS**: barrinhas de volume (verde/amarelo/vermelho), marca de pico,
  aviso de estouro, slider e mute por canal — no app e no painel flutuante. Mutar silencia
  só o trecho mutado no vídeo final.
- **Painel flutuante lateral** arrastável, com modo invisível (não aparece na gravação) e
  controle pela notificação: Parar, Pausar/Continuar, Abrir/Fechar painel.
- **Limpeza de ruído por IA (MossFormer2)**: depois de gravar, limpa só a sua voz, com prévia
  de ~15 s antes/depois. O original nunca é alterado; gera uma cópia `_limpo`.
- **IA de voz ao vivo** (DeepFilterNet3 / GTCRN, do Poise) e balanceamento automático
  voz × call.
- Galeria própria com player, português e inglês, tema vermelho e preto.
- Smart Mic automático; modo híbrido opcional com REK Control para a voz e Shizuku para áudio interno permitido.
- Orientação Automática (trechos nativos), Retrato ou Paisagem.

## Requisitos e Shizuku

- Para gravar **chamadas** (Discord/WhatsApp) com a sua voz junto, o REK usa o
  [Shizuku](https://shizuku.rikka.app/) — acesso de shell via depuração sem fio, **sem root**.
  No Galaxy A54 isso é obrigatório: sem Shizuku, o Android entrega silêncio no microfone
  durante chamadas. Em outros aparelhos pode variar.
- O Shizuku precisa ser reativado após reiniciar o celular (limitação dele, não do REK).
- Avise os participantes da chamada de que você está gravando.

## Modelo de limpeza (opcional)

O modelo MossFormer2 (~94 MB) **não vem no APK**: você baixa dentro do app, só se quiser,
em Ajustes › Microfone e IA (use Wi-Fi). O app confere o tamanho e o SHA-256 antes de
aceitar, e dá para apagar o modelo depois. A limpeza roda 100% no aparelho; pode levar
minutos e esquentar em gravações longas.

## Privacidade

Sem conta, sem anúncios, sem telemetria, sem nuvem. Nada é enviado para servidor nenhum.
A permissão de internet existe só para você baixar o modelo opcional de limpeza.

## Limitações honestas

- Testado de verdade no Galaxy A54; outros aparelhos/marcas podem se comportar diferente,
  principalmente na captura de call.
- Se o aparelho/app só entregar áudio misturado, jogo e call compartilham um canal só
  ("Jogo + call") — o REK mostra isso em vez de fingir separação.
- A limpeza por IA só funciona em gravações cujas trilhas separadas ainda estão no app,
  e pode deixar um pouco de ruído residual.
- Apps com DRM (streaming protegido) gravam tela preta — limitação do Android.

## Reportar problema

Abra uma **Issue** neste repositório com: modelo do celular, versão do Android, o que você
fez, o que aconteceu e, se der, print da aba Diagnóstico do REK. Não envie senhas nem tokens.

## Créditos e licenças

- Base de áudio e modelos DeepFilterNet3/GTCRN: [Poise Android](https://github.com/chabandou/poise-android)
  (chabandou), licença MIT — veja [LICENSE](LICENSE). Código importado no commit
  `2014cd0d06b2effa24b1ab1c95013f785f38dc80`, créditos preservados.
- MossFormer2_SE_48K: Alibaba SLAB / ClearerVoice-Studio, pesos Apache-2.0. O arquivo ONNX
  baixado é uma exportação INT8 de terceiro (`ipsilondev/MossFormer2-SE-48K-ONNX`, revisão
  fixada e hash verificado no app) — detalhes em [docs/BETA-21.md](docs/BETA-21.md).
- Inferência: ONNX Runtime (Microsoft, MIT). Shizuku: RikkaApps (Apache-2.0).
- Histórico de versões: [CHANGELOG.md](CHANGELOG.md).

## Desenvolvimento

JDK 17, Android SDK 34, NDK e CMake 3.22.1. `cd android && ./gradlew assembleDebug`.
O APK público de release é gerado pelo workflow de release com chave própria guardada
fora do repositório — veja [docs/RELEASE-PUBLICO.md](docs/RELEASE-PUBLICO.md).
