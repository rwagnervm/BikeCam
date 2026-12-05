# Plano: dividir o BikeCam em quatro projetos

Situação em 02/12/2026: um único app Android (`app/`, pacote `com.bikecam`, v0.4.0 na branch
`gopro-v0.3`), com gravação pela câmera do celular, modo GoPro, vídeos da GoPro, Strava e
renderização de vídeo externo com o OSD.

Objetivo: quatro produtos num **único repositório**, sem código repetido.

| Produto | Onde roda | Função |
|---|---|---|
| **BikeCam** | celular Android | grava com a câmera do celular, sensores BLE e o OSD (como na v1) |
| **BikeCamOverlay** | celular Android | vídeo da GoPro ou de arquivo + trilha (Strava/FIT/GPX/TCX) → vídeo com OSD |
| **BikeCamOverlayPC** | Docker (Linux/Windows) ou JAR | o mesmo no computador, com FFmpeg acelerado pela GPU quando houver |
| **BikeGoPro** | celular Android e Wear OS | acerta a hora da GoPro, inicia/para, HiLight, bateria e cartão |

## 1. Estrutura do repositório

```
core/
  model/          (JVM)      TelemetrySnapshot, ActivitySample, TrackPoint
  track/          (JVM)      leitores FIT/GPX/TCX, gravadores FIT/GPX, ElevationEstimator,
                             TripComputer, SpeedSelector, dados e cliente do Strava (sem Android)
  hud/            (JVM)      HudLayout, presets, temas, ElevationProfile, TrackPath, HudRenderer
                             desenhando sobre uma interface HudCanvas; fonte Teko
  video/          (JVM)      Mp4Metadata, GPMF (GoProMotion), GoProChapters, GyroSync, SyncMath,
                             RideTimeline, RenderPlan, VideoStartCandidates
  gopro/          (JVM)      GoProProtocol, GoProHttp, GoProMedia
  hud-android/    (Android)  HudCanvas sobre android.graphics, carga da fonte, MapTiles,
                             editor do HUD (Compose)
  gopro-android/  (Android)  GoProController, GATT, Wi-Fi, biblioteca de mídia, liveview
  ui-android/     (Android)  tema Compose, componentes comuns, tela do Strava, armazenamento seguro
apps/
  bikecam/              com.bikecam
  overlay/              com.bikecam.overlay
  bikegopro/            com.bikecam.bikegopro (celular)
  bikegopro-wear/       com.bikecam.bikegopro (relógio; mesmo pacote, exigido pela Data Layer)
pc/
  overlay-pc/           Kotlin/JVM + servidor web local + FFmpeg; Dockerfile
docs/
```

Os módulos JVM não dependem do Android: são reaproveitados pelo PC e testados com JUnit puro.
Hoje 31 arquivos já não importam nada do Android e passam direto. Os que precisam de ajuste:

- `HudRenderer`, `HudIcons`, `HudFonts`, `MapTiles`: passam a desenhar sobre `HudCanvas`
  (caminho, texto, arco, imagem, transformações). O Canvas do Android e o Skia são a mesma
  biblioteca, então o adaptador do PC (Skiko) é quase 1:1.
- `StravaClient`: trocar `android.net.Uri` por `java.net.URI` e receber o armazenamento de
  tokens por interface (Keystore no Android; arquivo com permissão restrita no PC).

## 2. Fases

Cada fase termina com tudo compilando, testes e lint passando e o app instalado e conferido
no celular. Commits e push só entre **18h e 24h**.

### Fase 0: ponto de retorno

- Fazer commit do estado atual da `gopro-v0.3` (v0.4.0, testado), na janela das 18h às 24h.
- Criar a branch `modulos` para a reestruturação.

### Fase 1: módulos JVM sem mudar comportamento ✅ (02/12/2026)

Feito na branch `modulos`. O que saiu diferente do previsto:
- O plugin `kotlin("jvm")` vem do mesmo pacote do plugin Kotlin do Android, já no cache: a
  build continua offline.
