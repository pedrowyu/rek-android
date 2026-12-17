# REK Beta 22 — primeira versão pública

**Record. Relive. Repeat.** Gravador de tela Android para gameplay e chamadas, com sua voz,
a call e o jogo em trilhas separadas.

## Destaques
- Mixer ao vivo estilo OBS: volume, pico, aviso de estouro e mute por canal (voz / call / jogo),
  no app e no painel flutuante. Mute silencia só o trecho mutado.
- Separação jogo × call com Shizuku (com canal combinado honesto quando o aparelho não separa).
- Painel flutuante lateral arrastável, modo invisível e controle pela notificação
  (Parar, Pausar/Continuar, Abrir/Fechar painel).
- Limpeza de ruído por IA (MossFormer2) pós-gravação, só na sua voz, com prévia de ~15 s;
  modelo opcional de ~94 MB baixado dentro do app. Original nunca é alterado.
- IA de voz ao vivo (DeepFilterNet3/GTCRN), balanceamento voz × call, galeria com player,
  PT-BR e inglês, sem conta/anúncio/telemetria/nuvem.

## Antes de instalar
- Android 10+, arm64. Para gravar call com sua voz, instale e ative o Shizuku (sem root);
  no Galaxy A54 ele é obrigatório para isso e precisa reativar após reiniciar o celular.
- Quem usava beta de teste: desinstale a antiga uma vez (chave de assinatura nova).
  Gravações na galeria não são apagadas.
- Beta validada no Galaxy A54 (Android 16); outros aparelhos podem variar. Avise quem
  estiver na call que você está gravando.

Problemas? Abra uma Issue com modelo do celular, Android e print do Diagnóstico.
