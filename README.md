# Stremio Fork — celular e TV

App para Android (celular e Android TV; iPhone e iPad no futuro) do [fork do stremio-web](https://github.com/batatinhafcbatatinha-pixel/stremio-web), com núcleo em Rust e player **mpv** nativo.

- **Mesma interface do fork** (preview na barra, legendas, pular abertura, painel técnico, TV ao vivo…), embutida no APK.
- **Player mpv:** toca HEVC, AV1, legendas ASS e HDR com o decodificador do aparelho (MediaCodec), em vez do player do navegador.
- **Android TV:** aparece na tela inicial da TV, abre no modo TV (foco e fontes maiores) e funciona com o controle remoto.
- **Servidor de streaming no próprio celular:** torrents tocam sem PC. O app traz o Node.js para Android ([nodejs-mobile](https://github.com/nodejs-mobile/nodejs-mobile)) e o `server.js` oficial da Stremio (o mesmo do app de PC), que ouve só dentro do aparelho (127.0.0.1:11470). Quem preferir pode usar o servidor de um PC na rede.

## iPhone e iPad

`ios/` monta a mesma interface sobre o mpv ([MPVKit](https://github.com/mpvkit/MPVKit)) com o mesmo núcleo Rust (`core/src/ffi.rs`). O `.ipa` (sem assinatura) sai no mesmo release do Android, para instalar com AltStore, SideStore ou Sideloadly (eles assinam com o seu Apple ID). O iOS não deixa um app rodar Node, então o servidor de streaming é o de um PC na rede: na primeira abertura o app pede o endereço dele. Compila no CI; **ainda não foi testado num aparelho**.

- **Miniplayer e picture-in-picture:** o miniplayer da interface (vídeo num quadro no canto enquanto se navega) funciona como no PC: o mpv desenha só no quadro. O picture-in-picture usa a janela flutuante do iOS: como ela só aceita o player do sistema, o vídeo passa do mpv para um AVPlayer na mesma posição (MP4 e HLS direto; MKV e o resto pelo HLS que o servidor de streaming do PC gera) e volta para o mpv de onde parou. Ir para a tela inicial com o vídeo tocando também abre a janela. Também ainda não testado num aparelho.

O app de PC para Linux fica no [stremio-shell-ng](https://github.com/batatinhafcbatatinha-pixel/stremio-shell-ng#linux), junto com o de Windows; ele usa este mesmo núcleo.

## Instalar

1. Baixe o APK em [Releases](https://github.com/batatinhafcbatatinha-pixel/stremio-mobile/releases): `arm64-v8a` para quase todo celular e TV; `x86_64` para emulador.
2. Abra o arquivo no aparelho e permita instalar de fontes desconhecidas.
   - **Android TV:** instale pelo app *Downloader* ou por `adb install`, porque a TV não tem navegador de arquivos.
3. Abra o **Stremio Fork**. Ele já usa o servidor de streaming do próprio celular.

Para usar o servidor de um PC (Stremio ou o [app de Windows do fork](https://github.com/batatinhafcbatatinha-pixel/stremio-shell-ng) aberto, mesma rede): tecla de menu do controle ou toque longo no ícone › *Servidor de streaming*, e digite o endereço, como `192.168.0.10` (a porta 11470 entra sozinha). O botão *Este celular* volta para o servidor do aparelho.

## Como funciona

```
WebView (interface do fork)  ──chrome.webview──▶  MainActivity.kt ──JNI──▶  núcleo Rust (core/)
        ▲   transparente                                │                     ├─ server.rs: serve a interface em 127.0.0.1:11480,
        │                                               ▼                     │  injeta a ponte e repassa o resto ao servidor de streaming
                                                                              ├─ node.rs: Node.js (libnode.so) rodando o server.js
SurfaceView com o mpv  ◀──────────── MPVLib (libmpv) ◀─ ações               └─ bridge.rs: protocolo do player do shell de Windows
```

- A interface fala com o app pelo mesmo protocolo do [shell de Windows](https://github.com/batatinhafcbatatinha-pixel/stremio-shell-ng) (`ShellVideo` do stremio-video), então nada muda no web.
- O servidor de streaming oficial só libera CORS para os sites da Stremio. Por isso a interface acessa o servidor pela mesma origem dela, por um repasse no próprio app, sem abrir o servidor para outros sites.
- O servidor no celular: `node.rs` carrega o `libnode.so` do nodejs-mobile e chama `node::Start` numa thread própria com `bootstrap.js`, que contorna limites do Android e abre o `server.js`. O log fica em `cache/streaming-server.log` do app. O build baixa o `libnode.so` (v18.20.4) e o `server.js` (v4.23.0) dos sites oficiais e confere o SHA-256; nenhum dos dois fica no repositório. Não tem ffmpeg: o mpv toca direto, sem conversão.
- O libmpv para Android vem do pacote [`dev.jdtech.mpv:libmpv`](https://central.sonatype.com/artifact/dev.jdtech.mpv/libmpv), o build do mpv-android usado pelo Findroid.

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
