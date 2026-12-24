# REK 3.0 — login YouTube/Twitch/Kick corrigido (pronto pra push, NÃO validado)

Base: branch `feature/rek-3.0-live-studio` commit `c75b7c5`, lida só em texto.
Nada foi executado/buildado/testado aqui e nenhum segredo está nestes arquivos.
**Login NÃO está validado**: falta credencial real dos 3 provedores, domínio
HTTPS hospedado e teste em aparelho com conta real de cada plataforma.

## Arquivos (mesmos caminhos do repo, substituir/criar)

| Arquivo | O que muda |
|---|---|
| `tools/rek-auth/server.mjs` | refresh server-side, sessão longa, store cifrado, revogação, categoria, erros por código |
| `tools/rek-auth/server.test.mjs` | testes mockados: offline/consent, refresh, store sem texto puro, categoria Twitch/Kick, revogação |
| `tools/rek-auth/README.md` | operação, registro nos provedores, validação real obrigatória |
| `tools/rek-auth/.env.example` | nomes das variáveis (sem valores) |
| `android/.../rek/StudioAccounts.kt` | sessão persistente cifrada (AndroidKeyStore), erros por código, categoria |
| `android/.../rek/StudioAccountPanel.kt` | restaurar/renovar sessão, categoria, limites reais, mensagens por erro, desconectar revogando |
| `.github/workflows/rek.yml` | passa `vars.REK_AUTH_BASE_URL` pro build alpha |
| `.github/workflows/release.yml` | idem pro release |

Sem mudança: `rek-server-tests.yml` (já roda `node --check` + `node --test`
deste servidor), `build.gradle.kts` (já lê `REK_AUTH_BASE_URL` do ambiente),
recorder clássico, RTMP manual, TikTok manual.

## Incompatibilidades encontradas no c75b7c5 e corrigidas

1. **Google sem refresh token**: faltava `access_type=offline` +
   `prompt=consent`; o refresh (quando vinha) era descartado nos 3 provedores.
2. **Sessão de 10 min só em memória** (servidor e Android): fechar o app ou
   reiniciar o servidor deslogava. Agora: 30 dias idle deslizante / 90 dias
   teto, store AES-256-GCM no servidor (handle só como hash SHA-256),
   handle cifrado com AndroidKeyStore no aparelho, renovação transparente
   (`GET /v1/session` + prepare refrescam o access token no servidor,
   single-flight, rotação de refresh guardada, 401 força 1 refresh+retry,
   `invalid_grant` apaga e pede reconectar). Twitch valida token de hora em
   hora, como a Twitch exige.
3. **Desconectar não revogava**: agora revoga no provedor (Google `/revoke`,
   Twitch `/oauth2/revoke`, Kick `/oauth/revoke` com `token_hint_type`) e só
   então apaga; se o provedor não confirmar, o app avisa pra revogar manual
   nas configurações de apps conectados.
4. **Erros genéricos** ("não autorizou"): códigos estáveis do servidor
   (`reauth_required`, `scope_missing`, `live_not_enabled`, `no_channel`,
   `quota_exceeded`, `rate_limited`, `category_not_found`,
   `provider_not_configured`, `unsupported_ingest`...) com mensagem PT/EN
   específica; erro transitório não desloga, erro terminal limpa a sessão.
   Corpo de erro do provedor nunca é ecoado (pode conter chave).
5. **Twitch/Kick sem categoria**: campo opcional "nome exato"; servidor
   resolve Twitch `search/categories` → `game_id` e Kick
   `public/v2/categories` → `category_id`; nome errado = erro claro, em
   branco mantém a categoria atual. Título Twitch até 140 (antes cortava em
   100 calado).
6. **YouTube**: descrição até 5000 (antes cortava em 1000 calado), sem
   truncamento silencioso em nenhum campo, privacidade/kids obrigatórios
   mantidos, limpeza de broadcast/stream em falha mantida, prepare
   idempotente por 24 h (antes a idempotência morria com o processo).
7. **Kick**: identifica por `users` + canal do dono, usa URL retornada pela
   API (fallback só o ingest RTMPS global documentado), chave ausente =
   `scope_missing` em vez de destino inválido.
8. **Escopos conferidos** na resposta de token e, na Twitch, no
   `/oauth2/validate` (connect + horário). Callback trata `error=`
   (consentimento negado). `force_verify=true` na Twitch pra escolher a
   conta certa.
9. **Workflows não passavam `REK_AUTH_BASE_URL`**: build de CI sempre saía
   com login desligado. Agora vem de repository **variable** (valor público,
   não secret).
10. Editar título/descrição/categoria/privacidade/kids depois de preparar
    limpa o destino preparado (antes ficava destino velho liberado).

Limites assumidos e documentados: broker de **instância única** (arquivo
cifrado; escalar pede banco de verdade), categoria só por nome exato (sem
autocomplete), YouTube sem categoria (não pedida; padrão do canal), stream
key preparada fica cifrada no servidor por até 24 h pra retry idempotente.

## O que o Pedro precisa obter/configurar (nesta ordem)

