# Beta 22 — Mixer de áudio estilo OBS

Estado: **não validada em aparelho** até o Pedro testar no Galaxy A54. Branch
`feature/mixer-audio` a partir de `feature/mossformer2-limpeza` (Beta 21, PR #1, não mergeada),
para testar mixer + limpeza juntos. Draft PR próprio; merge só depois da validação dele.

## O que é

Mixer ao vivo durante a gravação, igual OBS: cada canal tem barrinha VU
(verde abaixo de -12 dB, amarela até -3 dB, vermelha acima), marcador de pico branco que
segura o ponto mais alto por 2 s e depois cai, lâmpada de clip que fica acesa 3 s depois de
estourar (-1 dB ou mais), slider de volume e botão de mute. O nível mostrado é pós-fader
(depois do slider), como no OBS: subir o slider aproxima a barrinha do vermelho.

## Canais por modo (honesto)

A captura atual tem **duas trilhas reais em todos os modos**, então o mixer tem dois canais:

| Modo | Canal 1 | Canal 2 |
|---|---|---|
| Solo (só mic) | Minha voz | — (sem áudio interno) |
| Gameplay sem Shizuku | Minha voz | Áudio interno (jogo) |
| Discord com Shizuku | Minha voz | Jogo + call (amigos) |
| Discord sem Shizuku | Minha voz (pode vir silenciada) | Áudio interno (jogo; call não entra) |

Jogo e call **não são trilhas separadas hoje**: a captura de playback do Android e o loopback
do Shizuku entregam os dois já misturados numa trilha interna só. Fingir um terceiro canal
"Call" seria simulação; separar de verdade exigiria outra captura no shell (trabalho futuro).

## Onde fica

- **Aba Gravar**, durante a gravação: card "Mixer ao vivo" com os dois canais completos.
- **Painel flutuante**: botão ≡ abre o mixer compacto (barrinha, −/+, % e mute por canal)
  por cima do jogo. Minimizar ou deixar invisível esconde o mixer junto; o modo invisível
  da Beta 19 não muda.

## Interação com o que já existia

- Reusa os volumes existentes (`voiceLevel`/`gameLevel`/`masterLevel`); nenhum sistema novo
  de volume. Os sliders de Ajustes › Volumes continuam valendo e ficam em sincronia.
- **Equilíbrio automático (Beta 17)**: mexer no slider da voz durante a gravação desliga o
  automático **naquela gravação** (ajuste manual prevalece). O slider de jogo/call e os mutes
  não desligam o automático.
- **Mute da voz** é o mute de gravação que já existia (zera a trilha, amigos não são afetados).
  **Mute do jogo/call** é novo: zera o canal na mixagem final.
- Volumes e mutes finais vão para o sidecar de trilhas da Beta 21, então a limpeza
  MossFormer2 remixa igual ao vídeo original.
- Picos são picos reais de amostra de cada trilha, medidos ao vivo (mic do app, mic Shizuku,
  playback e loopback Shizuku), lidos a cada tick de 250 ms do estado.

## Limitações honestas

- Sem canal separado de call (ver tabela acima).
- A barrinha atualiza no ritmo do estado (250 ms); o pico segurado e a lâmpada de clip
  compensam estouros curtos entre atualizações.
- O nível pós-fader não inclui o ganho do equilíbrio automático (só conhecido no fim) nem o
  volume geral; o vermelho indica risco no canal, e a saturação suave da mixagem continua
  segurando o arquivo final.
- Nada validado em aparelho ainda: qualidade do ajuste, sincronia dos sliders do painel e
  comportamento em call real precisam do teste do Pedro no A54.

## Atualização pós-teste do Pedro (2026-12-16)

Pedro testou e reportou: barrinhas meio travadas e pedido para separar jogo e call.

### Fluidez

- Picos por trilha agora são publicados a cada ~50 ms (20 Hz) num fluxo próprio
  (`MicService.mixerLevels`); o estado geral continua a 250 ms.
- No app, a barrinha anima por frame (~60 fps) com suavização estilo OBS (ataque
  instantâneo, queda de 30 dB/s); pico segurado e lâmpada de clip continuam corretos.
- No painel flutuante, as barrinhas atualizam a cada 50 ms enquanto o mixer está
  aberto e visível; fechar/minimizar/invisível para o ticker.

### Jogo e call separados (tentativa com fallback)

Com Shizuku no Android 14+, o shell agora tenta registrar **uma** AudioPolicy com
**dois** mixes loopback de usages disjuntos: call só `VOICE_COMMUNICATION`, jogo
`MEDIA/GAME/UNKNOWN`. Se funcionar, são três trilhas reais (voz / call / jogo) e o
mixer mostra três canais com slider e mute próprios; ducking abaixa só o jogo,
equilíbrio automático compara voz × call, e o sidecar guarda a trilha da call para a
limpeza MossFormer2 remixar igual.

Se qualquer etapa falhar (registro, sink, início da captura), cai automaticamente
para o canal combinado "Jogo + call" da Beta 22 original, com o motivo no
diagnóstico. Sem Shizuku, continua canal único de jogo.

**Não confirmado em aparelho ainda**: sink inicializado mas silencioso, vazamento
entre canais (app marcando usage errado), eco/volume dobrado no fone e sincronia
call × jogo em pausa/gravação longa só o teste no A54 diz. Diagnóstico esperado em
call + jogo: label `mic + call + game` e `split=1`.

## Correção do mute (teste do Pedro, 2026-12-16)

Pedro reportou que a separação jogo/call captava normal, mas "o mute em si não tá
pegando". Causa: o mute de jogo/call só era lido uma vez, na hora de finalizar — mutar
no meio da gravação e desmutar antes de parar deixava a trilha inteira audível no MP4
(só valia o estado do botão no fim). A barrinha refletia o mute, mas o vídeo não.

Correção: cada toque de mute (voz, call, jogo e canal combinado; no app e no painel
flutuante) é registrado com o instante na linha do tempo da gravação (pausas excluídas).
A mixagem final silencia exatamente os trechos mutados de cada canal e desmutar restaura
o volume do slider dali em diante. Os trechos vão para o sidecar de trilhas, então a
limpeza MossFormer2 e o preview A/B silenciam as mesmas partes. As trilhas capturadas
continuam intactas.

Importante: mutar continua valendo **só para a gravação**. O Pedro continua ouvindo o
jogo e a call no fone, e os amigos continuam ouvindo ele; o silêncio aparece no vídeo
final. Isso agora está escrito no card do mixer.

Reteste no A54: gravar com jogo + Discord, mutar a Call por ~10 s e desmutar, mutar o
Jogo por ~10 s e desmutar, mutar a voz falando; parar e conferir no MP4 da galeria que
cada canal some só no trecho mutado e volta depois. Repetir mutando pelo painel
flutuante e deixando um canal mutado até o fim.

## Painel flutuante faixa lateral (prévia C)

Pedro escolheu a **prévia C** entre as prévias A (compacto expandido), B (abas) e
C (faixa lateral) em 2026-12-16. O painel flutuante vira uma faixa vertical estreita
encostada na borda: REC + tempo, Pausar/Retomar, Voz (mute rápido, com estado
Mudo/atenção), Mixer, Invisível e Parar, com ícone e rótulo. Tocar em Mixer abre o
cartão do mixer ao lado da faixa, pelo lado de dentro da tela (3 canais com split,
2 no fallback combinado; barrinha fluida, −/+, % e mute por canal, com a automação
de mute por trecho). Arrastar pelo REC/tempo troca de lado (esquerda/direita) e
reposiciona na vertical para não brigar com os botões de ação dos jogos; lado e
posição ficam salvos e a faixa é recolocada dentro da tela ao girar
(retrato/paisagem). Tocar no REC/tempo minimiza para a bolha; o modo invisível da
Beta 19 continua igual (transparente, toque revela, segundo toque abre) e nada do
painel aparece no vídeo gravado. Fechar o mixer, minimizar ou ficar invisível para
o ticker das barrinhas.


## Painel C — correção e ajustes (2026-12-17)

Relato do Pedro no A54: mixers funcionando normal, painel bugado — arrastar a faixa para
o lado esquerdo crashava o app; pediu faixa menor, botão Invisível perto do REC e abrir/
fechar o painel pela notificação, com Parar, Pausar e Abrir painel.

- **Crash**: `snap()`/toque reordenavam os filhos do overlay (`removeAllViews` + re-add)
  de forma síncrona dentro do próprio handler de toque da alça REC/tempo, desanexando a
  view tocada no meio do gesto. Agora snap/toque rodam depois do dispatch do toque
  (`view.post`), e `orderChildren()` não desanexa nada quando a ordem já está certa.
- **Menor**: faixa de 64dp para 52dp, botões de 42dp para 34dp, fontes/paddings menores;
  cartão do mixer estreitado junto (barrinha 64dp → 52dp). Toque continua confortável e
  os rótulos legíveis.
- **Ordem**: REC/tempo, **Invisível**, Pausar, Voz, Mixer, Parar.
- **Notificação**: ações Parar, Pausar/Continuar e Abrir painel/Fechar painel. Abrir
  restaura a faixa visível mesmo se estava minimizada, invisível ou fechada (e cria o
  overlay na hora se ele não subiu com a gravação, havendo permissão); fechar esconde o
  overlay inteiro sem parar a gravação. O Android mostra no máximo 3 ações, então o
  mutar-voz da notificação saiu — ele continua no painel e no mixer.