- `core/hud` já nasceu com a parte sem desenho (`HudLayout`, `HudPresets`), porque
  `RideTimeline` usa `HudWidget`; `MountOrientation` foi para `core/model`.
- `GoProChapters`, `GoProDevice` e o casamento dos vídeos do celular com os da câmera
  (`PhoneVideoMatch`) foram para `core/gopro`.
- Os parsers BLE dos sensores ficaram no app (são só do BikeCam).
- 99 testes: 12 no app e 87 nos módulos.
- Acerto de hora na virada do segundo feito (`GoProProtocol.clockSyncAt`); falta conferir com a
  câmera ligada.

Plano original:

- Gradle com vários módulos; plugin `kotlin("jvm")` no catálogo de versões. É preciso uma
  build online para baixar o plugin; depois volta a funcionar com `--offline`.
- Mover os 31 arquivos puros para `core/model`, `core/track`, `core/video` e `core/gopro`,
  mantendo os nomes de pacote.
- Distribuir os 99 testes pelos módulos; os puros deixam de precisar do Robolectric.
- Acerto de hora da GoPro na virada do segundo: esperar o próximo segundo cheio e só então
  enviar o comando 0x0D. Hoje a fração é descartada, o que deixa até 1 s de atraso. Estudar
  também o comando 0x0F (com fuso e horário de verão) e em quais modelos ele existe.
- **Pronto quando:** o app continua igual no celular e todos os testes passam.

### Fase 2: HUD independente do Android ✅ (02/12/2026)

Feito na branch `modulos`:
- `HudRenderer` e ícones em `core/hud`, desenhando sobre `HudCanvas`.
- `HudPath`: caminhos próprios, com leitor de SVG e conversão dos arcos em cúbicas.
- `core/hud-android`: `AndroidHudCanvas`, `AndroidHudRenderer`, fonte e cache de tiles.
- Fonte Teko como recurso Java de `core/hud`, a mesma cópia para o celular e o PC.
- Comparação antes × depois: 158 imagens (3 modelos × 2 orientações × ao vivo/renderização,
  4 temas, todos os estilos em duas escalas, mapa com tiles) idênticas pixel a pixel, e as
  posições dos mostradores também.
- 110 testes; o renderizador roda num teste JVM puro, sem Android.

Plano original:

- Criar `HudCanvas` e o adaptador Android; `HudRenderer`, ícones, perfil e mapa passam a
  usá-lo; fonte Teko em `core/hud`.
- Comparar imagens antes e depois com as prévias do Robolectric, nos 3 modelos, 4 temas e
  todos os estilos. A diferença deve ser zero ou só de suavização.
- **Pronto quando:** as prévias batem e a gravação ao vivo e a renderização no celular
  continuam iguais.

### Fase 3: separar BikeCam e BikeCamOverlay ✅ (02/12/2026, falta conferir no celular)

Feito na branch `modulos`:
- `app/` virou `apps/bikecam` (`com.bikecam`, 0.3.0); novo `apps/overlay` (`com.bikecam.overlay`,
  0.3.0, "BikeCam Overlay"), com os arquivos movidos por `git mv` e os nomes de pacote mantidos.
- `core/ui-android`: componentes comuns, `LayoutEditor` (editor genérico do HUD) e `Permissions`.
  Cada app tem o seu `Permissions.required()`.
- `core/gopro-android`: `GoProController`, GATT, Wi-Fi, liveview e `goProStatusText`, com as
  permissões de Bluetooth e Wi-Fi no manifesto do próprio módulo. `LinkState` foi para `core/model`.
- No Overlay: a tela inicial é "Vídeo com HUD"; "Ajustes" tem a escolha da GoPro e o fundo do mapa.
  A lista e o download dos vídeos (`GoProLibrary`, `GoProDownloadService`, `PhoneGoProVideos`)
  ficaram no app. O retorno do Strava é `bikecamoverlay://localhost/strava`.
