# Lançamento público do REK — preparação e checklist

Nada aqui publica sozinho: repo continua privado e nenhuma release é criada até o Pedro aprovar.

## ⚠️ Assinatura: a chave de teste NÃO pode ir a público
- Hoje o APK de teste é assinado com `android/keystore/rek-test.keystore`, **commitada no repo**,
  com a senha escrita em `android/app/build.gradle.kts`. Se o repo abrir assim, qualquer pessoa
  baixa a chave e assina APKs como se fossem o REK (atualização falsa por cima do app instalado).
- Solução preparada: chave de **release nova e secreta**, fora do git. O Gradle já lê
  `android/keystore.properties` (ignorado pelo git); o workflow `release.yml` reconstrói esse
  arquivo a partir dos Secrets do GitHub e roda `assembleRelease` (minificado).
- Impacto: quem instalou beta de teste (inclusive o Pedro) desinstala e reinstala **uma vez**.
  Gravações em Filmes › REK ficam; dados internos do app (trilhas p/ limpeza, ajustes) se perdem.
- Depois de publicar com a chave nova, ela é para sempre: perder a chave = ninguém mais atualiza
  por cima. Guardar backup fora do GitHub também.

### Passo do Pedro: gerar a chave e cadastrar os Secrets (uma vez)
Num computador com JDK (ou peça ajuda para gerar e entregar o arquivo com segurança — nunca
mande senha/token em chat):
```
keytool -genkeypair -v -keystore rek-release.keystore -alias rek -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 rek-release.keystore   # copia a saída
```
No GitHub: repo › Settings › Secrets and variables › Actions › New repository secret, criar:
- `REK_KEYSTORE_BASE64` — saída do base64 acima
- `REK_KEYSTORE_PASSWORD` — senha da keystore
- `REK_KEY_ALIAS` — `rek`
- `REK_KEY_PASSWORD` — senha da chave

## ⚠️ Marca/logo
`docs/BRAND.md` registra: verificar autorização do símbolo derivado de Rabbitude antes de
distribuição pública. Decisão do Pedro antes de publicar: confirmar autorização, trocar o
símbolo, ou publicar assumindo o risco. O ícone atual do app é o coelho geométrico.

## Checklist para publicar (ordem)
1. [ ] Pedro aprova README, notas da release e nome da versão (manter "Beta 22"? tag `v0.1.0-beta22`).
2. [ ] Decidir o logo (acima).
3. [ ] Gerar chave de release + cadastrar os 4 Secrets + backup da chave fora do GitHub.
4. [ ] Mergear esta branch (README público, workflow de release, notas).
5. [ ] Rodar o workflow "REK release" manualmente e baixar o artefato `rek-release-apk`;
       instalar no A54 (desinstalando a beta de teste) e validar: abre, grava, mixer, painel.
6. [ ] Tornar o repo público (Settings › Danger Zone › Change visibility). Fica visível:
       todo o histórico de commits (inclui a chave de TESTE antiga — inofensiva após a troca,
       mas nunca reutilizar), docs internos de beta, CHANGELOG, issues/PRs. Conferir antes se
       há algo pessoal nos docs/commits que não deva ir a público.
7. [ ] Criar a Release com a tag aprovada, colar `docs/RELEASE-NOTES-beta22.md` e anexar o
       APK de release renomeado (ex.: `REK-0.1.0-beta22.apk`). Marcar como pre-release se
       mantiver "beta" no nome.
8. [ ] Testar o link público de download deslogado e a instalação limpa.

## Licenças conferidas
- Poise (base + DeepFilterNet3/GTCRN): MIT, copyright chabandou, LICENSE na raiz, créditos no README.
- MossFormer2 pesos: Apache-2.0; ONNX baixado é exportação de terceiro com revisão+hash fixados
  (docs/BETA-21.md) — declarado no README, sem redistribuir o modelo no repo/APK.
- ONNX Runtime MIT; Shizuku Apache-2.0; AndroidX/Compose Apache-2.0.

## Workflow de release (criar em .github/workflows/release.yml)
O conector não tem permissão de workflows (403), então este arquivo entra pela interface web do GitHub. Conteúdo pronto:

```yaml
name: REK release
# Manual only: builds the signed public APK from Secrets. Publishing the GitHub
# Release (tag + notes + APK) stays a human decision.
on:
  workflow_dispatch:
permissions:
  contents: read
jobs:
  release:
    runs-on: ubuntu-latest
    timeout-minutes: 40
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'
      - name: Install Android packages
        shell: bash
        run: |
          set -euo pipefail
          sdkmanager_bin="$(command -v sdkmanager || true)"
          if [[ -z "$sdkmanager_bin" ]]; then
            sdkmanager_bin="$(find "$ANDROID_HOME/cmdline-tools" -path '*/bin/sdkmanager' -type f | sort -V | tail -n 1)"
          fi
          test -x "$sdkmanager_bin"
          "$sdkmanager_bin" "platforms;android-34" "build-tools;34.0.0" "ndk;25.1.8937393" "cmake;3.22.1"
      - name: Restore release key from Secrets
        env:
          KEYSTORE_BASE64: ${{ secrets.REK_KEYSTORE_BASE64 }}
          KEYSTORE_PASSWORD: ${{ secrets.REK_KEYSTORE_PASSWORD }}
          KEY_ALIAS: ${{ secrets.REK_KEY_ALIAS }}
          KEY_PASSWORD: ${{ secrets.REK_KEY_PASSWORD }}
        shell: bash
        run: |
          set -euo pipefail
          test -n "$KEYSTORE_BASE64" || { echo "Missing REK_KEYSTORE_BASE64 secret"; exit 1; }
          printf '%s' "$KEYSTORE_BASE64" | base64 -d > "$RUNNER_TEMP/rek-release.keystore"
          {
            echo "storeFile=$RUNNER_TEMP/rek-release.keystore"
            echo "storePassword=$KEYSTORE_PASSWORD"
            echo "keyAlias=$KEY_ALIAS"
            echo "keyPassword=$KEY_PASSWORD"
          } > android/keystore.properties
      - name: Build signed release APK and unit test
        working-directory: android
        run: chmod +x gradlew && ./gradlew --no-daemon assembleRelease testDebugUnitTest
      - name: Verify signature
        shell: bash
        run: |
          set -euo pipefail
          apk="$(ls android/app/build/outputs/apk/release/*.apk | head -n1)"
          "$ANDROID_HOME/build-tools/34.0.0/apksigner" verify --print-certs "$apk"
          cp "$apk" "REK-$(grep -o 'versionName = "[^"]*"' android/app/build.gradle.kts | cut -d'"' -f2).apk"
      - uses: actions/upload-artifact@v4
        with:
          name: rek-release-apk
          path: REK-*.apk
          if-no-files-found: error
          retention-days: 30
```
