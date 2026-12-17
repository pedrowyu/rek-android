# Beta 21 — Limpar ruído (IA) com MossFormer2

Estado: **não validada em aparelho** até o Pedro testar no Galaxy A54. Build: Actions › REK alpha build › Run workflow na branch feature/mossformer2-limpeza (o workflow só dispara em push na main/dispatch).
(Beta 20 foi validada pelo Pedro no A54 em 2026-12-15.)

## O que é

DeepFilterNet3/GTCRN limpam a voz ao vivo, mas em gravação solo ainda sobra ruído. A Beta 21
adiciona uma limpeza **offline pós-gravação** com o **MossFormer2_SE_48K** (ClearerVoice-Studio,
Alibaba SLAB), aplicada **somente à trilha do microfone**. Áudio interno (jogo, voice chat do
Roblox, amigos, call) não passa pelo modelo e entra na remixagem intocado. Denoisers não são
empilhados: o MossFormer2 roda sobre a voz **original** (antes do DeepFilter/GTCRN) e substitui
o denoise ao vivo na cópia limpa; ganho/AGC/limiter são os mesmos da trilha tratada.

## Fluxo

1. A gravação original salva na galeria imediatamente, como antes. Nada muda no ato de gravar.
2. Na Galeria, abrir um vídeo → **Limpar ruído (IA)**.
3. **Prévia de 15 s** (trecho com mais voz): ouvir original × limpo, já na mistura final.
4. Confirmar → job em segundo plano (foreground service, cancelável, com progresso) gera
   `REK_<data>_limpo.mp4` em Filmes › REK. O original nunca é modificado nem apagado.

Para isso, gravações novas guardam um sidecar `<id>_tracks.properties` em
`filesDir/recordings` com trilhas, offsets e volumes usados. Gravações anteriores à Beta 21 são
encontradas pelo nome dos arquivos WAV, com volumes padrão (a tela avisa). Se a trilha de voz
separada não existir mais no app, a limpeza é recusada com explicação — sem simular separação.

## Modelo: download opcional, nunca embutido

- Pesos: MossFormer2_SE_48K, Alibaba SLAB / ClearerVoice-Studio, **Apache-2.0**
  (checkpoint oficial `alibabasglab/MossFormer2_SE_48K`).
- Arquivo baixado: exportação ONNX INT8 publicada em
  `huggingface.co/ipsilondev/MossFormer2-SE-48K-ONNX`, revisão fixada
  `40dd49e2d52152d08e5a09a63a5d9465e6bf6329`, 94.268.636 bytes,
  SHA-256 `2f98c2b3d16cd30f9367181a4328a813a5455121267138836f25218467957b54`.
  O app verifica tamanho e SHA-256 antes de aceitar; download parcial/corrompido é apagado.
- O download só acontece quando o usuário toca em baixar (Ajustes › Microfone e IA); dá para
  apagar o modelo depois. Nenhum áudio sai do aparelho. Permissão INTERNET existe só para isso.
- Créditos também na tela de ajustes. DeepFilterNet3/GTCRN continuam do Poise (MIT).

## Implementação

- ONNX Runtime Android 1.20.0 (arm64-v8a). Grafo fixo: entrada `fbanks` [1,496,180],
  saída `mask` [1,496,961] — janela de 4 s a 48 kHz.
- Front-end em Kotlin puro (`MossFormerDsp`): fbank Kaldi 60 mel (frame 40 ms, shift 8 ms,
  Hamming, dither 1.0 no domínio ×32768, remoção de DC, pré-ênfase 0,97) + delta + delta-delta;
  STFT/iSTFT FFT 1920, hop 384, Hamming, 961 bins; máscara real multiplica a magnitude.
- Janelas de 4 s a cada 3 s, crossfade raised-cosine de 1 s, streaming por arquivo (só uma
  janela + overlap na memória), cancelável entre janelas.
- Remixagem reusa `Mp4Audio.join`: vídeo copiado do MP4 final, voz limpa + trilha interna
  original, mesmos volumes/ducking/balanceamento da gravação.

## Limitações honestas

- Tempo de limpeza no A54 ainda não medido; modelo é pesado (55M parâmetros) e pode esquentar.
- Só limpa gravações cujas trilhas separadas ainda estão no app.
- Qualidade do front-end Kotlin vs. referência PyTorch precisa de validação auditiva do Pedro
  (prévia A/B existe para isso); testes unitários cobrem FFT/STFT/fbank/janelas, não o modelo.