- No BikeCam saíram o modo GoPro (gravar, HiLight, liveview, tela "Câmera"), a renderização, o
  Strava, o Wi-Fi, a galeria e o media3. O gravador de sessão voltou ao comportamento da v0.2.0.
- Módulos de biblioteca novos pedem uma build online na primeira vez (dependências que o app não
  usava nas mesmas versões); depois, `--offline` volta a funcionar.
- 110 testes, lint sem erros nos cinco módulos Android.

- Fundo do mini-mapa nos dois apps: sem mapa, ruas (OpenStreetMap) ou satélite (MapTiler
  `satellite-v2`, tiles JPEG de 512 px). A chave fica em `maptiler.key` no `local.properties` e só
  entra no APK de debug; o crédito da fonte encolhe para caber no mapa.
- Publicado como v0.3.0 (um commit só com as fases 0 a 3, sobre a v0.2.0).

Pendências desta fase:
- Conferir no celular, com a GoPro: os dois apps lado a lado, a gravação pelo BikeCam e o fluxo
  completo do Overlay (parear, lista, download, Strava, renderização).
- ~~Vídeos baixados pela versão antiga~~: movidos para `Android/data/com.bikecam.overlay/files/Movies`.
- Layout do vídeo e login do Strava recomeçam no Overlay (exportar/importar JSON e entrar de novo).

Plano original:

**BikeCamOverlay** (`com.bikecam.overlay`, novo):
- Telas de renderização, sincronização, vídeos da GoPro, Strava e editor do HUD.
- Serviços de download e de renderização.
- Strava com novo endereço de retorno (`bikecamoverlay://localhost`). O domínio continua
  `localhost`, então o mesmo app do Strava e as mesmas credenciais servem.

**BikeCam** (`com.bikecam`, atualiza o app instalado):
- Sai o modo GoPro do `RecordingService`, a opção de câmera GoPro, os vídeos da GoPro, a
  renderização e o Strava.
- Fica a câmera do celular, os sensores BLE, o botão remoto ESP32, as fotos, a exportação
  FIT/GPX e o OSD novo com o editor.

**Migração:**
- O layout do HUD de renderização passa ao Overlay pelo exportar/importar JSON que já existe.
- Será preciso entrar no Strava de novo no Overlay.

**Pronto quando:** os dois apps estão instalados lado a lado e cada fluxo foi conferido no
celular: gravação pelo celular; e lista da GoPro → download → Strava → renderização.

### Fase 4: BikeGoPro (celular e relógio) ✅ (02/12/2026, falta testar com a GoPro e o relógio)

Feito:
- `core/gopro`: status 6 (superaquecendo), 33 (cartão, int8 com sinal), 35 (segundos de vídeo
  restantes), 54 (KB livres, uint64) e 85 (fria demais), conferidos no SDK Python oficial do Open GoPro;
  `SdCardStatus` e `GoProFormat` (tempos e espaço), com testes. O status 13 (segundos gravados) e o 70
  (bateria) já eram lidos. Os outros apps passam a receber esses status também, sem mudar nada neles.
- `core/gopro-remote` (biblioteca Android): `GoProRemote` (câmera salva, conectar/liberar,
  gravar/parar e HiLight com vibração) e `GoProRemoteService`. O serviço fica em primeiro plano como
  `connectedDevice`, com wake lock parcial para o keep alive de 3 s, e mostra uma notificação com
  Gravar/Parar, HiLight e Liberar. O app pode acrescentar algo à notificação pelo `GoProRemoteHost`.
- `apps/bikegopro` (`com.bikecam.bikegopro`, 0.3.0): tecla grande, estado, prévia ao vivo e escolha
  da câmera.
- `apps/bikegopro-wear` (mesmo pacote, minSdk 30): Compose for Wear OS Material 3 1.5.6 e Ongoing
  Activity (`wear-ongoing` 1.0.0) com o cronômetro da gravação. Sem Wi-Fi: o manifesto remove essas
  permissões.
