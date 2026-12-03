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
| **GoProBike** | celular Android e Wear OS | acerta a hora da GoPro, inicia/para, HiLight, bateria e cartão |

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
  goprobike/            com.bikecam.goprobike (celular)
  goprobike-wear/       com.bikecam.goprobike (relógio; mesmo pacote, exigido pela Data Layer)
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

### Fase 4: GoProBike (celular e relógio) ✅ (02/12/2026, falta testar com a GoPro e o relógio)

Feito:
- `core/gopro`: status 6 (superaquecendo), 33 (cartão, int8 com sinal), 35 (segundos de vídeo
  restantes), 54 (KB livres, uint64) e 85 (fria demais), conferidos no SDK Python oficial do Open GoPro;
  `SdCardStatus` e `GoProFormat` (tempos e espaço), com testes. O status 13 (segundos gravados) e o 70
  (bateria) já eram lidos. Os outros apps passam a receber esses status também, sem mudar nada neles.
- `core/gopro-remote` (biblioteca Android): `GoProRemote` (câmera salva, conectar/liberar,
  gravar/parar e HiLight com vibração) e `GoProRemoteService`. O serviço fica em primeiro plano como
  `connectedDevice`, com wake lock parcial para o keep alive de 3 s, e mostra uma notificação com
  Gravar/Parar, HiLight e Liberar. O app pode acrescentar algo à notificação pelo `GoProRemoteHost`.
- `apps/goprobike` (`com.bikecam.goprobike`, 0.3.0): tecla grande, estado, prévia ao vivo e escolha
  da câmera.
- `apps/goprobike-wear` (mesmo pacote, minSdk 30): Compose for Wear OS Material 3 1.5.6 e Ongoing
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

Fica para depois: o botão remoto ESP32 comandar a GoPro pelo GoProBike.

**Pronto quando:** o relógio inicia e para a GoPro num pedal real e a hora do vídeo bate com a
do ciclocomputador em menos de 0,5 s.

### Fase 5: BikeCamOverlayPC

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
- Versões e tags por produto (`bikecam-v1.0`, `overlay-v1.0`, `goprobike-v1.0`,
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
| 4 GoProBike | médio | 1 |
| 5 OverlayPC | grande | 2 |
| 6 Acabamento | pequeno | todas |

A Fase 4 pode vir logo depois da 1, antes da 2 e da 3, se o GoProBike for mais urgente.

## 4. Regras que continuam valendo

- Commits e push só quando pedido e só entre 18h e 24h; e-mail pessoal nos commits.
- O segredo do Strava fica fora do repositório, do APK de release e da imagem Docker.
  Os dados do Strava não são guardados.
- O APK de debug contém o segredo e não é publicado.

## 5. Em aberto

- GoProBike: a GoPro aceita relógio e celular pareados ao mesmo tempo?
- Qual modelo de GoPro, para saber se há comando de hora com fuso (0x0F) e COHN (HERO12+)?
- PC: há uma máquina com NVIDIA para testar NVENC no Docker do Windows?
