# BikeCam

Apps para vídeos de pedal com OSD (On Screen Display, informações sobre a imagem) de telemetria:
velocidade, média, FC (frequência cardíaca), cadência, potência, mini-mapa com a trilha, distância,
altitude, inclinação %, ganho de elevação, perfil de elevação e relógio.

- **BikeCam** (`apps/bikecam`, Android, Kotlin + Jetpack Compose + CameraX): grava vídeo do guidão
  com a câmera do celular, com o OSD queimado nos quadros, e salva a trilha bruta em GPX (GPS Exchange
  Format)/FIT (Flexible and Interoperable Data Transfer)/JSONL (JSON Lines, um objeto por linha).
- **BikeCam Overlay** (`apps/overlay`, Android): desenha o OSD sobre o vídeo de uma GoPro (lista e
  baixa os vídeos pelo Wi-Fi dela) ou de outra câmera, a partir da trilha de um passeio do Strava ou de
  um arquivo FIT/TCX/GPX.
- **BikeGoPro** (`apps/bikegopro` no celular e `apps/bikegopro-wear` no relógio Wear OS): controle
  remoto da GoPro, que acerta a hora dela, inicia/para a gravação com vibração, marca HiLight e mostra
  bateria, cartão e tempo de vídeo restante.
- **BikeCam Overlay PC** (`pc/overlay-pc`, em andamento): o Overlay no computador, numa página local
  no navegador. O HUD é desenhado pelo Skia e o vídeo passa pelo FFmpeg, acelerado pela GPU.

## Exemplos

Quadro de um vídeo gravado pelo app, com o OSD queimado na imagem (hora, inclinação, ganho,
altitude, mini-mapa, FC, cadência, distância, velocidade GPS (Global Positioning System) e média):

![Exemplo de quadro com OSD do BikeCam](docs/exemplo-osd.jpg)

