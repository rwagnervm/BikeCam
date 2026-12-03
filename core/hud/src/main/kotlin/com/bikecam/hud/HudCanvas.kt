package com.bikecam.hud

/**
 * Superfície onde o [HudRenderer] desenha. Cada plataforma implementa com a sua biblioteca
 * (android.graphics no celular, Skia no computador); o renderizador só conhece esta interface.
 *
 * Cores em ARGB (0xAARRGGBB). Coordenadas em pixels, com y para baixo. Traços sempre com pontas e
 * junções arredondadas. Texto sempre na fonte dos números do HUD (Teko SemiBold), com suavização.
 */
interface HudCanvas {
    fun save()
    fun restore()

    /** Gira o que for desenhado depois em [degrees] (horário) em volta de ([px], [py]). */
    fun rotate(degrees: Float, px: Float, py: Float)

    fun clipRect(left: Float, top: Float, right: Float, bottom: Float)
    fun clipRoundRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float)

    fun fillRect(left: Float, top: Float, right: Float, bottom: Float, color: Int)
    fun fillRoundRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int)
    fun fillCircle(cx: Float, cy: Float, radius: Float, color: Int)
    fun fillPath(path: HudPath, color: Int)
    fun strokePath(path: HudPath, width: Float, color: Int)
    fun strokeLine(x0: Float, y0: Float, x1: Float, y1: Float, width: Float, color: Int)

    /** Arco da elipse inscrita no retângulo, de [startDeg] (0 = 3 horas, sentido horário) por [sweepDeg]. */
    fun strokeArc(left: Float, top: Float, right: Float, bottom: Float, startDeg: Float, sweepDeg: Float, width: Float, color: Int)

    /** Largura do texto com a fonte em [size] px. */
    fun textWidth(text: String, size: Float): Float

    /** Altura do desenho do algarismo "0" com a fonte em [size] px (para dimensionar pelo tamanho dos números). */
    fun digitHeight(size: Float): Float

    /** Texto com a linha de base em [baseline] e sombra difusa ([shadowRadius] como no Android, deslocada [shadowDy] para baixo). */
    fun drawText(
        text: String, x: Float, baseline: Float, size: Float, align: TextAlign, color: Int,
        shadowRadius: Float, shadowDy: Float, shadowColor: Int,
    )

    /**
     * Pedaço ([srcLeft]..[srcBottom], em pixels da imagem) de um tile do mapa esticado no destino,
     * com filtro bilinear, sem transparência e no tom [look] (ver [MapLook]).
     */
    fun drawMapTile(
        image: HudImage, srcLeft: Int, srcTop: Int, srcRight: Int, srcBottom: Int,
        dstLeft: Float, dstTop: Float, dstRight: Float, dstBottom: Float, look: MapLook,
    )
}

enum class TextAlign { LEFT, CENTER, RIGHT }

/** Tom do fundo do mini-mapa, para a trilha clara se destacar. */
enum class MapLook {
    /** Mapa de ruas quase sem cor e bem escurecido: saturação 0,25 e brilho ~0,5. */
    MUTED,

    /** Foto de satélite com as cores, só um pouco escurecida: saturação 0,9 e brilho 0,75. */
    NATURAL,
}

/** Fundo do mini-mapa escolhido nos ajustes. */
enum class MapBackground(val label: String) {
    NONE("Sem mapa"),
    STREETS("Ruas (OpenStreetMap)"),
    SATELLITE("Satélite (MapTiler)"),
}

/** Imagem da plataforma (tile do mapa). */
interface HudImage {
    val width: Int
    val height: Int
}

/** Retângulo mutável (o renderizador reaproveita um a cada mostrador, sem alocar por quadro). */
class HudRect(var left: Float = 0f, var top: Float = 0f, var right: Float = 0f, var bottom: Float = 0f) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun set(left: Float, top: Float, right: Float, bottom: Float) {
        this.left = left
        this.top = top
        this.right = right
        this.bottom = bottom
    }

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    fun copy() = HudRect(left, top, right, bottom)

    override fun equals(other: Any?) =
        other is HudRect && left == other.left && top == other.top && right == other.right && bottom == other.bottom

    override fun hashCode() = ((left.hashCode() * 31 + top.hashCode()) * 31 + right.hashCode()) * 31 + bottom.hashCode()

    override fun toString() = "HudRect($left, $top, $right, $bottom)"
}

/** Fonte de tiles quadrados do mapa (OpenStreetMap, satélite…), em coordenadas XYZ. */
interface TileSource {
    /** Crédito exigido pela fonte, mostrado no mini-mapa enquanto há tiles na tela. */
    val attribution: String get() = "© OpenStreetMap"

    val look: MapLook get() = MapLook.MUTED

    /** Lado do tile em pixels: o zoom é escolhido para cada tile aparecer perto do tamanho original. */
    val tileSizePx: Int get() = 256

    /** Nunca bloqueia: devolve o tile se estiver em memória; senão null e busca em segundo plano. */
    fun tile(z: Int, x: Int, y: Int): HudImage?

    /** Só consulta a memória, sem disparar download (usado para o fallback de zoom menor). */
    fun peek(z: Int, x: Int, y: Int): HudImage? = null

    /** Bloqueia até [timeoutMs] esperando o tile (disco ou rede). Só para fora das threads de vídeo/UI. */
    fun await(z: Int, x: Int, y: Int, timeoutMs: Long): HudImage? = tile(z, x, y)
}
