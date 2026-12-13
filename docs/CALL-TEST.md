# Protocolo de validação REK Call

Dispositivo alvo: Galaxy A54 / Android 16 / One UI 8.5 / fone com fio.

Obter consentimento para gravar a sessão e avisar participantes. Usar conteúdo de teste conhecido. Registrar modelo do dispositivo, versão do sistema e aplicativo, fonte de captura, dispositivo roteado, estado de silenciamento, RMS e pico. Não guardar conteúdo privado nos logs.

1. Gravar fala de referência sem chamada (microfone e playback permitido).
2. Repetir no Discord em chamada de teste; depois no WhatsApp.
3. Comparar voz local, voz remota (se acessível) e som do jogo individualmente. Registrar indisponibilidade, não simular fontes.
4. Aplicar ganho inicialmente moderado e limitador apenas ao microfone capturado. Comparar nível, distorção e ruído antes/depois.
5. Validar que a chamada não muda de rota/volume e que os participantes ouvem o usuário normalmente.
6. Testar interrupções, encerramento de projeção e arquivo final.

Critério de sucesso inicial: fonte local audível e estável; se o Android entregar silêncio, exibir diagnóstico, não prometer recuperação. O gravador privilegiado da Samsung não comprova acesso equivalente por apps comuns.
## Beta 05
Compare each scenario with REK Control on and off. Send the shared diagnostic: it lists the source chain, silencing checks, restarts and padded milliseconds. "Silenced checks 0 / N" with audible mic RMS during a call is the evidence that call capture works on this device.
