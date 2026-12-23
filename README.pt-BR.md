[English](README.md) | **Português (Brasil)**

# Stremio Fork para Android

Um app do Stremio para celular Android e Android TV: interface nativa (Jetpack Compose), o núcleo oficial do Stremio em Rust e o player mpv. Divide recursos e conta com o [fork do stremio-web](https://github.com/batatinhafcbatatinha-pixel/stremio-web). Uma versão para iPhone e iPad está a caminho.

Ele traz o próprio servidor de streaming, então torrents tocam no celular sem PC por perto.

## X-Ray

Pausou, aparece quem está na tela, reconhecido pelo rosto, com foto, ator e personagem. Em animação mostra as vozes, inclusive a dublagem brasileira quando o áudio é dublado. A comparação dos rostos roda no próprio celular, sem precisar do PC.

![X-Ray na pausa, no app de TV](docs/img/xray.jpg)

## Assistir juntos

Crie uma sala e mande o convite. O filme toca em cada aparelho, com a conta e os addons de cada um, e todo mundo fica no mesmo play, pausa e posição. Com a sala de cinema ligada, o vídeo vira a tela de um cinema e cada pessoa é um avatar numa poltrona, no estilo da party do Xbox 360, com reações. A sala roda no [stremio-subgen](https://github.com/batatinhafcbatatinha-pixel/stremio-subgen), num PC ou hospedado em algum lugar que todos alcancem.

![Sala de cinema](docs/img/sala-de-cinema.jpg)

## Prévia na barra de tempo

Passe o dedo na barra para ver o quadro daquele ponto. Na horizontal aparece também uma faixa com três cenas.

![Prévia de quadro na barra](docs/img/previa-quadro.jpg)

## O resto

- Pular abertura, recap e créditos, e próximo episódio no fim.
- Legendas sincronizadas pelo celular: elas aparecem na hora, e ele ouve alguns trechos com diálogo para trocar pelas que estão no tempo certo. Levou cerca de 20 s em dois torrents 1080p num Galaxy S10e; um torrent mais lento que o vídeo demora mais. Legendas feitas por pessoas, português do Brasil primeiro, atraso ajustável, arquivo ou link, escolha lembrada por série.
- Fontes com selos de qualidade, ordenadas por Melhor combinação (qualidade, seeders e se o arquivo acompanha a sua internet), aviso quando o celular não decodifica algo e troca para a próxima fonte quando uma falha.
- Opcional: baixar um trecho antes de começar e limitar a resolução, para um PC converter arquivos grandes.
- Tela de addons: buscar, instalar, desligar um sem remover (continua na conta, mas não dá fontes nem fileiras) ou remover. O que não respondeu na última vez que o app o usou ganha um "Não está funcionando" amarelo.
- Temas (os da conta, inclusive por link), Descobrir com filtros, TV ao vivo, recomendações, semelhantes, mais do diretor, listas (Favoritos, Assistir novamente, Abandonei) e estatísticas.
- No player: painel técnico, repetição A-B, quadro a quadro, legenda por IA, Anime4K (modos leves).
- Extensões (as mesmas da web) e sincronização de listas, marcações e filtros entre os aparelhos da conta, pelo serviço do PC.
- Miniplayer e picture-in-picture.
- O mpv toca HEVC, AV1, legendas ASS e HDR com o decodificador do aparelho.
- No Android TV o app aparece na tela inicial.

Só isto precisa do [stremio-subgen](https://github.com/batatinhafcbatatinha-pixel/stremio-subgen) num PC: legenda por IA, legendas feitas por pessoas, detecção de abertura pelo áudio, assistir juntos e sincronização entre aparelhos. O resto funciona só com o celular.

## Instalar

1. Baixe o APK em [Releases](https://github.com/batatinhafcbatatinha-pixel/stremio-mobile/releases): `arm64-v8a` para quase todo celular e TV, `x86_64` para emulador.
2. Abra no aparelho e permita instalar de fontes desconhecidas. No Android TV, use o app Downloader ou `adb install`.
3. Abra o Stremio Fork. Ele já usa o servidor de streaming do próprio celular.

Para usar o servidor de um PC (o Stremio oficial ou o [deste repositório](#servidor-de-streaming-no-pc), na mesma rede): Configurações › Reprodução › Endereço do servidor, digite o endereço completo, como `http://192.168.0.10:11470`, e toque em Salvar servidor.

## iPhone e iPad

`ios/` põe a interface do fork do stremio-web sobre o mpv ([MPVKit](https://github.com/mpvkit/MPVKit)) com o mesmo núcleo em Rust. O `.ipa` sem assinatura sai no mesmo release do APK, para instalar com AltStore, SideStore ou Sideloadly. O iOS não deixa apps rodarem Node, então o servidor de streaming tem que ser um PC na rede; o app pede o endereço na primeira vez. Compila no CI, mas **ainda não foi testado num aparelho**.

## Servidor de streaming no PC

Para celulares e TVs da rede usarem um PC como servidor (o app nativo de PC não precisa disso):

```sh
node scripts/pc-server.mjs
```

Na primeira vez ele baixa o `server.js` oficial da Stremio (a mesma versão do APK, conferida por SHA-256) e roda na porta 11470. Use `FFMPEG_BIN` e `FFPROBE_BIN` se o ffmpeg não estiver no PATH.

## Montar

Precisa de JDK 17, Android SDK e NDK, Rust (rustup) com `cargo-ndk` e Node.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk
cd android && ./gradlew assembleRelease   # só um tipo de aparelho, mais rápido: -Pabi=arm64-v8a
```

Os APKs ficam em `android/app/build/outputs/apk/`.

## Legal

Projeto não oficial, sem ligação com a Stremio ou a Smart Code. Não hospeda nem distribui conteúdo. O que você assiste vem dos addons que você instala, e o uso é responsabilidade sua. Os prints mostram filmes em domínio público.

## Licença

[GPL-2.0](LICENSE), a mesma do stremio-web. O mpv e o FFmpeg têm licenças próprias (GPL/LGPL). O detector de voz da sincronia de legendas usa o modelo [Silero VAD](https://github.com/snakers4/silero-vad) v6 (MIT).