▶️ [Assistir exemplo no YouTube](https://www.youtube.com/watch?v=ljy5OcVNnTk)

## Instalação
Baixe o APK (Android Package) da [última release](https://github.com/rwagnervm/BikeCam/releases/latest)
e abra no celular (permita “instalar apps desconhecidos” para o navegador ou gerenciador de arquivos).
Os apps podem ficar instalados juntos. Requer Android 8.0+ (o BikeGoPro do relógio, Wear OS 3+).

## Build
```bash
./gradlew assembleDebug          # todos os APKs
./gradlew test                   # todos os testes: apps (parsers BLE (Bluetooth Low Energy)) e módulos core/
adb install -r apps/bikecam/build/outputs/apk/debug/bikecam-debug.apk
adb install -r apps/overlay/build/outputs/apk/debug/overlay-debug.apk
adb install -r apps/bikegopro/build/outputs/apk/debug/bikegopro-debug.apk
adb -s <relógio> install -r apps/bikegopro-wear/build/outputs/apk/debug/bikegopro-wear-debug.apk
```
Requer Android 8.0+ (minSdk 26). Para testar sem sensores: Ajustes → "Dados simulados".

### Qualidade do código
```bash
./gradlew detekt              # análise estática + estilo (ktlint); regras em config/detekt/detekt.yml
./gradlew koverXmlReport      # cobertura dos testes dos módulos JVM: build/reports/kover/report.xml
./gradlew detektBaselineAll   # aceita os problemas atuais do detekt (config/detekt/baseline/)
```
Os problemas que já existiam ficam no baseline, então o `detekt` só falha com código novo ou
alterado. Relatório de cada módulo em `<módulo>/build/reports/detekt/detekt.html`. O Gradle usa o
Java 21 (`gradle/gradle-daemon-jvm.properties`), porque o detekt não roda no Java 25.

O GitHub Actions ([.github/workflows/qualidade.yml](.github/workflows/qualidade.yml)) roda os testes,
o detekt e a cobertura em cada push e pull request. Os problemas aparecem na aba Security → Code
scanning. Com o segredo `SONAR_TOKEN` no repositório, o resultado também vai ao
[SonarCloud](https://sonarcloud.io/project/overview?id=rwagnervm_BikeCam) (`./gradlew sonar`).

### Dependências
O Dependabot ([.github/dependabot.yml](.github/dependabot.yml)) abre pull requests aos sábados com
versões novas das bibliotecas, dos plugins, do Gradle wrapper e das actions. O workflow
[dependencias.yml](.github/workflows/dependencias.yml) envia o grafo de dependências ao GitHub a cada
push na `main`, para os alertas de vulnerabilidade cobrirem também as transitivas (os alertas precisam
estar ligados em Settings → Advanced Security).

O código compartilhado fica em `core/`: módulos Kotlin/JVM, sem Android, que também servirão ao app de
computador, e bibliotecas Android usadas pelos apps (ver [docs/plano-divisao.md](docs/plano-divisao.md)):

| Módulo | Conteúdo |
|---|---|
| `core/model` | telemetria, pontos da trilha, traçado, perfil de elevação |
| `core/hud` | layout, mostradores, temas, modelos e desenho do HUD (sobre `HudCanvas`) |
| `core/hud-android` | `HudCanvas` com `android.graphics`, fonte e tiles do mapa (biblioteca Android) |
| `core/ui-android` | componentes Compose comuns e editor de layout do HUD (biblioteca Android) |
| `core/track` | leitura/escrita FIT, GPX, TCX e Strava; contas da telemetria |
| `core/gopro` | protocolo Open GoPro (BLE e HTTP), capítulos e vídeos da câmera |
| `core/gopro-android` | GoPro pelo Bluetooth (comandos, hora, status), Wi-Fi da câmera e liveview (biblioteca Android) |
| `pc/overlay-pc` | Overlay no computador: HUD pelo Skia (Skiko), vídeo pelo FFmpeg, detecção da GPU, Docker |
| `core/gopro-remote` | controle remoto do BikeGoPro: câmera salva, serviço que mantém a conexão, vibração (biblioteca Android) |
| `core/video` | metadados MP4/GPMF, sincronia vídeo × trilha, linha do tempo da renderização |

## BikeCam: como funciona
- **OSD no vídeo**: `OverlayEffect` do CameraX aplicado só ao `VideoCapture`. A telemetria (5 Hz)
  vira um `Picture` em background; o callback por quadro só reproduz a última `Picture` pronta,
  então sensores lentos nunca derrubam quadros (`recording/OsdOverlay.kt`).
- **HUD na tela**: o preview é limpo e o mesmo `HudRenderer` desenha o HUD por cima em Compose.
- **Velocidade**: sensor BLE CSC (Cycling Speed and Cadence) se conectado e com dado recente; senão GPS (`SpeedSelector.kt`, em `core/track`).
- **BLE**: FC (0x180D) e CSC (0x1816), vários sensores ao mesmo tempo, reconexão com backoff
  (`telemetry/ble/BleSensorManager.kt`).
- **Foreground service** durante a gravação; a tela escurece após 5 s (toque devolve o brilho).
- **Mini-mapa** (`HudRenderer.kt` e `TrackPath.kt` em `core/`, `MapTiles.kt` em `core/hud-android`): norte para cima,
  redondo ou quadrado, centrado na posição, ~600 m de lado, com a trilha desde o início da gravação e uma seta no rumo.
  Fundo (Ajustes → "Fundo do mini-mapa", nos dois apps): ruas do OpenStreetMap, satélite do MapTiler ou
  nenhum. Os tiles são baixados em segundo plano e guardados em cache (até 150 MB por fundo); sem internet,
  o mapa mostra só a trilha. O crédito de cada fonte aparece no mapa enquanto há tiles na tela.
- **Satélite** (MapTiler, `satellite-v2`: JPEG de 512 px, até 8 cm/pixel em áreas urbanas): precisa de uma
  chave própria, criada em [cloud.maptiler.com](https://cloud.maptiler.com/account/keys/), em `maptiler.key`
  no `local.properties` (fora do git); só o build de debug a leva. O plano grátis é para uso não comercial
  (100 mil pedidos por mês) e os termos pedem o crédito "© MapTiler © OpenStreetMap contributors" visível;
  vídeos são permitidos em canais de até 100 mil inscritos. A foto fica colorida e um pouco escurecida, e o
  mapa de ruas, quase sem cor, para a trilha se destacar.
- **Inclinação e ganho de elevação** (`ElevationEstimator.kt`, em `core/track`): barômetro (altitude
  relativa) calibrado devagar pelo GPS; inclinação = Δaltitude/Δdistância em janela de 40 m,
  combinada por filtro complementar com a variação do pitch do acelerômetro (descontando dv/dt).
  Ganho com histerese de 2 m, só em movimento. Sem barômetro, usa GPS (janela 120 m, histerese 5 m).
- **Menu** (botão ☰, oculto durante a gravação): Sensores, Editar HUD e Ajustes, cada um com uma descrição e o estado atual, mais atalhos (áudio, botões de volume,
  confirmação, escurecer a tela).
- **Editor do HUD** (menu → "Editar HUD"): arrastar para mover, tocar para selecionar, −/+ para o tamanho,
  botão do estilo (número, barra, arco de traços, arco liso; mapa redondo ou quadrado; perfil em linha ou na
  largura toda), "Mostradores" para ligar/desligar e "Aparência" para as cores e os modelos prontos
  (`HudPresets.kt`, em `core/hud`). Um layout por orientação, salvo no DataStore.
- **Aparência do HUD**: sem caixas de fundo; números em Teko SemiBold (licença OFL, em
  `core/hud/src/main/resources/com/bikecam/hud`), ícones em traço e sombra para a leitura sobre qualquer imagem.
- **Desenho independente de plataforma**: o `HudRenderer` (em `core/hud`) desenha numa interface própria
  (`HudCanvas`); `core/hud-android` a implementa com `android.graphics`, e o app de computador fará o mesmo com Skia.
- **Fotos durante a gravação**: "FOTO" (limpa, com GPS no EXIF (Exchangeable Image File Format, metadados da foto)) e "FOTO +HUD" (carimbada com o
  mesmo HudRenderer), na maior resolução 16:9 que o aparelho aceita junto com o vídeo, em modo de
  máxima qualidade (ou "disparo rápido", nos Ajustes) e JPEG (Joint Photographic Experts Group) 95. Se o aparelho não aceitar foto +
  vídeo na resolução escolhida, os botões somem.
- **Botões de volume** (tela de gravação): Vol+ inicia/para a gravação e Vol− tira foto (com HUD ou
  limpa, nos Ajustes), sem olhar a tela; controles remotos Bluetooth de selfie também funcionam.
  Confirmação por vibração e som: 1 longa = gravando, 2 curtas = parou, 1 curta = foto, 3 = erro.
  Com a opção ligada a tela não apaga na tela de gravação (o Android não entrega as teclas com ela
  apagada).
- **Botão remoto BLE** (Sensores → Procurar): um botão próprio, por exemplo um ESP32-C6 com o sketch
  de [`docs/botao-remoto-esp32`](docs/botao-remoto-esp32/botao-remoto-esp32.ino). Aperto curto
  inicia/para a gravação, aperto longo tira foto (ou marca HiLight na GoPro); o LED do botão mostra
  se está gravando. Como os eventos chegam ao serviço de gravação, parar funciona mesmo com a tela
  apagada. Serviço GATT `b1ce0001-0000-4b1c-8a3e-62696b65636d`: característica `…0002` (notify,
  1 byte: `01` gravar/parar, `02` foto/HiLight) e `…0003` (write, 1 byte: 1 = gravando).
- **Estabilização** (Ajustes): desligada, "Vídeo (EIS)" (Electronic Image Stabilization, estabilização eletrônica) ou "Vídeo + prévia" (modo
  `PREVIEW_STABILIZATION` do Android 13+); nas duas últimas o estabilizador óptico (OIS, Optical Image Stabilization) é pedido
  explicitamente. Os Ajustes mostram o que o aparelho suporta e o modo em uso.
- **Modo economia** (botão "ECO"): tira a imagem da câmera da tela e mostra só números grandes em
  fundo preto; o vídeo continua sendo gravado com o OSD completo.
- **Gravação em partes** (Ajustes): divide o vídeo a cada 5/10/15/30 min. Cada parte é um MP4 (MPEG-4 Part 14)
  completo; a trilha GPX/FIT/JSONL continua única para o passeio inteiro.

## BikeCam Overlay
Desenha o HUD de uma trilha sobre o vídeo da GoPro ou de outra câmera (`core/track`, `core/video`,
`apps/overlay/.../render/`, `.../strava/`). A tela inicial é "Vídeo com HUD"; em "Ajustes" ficam a GoPro e
o fundo do mapa.
- **GoPro** (Ajustes → Procurar GoPro → Usar, uma vez; HERO9 ou mais nova): na GoPro, Preferências →
  Conexões → Conectar dispositivo → GoPro Quik, e aceitar o pareamento do Android. O app usa a
  [API oficial Open GoPro](https://gopro.github.io/OpenGoPro/ble/): pelo Bluetooth liga o Wi-Fi da
  câmera e acerta o relógio dela pelo do celular (na virada do segundo).
- **Vídeo**: um ou mais capítulos (`GX01…`, `GX02…`) da mesma gravação, por arquivo ou pela lista
  **Vídeos da GoPro** (`GoProLibrary.kt`), que junta:
  - os do cartão da câmera, pelo Wi-Fi dela (Android 10+): miniatura, duração, tamanho, capítulos agrupados e
    download em segundo plano, com fila e retomada de onde parou. Ficam na pasta do app
    (`Android/data/com.bikecam.overlay/files/Movies/gopro`), podem ser apagados pela lista e somem ao desinstalar;
  - os que já estão no celular (exportados pelo Quik ou copiados por cabo), com permissão para ler os vídeos.
- **Trilha**: arquivo FIT, TCX ou GPX (pelo botão ou por "Compartilhar" em outro app) ou um passeio do
  **Strava**. Com um vídeo já escolhido, a lista do Strava começa pelos passeios daquele dia e marca os
  que cobrem o horário do vídeo.
- **Sincronia**: candidatos de início pelos metadados do vídeo, ajuste fino e prévia; **saída** em
  1080p, 4K ou original, H.264 ou HEVC, em segundo plano, em `Movies/BikeCam/render_….mp4`.
- **Sincronia pelo giroscópio** (`GyroSync.kt`, em `core/video`): o relógio da câmera pode estar errado por dezenas
  de segundos. O botão compara as curvas do giroscópio que a GoPro grava no MP4 (mesmo nas sem GPS) com o
  rumo da trilha, até ±2 min, e só aplica o ajuste se um instante for claramente melhor que os outros. Precisa
  de um vídeo de 40 s ou mais com alguma curva. O ajuste pode ser reaproveitado nos outros vídeos do dia.
- **Velocidade**: a do aparelho quando a trilha traz (FIT, TCX). No GPX e no Strava ela é calculada pela
  posição, com mediana contra saltos do GPS (num passeio de 99 km, 0,7 km/h de diferença média do FIT).

**Configurar o Strava** (uma vez): o acesso usa um app de API criado por você em
[strava.com/settings/api](https://www.strava.com/settings/api), com "Authorization Callback Domain" =
`localhost`; o Strava exige assinatura ativa. Cole o Client ID e o Client Secret na tela do Strava do
BikeCam Overlay. Eles e os tokens ficam cifrados (Android Keystore) só no celular; o APK e o repositório não levam
segredo. Para compilar um APK pessoal já configurado, ponha `strava.clientId` e `strava.clientSecret` no
`local.properties` (fora do git): só o build de debug os leva, então não publique esse APK. As trilhas baixadas ficam só na memória, porque as regras da API limitam guardar os dados;
confira essas regras antes de publicar um vídeo com dados vindos de lá.

## BikeGoPro
Controle remoto da GoPro (HERO9 ou mais nova) pelo Bluetooth, no celular ou no relógio (Galaxy Watch4 ou
mais novo, Wear OS 3+). O app do relógio funciona sozinho, sem o do celular.
- **Parear** (uma vez em cada aparelho): na GoPro, Preferências → Conexões → Conectar dispositivo → GoPro
  Quik; no app, escolher a câmera na lista.
- **Ao abrir**, o app conecta à câmera salva e acerta o relógio dela pelo do aparelho, na virada do segundo.
- **Gravar/Parar**: a tecla grande. Quando a câmera confirma, o aparelho vibra: uma vibração longa ao
  começar e duas curtas ao parar; três rápidas se a câmera recusar. Durante a gravação a tecla mostra o
  tempo gravado, e o **HiLight** marca o momento no vídeo (uma vibração curta).
- **Estado**: bateria, situação do cartão, espaço livre e quanto vídeo ainda cabe; avisos de
  superaquecimento e de frio.
- **Tela apagada**: um serviço em primeiro plano mantém a conexão, com notificação com Gravar/Parar,
  HiLight e Liberar. No relógio ela vira uma Ongoing Activity, com o cronômetro da gravação na face do
  relógio.
- **Liberar câmera**: a GoPro aceita uma conexão Bluetooth por vez. Liberar no celular deixa o relógio
  conectar, e vice-versa.
- **Prévia ao vivo** (só no celular): imagem da câmera pelo Wi-Fi dela, para enquadrar. Até a HERO11 a
  câmera não grava com a prévia ligada, então ela é fechada ao começar a gravar.

## BikeCam Overlay PC
O mesmo HUD do Overlay sobre vídeos no computador (Linux ou Windows), numa página local.

**Com Docker** (Linux, ou Windows com NVIDIA), na pasta `pc/overlay-pc`, depois de
`./gradlew :pc:overlay-pc:installDist` na raiz:
```bash
VIDEOS=~/Videos/gopro docker compose -f compose.intel.yml up    # ou compose.nvidia.yml / compose.cpu.yml
```
Abra http://localhost:8080. Os vídeos e as trilhas ficam na pasta `VIDEOS`, e os prontos saem em
`SAIDA` (padrão `./saida`), também baixáveis pela página. A porta só fica aberta para este computador:
a página não tem senha.

Para não repetir as variáveis, ponha-as no arquivo `pc/overlay-pc/.env`, que fica fora do git:
```
VIDEOS=/home/voce/Videos/gopro
SAIDA=/home/voce/Videos/prontos
```
A pasta `VIDEOS` é só lida, e arquivos novos aparecem ao clicar em ↻. Não use atalhos apontando para
fora dela, porque o contêiner não alcança o destino. No Linux, os vídeos prontos ficam com o usuário
dono de `SAIDA` ou de `VIDEOS` (para escolher outro, `PUID` e `PGID` no `environment` do compose).

Na página:
1. **Vídeo**: os capítulos da GoPro (`GX01…`, `GX02…`) entram juntos.
2. **Trilha**: FIT, GPX ou TCX da pasta, enviado pela página ou um passeio do **Strava**. Com o vídeo
   escolhido, a lista do Strava começa pelos passeios daquele dia e marca os que cobrem o vídeo.
3. **Sincronia**: palpites de hora do vídeo e ajuste fino. Dá para usar as curvas do giroscópio da
   GoPro ou digitar a hora de um relógio que aparece no quadro.
4. **HUD**: modelo, cores e fundo do mapa. "Editar HUD", embaixo da prévia, mostra cada mostrador
   numa caixa: arraste para mudar de lugar, desmarque para tirar do vídeo, e mude o tamanho e o
   estilo do selecionado. O layout pode ser exportado para o celular, ou importado de lá.
5. **Vídeo final**: codificador, resolução e trecho, com progresso e "Cancelar".

A prévia toca o vídeo com o HUD por cima (▶ ou espaço). Para isso, o programa faz uma cópia leve do
vídeo (1280 px, H.264) em `dados/previas`, uma vez por gravação: uns 20 s para 2 min de 4K com a GPU.
Enquanto isso, a prévia mostra quadros parados.

**Strava no PC**: serve o mesmo app de API do celular (domínio de retorno `localhost`). Digite o
Client ID e o Client Secret na página, ou passe `STRAVA_CLIENT_ID` e `STRAVA_CLIENT_SECRET` ao
compose, e clique em "Conectar ao Strava". O login abre no navegador e volta para
`http://localhost:8080/strava/callback`. O Client ID/Secret e os tokens ficam em `dados/strava.json`,
legível só pelo dono; os passeios ficam só na memória.

Abrir a página de outro computador (rodando com `--host 0.0.0.0` ou publicando a porta): ponha o
nome usado no endereço em `OVERLAY_HOSTS` (ex.: `OVERLAY_HOSTS=servidor`). Sem isso, a página recusa
o acesso, o que impede que um site qualquer leia a página pelo navegador. O login do Strava só
volta para `localhost`, a não ser que o domínio de retorno do app de API seja trocado.

**Sem Docker**: precisa de Java 17+ e FFmpeg (no PATH, ou indicado em `FFMPEG`/`FFPROBE`).
```bash
./gradlew :pc:overlay-pc:installDist
B=pc/overlay-pc/build/install/overlay-pc/bin/overlay-pc   # no Windows: overlay-pc.bat
$B serve --videos ~/Videos/gopro                           # a página, em http://localhost:8080
$B gpus                                                    # o que funciona: NVENC, QSV, VA-API, AMF, CPU
$B render --video GX010123.MP4 --track pedal.fit --res 1080 --map ruas
$B bench --video GX010123.MP4 --track pedal.fit --seconds 60   # compara os aceleradores
```
- **Sincronia**: o programa lista os palpites de hora do vídeo; `--start N` escolhe um e `--offset-ms`
  faz o ajuste fino.
- **Layout**: o padrão é o modelo "coluna"; `--layout` usa um layout exportado pelo app.
- **Mapa**: tiles em cache em `OVERLAY_DATA` (padrão `./dados`). O satélite precisa de `MAPTILER_KEY`.
- **GPU**: a GPU decodifica e codifica. Quando o FFmpeg tem `overlay_cuda` ou `overlay_vaapi`, o HUD
  também é misturado nela; senão, na CPU, umas 3 vezes mais devagar. No Linux, use o Docker: o FFmpeg
  da imagem tem esses filtros e o driver da Intel completo. No Windows com NVIDIA, use o Docker
  Desktop com `compose.nvidia.yml`. Com um vídeo real da GoPro (HEVC de 10 bits), 30 s de 4K levam
  uns 26 s numa RTX 3050 e uns 34 s numa Iris Xe; em 1080p, uns 8 s na RTX 3050.
- **Linha de comando no Docker**: `docker compose -f pc/overlay-pc/compose.nvidia.yml run --rm overlay-pc render --video /videos/GX010123.MP4 --track /videos/pedal.fit`.

## Arquivos gerados
- `Movies/BikeCam/ride_AAAAMMDD_HHMMSS.mp4` (BikeCam: H.264, com OSD); em partes: `ride_…_02.mp4`, `_03`…
- `Movies/BikeCam/render_AAAAMMDD_HHMMSS.mp4` (BikeCam Overlay: vídeo com HUD)
- `Pictures/BikeCam/bikecam_AAAAMMDD_HHMMSS.jpg` (limpa) e `…_hud.jpg` (carimbada)
- `Documents/BikeCam/ride_….gpx`, `.fit` (upload no Strava, com ganho de elevação) e `.jsonl`
  (telemetria a 5 Hz; `seg` = parte do vídeo e `v` = ms desde o início dessa parte, para
  re-renderizar overlay/mini-mapa)

## Limitações conhecidas
- **H.265**: o CameraX 1.5 não expõe escolha de codec para vídeo SDR (Standard Dynamic Range); ele só usa HEVC em HDR (High Dynamic Range)
  10-bit, que não combina com o OSD. O vídeo continua em H.264.
- Entre as partes da gravação segmentada fica uma lacuna de uma fração de segundo (o CameraX não
  troca de arquivo sem parar o encoder).
- A localização usa os serviços do Google Play (aparelhos sem eles ficam sem GPS).
