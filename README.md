# Stremio Fork — celular e TV

App para Android (celular e Android TV; iPhone e iPad no futuro) do [fork do stremio-web](https://github.com/batatinhafcbatatinha-pixel/stremio-web), com núcleo em Rust e player **mpv** nativo.

- **Mesma interface do fork** (preview na barra, legendas, pular abertura, painel técnico, TV ao vivo…), embutida no APK.
- **Player mpv:** toca HEVC, AV1, legendas ASS e HDR com o decodificador do aparelho (MediaCodec), em vez do player do navegador.
- **Android TV:** aparece na tela inicial da TV, abre no modo TV (foco e fontes maiores) e funciona com o controle remoto.
- **Servidor de streaming do PC:** torrents e conversões rodam no PC, como na Samsung TV. O app pergunta o endereço na primeira vez.

## Instalar

1. No PC, deixe o Stremio (ou o [app de Windows do fork](https://github.com/batatinhafcbatatinha-pixel/stremio-shell-ng)) aberto. O PC e o aparelho precisam estar na mesma rede.
2. Baixe o APK em [Releases](https://github.com/batatinhafcbatatinha-pixel/stremio-mobile/releases): `arm64-v8a` para quase todo celular e TV; `x86_64` para emulador.
3. Abra o arquivo no aparelho e permita instalar de fontes desconhecidas.
   - **Android TV:** instale pelo app *Downloader* ou por `adb install`, porque a TV não tem navegador de arquivos.
4. Abra o **Stremio Fork** e digite o endereço do PC, como `192.168.0.10`. A porta 11470 entra sozinha.

Para trocar o endereço depois, use a tecla de menu do controle ou o toque longo no ícone › *Servidor do PC*.

## Como funciona

```
WebView (interface do fork)  ──chrome.webview──▶  MainActivity.kt ──JNI──▶  núcleo Rust (core/)
        ▲   transparente                                │                     ├─ server.rs: serve a interface em 127.0.0.1:11480,
        │                                               ▼                     │  injeta a ponte e repassa o resto ao servidor do PC
SurfaceView com o mpv  ◀──────────── MPVLib (libmpv) ◀─ ações               └─ bridge.rs: protocolo do player do shell de Windows
```

- A interface fala com o app pelo mesmo protocolo do [shell de Windows](https://github.com/batatinhafcbatatinha-pixel/stremio-shell-ng) (`ShellVideo` do stremio-video), então nada muda no web.
- O servidor de streaming oficial só libera CORS para os sites da Stremio. Por isso a interface acessa o servidor pela mesma origem dela, por um repasse no próprio app, sem abrir o servidor para outros sites.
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

## Legal

Projeto não oficial, sem ligação com a Stremio ou a Smart Code. Não hospeda nem distribui conteúdo. O que você assiste vem dos addons que você instala, e a responsabilidade pelo uso é sua.

## Licença

[GPL-2.0](LICENSE), a mesma do stremio-web. O mpv e o FFmpeg têm licenças próprias (GPL/LGPL).
