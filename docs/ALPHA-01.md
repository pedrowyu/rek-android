# REK alpha 01 — laboratório de microfone

O APK usa applicationId com.rek.android e não substitui o Poise. O namespace original permanece para compatibilidade JNI. O launcher do REK não ativa serviços antigos, não solicita internet e não altera o roteamento/volume do sistema.

Testar primeiro fora de call e depois durante Discord e WhatsApp, com consentimento. Escolher Off para diagnóstico puro, depois DF3 ou GTCRN. Iniciar o teste com o app visível, ir à chamada, retornar ou parar pela notificação. O teste encerra automaticamente após 10 minutos. Compartilhar os WAVs original/tratado para comparar. Arquivos ficam no armazenamento privado do app; apagar pelo botão ou desinstalar. Modelos podem introduzir atraso (DF3 32 ms). O ganho é limitado por pico e o AGC é experimental. Os dBFS são RMS por frame, não uma medida de loudness integrada. Silenciamento indica política do Android e não pode ser corrigido por ganho.

Não é um gravador de tela. Não captura playback ou áudio remoto. Não usa AccessibilityService. Compatibilidade real ainda não confirmada. Ícone vetorial provisório inspirado na identidade aprovada; não é o arquivo final da logo. Build e testes devem passar no Actions antes de instalar.

Referência: https://developer.android.com/media/platform/sharing-audio-input
