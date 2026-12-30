# ANON Flex 3.17 — app + módulo (com.anon.flex)

App Android em português com UI WebView e módulo Xposed/LSPosed: mods e hooks (JSON/JS),
barra de vidro no Instagram (InstaGlass portado), repositórios de módulos (KernelSU, LSPosed
e o catálogo de módulos próprio), análise de APK, terminal e banner de anúncios.

- Site oficial / download: https://anonflex.surge.sh/ (https://anonflex.surge.sh/app.html)
- Release com APK assinado: https://github.com/OffModzKkkkj/anon-flex/releases
- Módulo KernelSU (pacote da casa, inclui o pack de ferramentas): https://github.com/OffModzKkkkj/anon-ksu
- Catálogo de módulos (app, módulos e mods): https://anonflex.surge.sh/mods.html (JSON: https://anonflex.surge.sh/mods.json)

## Instalar

1. Baixe o APK da release (v3.17, sha256 `77ff1b2e27092c741f6735010fdbe472108c78b4ef2acbd283003d729dd24004`).
2. Android 9+ (minSdk 28), targetSdk 28. Conceda root (Magisk/KernelSU/APatch).
3. LSPosed: ative `com.anon.flex` e marque os apps do escopo (ex.: Instagram).
4. KernelSU/APatch: ZygiskNext + LSPosed para o módulo Xposed.

## Estrutura

- `src/com/anon/flex/` — app + módulo Xposed (FlexEntry, IgPort, JsonHooks, GlassBar, FlexBridge, Repos...)
- `ui/` — interface (index.html, app.js, style.css) embutida pelo `gen_uiassets.py`
- `stubs/` — stubs da API Xposed para compilar sem o framework
- `res/`, `assets/` — recursos do APK
- `build.sh` — build (aapt2, javac/ecj, d8, apksigner)

## Build

Requer Android SDK build-tools (aapt2), `android.jar`, `r8.jar`, `apksigner.jar`, `rhino.jar` e JDK.
O build espera `libs/iglass-classes.dex` (dex do módulo InstaGlass original, `com.maciasdxv.igglass`,
de terceiros — NÃO redistribuído neste repositório) e o coloca como `classes2.dex`. O APK assinado
é gerado com a keystore do autor (não versionada).

## Licença

Código público para leitura. **Todos os direitos reservados** — ver `LICENSE`. Sem fork, cópia
ou redistribuição sem autorização do autor.

## Nota de publicação

Na primeira subida deste repositório os arquivos apareceram em base64 (código aleatório): a API de
árvores do GitHub (`git/trees`) espera o campo `content` em **texto puro**, mas o script de publicação
mandou base64 — o GitHub gravou a string base64 literalmente como se fosse o arquivo. Corrigido em
29/12/2026 passando pela API de blobs (`git/blobs`, `encoding: base64`): **todo o conteúdo agora é
texto legível**, nada aqui é criptografado — sendo base64 apenas quando o arquivo binário pede.
