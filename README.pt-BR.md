[English](README.md) | **Português (Brasil)**

# Stremio Fork para Android

Um app do Stremio para celular Android e Android TV: interface nativa (Jetpack Compose), o núcleo oficial do Stremio em Rust e o player mpv. Divide recursos e conta com o [fork do stremio-web](https://github.com/batatinhafcbatatinha-pixel/stremio-web). Há também uma [versão para iPhone e iPad](#iphone-e-ipad), ainda não testada num aparelho.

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
- Legendas sincronizadas pelo celular: elas aparecem na hora, e ele ouve alguns trechos com diálogo para trocar pelas que estão no tempo certo. Num Galaxy S10e levou de 17 s a 1 min em torrents 1080p. Um torrent mais lento que o vídeo demora mais, e um episódio em que falam sem pausa pode não bater. Legendas feitas por pessoas, português do Brasil primeiro, atraso ajustável, arquivo ou link, escolha lembrada por série.
- Fontes com selos de qualidade, ordenadas por Melhor combinação (qualidade, seeders e se o arquivo acompanha a sua internet), aviso quando o celular não decodifica algo e troca para a próxima fonte quando uma falha.
- Bandeiras em cada fonte com os idiomas do áudio, lidos do que o addon escreveu. Se ele não diz nada, vale o idioma original do título (Wikidata).
- Opcional: baixar um trecho antes de começar e limitar a resolução, para um PC converter arquivos grandes.
- Temas (os da conta, inclusive por link), Descobrir com filtros, TV ao vivo, recomendações, semelhantes, mais do diretor, listas (Favoritos, Assistir novamente, Abandonei) e estatísticas.
- No player: painel técnico, repetição A-B, quadro a quadro, legenda por IA, Anime4K (modos leves).
- Extensões (as mesmas da web) e sincronização de listas, marcações e filtros entre os aparelhos da conta, pelo serviço do PC.
- Miniplayer e picture-in-picture.
- Atualiza a si mesmo pelo último release daqui (Configurações › Procurar atualização).
- O mpv toca HEVC, AV1, legendas ASS e HDR com o decodificador do aparelho.
- No Android TV o app aparece na tela inicial.
- Temas de época, com luzes e desenhos (Natal, Ano-Novo e outros), que entram sozinhos na data.
- Fontes que não vão tocar saem da lista: imagem que o aparelho não decodifica, ou torrents cujos seeders de agora não dão conta do arquivo. A que não manda quase nada por 45 segundos dá lugar à próxima.
- A hora em que o filme termina, na página dele e no player.
- Os outros filmes da mesma franquia na página do filme.
- Nitidez da imagem (só no Android).

Só isto precisa do [stremio-subgen](https://github.com/batatinhafcbatatinha-pixel/stremio-subgen) num PC: legenda por IA, legendas feitas por pessoas, assistir juntos e sincronização entre aparelhos. O resto funciona só com o celular.

## Instalar

1. Baixe o APK em [Releases](https://github.com/batatinhafcbatatinha-pixel/stremio-mobile/releases): `arm64-v8a` para quase todo celular e TV, `x86_64` para emulador.
2. Abra no aparelho e permita instalar de fontes desconhecidas. No Android TV, use o app Downloader ou `adb install`.
3. Abra o Stremio Fork. Ele já usa o servidor de streaming do próprio celular.

Para usar o servidor de um PC (o Stremio oficial ou o [deste repositório](#servidor-de-streaming-no-pc), na mesma rede): Configurações › Reprodução › Endereço do servidor, digite o endereço completo, como `http://192.168.0.10:11470`, e toque em Salvar servidor.

## iPhone e iPad

`ios/` é um app nativo em SwiftUI com as mesmas telas do Android, sobre o mesmo núcleo em Rust e o mpv ([MPVKit](https://github.com/mpvkit/MPVKit)). Ele tem o próprio servidor de torrent ([librqbit](https://github.com/ikatson/rqbit)), então os torrents tocam no próprio celular, e a faixa de cenas, o X-Ray, a sincronização de legendas e o pular abertura também rodam nele. O `.ipa` sem assinatura sai no mesmo release do APK, para instalar com AltStore, SideStore ou Sideloadly. Compila no CI, mas **ainda não foi testado num aparelho**.

Ainda faltam: extensões, modo cinema, sincronização entre aparelhos, Anime4K, preparar um título antes de assistir, nitidez da imagem e legendas por IA.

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