- Conferido no emulador Wear OS 6 (redondo grande): a tela de busca, a tela principal com uma câmera
  salva, o serviço em primeiro plano `connectedDevice`, a Ongoing Activity na notificação, e o "Liberar
  câmera", que encerra o serviço. O app do celular só foi instalado, porque o celular estava bloqueado.
- Os dois apps conectam ao abrir. Escolheu-se isso porque abrir o app já é querer usar a câmera, e o
  "Liberar câmera" passa a conexão para o outro aparelho.

Plano original. Funções, iguais nos dois:
- Parear a GoPro.
- Acertar a hora ao conectar (com a correção da Fase 1).
- Iniciar e parar a gravação com vibração ao confirmar, e mostrar o tempo gravado.
- Marcar HiLight.
- Mostrar bateria (status 70), espaço livre no cartão (status 54, em KB), tempo de vídeo
  restante (status 35) e situação do cartão (status 33). Conferir os números na
  documentação Open GoPro.

Celular:
- Compose, com o liveview da GoPro para enquadrar (já existe em `gopro-android`).

Relógio (Wear OS 3+, Galaxy Watch4 ou mais novo):
- Compose for Wear OS.
- Serviço em primeiro plano `connectedDevice` com Ongoing Activity, para manter a conexão com
  a tela apagada.
- Uma tecla grande de iniciar/parar.
- Depois: um Tile para iniciar/parar sem abrir o app.

Pontos a testar no aparelho antes de fechar o desenho:
1. **Só uma conexão BLE por vez:** se a GoPro aceita os dois pareados e alterna sem parear de
   novo. Previsto: botão "Liberar câmera" e reconexão automática de quem a pedir.
2. **Bateria do relógio** num pedal de 3 a 4 h, com o keep alive a cada 3 s. Se gastar muito:
   modo econômico que conecta só para comandar, e confirmar se a GoPro acorda pela conexão BLE.
3. **Atraso real do acerto de hora:** comparar a hora no nome/metadado do MP4 com o relógio.

Fica para depois: o botão remoto ESP32 comandar a GoPro pelo BikeGoPro.

**Pronto quando:** o relógio inicia e para a GoPro num pedal real e a hora do vídeo bate com a
do ciclocomputador em menos de 0,5 s.

### Fase 5: BikeCamOverlayPC (em andamento)

Feito em 03/12/2026, o protótipo de linha de comando em `pc/overlay-pc`:
- `SkiaHudCanvas` (Skiko 0.156.1): as 158 imagens de referência do HUD saem praticamente iguais às
  do Android. No pior caso, 1,1 % dos pixels difere, só no anti-serrilhado da borda do texto e da sombra.
- Tiles de ruas e de satélite com cache em disco (`OVERLAY_DATA/mapas`), como no celular.
- `overlay-pc gpus`, `render` e `bench`. A trilha e a hora do vídeo usam `core/track` e
  `core/video`; o layout pode ser o JSON exportado pelo app.
- Detecção que codifica de verdade com cada acelerador e testa modos de taxa alternativos. A iGPU
  Tiger Lake só codifica em "low power", e o driver livre do Ubuntu (`intel-media-va-driver`) aceita
  aí só qualidade constante (CQP); o HEVC falha nesse driver.
- Mistura do HUD na GPU (`overlay_cuda`, `overlay_vaapi`) testada na detecção. Se não houver, ou se
  falhar no meio, a mistura volta para a CPU.
- Dockerfile (Temurin 21 JRE e jellyfin-ffmpeg 8.1.3-2, fixo) e compose para CPU, Intel/AMD e NVIDIA.

Medido no notebook (Iris Xe), vídeo de teste 4K HEVC de 60 s com áudio, 30 s renderizados:

| Saída | Docker (jellyfin-ffmpeg 8.1), VA-API + mistura na GPU | Quick Sync, mistura na CPU | Só CPU (x264) | FFmpeg 4.4 do Ubuntu, VA-API + mistura na CPU |
|---|---|---|---|---|
| 4K | **1,62×** do tempo real | 0,54× | 0,13× | 0,48× |
| 1080p | **3,84×** | 1,04× | 0,41× | 1,00× |

