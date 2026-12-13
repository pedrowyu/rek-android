# Importação e compilação de referência

A primeira execução falhou na configuração do SDK: a ação setup-android tentou instalar o pacote obsoleto `tools`. O checkout upstream funcionou.

O workflow revisado importa a árvore Git original do Poise para `android/`, preservando executáveis, binários, pesos, testes, licença e documentação. O commit de origem é `2014cd0d06b2effa24b1ab1c95013f785f38dc80`. A árvore importada é comparada com a árvore de origem antes de fazer o push.

Apenas a etapa de importação tem permissão de escrita. A compilação roda em job separado com acesso de leitura, usando o SDK já instalado no runner. Não há execução de código upstream no job de importação.

O resultado da compilação precisa ser verificado na aba Actions. O APK gerado nesta fase ainda é o Poise de referência, não o gravador REK.
