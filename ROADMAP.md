# Roadmap

- [ ] Fase 1: importar o Poise de forma reproduzível, preservar licença e modelos, compilar e executar testes unitários.
- [ ] Fase 2: protótipo de diagnóstico de áudio: microfone, playback permitido, roteamento e silenciamento pelo Android. Medir RMS/picos com fone com fio, fora e dentro de chamadas, sem alterar o roteamento do Discord/WhatsApp.
- [ ] Fase 3: MediaProjection, MediaCodec e MediaMuxer; MP4 1080p/60 quando suportado; gravação em primeiro plano com consentimento.
- [ ] Fase 4: DeepFilterNet3/GTCRN, ganho, AGC, limitador, mixagem e sincronização. Preservar som do jogo por padrão. Sem prometer faixas de call separadas.
- [ ] Fase 5: REK em Compose, pt-BR/en, preto AMOLED e degradê azul/ciano. Identidade visual em docs/BRAND.md.
- [ ] Fase 6: galeria, replay, facecam, ajustes avançados e releases.

Sem root, anúncios, telemetria ou contorno de segurança. Não declarar compatibilidade sem teste em dispositivo real. Acessibilidade não concede acesso genérico ao downlink VoIP. Avaliar requisitos de uso legítimo e distribuição antes de implementar qualquer serviço de acessibilidade.