O que pesava, em ordem:
1. **Descer os quadros para a CPU e misturar ali.** Só com FFmpeg, 20 s de 4K: tudo na GPU sem HUD
   leva 7,8 s; com o HUD misturado na GPU (`overlay_vaapi`), 8,6 s. A mistura na GPU respeita o alfa
   pré-multiplicado do Skia, e a imagem é igual à da mistura na CPU.
2. **Sombra do texto.** Com `ImageFilter.makeDropShadow`, cada texto ia para uma camada à parte: 120 ms
   por quadro 4K. Com o desfoque só da máscara das letras (`MaskFilter`, como o `setShadowLayer` do
   Android), 23 ms. As 158 imagens continuam praticamente iguais às do Android.
3. Copiar os pixels do quadro do HUD: 8 ms em 4K.

O FFmpeg 4.4 do Ubuntu não tem `overlay_vaapi`. O jellyfin-ffmpeg fora do Docker também não serve:
o libva dele só acha o driver da Intel em `/usr/lib/jellyfin-ffmpeg`, e o driver livre do sistema
(22.3.1) falha no processamento de vídeo. Por isso o caminho no Linux é o Docker.

Página web (`overlay-pc serve`, padrão do Docker), feita em 03/12/2026:
- Servidor HTTP do próprio Java (`com.sun.net.httpserver`) e uma página em HTML/JS, sem bibliotecas,
  em `src/main/resources/web/index.html`.
- Passos: vídeo (capítulos da GoPro juntos pelo demuxer `concat`), trilha (da pasta ou enviada),
  sincronia (palpites, ajuste fino, giroscópio, relógio visível no quadro), HUD (modelo, cores, mapa,
  layout JSON do app), vídeo final (codificador, resolução, trecho, progresso, cancelar, download).
- Prévia: o FFmpeg extrai o quadro (do capítulo certo) e o Skia desenha o HUD por cima.
- No lugar do gráfico de velocidade do plano original ficaram a prévia com o HUD, o giroscópio e o
  relógio visível, que já resolvem a sincronia no celular.
- Segurança: só arquivos dentro da pasta de vídeos (caminhos que saem dela são recusados). O compose
  publica a porta só em 127.0.0.1, porque a página não tem senha.
- Prévia que toca: cópia leve da gravação (`PreviewVideo`: lado maior de 1280 px, H.264, um
  quadro-chave por segundo, áudio AAC) feita na GPU e servida com `Range`; o navegador não toca
  o HEVC de 10 bits da GoPro. O HUD vem à parte (`POST /api/hud`, PNG transparente, ~70 ms em
  1280×720) com o retângulo de cada mostrador no cabeçalho `X-Hud-Bounds`. Guarda as 5 cópias
  mais recentes.
- Editor do HUD na prévia: arrastar, ligar/desligar, tamanho e estilo; a mesma conta de posição
  do editor do celular (centro normalizado). Exporta e importa o JSON do app.
- Vídeo real da GoPro (HEVC Main 10, girado 180° nos metadados): com os quadros na GPU, a conversão
  para 8 bits (`scale_vaapi=…:format=nv12`) e a rotação (`transpose_vaapi`) ficam explícitas,
  porque o FFmpeg não faz nenhuma das duas sozinho. Sem isso, o H.264 da GPU recusava o vídeo
  ("Broken pipe" na página) e a saída ficava de cabeça para baixo. 20 s de 4K a 0,96× e 10 s de
  1080p a 1,85× do tempo real na Iris Xe.
- O contêiner começa como root e passa para o usuário do computador (`docker-entrypoint.sh`:
  `PUID`/`PGID`, o dono de `/saida` ou o de `/videos`), com os grupos donos de `/dev/dri`. Assim os
  arquivos prontos não ficam com o root e nenhum número de grupo precisa ser configurado.
