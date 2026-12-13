# Stremio Fork — celular e TV

App para Android (celular e Android TV; iPhone e iPad no futuro) do [fork do stremio-web](https://github.com/batatinhafcbatatinha-pixel/stremio-web), com núcleo em Rust e player **mpv** nativo.

## O que muda em relação ao Stremio oficial

- **X-Ray na pausa:** ao pausar, mostra quem está na tela (reconhecido pelo rosto), com foto, ator e personagem.
- **Assistir juntos:** cria uma sala e manda o link; todo mundo assiste sincronizado (play, pausa e posição).
- **Sala de cinema (estilo party do Xbox 360):** no Assistir juntos, o vídeo vira a tela de um cinema e cada pessoa é um avatar na poltrona, com reações.
- **Prévia de quadro na barra:** ao passar o dedo na barra de duração, mostra o quadro daquele ponto.
- **Pular abertura, recap e créditos:** botão para pular, e próximo episódio no fim.
- **Legendas sempre sincronizadas:** só aparece a que a fala do vídeo confirma, já no tempo certo; feitas por pessoas, pt-BR automática, atraso ajustável, arquivo ou link e escolha lembrada por série.
- **Fontes detalhadas:** selos de qualidade, ordenação por **Melhor combinação** (qualidade, seeders e se o arquivo acompanha a sua internet) e as outras, aviso do que o celular não decodifica e troca automática para a próxima quando uma falha.
- **Preparar antes de assistir** e **resolução máxima** ([abaixo](#reprodução-no-app-nativo)).
- **Descobrir** com filtros (ano, duração, nota IMDb, assistidos), **TV ao vivo** (programação no ar, CH+/CH−), **recomendações**, **semelhantes** e **mais do diretor**, **listas** (Favoritos, Assistir novamente, Abandonei), **estatísticas** e **temas** (os mesmos da conta, inclusive por link).
- **No player:** painel técnico, repetição A-B, quadro a quadro, faixa de 3 cenas (em paisagem), legenda por IA, abertura detectada pelo áudio e marcação manual, vozes e dublagem no X-Ray de animações, Anime4K (modos leves).
- **Extensões** (as mesmas da web) e **sincronização** de listas, marcações, filtros e extensões entre os aparelhos da conta, pelo serviço do PC.
- **Miniplayer e picture-in-picture:** o vídeo continua num quadro enquanto você navega.
- **Player mpv:** toca HEVC, AV1, legendas ASS e HDR com o decodificador do aparelho.
- **Servidor de streaming no próprio celular:** torrents tocam sem PC.
- **Android TV:** o app aparece na tela inicial da TV.
- **iPhone e iPad:** mesma interface sobre o mpv, num `.ipa` para instalar por sideload ([abaixo](#iphone-e-ipad)).

## O que o web tem e o Android não

- Atalhos de teclado personalizáveis (no celular não há teclado; no Android TV, CH+/CH− trocam de canal).
- As cenas animadas dos temas (aqui o tema muda só as cores).

## iPhone e iPad

`ios/` monta a mesma interface sobre o mpv ([MPVKit](https://github.com/mpvkit/MPVKit)) com o mesmo núcleo Rust (`core/src/ffi.rs`). O `.ipa` (sem assinatura) sai no mesmo release do Android, para instalar com AltStore, SideStore ou Sideloadly (eles assinam com o seu Apple ID). O iOS não deixa um app rodar Node, então o servidor de streaming é o de um PC na rede: na primeira abertura o app pede o endereço dele. Compila no CI; **ainda não foi testado num aparelho**.

- **Miniplayer e picture-in-picture:** o miniplayer da interface (vídeo num quadro no canto enquanto se navega) funciona como no PC: o mpv desenha só no quadro. O picture-in-picture usa a janela flutuante do iOS: como ela só aceita o player do sistema, o vídeo passa do mpv para um AVPlayer na mesma posição (MP4 e HLS direto; MKV e o resto pelo HLS que o servidor de streaming do PC gera) e volta para o mpv de onde parou. Ir para a tela inicial com o vídeo tocando também abre a janela. Também ainda não testado num aparelho.

O app de PC (Windows, Linux e macOS) é o [stremio-native](https://github.com/batatinhafcbatatinha-pixel/stremio-native), nativo em Rust; ele usa este mesmo núcleo.

## Instalar

1. Baixe o APK em [Releases](https://github.com/batatinhafcbatatinha-pixel/stremio-mobile/releases): `arm64-v8a` para quase todo celular e TV; `x86_64` para emulador.
2. Abra o arquivo no aparelho e permita instalar de fontes desconhecidas.
   - **Android TV:** instale pelo app *Downloader* ou por `adb install`, porque a TV não tem navegador de arquivos.
3. Abra o **Stremio Fork**. Ele já usa o servidor de streaming do próprio celular.

Para usar o servidor de um PC (o Stremio oficial aberto ou o [servidor deste repositório](#servidor-de-streaming-no-pc), na mesma rede): tecla de menu do controle ou toque longo no ícone › *Servidor de streaming*, e digite o endereço, como `192.168.0.10` (a porta 11470 entra sozinha). O botão *Este celular* volta para o servidor do aparelho.

## Como funciona

```
Interface (Jetpack Compose) ──JNI──▶ núcleo Rust (core/, com o stremio-core)
        │                              ├─ node.rs: Node.js (libnode.so) rodando o server.js
        ▼                              └─ server.rs: repasse ao servidor de streaming
SurfaceView com o mpv (MPVLib)
```

- No Android a interface é própria (Compose), não a do web. No iPhone é a do web numa WKWebView, falando com o app pelo protocolo do antigo shell de Windows (`ShellVideo`); ela acessa o servidor de streaming pela mesma origem, por um repasse no app, porque o servidor oficial só libera CORS para os sites da Stremio.
- O servidor no celular: `node.rs` carrega o `libnode.so` do nodejs-mobile e chama `node::Start` numa thread própria com `bootstrap.js`, que contorna limites do Android e abre o `server.js`. O log fica em `cache/streaming-server.log` do app. O build baixa o `libnode.so` (v18.20.4) e o `server.js` (v4.23.0) dos sites oficiais e confere o SHA-256; nenhum dos dois fica no repositório. Não tem ffmpeg: o mpv toca direto, sem conversão.
- O libmpv para Android vem do pacote [`dev.jdtech.mpv:libmpv`](https://central.sonatype.com/artifact/dev.jdtech.mpv/libmpv), o build do mpv-android usado pelo Findroid.

## Servidor de streaming no PC

Para celulares e TVs da rede usarem um PC como servidor (o app de PC nativo não precisa dele):

```sh
node scripts/pc-server.mjs
```

Na primeira vez ele baixa o `server.js` oficial da Stremio (a mesma versão que vai no APK, conferida por SHA-256) e o roda com os ajustes de `server-tuning.js`, na porta 11470. `FFMPEG_BIN` e `FFPROBE_BIN` apontam o ffmpeg quando ele não está no PATH. Os testes dos ajustes: `node --test tests/server-tuning.test.cjs` (depois de um build do Android, que baixa o `server.js`).

## Montar

Requisitos: JDK 17, Android SDK e NDK, Rust (via rustup) com `cargo-ndk`, e Node para a interface.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk
cd core && cargo test           # testes do núcleo
# a interface: no stremio-web (ao lado desta pasta)
npx pnpm@11 install && npx pnpm@11 run build
cd android && ./gradlew assembleRelease   # ou -PwebBuild=<pasta do build do web>
```

Os APKs ficam em `android/app/build/outputs/apk/`.

**Release:** em Actions › Release › Run workflow (com a tag, ou vazio para `v` + `versionName`). Ele monta o Android e o iOS e publica os dois num release só; se nenhum Mac do GitHub pegar o build do iOS, o release sai só com o Android. Os builds de push e pull request não guardam artefatos.

## Legal

Projeto não oficial, sem ligação com a Stremio ou a Smart Code. Não hospeda nem distribui conteúdo. O que você assiste vem dos addons que você instala, e a responsabilidade pelo uso é sua.

## Licença

[GPL-2.0](LICENSE), a mesma do stremio-web. O mpv e o FFmpeg têm licenças próprias (GPL/LGPL).

## Reprodução no app nativo

Em Configurações, **Preparar antes de assistir** reserva cache temporário em disco,
mostra progresso e estimativa conservadora e oferece **Assistir agora**. É opcional,
desativado por padrão. O servidor verifica espaço livre e limita a preparação a
8 GiB no Android (64 GiB no PC). Sem duração disponível, prepara o arquivo inteiro.
Sair do player libera a reserva; uma desconexão a expira em 30 segundos.
O tempo depende dos peers e não garante ausência de pausas.

**Resolução máxima** oferece Original, Automática, 4K, 1080p e 720p. Configure
o endereço completo de um servidor Stremio no PC, por exemplo
http://192.168.0.10:11470/, para converter com FFmpeg. Automática consulta o
decoder de hardware do aparelho, incluindo dimensões e FPS, e solicita 1080p
quando o vídeo acima de 1080p não é suportado. Sem resposta do probe, mantém
a fonte original. O servidor embutido no celular não transcodifica: nesse caso,
selecione uma fonte menor. As preferências são locais ao aparelho.

Validação de desenvolvimento:

- `node --test tests/server-tuning.test.cjs`: reservas, cancelamento, espaço e patches.
- `cd android && ./gradlew :app:compileDebugKotlin -PskipRust`: compilação da interface;
  não substitui teste de reprodução em aparelho nem recompila o núcleo Rust.