### 1. Domínio + hospedagem HTTPS do broker
- [ ] Um subdomínio próprio, ex. `auth.SEU-DOMINIO` (o domínio precisa ser
      dele: a verificação do Google exige domínio verificado no Search
      Console + política de privacidade nele).
- [ ] Host que rode Node 20+ contínuo, com volume persistente e proxy HTTPS
      (certificado válido, HSTS) apontando pra `127.0.0.1:8788`.
      Cloudflare Pages/Workers **não** serve pra este servidor como está
      (processo Node + arquivo); precisa VPS/container/PaaS com disco.
- [ ] Proxy **sem log de query string/cookie/Authorization** (código OAuth e
      revogação Kick viajam em query), rate limit em `/v1/connect/*` e
      `/oauth/callback/*`, sem cache.
- [ ] Gerar no host a chave do store: `openssl rand -base64 32` →
      `REK_AUTH_STORE_KEY` no secret manager do host + backup separado da
      chave e do arquivo `REK_AUTH_STORE_PATH`. Perder a chave = todo mundo
      reconecta (nada além disso quebra).
- [ ] Página de política de privacidade (+ termos) no domínio, cobrindo:
      refresh token cifrado no servidor, retenção 30/90 dias, exclusão +
      revogação ao desconectar, stream key preparada cifrada por 24 h, nome
      do canal guardado, links de revogação das plataformas.
- [ ] No GitHub do repo: Settings → Secrets and variables → Actions →
      **Variables** → `REK_AUTH_BASE_URL` = `https://auth.SEU-DOMINIO`
      (sem barra no fim). Segredo de provedor **nunca** vai pro GitHub/APK.

### 2. Google Cloud (YouTube)
- [ ] Projeto no Google Cloud + ativar **YouTube Data API v3**.
- [ ] Google Auth Platform: branding (nome REK, e-mail de suporte, logo),
      audiência **External**, escopo único
      `https://www.googleapis.com/auth/youtube.force-ssl`.
- [ ] Cliente OAuth tipo **Web application**, redirect URI exata:
      `https://auth.SEU-DOMINIO/oauth/callback/youtube`
      (sem JavaScript origins). Guardar Client ID/Secret só no host.
- [ ] Em **Testing**: só test users listados conectam e o refresh token do
      Google expira em **7 dias** — sessão longa só depois de publicar.
- [ ] Publicar = verificação OAuth do Google (escopo sensível): domínio
      verificado no Search Console, privacidade/termos no domínio,
      justificativa do escopo, vídeo demo do consentimento + preparo da
      live. Sem isso, teto de usuários e aviso de app não verificado.
- [ ] Quota padrão do projeto é compartilhada por todos os usuários; quota
      maior exige o formulário de auditoria/quota do YouTube API Services.
- [ ] Canal de teste com live liberada (verificação por telefone; primeira
      liberação pode levar até 24 h).

### 3. Twitch Developer Console
- [ ] Conta Twitch com 2FA → registrar aplicação, tipo **Confidential**,
      nome único, categoria do app, redirect URI exata:
      `https://auth.SEU-DOMINIO/oauth/callback/twitch`
- [ ] Copiar Client ID + gerar Client Secret → só no host.
- [ ] Escopos não se configuram no console; o broker pede
      `channel:read:stream_key` + `channel:manage:broadcast`.

### 4. Kick Developer
- [ ] Conta Kick com **2FA ligado** → configurações de desenvolvedor → criar
      aplicação, redirect URI exata:
      `https://auth.SEU-DOMINIO/oauth/callback/kick`
- [ ] Copiar Client ID + Client Secret → só no host. Webhook não é
      necessário pra login/live (deixar vazio se for opcional).
- [ ] Escopos pedidos pelo broker: `user:read`, `channel:read`,
      `channel:write`, `streamkey:read` (PKCE S256 obrigatório no Kick).

### 5. Variáveis no host do broker (ver `tools/rek-auth/.env.example`)
`NODE_ENV=production`, `REK_AUTH_BASE_URL`, `REK_AUTH_STORE_PATH`,
`REK_AUTH_STORE_KEY`, `GOOGLE_CLIENT_ID/SECRET`, `TWITCH_CLIENT_ID/SECRET`,
`KICK_CLIENT_ID/SECRET`, `PORT` opcional. Provedor sem credencial responde
`provider_not_configured` e os outros seguem funcionando — dá pra ligar um
de cada vez. Conferir `GET /healthz` (`persistent:true` + provedores).

## Validação obrigatória antes de falar que funciona
CI verde nos testes mockados **não** valida provedor nenhum. Com conta real
de cada plataforma, live privada/não listada primeiro: conectar, conta
errada, negar consentimento, preparar com/sem categoria, categoria errada,
ingest RTMPS chegando de verdade na plataforma, encerrar, reabrir o app
(sessão restaurada), reiniciar o broker (sessão sobrevive), access token
expirado renovando sozinho, desconectar e conferir o grant sumindo nas
configurações da plataforma, revogar pela plataforma e o REK pedir
reconexão, privacidade/kids conferidos no YouTube Studio, e logs do proxy
sem código/token/cookie/stream key.