- O contêiner recebe `TZ` (padrão America/Sao_Paulo): em UTC, os palpites de hora local errariam.
- Strava na página (`PcStrava`): o mesmo app de API do celular, com retorno em
  `http://<endereço da página>/strava/callback` (o Strava aceita `localhost` e `127.0.0.1` sem
  configurar). Client ID/Secret pela página ou por `STRAVA_CLIENT_ID`/`STRAVA_CLIENT_SECRET`;
  ele e os tokens em `/dados/strava.json` (permissão 600); passeios e pontos só na memória. A lista
  começa pelos passeios de um dia antes a um dia depois dos palpites do vídeo.
- Proteções da página, já que ela não tem senha: só aceita os nomes `localhost`, `127.0.0.1` e
  `[::1]` (mais `OVERLAY_HOSTS`) no cabeçalho Host, contra DNS rebinding, e os POST exigem o
  cabeçalho `X-BikeCam`, que outro site não consegue mandar.
- Conferido: o Strava aceita o retorno em `localhost` com o app de API (um endereço errado dá
  `redirect_uri invalid`). O login completo, a lista e o download dos pontos precisam do login
  no navegador.
- Testado no Docker com a Iris Xe: 30 s de 4K atravessando a emenda de dois capítulos, com a mistura
  na GPU, entre 1,0× e 1,25× do tempo real com o notebook já aquecido (1,62× frio). Cancelar apaga o
  arquivo parcial e encerra o FFmpeg.

- Testado numa NVIDIA (RTX 3050 de 6 GB, Windows 11 com Docker Desktop/WSL2, 6 núcleos), com o
  vídeo real da GoPro: NVENC com `overlay_cuda` e `transpose_cuda` funcionam. Dois achados:
  - O `overlay_cuda` devolve quadros alinhados a 32 linhas quando a base vem do decodificador (2176
    em vez de 2160): faixa verde embaixo. O programa mede a sobra com 2 quadros do próprio vídeo
    antes de renderizar e marca o recorte no vídeo (`h264_metadata`/`hevc_metadata`), sem recodificar.
  - O HUD em 4K levava ~100 ms de CPU por quadro ali (23 ms no notebook) e limitava tudo. Os quadros
    do HUD agora são desenhados em paralelo (até 6 threads, uma por núcleo menos uma).
  - 30 s do vídeo: 4K H.264 a 1,14× (0,61× antes), 4K HEVC a 1,23×, 1080p a 3,92× (1,72× antes).
    No notebook (VA-API), 4K a 0,88×, limitado pela iGPU.

Falta:
- Vídeo real da GoPro (capítulos `GX01…`/`GX02…` juntos) e comparar com a renderização do celular.

Primeiro um teste rápido, antes de construir a interface: um programa de linha de comando que
renderiza 1 minuto de vídeo da GoPro com o HUD. Medir a velocidade com CPU e com GPU no
notebook (Intel Iris Xe: VAAPI/QSV) e, se possível, numa NVIDIA.

Arquitetura:
- JAR Kotlin/JVM que reaproveita `core/track`, `core/video`, `core/hud` e `core/gopro`, com o
  HUD desenhado pelo Skiko (Skia).
- Servidor web local com uma página simples, aberta no navegador em `http://localhost:8080`.
  Telas: escolha do vídeo, trilha, sincronia com o gráfico de velocidade, prévia do quadro,
  layout do HUD e acompanhamento da renderização.

Fluxo de vídeo:
- O FFmpeg decodifica o vídeo.
- O JAR gera os quadros do HUD em RGBA com transparência e manda pelo pipe, na mesma taxa de
  atualização do HUD do Android, e não a 30 ou 60 fps.
- O FFmpeg sobrepõe o HUD (`overlay`) e codifica.
- O áudio é copiado.
- Primeira versão: sobreposição na CPU, decodificação e codificação na GPU. Depois, se valer
  a pena: `overlay_cuda`, `overlay_vaapi` ou `overlay_qsv`.

Detecção da GPU, ao iniciar:
1. Listar os aceleradores com `ffmpeg -hwaccels` e `-encoders`.
2. Testar de verdade cada candidato: codificar alguns quadros. Aparecer na lista não garante
   que funciona.
3. Ordem: NVENC (`--gpus all`) → QSV → VAAPI (`/dev/dri`) → AMF (só fora do Docker, no
   Windows) → CPU (libx264/libx265).
4. A página mostra o que foi encontrado e deixa escolher.

Docker:
- Imagem: Temurin 21 JRE + jellyfin-ffmpeg, que já traz NVENC, QSV e VAAPI com os drivers da
  Intel.
- Arquivos compose prontos para NVIDIA, Intel/AMD e só CPU.
- Pastas montadas: `/videos` (entrada), `/saida` e `/dados` (ajustes, tokens do Strava, cache
  de mapas).

| Host | GPU no Docker |
|---|---|
| Linux + NVIDIA | sim (nvidia-container-toolkit, `--gpus all`) |
| Linux + Intel/AMD | sim (`--device /dev/dri`) |
| Windows (WSL2) + NVIDIA | provável (`--gpus all`); NVENC a testar |
| Windows + Intel/AMD | não no Docker: usar o JAR direto com um FFmpeg para Windows (QSV/AMF) |

Conexão com a GoPro no computador:

| Caminho | Situação |
|---|---|
| Cartão SD ou pasta | sempre funciona; primeira versão |
| Cabo USB (Open GoPro com fio) | a câmera vira uma rede USB e responde à mesma API HTTP da lista e do download; sem Bluetooth e mais rápido que o Wi-Fi; segunda etapa |
| Wi-Fi da GoPro | o computador precisa entrar na rede da câmera, e sem outra placa de rede perde a internet |
| Bluetooth | não existe no Docker do Windows e no Linux exige acesso ao D-Bus do host; só fora do Docker no Linux, se fizer falta |

Strava no PC:
- Login pelo navegador com retorno em `http://localhost:8080/strava/callback`. Serve o mesmo
  app do Strava (domínio `localhost`).
- Credenciais do Strava por variável de ambiente ou arquivo em `/dados`, nunca dentro da
  imagem.

**Pronto quando:** um vídeo real da GoPro com trilha do Strava é renderizado no notebook com
GPU, e a imagem fica igual à do celular para o mesmo layout.

### Fase 6: acabamento

- Um README por produto e o README raiz explicando a família.
- Versões e tags por produto (`bikecam-v1.0`, `overlay-v1.0`, `bikegopro-v1.0`,
  `overlaypc-v1.0`).
- Revisar a mudança da API do Strava: nova base a partir de 04/01/2027; o endpoint antigo de
  desautorização sai em 01/06/2027.

## 3. Ordem e tamanho

| Fase | Tamanho | Depende de |
|---|---|---|
| 0 Ponto de retorno | pequeno | — |
| 1 Módulos JVM + hora na virada do segundo | médio | 0 |
| 2 HUD independente | médio | 1 |
| 3 BikeCam × Overlay | grande | 2 |
| 4 BikeGoPro | médio | 1 |
| 5 OverlayPC | grande | 2 |
| 6 Acabamento | pequeno | todas |

A Fase 4 pode vir logo depois da 1, antes da 2 e da 3, se o BikeGoPro for mais urgente.

## 4. Regras que continuam valendo

- Commits e push só quando pedido e só entre 18h e 24h; e-mail pessoal nos commits.
- O segredo do Strava fica fora do repositório, do APK de release e da imagem Docker.
  Os dados do Strava não são guardados.
- O APK de debug contém o segredo e não é publicado.

## 5. Em aberto

- BikeGoPro: a GoPro aceita relógio e celular pareados ao mesmo tempo?
- Qual modelo de GoPro, para saber se há comando de hora com fuso (0x0F) e COHN (HERO12+)?
- PC: há uma máquina com NVIDIA para testar NVENC no Docker do Windows?
