package com.example.ibizacustommap

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import com.example.ibizacustommap.DashboardIcons.Icon
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Dibuja el salpicadero sobre un Canvas de Android. Es un componente puro (no
 * sabe nada de Bluetooth, OBD ni Android Auto): recibe un [TelemetrySnapshot]
 * ya calculado y lo pinta. Diseño de referencia: `docs/design/referencia.webp`.
 * Todos los parámetros visuales salen de un [DashTheme] ([ThemeStore]).
 *
 * Lo usan MainScreen (Android Auto), DashboardPreviewActivity, DebugFrameExporter
 * y la pantalla de ajuste del diseño (debug); cada uno tiene su propia
 * instancia, porque guarda cachés y estado de animación.
 *
 * Capas:
 * 1. **Estática** (fondo, placas, marcos, neón, escala, iconos, haces, logo):
 *    se pinta UNA vez en un bitmap por tamaño de superficie y por valores de
 *    los campos "estáticos" del tema. Si estos cambian (p. ej. moviendo un
 *    slider) se regenera con un debounce de [STATIC_DEBOUNCE_MS].
 * 2. **Dinámica**: valores, barras, arco de RPM y marcha, cada frame.
 * 3. **Bloom global por umbral**: el frame a 1/4 (copia estática reducida más
 *    la parte dinámica redibujada a 1/4) pasa por un umbral de luminancia con
 *    rodilla suave, se le suma la capa emisiva (neón, halo de la marcha,
 *    aguja, zona roja), se desenfoca ([BoxBlur]) y se suma al frame (PLUS).
 *
 * Sin reservas de memoria por frame: Paint, rectángulos, búferes de texto
 * ([TextBuf]), métricas y bitmaps se crean una vez. Solo se reserva al cambiar
 * el tamaño o el tema, una vez por minuto (la hora) y ~1 vez por segundo si
 * hay [metricsSink].
 *
 * Coordenadas: lienzo de diseño de [DESIGN_W] × [DESIGN_H] unidades escalado
 * a la superficie entera de Android Auto (o al área que se le pase).
 */
class DashboardRenderer(
    private val logo: Bitmap? = null,
    /** Chivato de calibración (R:, RAW, SIM_OK). Solo en builds de debug. */
    private val debugOverlay: Boolean = BuildConfig.DEBUG,
    private val themeSource: StateFlow<DashTheme> = ThemeStore.theme,
    /** Si no es null, aquí se publica el resumen de métricas (~1 vez por segundo). */
    private val metricsSink: MutableStateFlow<MetricsSummary?>? = null,
    private val metricsOverlay: StateFlow<Boolean> = DashDebug.showMetricsOverlay,
    /** Tipografía de números y etiquetas. Por defecto, la del sistema. */
    typefaces: DashTypefaces = DashTypefaces.system(),
    /**
     * Placa pre-renderizada (2400×1080, [loadPlate]) para la capa estática.
     * Null → diseño procedural, igual que con plate.usePlate = 0.
     */
    private val plate: Bitmap? = null,
    /** Modo calibración (debug): contornos de todas las zonas y del arco encima del frame. */
    private val calibrationOverlay: StateFlow<Boolean> = DashDebug.plateCalibration,
) {

    /** Tiempos de los últimos frames. */
    val metrics = RenderMetrics()

    // ------------------------------------------------------------------
    // Pinceles y objetos reutilizados en cada frame
    // ------------------------------------------------------------------

    private val tfBold: Typeface = typefaces.number
    private val tfLabel: Typeface = typefaces.label

    private val numberPaint = textPaint(tfBold, WHITE)
    private val labelPaint = textPaint(tfLabel, WHITE)
    private val unitPaint = textPaint(tfLabel, UNIT)
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    /** Variante B: tiñe la banda metálica (multiplica) antes de sumarle la luz del arco. */
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        if (Build.VERSION.SDK_INT >= 29) blendMode = BlendMode.MULTIPLY else xfermode = MULTIPLY_MODE
    }
    // Geometría angular: ningún trazo con remate ni unión redondos.
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val glowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val glowText = textPaint(tfBold, WHITE).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeJoin = Paint.Join.MITER
        textAlign = Paint.Align.CENTER
    }

    /** Trazados reutilizados en cada frame (barra en paralelogramo, cajetín del aviso). */
    private val barPath = Path()

    /** Arco activo y su borde sobre la placa (siguen la forma real de los anillos). */
    private val bandPath = Path()
    private val edgePath = Path()
    private val bannerPath = Path()

    /** Alto de la cifra "8" por unidad de tamaño de letra (para dimensionar la marcha). */
    private val gearCapRatio: Float = run {
        val p = textPaint(tfBold, WHITE).apply { textSize = 100f }
        val bounds = Rect()
        p.getTextBounds("8", 0, 1, bounds)
        (bounds.height() / 100f).takeIf { it > 0f } ?: 0.7f
    }
    private val composite = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        if (Build.VERSION.SDK_INT >= 29) blendMode = BlendMode.PLUS
        else xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    private val overlayPaint = textPaint(tfLabel, Color.WHITE)

    private val arcRect = RectF()
    private val tmpRect = RectF()
    private val glyphBounds = Rect()
    private val barTmp = RectF()
    private val dstRect = RectF()
    private val fullArea = Rect()
    private val fm = Paint.FontMetrics()
    private val buf = TextBuf()
    private val buf2 = TextBuf()

    // ------------------------------------------------------------------
    // Caché y estado
    // ------------------------------------------------------------------

    private var geo: Geometry? = null
    private var lay: PanelLayout? = null
    private var background: Bitmap? = null
    private var bloom: Bloom? = null

    /** Placa escalada al tamaño actual (caché por tamaño, ver [scaledPlate]). */
    private var plateScaled: Bitmap? = null

    /** Pincel del modo calibración. */
    private val calibPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** Tema con el que se construyó la capa estática (y la geometría). */
    private var sTheme = DashTheme()
    private var builtKey: DoubleArray? = null

    /** Tema de este frame (para todo lo dinámico). */
    private var dTheme = DashTheme()
    private var lastTheme: DashTheme? = null

    /** Tema estático pendiente de aplicar tras el debounce. */
    private var pendingTheme: DashTheme? = null
    private var pendingSince = 0L

    // Shaders dinámicos: se rehacen solo si cambian el tema o la geometría.
    private var shaderTheme: DashTheme? = null
    private var shaderGeo: Geometry? = null
    private var silver: Shader? = null
    private var redActive: Shader? = null
    /** Placa: degradado de colores del tramo encendido (null = plateado + rojo). */
    private var rpmGradient: Shader? = null
    /** Placa B: el mismo degradado a tono completo, para teñir la banda (null en A). */
    private var rpmTint: Shader? = null
    private var gearHaloColor = 0

    /** Lienzo de la capa emisiva estática (1/4); solo mientras se construye la capa estática. */
    private var staticGlow: Canvas? = null

    /** 1 píxel real en unidades de diseño. */
    private var onePx = 1f

    /** 1 píxel real en unidades locales del cuentavueltas. */
    private var gaugePx = 1f

    /** RPM que se pintan: se acercan a la lectura real en cada frame para que el arco no vaya a saltos. */
    private var shownRpm = Float.NaN

    private var clockMinute = -1L
    private var clockText = DashFormat.NO_DATA

    /** Última capa de bloom ya procesada (para depuración). */
    val lastBloom: Bitmap? get() = bloom?.current

    /**
     * @param area zona donde dibujar (stableArea de Android Auto, en
     *   coordenadas de la superficie). Null o inválida → superficie completa.
     */
    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        s: TelemetrySnapshot,
        area: Rect? = null,
        nowMs: Long = SystemClock.uptimeMillis(),
    ) {
        val t0 = System.nanoTime()
        canvas.drawColor(Color.BLACK)
        if (width <= 0 || height <= 0) return
        fullArea.set(0, 0, width, height)
        val a = if (area != null && !area.isEmpty && fullArea.contains(area)) area else fullArea

        val t = themeSource.value
        if (t !== lastTheme) onThemeChanged(t, nowMs)
        dTheme = t
        val g = ensureStatic(a.width(), a.height(), t, nowMs)
        val b = bloom ?: return
        ensureDynamicShaders(t, g)

        shownRpm = when {
            s.rpm.isNaN() -> Float.NaN
            shownRpm.isNaN() -> s.rpm
            else -> shownRpm + (s.rpm - shownRpm) * RPM_SMOOTHING
        }

        // 1. Capa estática.
        background?.let { canvas.drawBitmap(it, a.left.toFloat(), a.top.toFloat(), null) }
        val t1 = System.nanoTime()

        // Con intensidad 0 el umbral no aporta nada: no hace falta el frame a 1/4.
        val threshold = t.bloom.intensity > 0f

        // 2. Capa dinámica en pantalla, con lo emisivo a la capa de bloom.
        b.begin(threshold)
        canvas.save()
        canvas.translate(a.left.toFloat(), a.top.toFloat())
        designSpace(canvas, g)
        b.emissiveCanvas.save()
        b.emissiveCanvas.scale(b.sx, b.sy)
        designSpace(b.emissiveCanvas, g)
        drawDynamic(canvas, b.emissiveCanvas, g, s, nowMs)
        b.emissiveCanvas.restore()
        canvas.restore()
        val t2 = System.nanoTime()

        // 3. Bloom: la parte dinámica otra vez a 1/4 sobre la copia estática,
        //    umbral + emisivo, desenfoque y suma sobre la misma área.
        if (threshold) {
            b.frameCanvas.save()
            b.frameCanvas.scale(b.sx, b.sy)
            designSpace(b.frameCanvas, g)
            drawDynamic(b.frameCanvas, null, g, s, nowMs)
            b.frameCanvas.restore()
        }
        b.finish(t.bloom, threshold)
        dstRect.set(a)
        canvas.drawBitmap(b.current, null, dstRect, composite)
        val t3 = System.nanoTime()

        if (metrics.record(t0, t1 - t0, t2 - t1, t3 - t2)) metricsSink?.value = metrics.summary()
        if (calibrationOverlay.value) drawCalibration(canvas, a, g)
        if (metricsOverlay.value) drawMetricsOverlay(canvas, a, g)
    }

    private fun designSpace(c: Canvas, g: Geometry) {
        c.scale(g.u, g.u)
        c.translate(0f, g.oy)
    }

    private fun drawDynamic(c: Canvas, glow: Canvas?, g: Geometry, s: TelemetrySnapshot, nowMs: Long) {
        drawGaugeDynamic(c, glow, g, s, nowMs)
        drawCells(c, g, s)
        drawBottom(c, g, s)
        drawTop(c, g, s)
        if (s.link != LinkState.LIVE) drawStatusBanner(c, g, s.link)
        if (debugOverlay) drawDebug(c, s)
    }

    // ------------------------------------------------------------------
    // Tema
    // ------------------------------------------------------------------

    /** Solo al cambiar de tema (no por frame): ¿cambia algo que obligue a regenerar la capa estática? */
    private fun onThemeChanged(t: DashTheme, nowMs: Long) {
        lastTheme = t
        val key = ThemeFields.staticKey(t)
        if (builtKey?.contentEquals(key) == true) {
            pendingTheme = null
        } else {
            pendingTheme = t
            pendingSince = nowMs
        }
    }

    private fun ensureStatic(w: Int, h: Int, t: DashTheme, nowMs: Long): Geometry {
        val current = geo
        val pending = pendingTheme
        val theme = when {
            current == null -> t
            current.w != w || current.h != h -> pending ?: sTheme
            pending != null && nowMs - pendingSince >= STATIC_DEBOUNCE_MS -> pending
            else -> return current
        }
        pendingTheme = null
        return buildStatic(w, h, theme)
    }

    private fun buildStatic(w: Int, h: Int, theme: DashTheme): Geometry {
        sTheme = theme
        builtKey = ThemeFields.staticKey(theme)
        val g = Geometry(w, h, theme, plate != null)
        onePx = 1f / g.u
        gaugePx = 1f / (g.u * g.k)
        lay = computeLayout(g)

        val bw = max(1, w / BLOOM_DOWNSCALE)
        val bh = max(1, h / BLOOM_DOWNSCALE)
        val glowBitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val glowCanvas = Canvas(glowBitmap).apply {
            drawColor(Color.BLACK)
            scale(bw.toFloat() / w, bh.toFloat() / h)
            designSpace(this, g)
        }
        staticGlow = glowCanvas
        // No se reciclan los bitmaps anteriores: un frame en vuelo podría estar usándolos.
        val bg = renderBackground(g)
        staticGlow = null
        // Con la placa, el bloom parte solo de lo que dibuja el código (sobre
        // negro, a 1/4): la placa no brilla, ya trae sus propios brillos.
        val bloomBase = if (g.plateMode) {
            Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { small ->
                val c = Canvas(small)
                c.drawColor(Color.BLACK)
                c.scale(bw.toFloat() / w, bh.toFloat() / h)
                designSpace(c, g)
                drawPlateCodeStatic(c, g, null)
            }
        } else {
            bg
        }
        background = bg
        bloom = Bloom(w, h, bw, bh, bloomBase, glowBitmap)
        geo = g
        return g
    }

    /** Placa escalada (bilineal) al tamaño de la superficie; solo se rehace si cambia el tamaño. */
    private fun scaledPlate(g: Geometry): Bitmap? {
        val src = plate ?: return null
        val pw = max(1, (PLATE_W * g.plateScale).roundToInt())
        val ph = max(1, (PLATE_H * g.plateScale).roundToInt())
        plateScaled?.let { if (it.width == pw && it.height == ph) return it }
        val scaled = if (src.width == pw && src.height == ph) src else Bitmap.createScaledBitmap(src, pw, ph, true)
        plateScaled = scaled
        return scaled
    }

    private fun ensureDynamicShaders(t: DashTheme, g: Geometry) {
        if (t === shaderTheme && g === shaderGeo) return
        shaderTheme = t
        shaderGeo = g
        // Variante B: el arco se SUMA a la banda metálica de la placa (la
        // ilumina), con los colores atenuados por additiveGain.
        val gain = if (g.arcOnBand) t.plate.additiveGain else 1f
        silver = SweepGradient(
            0f, 0f,
            intArrayOf(scaleRgb(t.arc.litStartColor, gain), scaleRgb(t.arc.litEndColor, gain), scaleRgb(t.arc.litEndColor, gain)),
            floatArrayOf(0f, g.scaleEnd, 1f),
        ).apply { setLocalMatrix(g.fromZero) }
        redActive = RadialGradient(
            0f, 0f, g.gOuter,
            intArrayOf(scaleRgb(t.arc.redInnerColor, gain), scaleRgb(t.arc.redInnerColor, gain), scaleRgb(t.arc.redOuterColor, gain)),
            floatArrayOf(0f, g.gInner / g.gOuter, 1f), Shader.TileMode.CLAMP,
        )
        // Placa (A y B), según rpmGradient: 1 = degradado por posición con los
        // colores de los LEDs del primer diseño (blanco que se calienta, naranja
        // y rojo); 2 = blanco plano y rojo plano desde la zona roja (corte
        // seco), que solo se ve al llegar a ella; 0 = plateado + rojo.
        // En B, dos pasadas: el color tiñe la banda (multiplicar, conserva su
        // relieve y satura) y luego se le suma algo de luz (rpmGainB), para
        // que los colores no se queden en un blanco lavado.
        val p = t.plate
        fun rpmShader(k: Float): Shader {
            fun at(rpm: Float) = g.sweepFor(rpm) / 360f
            val white = scaleRgb(p.rpmWhiteColor, k)
            val red = scaleRgb(p.rpmRedColor, k)
            val redAt = at(RpmScale.RED_RPM)
            val (colors, stops) = if (p.rpmGradient == 2) {
                intArrayOf(white, white, red, red) to floatArrayOf(0f, redAt, redAt, 1f)
            } else {
                intArrayOf(white, scaleRgb(p.rpmWarmColor, k), scaleRgb(p.rpmOrangeColor, k), red, red, red) to
                    floatArrayOf(
                        0f, at(p.rpmWarmAt),
                        at(max(p.rpmWarmAt, p.rpmOrangeAt)),
                        at(max(max(p.rpmWarmAt, p.rpmOrangeAt), RpmScale.RED_RPM)),
                        g.scaleEnd, 1f,
                    )
            }
            return SweepGradient(0f, 0f, colors, stops).apply { setLocalMatrix(g.fromZero) }
        }
        val useGradient = g.plateMode && p.rpmGradient != 0
        rpmGradient = if (useGradient) rpmShader(if (g.arcOnBand) p.rpmGainB else 1f) else null
        rpmTint = if (useGradient && g.arcOnBand) rpmShader(1f) else null
        setAdditive(arcPaint, g.arcOnBand)
        val c = t.gear.haloColor
        val k = t.gear.haloIntensity
        gearHaloColor = Color.rgb((Color.red(c) * k).toInt(), (Color.green(c) * k).toInt(), (Color.blue(c) * k).toInt())
    }

    // ------------------------------------------------------------------
    // Geometría
    // ------------------------------------------------------------------

    /**
     * Geometría del frame en unidades de diseño. Dos modos:
     * - **Procedural**: todo se calcula a partir de las constantes y del tema.
     * - **Placa** ([plateMode]): la imagen de la placa se encaja (sin
     *   deformar) en el área, y las zonas de datos y el cuentavueltas salen de
     *   [PlateTheme] y [PlateZonesTheme], medidos en la placa de 2400×1080.
     *   Los elementos dinámicos se adaptan a la placa, no al revés.
     * En los dos, el cuentavueltas usa coordenadas locales (centro en 0,0)
     * escaladas por [k], para que el código de dibujo sea el mismo.
     */
    private class Geometry(val w: Int, val h: Int, theme: DashTheme, plateAvailable: Boolean) {
        val u = min(w / DESIGN_W, h / DESIGN_H)
        val vw = w / u
        val vh = h / u
        val oy = (vh - DESIGN_H) / 2f
        val cx = vw / 2f

        val plateMode = plateAvailable && theme.plate.usePlate == 1

        /** Variante del arco activo sobre la placa: true = B (iluminando la banda metálica, aditivo). */
        val arcOnBand = plateMode && theme.plate.arcVariant == 1

        // Placa encajada en el área: escala, márgenes (px) y paso a unidades de diseño.
        val plateScale = min(w / PLATE_W, h / PLATE_H)
        val plateLeft = (w - PLATE_W * plateScale) / 2f
        val plateTop = (h - PLATE_H * plateScale) / 2f
        private val designPerPlatePx = plateScale / u
        fun plateX(px: Float) = (plateLeft + px * plateScale) / u
        fun plateY(py: Float) = (plateTop + py * plateScale) / u - oy
        private fun zone(l: Float, t: Float, r: Float, b: Float) =
            RectF(plateX(l * PLATE_W), plateY(t * PLATE_H), plateX(r * PLATE_W), plateY(b * PLATE_H))

        private val z = theme.zones
        private val pt = theme.plate

        // ---- Cuentavueltas ----

        /** Radio medio y ancho del arco activo en unidades locales. */
        val gR: Float
        val band: Float

        /**
         * Lift (forma de la placa, ver [shrink]) de los bordes interior y
         * exterior del arco activo. En A el arco mide grooveArcWidth y va
         * centrado en el surco: sus lifts se interpolan entre los de los dos
         * bordes del surco, para que siga centrado también donde se cierra.
         */
        val liftIn: Float
        val liftOut: Float
        init {
            if (plateMode && arcOnBand) {
                val inner = pt.bandInner
                val outer = max(inner + 1f, pt.bandOuter)
                gR = (inner + outer) / 2f / PLATE_LOCAL
                band = (outer - inner) / PLATE_LOCAL
                liftIn = pt.bandInnerLift
                liftOut = pt.bandOuterLift
            } else if (plateMode) {
                val gi = pt.grooveInner
                val go = max(gi + 1f, pt.grooveOuter)
                val w = pt.grooveArcWidth.coerceIn(1f, go - gi)
                val mid = (gi + go) / 2f
                fun liftAt(r: Float) = pt.grooveInnerLift + (pt.grooveOuterLift - pt.grooveInnerLift) * (r - gi) / (go - gi)
                gR = mid / PLATE_LOCAL
                band = w / PLATE_LOCAL
                liftIn = liftAt(mid - w / 2f)
                liftOut = liftAt(mid + w / 2f)
            } else {
                gR = G_R
                band = theme.arc.bandWidth
                liftIn = 0f
                liftOut = 0f
            }
        }
        val gInner = gR - band / 2f
        val gOuter = gR + band / 2f
        val gExtent = gOuter + 23f

        // Cuentavueltas lo más grande posible (hasta gaugeHeightShare del
        // alto); las columnas se quedan con el ancho que sobra.
        private val targetExtent = DESIGN_H * theme.layout.gaugeHeightShare / 2f
        val colW = ((vw - 2f * M - 2f * GAUGE_SIDE_GAP - 2f * targetExtent) / 2f)
            .coerceIn(theme.layout.columnMin, max(theme.layout.columnMin, theme.layout.columnMax))
        val extent = min(targetExtent, (vw - 2f * M - 2f * GAUGE_SIDE_GAP - 2f * colW) / 2f)

        /** Escala del cuentavueltas (unidades de diseño por unidad local). */
        val k = if (plateMode) designPerPlatePx * PLATE_LOCAL else extent / gExtent

        /** Centro del cuentavueltas. */
        val gcx = if (plateMode) plateX(pt.gaugeCx) else cx
        val cy = if (plateMode) plateY(pt.gaugeCy) else GAUGE_TOP + extent

        /** Ángulos del arco (grados de Canvas, horario desde las 3). */
        val startDeg = if (plateMode) pt.startDeg else RpmScale.START_DEG
        val sweepDeg = if (plateMode) pt.sweepDeg else RpmScale.SWEEP_DEG

        /** Rotación de los degradados del arco: posición 0 = el "0" de la escala. */
        val fromZero = Matrix().apply { setRotate(startDeg) }
        val scaleEnd = sweepDeg / 360f

        /**
         * Radio de los números de la escala (local); NaN = justo por dentro de
         * las marcas. En la placa, en el hueco que deja el arco: A, por dentro
         * del anillo interior; B, en el surco. Con la escala de 140° a 40° el 0
         * y el 7 no pisan el trapecio de la velocidad (con 135°-45° sí).
         */
        val scaleRadius = if (plateMode) (if (arcOnBand) pt.scaleRadiusB else pt.scaleRadius) / PLATE_LOCAL else Float.NaN

        /** Radio desde el que salen hacia dentro las marcas de la escala: en la placa, el borde interior del surco (sobre el anillo interior). */
        val tickR = if (plateMode) pt.grooveInner / PLATE_LOCAL else gInner

        /**
         * Forma real de los anillos de la placa: no son círculos. En la mitad
         * de arriba sí lo son (radios de PlateTheme), pero hacia abajo se
         * cierran: el radio a un ángulo de seno s es R − squash·max(0, s + lift),
         * con un lift por borde (desde qué altura empieza a cerrarse; > 0, por
         * encima de la horizontal). Medido en la placa con un error de ~3 px.
         * En procedural squash = 0: círculos.
         */
        val squash = if (plateMode) pt.squashPx / PLATE_LOCAL else 0f

        /** Lift de las marcas (siguen el anillo interior) y de los números (A: anillo interior; B: centro del surco). */
        val liftTicks = pt.grooveInnerLift
        val liftNumbers = if (arcOnBand) (pt.grooveInnerLift + pt.grooveOuterLift) / 2f else pt.grooveInnerLift

        /** Cuánto se cierra hacia dentro (local) un borde de [lift] en la dirección de seno [sin]. */
        fun shrink(sin: Float, lift: Float) = squash * max(0f, sin + lift)

        fun angleFor(rpm: Float) = startDeg + sweepFor(rpm)
        fun sweepFor(rpm: Float) =
            if (rpm.isNaN()) 0f else sweepDeg * (rpm.coerceIn(0f, RpmScale.MAX_RPM) / RpmScale.MAX_RPM)

        // Marcha (local): centro, alto de referencia y ancho máximo.
        val gearZone = zone(z.gearL, z.gearT, z.gearR, z.gearB)
        val gearX = if (plateMode) (gearZone.centerX() - gcx) / k else 0f
        val gearY = if (plateMode) (gearZone.centerY() - cy) / k else 0f
        val gearRefH = if (plateMode) gearZone.height() / k else 2f * GEAR_RING_R
        val gearMaxW = if (plateMode) gearZone.width() / k else GEAR_RING_R * 1.6f

        // Velocidad (local) sobre la placa; en procedural se calcula con el trapecio.
        val speedZone = zone(z.speedL, z.speedT, z.speedR, z.speedB)
        val speedX = if (plateMode) (speedZone.centerX() - gcx) / k else 0f
        val speedMid = if (plateMode) (speedZone.centerY() - cy) / k else (SPEED_TOP + SPEED_BOTTOM) / 2f
        val speedMaxW = if (plateMode) speedZone.width() / k - SPEED_SIDE_PAD else Float.NaN

        val speedTopY = cy + SPEED_TOP * k
        val speedBottomY = cy + SPEED_BOTTOM * k

        /**
         * Semiancho de la muesca central de la franja inferior en su borde
         * superior: lo justo para que la franja no pise el bisel del
         * cuentavueltas ni el panel de la velocidad (solo procedural).
         */
        val notchTop: Float = run {
            var need = 118f
            var y = BOTTOM_TOP
            while (y <= BOTTOM_BOTTOM) {
                val t = (y - BOTTOM_TOP) / (BOTTOM_BOTTOM - BOTTOM_TOP)
                if (t < 0.95f) {
                    var clear = 0f
                    // El bisel solo existe por encima de la abertura inferior (±30° de la vertical).
                    if (y <= cy + extent * COS_30 && y >= cy - extent) {
                        clear = sqrt(extent * extent - (y - cy) * (y - cy))
                    }
                    if (y in speedTopY..speedBottomY) {
                        val f = (y - speedTopY) / (speedBottomY - speedTopY)
                        clear = max(clear, (SPEED_TOP_HALF + (SPEED_BOTTOM_HALF - SPEED_TOP_HALF) * f) * k)
                    }
                    if (clear > 0f) need = max(need, (clear + 8f - NOTCH_BOTTOM * t) / (1f - t))
                }
                y += 2f
            }
            need
        }

        /** Logo: en procedural, centrado bajo la velocidad; en la placa, en su zona. */
        val logoZone: RectF = if (plateMode) {
            zone(z.logoL, z.logoT, z.logoR, z.logoB)
        } else {
            val lh = min(LOGO_H, BOTTOM_BOTTOM - speedBottomY - 10f).coerceAtLeast(24f)
            val lcy = (speedBottomY + BOTTOM_BOTTOM) / 2f
            RectF(cx - 200f, lcy - lh / 2f, cx + 200f, lcy + lh / 2f)
        }

        // ---- Zonas de datos ----

        val leftCells: List<RectF> = if (plateMode) {
            listOf(
                zone(z.cell1L, z.cell1T, z.cell1R, z.cell1B),
                zone(z.cell2L, z.cell2T, z.cell2R, z.cell2B),
                zone(z.cell3L, z.cell3T, z.cell3R, z.cell3B),
            )
        } else {
            List(3) { i ->
                val t = PANEL_TOP + i * (PANEL_H + PANEL_GAP)
                RectF(M, t, M + colW, t + PANEL_H)
            }
        }
        val rightCells: List<RectF> = if (plateMode) {
            listOf(
                zone(z.cell4L, z.cell4T, z.cell4R, z.cell4B),
                zone(z.cell5L, z.cell5T, z.cell5R, z.cell5B),
                zone(z.cell6L, z.cell6T, z.cell6R, z.cell6B),
            )
        } else {
            List(3) { i ->
                val t = PANEL_TOP + i * (PANEL_H + PANEL_GAP)
                RectF(vw - M - colW, t, vw - M, t + PANEL_H)
            }
        }
        val clock = if (plateMode) zone(z.clockL, z.clockT, z.clockR, z.clockB) else RectF(M, TOP_Y, M + TOP_W, TOP_Y + TOP_H)
        val temp = if (plateMode) zone(z.tempL, z.tempT, z.tempR, z.tempB) else RectF(vw - M - TOP_W, TOP_Y, vw - M, TOP_Y + TOP_H)
        val bottomLeft = RectF(M, BOTTOM_TOP, cx - notchTop, BOTTOM_BOTTOM)
        val bottomRight = RectF(cx + notchTop, BOTTOM_TOP, vw - M, BOTTOM_BOTTOM)

        /** Placa: las dos mitades de cada franja inferior (encendido, lambda, consumo, autonomía). */
        val bottomZones: List<RectF> = listOf(
            zone(z.bottom1L, z.bottom1T, z.bottom1R, z.bottom1B),
            zone(z.bottom2L, z.bottom2T, z.bottom2R, z.bottom2B),
            zone(z.bottom3L, z.bottom3T, z.bottom3R, z.bottom3B),
            zone(z.bottom4L, z.bottom4T, z.bottom4R, z.bottom4B),
        )

        /** Margen interior de las zonas de la placa (unidades de diseño). */
        val zonePad = pt.zonePad * designPerPlatePx

        /** Separación del texto de las celdas respecto al borde interior de su zona (unidades de diseño). */
        val cellTextPad = pt.cellTextPad * designPerPlatePx

        /** Alto de referencia de las celdas: en la placa, la media de sus zonas. */
        val panelH = if (plateMode) (leftCells + rightCells).map { it.height() }.average().toFloat() else PANEL_H
        private val cellScale = panelH / PANEL_H
        // En la placa, las barras suben barLift px: más abajo pisan el chaflán inferior del panel.
        val barTop = BAR_TOP * cellScale - if (plateMode) pt.barLift * designPerPlatePx else 0f
        val barH = BAR_H * cellScale
        /** "PEAK" de la celda de G-Force: en la placa, apoyado en el borde inferior de la barra (no cabe más abajo). */
        val peakBaseline = if (plateMode) barTop + barH else PEAK_BASELINE

        // Chaflanes de los paneles (a 45°), acotados para que quepan.
        val chamferOuter = theme.panel.chamferOuter
        val chamferInner = theme.panel.chamferInner

        /** Barras a todo el ancho del panel; solo se apartan de los chaflanes inferiores (o del margen de la zona). */
        val bars: List<RectF> = List(6) { i ->
            val r = cell(i)
            val right = i >= 3
            val barBottom = r.top + barTop + barH
            if (plateMode) {
                // Los paneles se cierran en chaflán por abajo (más por el lado del cuentavueltas): margen a los dos lados.
                val innerPad = pt.barInnerPad * designPerPlatePx
                val outerPad = pt.barOuterPad * designPerPlatePx
                if (right) RectF(r.left + innerPad, r.top + barTop, r.right - outerPad, barBottom)
                else RectF(r.left + outerPad, r.top + barTop, r.right - innerPad, barBottom)
            } else {
                // A la altura de la barra, cuánto se mete cada chaflán inferior (más 4 de aire).
                fun inset(cut: Float) = max(12f, min(cut, PANEL_H / 2f) - (r.bottom - barBottom) + 4f)
                val left = r.left + inset(if (right) chamferInner else chamferOuter)
                val end = r.right - inset(if (right) chamferOuter else chamferInner)
                RectF(left, r.top + barTop, end, barBottom)
            }
        }

        /**
         * Degradados de las barras: refrigerante, admisión, carga, boost, pedal.
         * En espejo: la columna izquierda se llena de izquierda a derecha y la
         * derecha de derecha a izquierda (siempre desde el borde exterior).
         */
        val barShaders: List<Shader> = BAR_COLORS.mapIndexed { i, (from, to) ->
            val b = bars[i]
            if (i < 3) LinearGradient(b.left, 0f, b.right, 0f, from, to, Shader.TileMode.CLAMP)
            else LinearGradient(b.right, 0f, b.left, 0f, from, to, Shader.TileMode.CLAMP)
        }

        /** Borde interior de la franja inferior izquierda (la muesca en diagonal) a la altura [y]. */
        fun notchEdgeLeft(y: Float): Float =
            cx - notchTop + (notchTop - NOTCH_BOTTOM) * (y - BOTTOM_TOP) / (BOTTOM_BOTTOM - BOTTOM_TOP)

        fun cell(i: Int) = if (i < 3) leftCells[i] else rightCells[i - 3]
    }

    /**
     * Maqueta de textos e iconos de paneles y franja inferior, calculada con
     * la capa estática (tamaños y posiciones fijos; el dinámico solo dibuja
     * valores en estos anclajes). Columna derecha en espejo de la izquierda:
     * icono junto al borde exterior y bloque etiqueta + valor junto al borde
     * interior (el que da al cuentavueltas).
     */
    private class PanelLayout(
        val valueSize: Float,
        val unitSize: Float,
        val labelSize: Float,
        /** Alto de las mayúsculas/cifras del valor: tamaño de los iconos. */
        val iconSize: Float,
        /** Líneas base dentro de la celda (desde su borde superior). */
        val valueBaseline: Float,
        val labelBaseline: Float,
        /** Por celda: x del icono (borde izquierdo) y anclaje del bloque. */
        val cellIconX: FloatArray,
        val cellAnchor: FloatArray,
        /** Franja inferior: tamaños propios (se encogen si no cabe todo). */
        val bottomValueSize: Float,
        val bottomUnitSize: Float,
        val bottomLabelSize: Float,
        val bottomIconSize: Float,
        val bottomIconGap: Float,
        val bottomBaseline: FloatArray,
        val bottomLabelBaseline: FloatArray,
        /** Ign Timing, Lambda, consumo, autonomía: anclaje y ancho máximo del valor. */
        val bottomAnchor: FloatArray,
        val bottomSlotW: FloatArray,
        /** Iconos de la franja: bujía, gota, surtidor (x del borde izquierdo). */
        val bottomIconX: FloatArray,
        /** Separadores en diagonal de cada franja (x en el centro). */
        val bottomDividerX: FloatArray,
    )

    /**
     * Calcula la maqueta de paneles y franja inferior para la capa estática.
     * Solo al construir la capa estática (puede reservar memoria).
     */
    private fun computeLayout(g: Geometry): PanelLayout {
        val ty = sTheme.typography
        // Alto de las cifras = valueCapShare del alto del panel (en la placa,
        // el alto medio de sus zonas); etiqueta y unidad, en proporción al valor.
        val cap = g.panelH * ty.valueCapShare
        val valueSize = cap / gearCapRatio
        val unitSize = valueSize * ty.unitScale
        val labelSize = valueSize * ty.labelScale
        val iconSize = cap * sTheme.layout.iconScale
        // Bloque etiqueta + valor (franja inferior, a tamaño completo).
        val blockH = labelSize * gearCapRatio + LABEL_GAP + cap

        // Celdas: en la placa el texto va algo más pequeño (cellTextScale),
        // para que quepa holgado dentro de los paneles dibujados.
        val cellK = if (g.plateMode) sTheme.plate.cellTextScale else 1f
        val cellCap = cap * cellK
        val cellValueSize = valueSize * cellK
        val cellLabelSize = labelSize * cellK
        // Bloque etiqueta + valor centrado en el hueco sobre la barra.
        val cellBlockH = cellLabelSize * gearCapRatio + LABEL_GAP + cellCap
        val valueBaseline = (g.barTop - CELL_TEXT_BOTTOM_GAP + cellBlockH) / 2f
        val labelBaseline = valueBaseline - cellCap - LABEL_GAP

        // Celdas: icono junto al borde exterior y bloque junto al interior.
        // El borde interior lleva el chaflán grande: el bloque se aparta lo justo
        // para que la etiqueta (lo más alto del bloque) no lo pise. En la placa,
        // cellTextPad lo separa de los chaflanes dibujados del panel.
        val labelTop = labelBaseline - cellLabelSize * gearCapRatio
        val innerPad = if (g.plateMode) g.cellTextPad else max(0f, g.chamferInner - labelTop) + INNER_PAD
        val outerPad = if (g.plateMode) g.zonePad else OUTER_PAD
        val cellIconX = FloatArray(6)
        val cellAnchor = FloatArray(6)
        for (i in 0 until 6) {
            val r = g.cell(i)
            if (i < 3) {
                cellIconX[i] = r.left + outerPad
                cellAnchor[i] = r.right - innerPad
            } else {
                cellIconX[i] = r.right - outerPad - iconSize
                cellAnchor[i] = r.left + innerPad
            }
        }

        // Franja inferior. Cada icono va junto a su dato, en el lado exterior:
        // izquierda [bujía][IGN TIMING] | [LAMBDA]; derecha [EST. CONS.][gota] | [RANGE][surtidor].
        val num = textPaint(tfBold, WHITE).apply { textSize = valueSize }
        val unit = textPaint(tfLabel, WHITE).apply { textSize = unitSize }
        val label = textPaint(tfLabel, WHITE).apply {
            textSize = labelSize
            letterSpacing = sTheme.detail.labelTracking
        }
        val t = TextBuf()
        fun valueW(sample: String, unitText: String, inline: Boolean): Float {
            t.clear().append(sample)
            val u = if (unitText.isEmpty()) 0f else if (inline) num.measureText(unitText) else unit.measureText(unitText) + UNIT_GAP
            return numberWidth(t, num) + u
        }
        // Anchos a tamaño completo (las autonomías de 4 cifras se encogen al dibujarlas).
        val ignW = max(label.measureText(LABEL_IGN), valueW("-88", "°", inline = true))
        val lambdaW = max(label.measureText(LABEL_LAMBDA), max(valueW("8.88", "", false), num.measureText("CUT")))
        val consW = max(label.measureText(LABEL_CONS), valueW("88.8", "L/100km", false))
        val rangeW = max(label.measureText(LABEL_RANGE), valueW("888", "km", false))
        val withIcon = iconSize + ICON_GAP

        val s: Float
        val baselines = FloatArray(4)
        val labelBaselines = FloatArray(4)
        val anchors: FloatArray
        val iconX: FloatArray
        val dividerX: FloatArray
        val slotW: FloatArray
        if (g.plateMode) {
            // Placa: cada dato (con su icono) centrado en su mitad de franja,
            // con un solo tamaño para los cuatro: el que quepa en todas.
            val z = g.bottomZones
            val need = floatArrayOf(withIcon + ignW, lambdaW, consW + withIcon, rangeW + withIcon)
            var fitS = 1f
            for (i in 0 until 4) {
                fitS = min(fitS, (z[i].width() - 2f * g.zonePad) / need[i])
                fitS = min(fitS, z[i].height() * BOTTOM_BLOCK_SHARE / blockH)
            }
            s = fitS.coerceAtLeast(0.5f)
            for (i in 0 until 4) {
                baselines[i] = z[i].top + (z[i].height() + blockH * s) / 2f
                labelBaselines[i] = baselines[i] - cap * s - LABEL_GAP * s
            }
            // Etiqueta, valor e icono se centran en su zona frame a frame, con el
            // ancho real de cada dato (drawBottomPlate): aquí no hay anclajes fijos.
            anchors = FloatArray(4)
            iconX = FloatArray(3)
            dividerX = floatArrayOf(0f, 0f) // los separadores ya están en la placa
            // Ancho útil del dato en su zona (sin el icono): se encoge si no cabe.
            slotW = FloatArray(4) { i -> z[i].width() - 2f * g.zonePad - if (i == 1) 0f else withIcon * s }
        } else {
            // Dos datos por lado repartidos a lo ancho, con el mismo espacio
            // libre fuera, entre ambos (separador) y junto a la muesca. Hueco
            // útil a la altura de las etiquetas (la muesca va en diagonal).
            val stripH = BOTTOM_BOTTOM - BOTTOM_TOP
            val textTopFull = BOTTOM_TOP + (stripH - blockH) / 2f
            val x0 = M + BOTTOM_OUTER_PAD
            val x1 = g.notchEdgeLeft(textTopFull) - OUTER_PAD
            val usable = x1 - x0
            val leftSum = withIcon + ignW + lambdaW
            val rightSum = consW + withIcon + rangeW + withIcon
            s = min(1f, (usable - 3f * BOTTOM_MIN_GAP) / max(leftSum, rightSum)).coerceAtLeast(0.5f)

            val bottomBaseline = BOTTOM_TOP + (stripH + blockH * s) / 2f
            baselines.fill(bottomBaseline)
            labelBaselines.fill(bottomBaseline - cap * s - LABEL_GAP * s)
            val bIcon = iconSize * s
            val bIconGap = ICON_GAP * s

            val gapL = (usable - leftSum * s) / 3f
            val sparkX = x0 + gapL
            val ignAnchor = sparkX + bIcon + bIconGap + ignW * s
            val lambdaLeft = ignAnchor + gapL
            val lambdaAnchor = lambdaLeft + lambdaW * s
            val divLeft = (ignAnchor + lambdaLeft) / 2f

            val gapR = (usable - rightSum * s) / 3f
            val consAnchor = 2f * g.cx - x1 + gapR
            val dropX = consAnchor + consW * s + bIconGap
            val rangeAnchor = dropX + bIcon + gapR
            val pumpX = rangeAnchor + rangeW * s + bIconGap
            val divRight = (dropX + bIcon + rangeAnchor) / 2f
            anchors = floatArrayOf(ignAnchor, lambdaAnchor, consAnchor, rangeAnchor)
            iconX = floatArrayOf(sparkX, dropX, pumpX)
            dividerX = floatArrayOf(divLeft, divRight)
            slotW = floatArrayOf(ignW * s, lambdaW * s, consW * s, rangeW * s)
        }

        return PanelLayout(
            valueSize = cellValueSize,
            unitSize = cellValueSize * ty.unitScale,
            labelSize = cellLabelSize,
            iconSize = iconSize,
            valueBaseline = valueBaseline,
            labelBaseline = labelBaseline,
            cellIconX = cellIconX,
            cellAnchor = cellAnchor,
            bottomValueSize = valueSize * s,
            bottomUnitSize = unitSize * s,
            bottomLabelSize = labelSize * s,
            bottomIconSize = iconSize * s,
            bottomIconGap = ICON_GAP * s,
            bottomBaseline = baselines,
            bottomLabelBaseline = labelBaselines,
            bottomAnchor = anchors,
            bottomSlotW = slotW,
            bottomIconX = iconX,
            bottomDividerX = dividerX,
        )
    }

    /**
     * Bitmaps del bloom a 1/4 de resolución, todos creados una vez por capa
     * estática: copia reducida del fondo, capa emisiva estática, lienzos de
     * trabajo, búferes de píxeles y dos salidas alternas (por si un frame aún
     * usa la anterior).
     */
    private class Bloom(w: Int, h: Int, private val bw: Int, private val bh: Int, staticFrame: Bitmap, private val staticEmissive: Bitmap) {
        val sx = bw.toFloat() / w
        val sy = bh.toFloat() / h
        private val staticSmall = Bitmap.createScaledBitmap(staticFrame, bw, bh, true)
        private val frameBitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        private val emissiveBitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val frameCanvas = Canvas(frameBitmap)
        val emissiveCanvas = Canvas(emissiveBitmap)
        private val outputs = Array(2) { Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888) }
        private val framePx = IntArray(bw * bh)
        private val emissivePx = IntArray(bw * bh)
        private val tmp = IntArray(bw * bh)
        private var index = 0
        var current: Bitmap = outputs[0]
            private set

        /** [threshold]: si hay que preparar también el frame a 1/4 para el umbral. */
        fun begin(threshold: Boolean) {
            if (threshold) frameCanvas.drawBitmap(staticSmall, 0f, 0f, null)
            emissiveCanvas.drawBitmap(staticEmissive, 0f, 0f, null)
        }

        fun finish(b: BloomTheme, threshold: Boolean) {
            if (threshold) {
                frameBitmap.getPixels(framePx, 0, bw, 0, 0, bw, bh)
                emissiveBitmap.getPixels(emissivePx, 0, bw, 0, 0, bw, bh)
                BloomMath.brightPass(framePx, emissivePx, bw * bh, b.threshold, b.knee, b.intensity)
            } else {
                // Sin umbral, el bloom es solo la capa emisiva (opaca: base negra).
                emissiveBitmap.getPixels(framePx, 0, bw, 0, 0, bw, bh)
            }
            BoxBlur.blurRgb(framePx, tmp, bw, bh, b.radius, b.passes)
            index = 1 - index
            current = outputs[index]
            current.setPixels(framePx, 0, bw, 0, 0, bw, bh)
        }
    }

    // ------------------------------------------------------------------
    // Capa estática (una vez por tamaño y por tema estático)
    // ------------------------------------------------------------------

    private fun renderBackground(g: Geometry): Bitmap {
        val bg = sTheme.background
        val bmp = Bitmap.createBitmap(g.w, g.h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (g.plateMode) {
            // La placa ya trae fondo, viñeta, grano, marcos, paneles, bisel,
            // carcasa, trapecio de la velocidad y neón: encima solo va lo que
            // dibuja el código (escala, iconos, pistas, etiquetas y logo).
            scaledPlate(g)?.let { c.drawBitmap(it, g.plateLeft, g.plateTop, null) }
            designSpace(c, g)
            drawPlateCodeStatic(c, g, staticGlow)
            return bmp
        }
        designSpace(c, g)
        val top = -g.oy
        val bottom = DESIGN_H + g.oy

        // Fondo con viñeta (algo más claro en el centro, oscuro en los bordes)
        // y una textura de carbono casi invisible.
        val edge = lerpColor(bg.baseColor, Color.BLACK, bg.vignette)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        p.shader = RadialGradient(
            g.cx, g.cy, max(g.vw, g.vh) * 0.62f,
            intArrayOf(bg.centerColor, bg.baseColor, edge),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, top, g.vw, bottom, p)
        c.drawRect(0f, top, g.vw, bottom, carbonPaint(alpha255(bg.textureAlpha)))

        drawPlates(c, g)
        drawTopStatic(c, g)

        val sg = staticGlow
        c.save()
        c.translate(g.cx, g.cy)
        c.scale(g.k, g.k)
        sg?.save()
        sg?.translate(g.cx, g.cy)
        sg?.scale(g.k, g.k)
        drawGaugeStatic(c, sg, g)
        drawSpeedPanelStatic(c)
        sg?.restore()
        c.restore()

        drawCellsStatic(c, g)
        drawBottomStatic(c, g)
        applyGrain(bmp)
        return bmp
    }

    /**
     * Placa: lo estático que dibuja el código, en el espacio de diseño. Se
     * llama dos veces: sobre la placa (frame) y sobre negro a 1/4 (base del
     * bloom, [sg] = null), para que la placa no entre en el bloom.
     */
    private fun drawPlateCodeStatic(c: Canvas, g: Geometry, sg: Canvas?) {
        c.save()
        c.translate(g.gcx, g.cy)
        c.scale(g.k, g.k)
        sg?.save()
        sg?.translate(g.gcx, g.cy)
        sg?.scale(g.k, g.k)
        drawGaugeStatic(c, sg, g)
        sg?.restore()
        c.restore()
        drawCellsStatic(c, g)
        drawBottomStatic(c, g)
    }

    /** Fondo estructural: placas chaflanadas detrás y entre los paneles. */
    private fun drawPlates(c: Canvas, g: Geometry) {
        val colBottom = PANEL_TOP + 3f * PANEL_H + 2f * PANEL_GAP
        val left = RectF(M - 8f, PANEL_TOP - 12f, M + g.colW + 20f, colBottom + 12f)
        val right = RectF(g.vw - M - g.colW - 20f, PANEL_TOP - 12f, g.vw - M + 8f, colBottom + 12f)
        // Placas con los mismos chaflanes a 45° que los paneles, algo mayores.
        val po = g.chamferOuter + 4f
        val pi = g.chamferInner + 6f
        plate(c, chamfer(left, po, pi), left, po, pi)
        plate(c, chamfer(right, pi, po), right, pi, po)

        val topL = RectF(M - 8f, 2f, g.clock.right + 56f, TOP_Y + TOP_H + 12f)
        val topR = RectF(g.temp.left - 56f, 2f, g.vw - M + 8f, TOP_Y + TOP_H + 12f)
        plate(c, chamfer(topL, po, pi), topL, po, pi)
        plate(c, chamfer(topR, pi, po), topR, pi, po)

        // Placas pequeñas entre paneles, en el lado que da al cuentavueltas,
        // con dos muescas en el centro.
        for (i in 0 until 2) {
            val gy = PANEL_TOP + (i + 1) * PANEL_H + i * PANEL_GAP + PANEL_GAP / 2f
            val lx0 = g.leftCells[0].right - 46f
            val lx1 = g.leftCells[0].right + 30f
            val rx0 = g.rightCells[0].left - 30f
            val rx1 = g.rightCells[0].left + 46f
            plate(c, hexBar(lx0, lx1, gy, 7f), RectF(), 0f, 0f, bevel = false)
            plate(c, hexBar(rx0, rx1, gy, 7f), RectF(), 0f, 0f, bevel = false)
            barNotches(c, (lx0 + lx1) / 2f, gy, 7f)
            barNotches(c, (rx0 + rx1) / 2f, gy, 7f)
        }

        val bottom = RectF(M - 8f, BOTTOM_TOP - 16f, g.vw - M + 8f, BOTTOM_BOTTOM + 8f)
        plate(c, chamfer(bottom, po, po), bottom, po, po)
    }

    private fun plate(c: Canvas, path: Path, bounds: RectF, cutLeft: Float, cutRight: Float, bevel: Boolean = true) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = sTheme.panel.plateColor }
        c.drawPath(path, fill)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = designLine(1f)
            color = Color.rgb(28, 28, 33)
            // Luz cenital: filo claro arriba, oscuro abajo.
            if (bounds.height() > 0f) shader = litGradient(bounds, color, sTheme.light.edgeLift)
        }
        c.drawPath(path, stroke)
        stroke.shader = null
        if (bevel) {
            stroke.color = Color.argb(alpha255(sTheme.panel.plateBevelAlpha), 255, 255, 255)
            c.drawLine(bounds.left + cutLeft, bounds.top + stroke.strokeWidth, bounds.right - cutRight, bounds.top + stroke.strokeWidth, stroke)

            // Doble línea fina del marco: un segundo contorno paralelo por
            // fuera, a frameLineOffset (los chaflanes a 45° crecen (2-√2)·d).
            val d = sTheme.detail
            if (d.frameLineOffset > 0f && d.frameLineAlpha > 0f) {
                val o = d.frameLineOffset
                tmpRect.set(bounds.left - o, bounds.top - o, bounds.right + o, bounds.bottom + o)
                val grow = o * (2f - SQRT_2)
                val outer = chamfer(tmpRect, cutLeft + grow, cutRight + grow)
                val line = Color.argb(alpha255(d.frameLineAlpha), 255, 255, 255)
                stroke.strokeWidth = designLine(1f)
                stroke.strokeJoin = Paint.Join.MITER
                stroke.shader = LinearGradient(
                    0f, tmpRect.top, 0f, tmpRect.bottom,
                    line, scaleAlpha(line, 1f - sTheme.light.downShade), Shader.TileMode.CLAMP,
                )
                c.drawPath(outer, stroke)
                stroke.shader = null
            }
        }
    }

    /** Dos muescas verticales en el centro de una placa separadora de semialto [half]. */
    private fun barNotches(c: Canvas, cx: Float, cy: Float, half: Float) {
        val d = sTheme.detail
        if (d.notchSize <= 0f) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(designLine(2f), 2f)
            color = Color.BLACK
        }
        val h = min(d.notchSize, half * 2f - 4f) / 2f
        val dx = max(d.notchGap, p.strokeWidth * 2f) / 2f
        c.drawLine(cx - dx, cy - h, cx - dx, cy + h, p)
        c.drawLine(cx + dx, cy - h, cx + dx, cy + h, p)
    }

    private fun drawTopStatic(c: Canvas, g: Geometry) {
        // Cajas bajas: el chaflán interior se limita al 40 % del alto para que no acabe en pico.
        val o = min(g.chamferOuter, TOP_H * 0.4f)
        val i = min(g.chamferInner, TOP_H * 0.4f)
        drawPanel(c, chamfer(g.clock, o, i), g.clock, outerLeft = true, outerCut = o, leftTopCut = o, rightTopCut = i)
        drawPanel(c, chamfer(g.temp, i, o), g.temp, outerLeft = false, outerCut = o, leftTopCut = i, rightTopCut = o)

        // Acentos de los marcos: línea bajo cada caja que sube en diagonal.
        val y = g.clock.bottom + 7f
        val diagTop = g.clock.top + 34f
        neonPath(c, Path().apply {
            moveTo(g.clock.left + 6f, y)
            lineTo(g.clock.right - 18f, y)
            lineTo(g.clock.right + 10f, diagTop)
            lineTo(g.clock.right + 46f, diagTop)
        }, secondary = true)
        neonPath(c, Path().apply {
            moveTo(g.temp.right - 6f, y)
            lineTo(g.temp.left + 18f, y)
            lineTo(g.temp.left - 10f, diagTop)
            lineTo(g.temp.left - 46f, diagTop)
        }, secondary = true)
    }

    /** Cuentavueltas en coordenadas locales: centro en (0,0), tamaño base. */
    private fun drawGaugeStatic(c: Canvas, sg: Canvas?, g: Geometry) {
        // Con la placa, carcasa, esfera, bisel y anillos ya están en la imagen.
        if (!g.plateMode) drawGaugeHousing(c, sg, g)
        drawGaugeScale(c, sg, g)
    }

    /** Carcasa, esfera, bisel con brillos, anillo de la marcha y arco de neón (solo procedural). */
    private fun drawGaugeHousing(c: Canvas, sg: Canvas?, g: Geometry) {
        val lt = sTheme.light
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

        // Carcasa circular hundida: fondo #0B0B0D con sombra interior arriba
        // (su pared superior tapa la luz cenital) y el labio inferior iluminado.
        val rh = g.gExtent + lt.housingMargin
        if (lt.housingMargin > 0f) {
            p.color = lt.frameColor
            c.drawCircle(0f, 0f, rh, p)
            c.save()
            c.clipPath(Path().apply { addCircle(0f, 0f, rh, Path.Direction.CW) })
            val shade = Path().apply {
                fillType = Path.FillType.EVEN_ODD
                addCircle(0f, 0f, rh + 60f, Path.Direction.CW)
                addCircle(0f, HOUSING_SHADOW_DY, rh - 1f, Path.Direction.CW)
            }
            p.color = Color.argb(alpha255(lt.housingShadow), 0, 0, 0)
            p.maskFilter = BlurMaskFilter(HOUSING_SHADOW_BLUR, BlurMaskFilter.Blur.NORMAL)
            c.drawPath(shade, p)
            p.maskFilter = null
            c.restore()
            val lip = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = gaugeLine(1.5f)
                val lit = lerpColor(sTheme.panel.edgeColor, Color.WHITE, lt.edgeLift * 2f)
                val mid = sTheme.panel.edgeColor
                val dark = lerpColor(sTheme.panel.edgeColor, Color.BLACK, lt.downShade)
                // Ángulos de SweepGradient: 0.25 = abajo, 0.75 = arriba.
                shader = SweepGradient(0f, 0f, intArrayOf(mid, lit, mid, dark, mid), floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f))
            }
            c.drawCircle(0f, 0f, rh, lip)
        }

        // Esfera con profundidad: más clara en el centro, negra en el borde.
        p.shader = RadialGradient(
            0f, 0f, g.gOuter + 26f,
            intArrayOf(Color.rgb(22, 22, 25), Color.rgb(10, 10, 12), Color.rgb(3, 3, 4)),
            floatArrayOf(0f, 0.68f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawCircle(0f, 0f, g.gOuter + 26f, p)
        p.shader = null

        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        // Bisel exterior grueso de metal plateado, abierto por abajo (ahí va
        // el panel de la velocidad). Luz cenital: claro arriba, oscuro abajo
        // (en SweepGradient 0.25 = abajo y 0.75 = arriba).
        val silverMid = lerpColor(lt.bezelDark, lt.bezelLight, 0.42f)
        ring.shader = SweepGradient(
            0f, 0f,
            intArrayOf(silverMid, lt.bezelDark, silverMid, lt.bezelLight, silverMid),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
        )
        ring.strokeWidth = 14f
        arc(c, g.gOuter + 16f, BEZEL_START, BEZEL_SWEEP, ring)
        // Filo exterior del bisel, también con la luz de arriba.
        ring.shader = SweepGradient(
            0f, 0f,
            intArrayOf(silverMid, lt.bezelDark, silverMid, lerpColor(lt.bezelLight, Color.WHITE, 0.5f), silverMid),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
        )
        ring.strokeWidth = max(1.2f, gaugeLine(1f))
        arc(c, g.gOuter + 23f, BEZEL_START, BEZEL_SWEEP, ring)
        ring.shader = null
        ring.strokeWidth = 3f
        ring.color = Color.rgb(3, 3, 4)
        arc(c, g.gOuter + 8f, BEZEL_START, BEZEL_SWEEP, ring)

        // Dos brillos especulares puntuales en la parte alta del bisel.
        if (lt.bezelSpecular > 0f) {
            val spec = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            for (j in SPECULAR_DEG.indices) {
                val center = SPECULAR_DEG[j]
                val span = SPECULAR_SPAN[j]
                val white = Color.argb(alpha255(lt.bezelSpecular * SPECULAR_ALPHA[j]), 255, 255, 255)
                val clear = withAlpha(white, 0)
                spec.shader = SweepGradient(
                    0f, 0f, intArrayOf(clear, clear, white, clear, clear),
                    floatArrayOf(0f, (center - span / 2f) / 360f, center / 360f, (center + span / 2f) / 360f, 1f),
                )
                spec.strokeWidth = 5f
                arc(c, g.gOuter + 17f, center - span / 2f, span, spec)
                sg?.let { glowCanvas ->
                    spec.strokeWidth = 3f
                    arc(glowCanvas, g.gOuter + 17f, center - span / 2f, span, spec)
                }
            }
        }

        // Anillo interior alrededor de la marcha.
        ring.strokeWidth = max(1.5f, gaugeLine(1f))
        ring.color = sTheme.panel.edgeColor
        c.drawCircle(0f, 0f, GEAR_RING_R, ring)

        // Arco exterior de neón en el lado de la zona roja: rojo de apoyo
        // (atenuado), por fuera del bisel plateado.
        val neonR = g.gOuter + 25.5f
        tmpRect.set(-neonR, -neonR, neonR, neonR)
        neonPath(c, Path().apply { addArc(tmpRect, -60f, 105f) }, gaugePx, sg, secondary = true)
    }

    /**
     * Banda apagada, zona roja en reposo, separadores, marcas y números. Con
     * la placa, la banda apagada y su relieve son los de la imagen; la zona
     * roja se pinta encima (variante B: sumada a la banda metálica).
     */
    private fun drawGaugeScale(c: Canvas, sg: Canvas?, g: Geometry) {
        val arcTheme = sTheme.arc
        val redStart = g.angleFor(RpmScale.RED_RPM)
        val redSweep = g.sweepDeg - g.sweepFor(RpmScale.RED_RPM)
        val band = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = g.band
        }
        if (!g.plateMode) {
            band.shader = SweepGradient(
                0f, 0f,
                intArrayOf(arcTheme.dimStartColor, arcTheme.dimEndColor, arcTheme.dimEndColor),
                floatArrayOf(0f, g.scaleEnd, 1f),
            ).apply { setLocalMatrix(g.fromZero) }
            arc(c, g.gR, g.startDeg, g.sweepFor(RpmScale.RED_RPM), band)
        }
        // Zona roja en reposo con su halo. Con la placa no: el rojo solo
        // aparece cuando las vueltas llegan a él (capa dinámica).
        if (!g.plateMode) {
            band.shader = RadialGradient(
                0f, 0f, g.gOuter,
                intArrayOf(arcTheme.redIdleInnerColor, arcTheme.redIdleInnerColor, arcTheme.redIdleOuterColor),
                floatArrayOf(0f, g.gInner / g.gOuter, 1f), Shader.TileMode.CLAMP,
            )
            arc(c, g.gR, redStart, redSweep, band)
            band.shader = null
            sg?.let {
                band.color = Color.rgb(120, 8, 16)
                arc(it, g.gR, redStart, redSweep, band)
            }
        }

        // Relieve de la banda: filo exterior claro, filo interior oscuro.
        if (!g.plateMode) {
            val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = gaugeLine(1.4f)
            }
            edge.color = Color.argb(90, 255, 255, 255)
            arc(c, g.gOuter - 0.7f, g.startDeg, g.sweepDeg, edge)
            edge.color = Color.argb(220, 0, 0, 0)
            arc(c, g.gInner + 0.7f, g.startDeg, g.sweepDeg, edge)
            edge.color = Color.rgb(64, 64, 70)
            edge.strokeWidth = gaugeLine(1.2f)
            arc(c, g.gInner - 3f, g.startDeg, g.sweepDeg, edge)
        }

        // Separadores negros de 3 px cada 1000 rpm y, por dentro de la banda,
        // marcas cada 250 rpm: largas en los miles, medias en los 500 y
        // cortas en el resto (todas de al menos minLinePx y bien contrastadas).
        val detail = sTheme.detail
        val tick = Paint(Paint.ANTI_ALIAS_FLAG)
        var rpm = 0f
        while (rpm <= RpmScale.MAX_RPM + 1f) {
            if (rpm % 1000f == 0f) {
                if (rpm > 0f && rpm < RpmScale.MAX_RPM) {
                    tick.color = Color.BLACK
                    tick.strokeWidth = gaugeLine(3f)
                    radialLine(c, g, rpm, g.gInner, g.gOuter, tick)
                }
                tick.color = Color.rgb(170, 170, 176)
                tick.strokeWidth = gaugeLine(2f)
                radialLine(c, g, rpm, g.tickR - 3f, g.tickR - 13f, tick, g.liftTicks, g.liftTicks)
            } else {
                val half = rpm % 500f == 0f
                tick.color = detail.minorTickColor
                tick.strokeWidth = gaugeLine(if (half) 2f else 1.5f)
                val len = if (half) detail.minorTickLength * 1.4f else detail.minorTickLength
                radialLine(c, g, rpm, g.tickR - 3f, g.tickR - 3f - len, tick, g.liftTicks, g.liftTicks)
            }
            rpm += 250f
        }

        // Números 0 a 7: blancos y, en la zona roja, rojos.
        val num = textPaint(tfBold, WHITE).apply {
            textAlign = Paint.Align.CENTER
            // Con la placa, algo más pequeños (scaleNumberScale) para que quepan entre las marcas y el cajetín.
            textSize = sTheme.typography.scaleNumberSize * (if (g.plateMode) sTheme.plate.scaleNumberScale else 1f)
        }
        // Justo por dentro de las marcas, según el tamaño de los números.
        val rr = if (g.scaleRadius.isNaN()) g.gInner - 16f - num.textSize * 0.5f else g.scaleRadius
        // Con la placa, el 0 y el 7 se apartan unos grados de los extremos:
        // justo en ellos el anillo se cierra contra el cajetín de la velocidad.
        val inset = if (g.plateMode) sTheme.plate.scaleEndInsetDeg else 0f
        for (k in RpmScale.labels) {
            // Con la placa la escala empieza sin número (el 0 sobra).
            if (g.plateMode && k == 0) continue
            val deg = g.angleFor(k * 1000f).coerceIn(g.startDeg + inset, g.startDeg + g.sweepDeg - inset)
            val a = Math.toRadians(deg.toDouble())
            val ca = cos(a).toFloat()
            val sa = sin(a).toFloat()
            // En la placa, siguiendo la forma del anillo (se cierra hacia abajo).
            val r = rr - g.shrink(sa, g.liftNumbers)
            val red = k * 1000f >= RpmScale.RED_RPM
            num.color = if (red) Color.rgb(0xFF, 0x1A, 0x2A) else WHITE
            drawCentered(c, k.toString(), r * ca, r * sa, num)
            if (red && sg != null) {
                num.color = Color.rgb(150, 10, 20)
                drawCentered(sg, k.toString(), r * ca, r * sa, num)
            }
        }
    }

    private fun drawSpeedPanelStatic(c: Canvas) {
        val path = Path().apply {
            moveTo(-SPEED_TOP_HALF, SPEED_TOP)
            lineTo(SPEED_TOP_HALF, SPEED_TOP)
            lineTo(SPEED_BOTTOM_HALF, SPEED_BOTTOM)
            lineTo(-SPEED_BOTTOM_HALF, SPEED_BOTTOM)
            close()
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        p.shader = LinearGradient(0f, SPEED_TOP, 0f, SPEED_BOTTOM, Color.rgb(24, 24, 28), sTheme.panel.bottomColor, Shader.TileMode.CLAMP)
        c.drawPath(path, p)
        c.drawPath(path, carbonPaint(40))
        // Trapecio de bordes nítidos: filo fino y claro con uniones en ángulo.
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.MITER
            strokeWidth = gaugeLine(1.5f)
            color = lerpColor(sTheme.panel.edgeColor, Color.WHITE, 0.15f)
        }
        c.drawPath(path, stroke)
        stroke.color = Color.argb(alpha255(sTheme.panel.bevelAlpha), 255, 255, 255)
        stroke.strokeWidth = gaugeLine(1f)
        val y = SPEED_TOP + stroke.strokeWidth
        c.drawLine(-SPEED_TOP_HALF + 3f, y, SPEED_TOP_HALF - 3f, y, stroke)
    }

    private fun drawCellsStatic(c: Canvas, g: Geometry) {
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 34) }
        val l = lay ?: return
        val o = g.chamferOuter
        val n = g.chamferInner
        for (i in 0 until 6) {
            val r = g.cell(i)
            val right = i >= 3
            if (!g.plateMode) {
                drawPanel(
                    c, if (right) chamfer(r, n, o) else chamfer(r, o, n), r,
                    outerLeft = !right, outerCut = o,
                    leftTopCut = if (right) n else o, rightTopCut = if (right) o else n,
                )
            }
            // Icono junto al borde exterior, del alto de las cifras del valor y
            // apoyado en su misma línea base.
            val icon = CELL_ICONS[i]
            val color = if (icon == Icon.TARGET) Color.rgb(140, 140, 146) else CELL_ICON_COLORS[i]
            DashboardIcons.draw(
                c, icon, l.cellIconX[i], r.top + l.valueBaseline - l.iconSize, l.iconSize, color,
                glow = false, weight = ICON_WEIGHT,
            )
            // Pista de la barra: rectángulo de extremos cuadrados.
            if (i != GFORCE_CELL) c.drawRect(g.bars[i], track)
        }
    }

    private fun drawBottomStatic(c: Canvas, g: Geometry) {
        if (!g.plateMode) drawBottomFrame(c, g)
        drawBottomContent(c, g)
    }

    /** Paneles de la franja inferior, barridos rojos, haces hacia el logo y separadores (solo procedural). */
    private fun drawBottomFrame(c: Canvas, g: Geometry) {
        val cx = g.cx
        val o = g.chamferOuter
        val left = Path().apply {
            moveTo(M, BOTTOM_TOP + o)
            lineTo(M + o, BOTTOM_TOP)
            lineTo(cx - g.notchTop, BOTTOM_TOP)
            lineTo(cx - NOTCH_BOTTOM, BOTTOM_BOTTOM)
            lineTo(M, BOTTOM_BOTTOM)
            close()
        }
        val right = Path().apply {
            moveTo(g.vw - M, BOTTOM_TOP + o)
            lineTo(g.vw - M - o, BOTTOM_TOP)
            lineTo(cx + g.notchTop, BOTTOM_TOP)
            lineTo(cx + NOTCH_BOTTOM, BOTTOM_BOTTOM)
            lineTo(g.vw - M, BOTTOM_BOTTOM)
            close()
        }
        // Una sola línea superior: el barrido que baja hacia el logo va sobre
        // el propio borde del panel (sin la línea de neón del panel).
        drawPanel(c, left, g.bottomLeft, outerLeft = true, outerCut = o, leftTopCut = o, rightTopCut = 0f, topLine = false)
        drawPanel(c, right, g.bottomRight, outerLeft = false, outerCut = o, leftTopCut = 0f, rightTopCut = o, topLine = false)

        // Barridos inferiores: rojo de apoyo, atenuado.
        neonPath(c, Path().apply {
            moveTo(M + o, BOTTOM_TOP)
            lineTo(cx - g.notchTop, BOTTOM_TOP)
            lineTo(cx - NOTCH_BOTTOM, BOTTOM_BOTTOM)
        }, secondary = true)
        neonPath(c, Path().apply {
            moveTo(g.vw - M - o, BOTTOM_TOP)
            lineTo(cx + g.notchTop, BOTTOM_TOP)
            lineTo(cx + NOTCH_BOTTOM, BOTTOM_BOTTOM)
        }, secondary = true)

        drawLogoBeams(c, g)
        lay?.let {
            slantedDivider(c, it.bottomDividerX[0])
            slantedDivider(c, it.bottomDividerX[1])
        }
    }

    /**
     * Etiquetas (sobre el valor, alineadas a su anclaje), iconos junto a su
     * bloque y logo. Izquierda alineada a la derecha; derecha en espejo.
     */
    private fun drawBottomContent(c: Canvas, g: Geometry) {
        val l = lay ?: return
        // Con la placa, etiquetas e iconos van con su valor en la capa dinámica (drawBottomPlate).
        if (!g.plateMode) drawBottomLabelsAndIcons(c, l)
        drawLogo(c, g)
    }

    private fun drawBottomLabelsAndIcons(c: Canvas, l: PanelLayout) {
        val label = textPaint(tfLabel, sTheme.typography.labelColor).apply {
            textSize = l.bottomLabelSize
            letterSpacing = sTheme.detail.labelTracking
        }
        label.textAlign = Paint.Align.RIGHT
        c.drawText(LABEL_IGN, l.bottomAnchor[0], l.bottomLabelBaseline[0], label)
        c.drawText(LABEL_LAMBDA, l.bottomAnchor[1], l.bottomLabelBaseline[1], label)
        label.textAlign = Paint.Align.LEFT
        c.drawText(LABEL_CONS, l.bottomAnchor[2], l.bottomLabelBaseline[2], label)
        c.drawText(LABEL_RANGE, l.bottomAnchor[3], l.bottomLabelBaseline[3], label)

        // Bujía con el encendido, gota con el consumo y surtidor con la autonomía.
        val size = l.bottomIconSize
        DashboardIcons.draw(c, Icon.SPARK_PLUG, l.bottomIconX[0], l.bottomBaseline[0] - size, size, Color.rgb(200, 200, 206), glow = false, weight = ICON_WEIGHT)
        DashboardIcons.draw(c, Icon.FUEL_DROP, l.bottomIconX[1], l.bottomBaseline[2] - size, size, Color.rgb(226, 226, 230), glow = false, weight = ICON_WEIGHT)
        DashboardIcons.draw(c, Icon.FUEL_PUMP, l.bottomIconX[2], l.bottomBaseline[3] - size, size, Color.rgb(226, 226, 230), glow = false, weight = ICON_WEIGHT)
    }

    private fun drawLogo(c: Canvas, g: Geometry) {
        // Logo (solo el emblema, sin el texto de debajo), encajado y centrado en su zona.
        logo?.let { bmp ->
            val src = Rect(
                (bmp.width * 0.2f).toInt(), 0,
                (bmp.width * 0.8f).toInt(), (bmp.height * 0.66f).toInt(),
            )
            val z = g.logoZone
            val hLogo = min(z.height(), z.width() * src.height() / src.width())
            val wLogo = hLogo * src.width() / src.height()
            val dst = RectF(z.centerX() - wLogo / 2f, z.centerY() - hLogo / 2f, z.centerX() + wLogo / 2f, z.centerY() + hLogo / 2f)
            c.drawBitmap(bmp, src, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        }
    }

    /**
     * Dos haces rojos en V que bajan hacia el logo por los lados de la muesca:
     * trapecios con degradado transparente (arriba) → rojo (junto al logo), y
     * su halo en la capa emisiva.
     */
    private fun drawLogoBeams(c: Canvas, g: Geometry) {
        val cx = g.cx
        // Rojo de apoyo: intensidad y grosor atenuados como los barridos.
        val halo = scaleAlpha(sTheme.neon.haloColor, neonAlpha(true))
        val w = neonWidth(true)
        for (side in listOf(-1f, 1f)) {
            val beam = Path().apply {
                moveTo(cx + side * (g.notchTop - 4f), BOTTOM_TOP + 4f)
                lineTo(cx + side * (g.notchTop - 4f - 18f * w), BOTTOM_TOP + 4f)
                lineTo(cx + side * (NOTCH_BOTTOM - 4f - 10f * w), BOTTOM_BOTTOM - 4f)
                lineTo(cx + side * (NOTCH_BOTTOM - 4f), BOTTOM_BOTTOM - 4f)
                close()
            }
            val fade = LinearGradient(
                0f, BOTTOM_TOP, 0f, BOTTOM_BOTTOM,
                intArrayOf(withAlpha(halo, 0), scaleAlpha(halo, 150f / 255f), halo),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = fade }
            c.drawPath(beam, p)
            staticGlow?.drawPath(beam, p)
        }
    }

    // ------------------------------------------------------------------
    // Capa dinámica (frame a frame, sin reservar memoria)
    // ------------------------------------------------------------------

    private fun drawGaugeDynamic(c: Canvas, glow: Canvas?, g: Geometry, s: TelemetrySnapshot, nowMs: Long) {
        c.save()
        c.translate(g.gcx, g.cy)
        c.scale(g.k, g.k)
        glow?.save()
        glow?.translate(g.gcx, g.cy)
        glow?.scale(g.k, g.k)

        drawRpm(c, glow, g, nowMs)

        // Marcha: relleno blanco puro; el rojo va solo en el halo (capa
        // emisiva). Sin datos, "--" en gris y sin halo.
        val gear = s.gearDisplay
        val noGear = gear == DashFormat.NO_DATA
        numberPaint.textAlign = Paint.Align.CENTER
        numberPaint.color = if (noGear) NO_DATA_GRAY else Color.WHITE
        // La cifra ocupa heightShare del diámetro del anillo interior que la rodea (en la placa, del alto de su zona).
        val gearSize = dTheme.gear.heightShare * g.gearRefH / gearCapRatio * (if (g.plateMode) dTheme.plate.gearScale else 1f)
        fit(numberPaint, gear, gearSize, g.gearMaxW)
        // Centrada en el interior del cuentavueltas por su silueta real (así
        // también el "--" queda en el centro).
        numberPaint.getTextBounds(gear, 0, gear.length, glyphBounds)
        val gearBaseline = g.gearY - (glyphBounds.top + glyphBounds.bottom) / 2f
        if (!noGear && glow != null) {
            glowText.textSize = numberPaint.textSize
            glowText.strokeWidth = dTheme.gear.haloRadius
            glowText.color = gearHaloColor
            glow.drawText(gear, g.gearX, gearBaseline, glowText)
        }
        c.drawText(gear, g.gearX, gearBaseline, numberPaint)

        // Velocidad, centrada en vertical en su cajetín (trapecio, o su zona en la placa) bajo el
        // arco; tan ancha como permita el trapecio a la altura de sus cifras.
        DashFormat.int(s.speedKmh, buf)
        numberPaint.color = if (s.speedKmh.isNaN()) NO_DATA_GRAY else WHITE
        val speedMid = g.speedMid
        val capTop = speedMid - dTheme.typography.speedSize * gearCapRatio / 2f
        val halfAtTop = SPEED_TOP_HALF + (SPEED_BOTTOM_HALF - SPEED_TOP_HALF) * (capTop - SPEED_TOP) / (SPEED_BOTTOM - SPEED_TOP)
        val speedMaxW = if (g.plateMode) g.speedMaxW else 2f * halfAtTop - SPEED_SIDE_PAD
        fit(numberPaint, buf, dTheme.typography.speedSize, speedMaxW)
        drawNumber(c, buf, g.speedX, speedMid + numberPaint.textSize * gearCapRatio / 2f, numberPaint, Paint.Align.CENTER)

        glow?.restore()
        c.restore()
    }

    private fun drawRpm(c: Canvas, glow: Canvas?, g: Geometry, nowMs: Long) {
        val v = shownRpm
        if (v.isNaN() || v <= 0f) return
        val arcTheme = dTheme.arc

        arcRect.set(-g.gR, -g.gR, g.gR, g.gR)
        val gradient = rpmGradient
        arcPaint.color = Color.WHITE // opaco: el alfa del color se aplica también al degradado
        arcPaint.strokeWidth = g.band
        if (gradient != null) {
            // Tramo encendido de un solo trazo: los colores avanzan con las vueltas.
            rpmTint?.let {
                tintPaint.shader = it
                bandArc(c, g, g.startDeg, g.sweepFor(v), tintPaint)
            }
            arcPaint.shader = gradient
            bandArc(c, g, g.startDeg, g.sweepFor(v), arcPaint)
        } else {
            // Tramo encendido: degradado plateado.
            arcPaint.shader = silver
            bandArc(c, g, g.startDeg, g.sweepFor(min(v, RpmScale.RED_RPM)), arcPaint)
        }
        arcPaint.shader = null

        // Zona roja encendida: degradado radial (sin el degradado de colores) y halo.
        if (RpmScale.isRed(v)) {
            val start = g.angleFor(RpmScale.RED_RPM)
            val sweep = g.sweepFor(v) - g.sweepFor(RpmScale.RED_RPM)
            if (gradient == null) {
                arcPaint.shader = redActive
                bandArc(c, g, start, sweep, arcPaint)
                arcPaint.shader = null
            }
            glow?.let {
                glowStroke.color = arcTheme.redOuterColor
                glowStroke.strokeWidth = g.band + 6f
                bandArc(it, g, start, sweep, glowStroke, grow = 3f)
            }
        }

        // Corte: todo el arco parpadea en rojo.
        if (RpmScale.isAtLimit(v) && (nowMs / BLINK_MS) % 2L == 0L) {
            arcPaint.shader = redActive
            bandArc(c, g, g.startDeg, g.sweepDeg, arcPaint)
            arcPaint.shader = null
            glow?.let {
                glowStroke.color = arcTheme.redOuterColor
                glowStroke.strokeWidth = g.band + 8f
                bandArc(it, g, g.startDeg, g.sweepDeg, glowStroke, grow = 4f)
            }
        }

        // Reflejo especular de 2 px en el borde exterior del tramo encendido.
        val litSweep = g.sweepFor(v)
        arcPaint.color = Color.argb(alpha255(arcTheme.specularAlpha), 255, 255, 255)
        arcPaint.strokeWidth = 2f * gaugePx
        if (g.plateMode) {
            profileEdge(edgePath, g, g.startDeg, litSweep, g.gOuter - gaugePx, g.liftOut)
            c.drawPath(edgePath, arcPaint)
        } else {
            tmpRect.set(-(g.gOuter - gaugePx), -(g.gOuter - gaugePx), g.gOuter - gaugePx, g.gOuter - gaugePx)
            c.drawArc(tmpRect, g.startDeg, litSweep, false, arcPaint)
        }

        // Separadores negros de 3 px por encima del relleno.
        linePaint.strokeCap = Paint.Cap.BUTT
        linePaint.color = Color.BLACK
        linePaint.strokeWidth = 3f * gaugePx
        var k = 1000f
        while (k < v && k < RpmScale.MAX_RPM) {
            radialLine(c, g, k, g.gInner, g.gOuter, linePaint)
            k += 1000f
        }

        // Posición actual: línea radial blanca, lo más brillante del arco.
        linePaint.strokeCap = Paint.Cap.BUTT
        linePaint.color = Color.WHITE
        linePaint.strokeWidth = arcTheme.needleWidthPx * gaugePx
        radialLine(c, g, v, g.gInner - 4f, g.gOuter + 4f, linePaint)
        glow?.let {
            glowStroke.color = Color.WHITE
            glowStroke.strokeWidth = arcTheme.needleWidthPx * 2.4f * gaugePx
            radialLine(it, g, v, g.gInner - 6f, g.gOuter + 6f, glowStroke)
        }
    }

    private fun drawCells(c: Canvas, g: Geometry, s: TelemetrySnapshot) {
        DashFormat.int(s.oilTemp, buf)
        drawCell(
            c, g, 0, if (s.oilTempFromCoolant) "COOLANT TEMP" else "OIL TEMP", buf, "°C",
            when {
                s.oilTemp >= 118f -> ALERT
                s.oilTemp >= 110f -> ORANGE
                else -> WHITE
            },
            DashFormat.fraction(s.oilTemp, 40f, 130f), s.oilTemp.isNaN(),
        )
        DashFormat.int(s.intakeTemp, buf)
        drawCell(
            c, g, 1, "INTAKE TEMP", buf, "°C",
            when {
                // 50-55 °C es normal en un TSI con calor/tráfico (aire tras el intercooler).
                s.intakeTemp >= 70f -> ALERT
                s.intakeTemp >= 60f -> ORANGE
                else -> WHITE
            },
            DashFormat.fraction(s.intakeTemp, -10f, 80f), s.intakeTemp.isNaN(),
        )
        // En un turbo la carga llega al 100 % en cada aceleración a fondo: no es una alarma.
        DashFormat.int(s.engineLoad, buf)
        drawCell(
            c, g, 2, "ENGINE LOAD", buf, "%",
            if (s.engineLoad >= 95f) ORANGE else WHITE,
            DashFormat.fraction(s.engineLoad, 0f, 100f), s.engineLoad.isNaN(),
        )
        DashFormat.oneDecimal(s.turboPressure, buf)
        drawCell(
            c, g, 3, "BOOST", buf, "bar",
            when {
                s.turboPressure >= 1.4f -> ALERT
                s.turboPressure >= 1.2f -> ORANGE
                else -> WHITE
            },
            DashFormat.fraction(s.turboPressure, -1f, 1.5f), s.turboPressure.isNaN(),
        )
        DashFormat.int(s.throttlePercent, buf)
        drawCell(
            c, g, 4, if (s.throttleIsPedal) "PEDAL" else "THROTTLE", buf, "%",
            WHITE, DashFormat.fraction(s.throttlePercent, 0f, 100f), s.throttlePercent.isNaN(),
        )
        drawGForce(c, g, s)
    }

    /**
     * Celda: el icono va junto al borde exterior (capa estática) y el bloque
     * etiqueta + valor junto al borde interior: alineado a la derecha en la
     * columna izquierda y a la izquierda en la derecha (espejo exacto). Barra a
     * todo el ancho, de extremos cuadrados, rellena desde el borde exterior y
     * acabada en diagonal (paralelogramo), con un brillo ceñido (capas rectas).
     */
    private fun drawCell(
        c: Canvas, g: Geometry, i: Int, label: String, text: TextBuf, unit: String,
        color: Int, fraction: Float, noData: Boolean,
    ) {
        val l = lay ?: return
        val r = g.cell(i)
        val right = i >= 3
        drawBlock(c, l, i, r.top, label, text, unit, if (noData) NO_DATA_GRAY else color, noData)

        val bar = g.bars[i]
        if (fraction > 0f) {
            barTmp.set(bar)
            val len = max(bar.height(), bar.width() * fraction)
            if (right) barTmp.left = bar.right - len else barTmp.right = bar.left + len
            val glowColor = BAR_COLORS[i].second
            shapePaint.shader = null
            for (j in BAR_GLOW_GROW.indices) {
                val grow = BAR_GLOW_GROW[j]
                shapePaint.color = withAlpha(glowColor, BAR_GLOW_ALPHA[j])
                tmpRect.set(barTmp.left - grow, barTmp.top - grow, barTmp.right + grow, barTmp.bottom + grow)
                c.drawRect(tmpRect, shapePaint)
            }
            // Parte rellena: cuadrada en el borde exterior y cortada a 45° en la punta.
            val h = barTmp.height()
            barPath.reset()
            if (!right) {
                barPath.moveTo(barTmp.left, barTmp.top)
                barPath.lineTo(barTmp.right, barTmp.top)
                barPath.lineTo(max(barTmp.left, barTmp.right - h), barTmp.bottom)
                barPath.lineTo(barTmp.left, barTmp.bottom)
            } else {
                barPath.moveTo(barTmp.right, barTmp.top)
                barPath.lineTo(barTmp.left, barTmp.top)
                barPath.lineTo(min(barTmp.right, barTmp.left + h), barTmp.bottom)
                barPath.lineTo(barTmp.right, barTmp.bottom)
            }
            barPath.close()
            shapePaint.color = Color.WHITE // opaco: el alfa del color se aplica también al degradado
            shapePaint.shader = g.barShaders[i]
            c.drawPath(barPath, shapePaint)
            shapePaint.shader = null
        }
    }

    /**
     * Bloque etiqueta + valor + unidad en el anclaje de la celda [i]: la
     * etiqueta encima, al 40 % del valor; el valor, dominante. Se encoge si no
     * cabe hasta el icono.
     */
    private fun drawBlock(
        c: Canvas, l: PanelLayout, i: Int, top: Float,
        label: String, text: TextBuf, unit: String, color: Int, noData: Boolean,
    ) {
        val right = i >= 3
        val anchor = l.cellAnchor[i]
        val avail = if (right) l.cellIconX[i] - ICON_GAP - anchor else anchor - (l.cellIconX[i] + l.iconSize + ICON_GAP)
        unitPaint.textAlign = Paint.Align.LEFT
        unitPaint.textSize = l.unitSize
        val unitW = if (noData) 0f else unitPaint.measureText(unit) + UNIT_GAP
        numberPaint.color = color
        fit(numberPaint, text, l.valueSize, avail - unitW)
        labelPaint.color = sTheme.typography.labelColor
        labelPaint.letterSpacing = sTheme.detail.labelTracking
        fit(labelPaint, label, l.labelSize, avail)
        val valueW = numberWidth(text, numberPaint)
        val baseline = top + l.valueBaseline
        val labelBaseline = top + l.labelBaseline
        if (!right) {
            labelPaint.textAlign = Paint.Align.RIGHT
            c.drawText(label, anchor, labelBaseline, labelPaint)
            val valueRight = anchor - unitW
            drawNumber(c, text, valueRight, baseline, numberPaint, Paint.Align.RIGHT)
            if (!noData) c.drawText(unit, valueRight + UNIT_GAP, baseline, unitPaint)
        } else {
            labelPaint.textAlign = Paint.Align.LEFT
            c.drawText(label, anchor, labelBaseline, labelPaint)
            drawNumber(c, text, anchor, baseline, numberPaint, Paint.Align.LEFT)
            if (!noData) c.drawText(unit, anchor + valueW + UNIT_GAP, baseline, unitPaint)
        }
    }

    private fun drawGForce(c: Canvas, g: Geometry, s: TelemetrySnapshot) {
        val l = lay ?: return
        val r = g.cell(GFORCE_CELL)
        val noData = s.gForce.isNaN()

        // Punto del centro de la diana (la diana es el icono estático del borde exterior).
        val dotX = l.cellIconX[GFORCE_CELL] + l.iconSize / 2f
        val dotY = r.top + l.valueBaseline - l.iconSize / 2f
        shapePaint.shader = null
        shapePaint.color = Color.argb(60, 255, 255, 255)
        c.drawCircle(dotX, dotY, l.iconSize * 0.16f, shapePaint)
        shapePaint.color = if (noData) NO_DATA_GRAY else WHITE
        c.drawCircle(dotX, dotY, l.iconSize * 0.09f, shapePaint)

        val color = when {
            noData -> NO_DATA_GRAY
            s.gForce >= 1.0f -> ORANGE
            else -> WHITE
        }
        DashFormat.oneDecimal(s.gForce, buf)
        drawBlock(c, l, GFORCE_CELL, r.top, "G-FORCE", buf, "G", color, noData)
        if (!s.gForcePeak.isNaN()) {
            // Debajo del valor, como una etiqueta (mismo tamaño y color).
            buf.clear().append("PEAK ")
            buf2.clear()
            DashFormat.oneDecimal(s.gForcePeak, buf2)
            buf.append(buf2)
            labelPaint.textSize = l.labelSize
            labelPaint.color = sTheme.typography.labelColor
            labelPaint.letterSpacing = sTheme.detail.labelTracking
            drawNumber(c, buf, l.cellAnchor[GFORCE_CELL], r.top + g.peakBaseline, labelPaint, Paint.Align.LEFT)
        }
    }

    /**
     * Franja inferior con la misma lógica que las celdas: cada valor en su
     * anclaje (a la derecha en la franja izquierda, a la izquierda en la
     * derecha), con su icono al lado ya pintado en la capa estática.
     */
    private fun drawBottom(c: Canvas, g: Geometry, s: TelemetrySnapshot) {
        val l = lay ?: return
        DashFormat.int(s.ignitionTiming, buf)
        bottomValue(c, g, l, buf, "°", 0, LABEL_IGN, alignRight = true, grey = s.ignitionTiming.isNaN(), unitInline = true)
        // Lambda ≥ 1.5 no se da en combustión de gasolina: es corte de inyección.
        val cut = !s.lambda.isNaN() && s.lambda >= LAMBDA_FUEL_CUT
        if (cut) buf.clear().append("CUT") else DashFormat.twoDecimals(s.lambda, buf)
        bottomValue(c, g, l, buf, "", 1, LABEL_LAMBDA, alignRight = true, grey = s.lambda.isNaN() || cut)
        DashFormat.oneDecimal(s.fuelConsumption, buf)
        bottomValue(c, g, l, buf, "L/100km", 2, LABEL_CONS, alignRight = false, grey = s.fuelConsumption.isNaN())
        DashFormat.int(s.rangeKm, buf)
        bottomValue(c, g, l, buf, "km", 3, LABEL_RANGE, alignRight = false, grey = s.rangeKm.isNaN())
    }

    /**
     * Valor [slot] de la franja inferior; se encoge si no cabe en su hueco (p.
     * ej. 4 cifras de autonomía). En procedural va en su anclaje fijo (la
     * etiqueta y el icono están en la capa estática). Con la placa, el bloque
     * etiqueta + valor y su icono se centran en su zona con el ancho real del
     * dato, por eso se dibujan aquí, frame a frame.
     */
    private fun bottomValue(
        c: Canvas, g: Geometry, l: PanelLayout, text: TextBuf, unit: String, slot: Int, label: String,
        alignRight: Boolean, grey: Boolean, unitInline: Boolean = false,
    ) {
        numberPaint.color = if (grey) NO_DATA_GRAY else WHITE
        numberPaint.textSize = l.bottomValueSize
        unitPaint.textSize = l.bottomUnitSize
        unitPaint.textAlign = Paint.Align.LEFT
        val showUnit = !text.contentEquals(DashFormat.NO_DATA) && unit.isNotEmpty()
        // El símbolo de grados va pegado y al tamaño del número.
        val unitP = if (unitInline) numberPaint else unitPaint
        var gap = if (unitInline) 0f else UNIT_GAP
        var valueW = numberWidth(text, numberPaint)
        var unitW = if (showUnit) gap + unitP.measureText(unit) else 0f
        val slotW = l.bottomSlotW[slot]
        if (valueW + unitW > slotW) {
            val k = slotW / (valueW + unitW)
            numberPaint.textSize *= k
            unitPaint.textSize *= k
            gap *= k
            valueW *= k
            unitW *= k
        }
        val totalW = valueW + unitW
        val baseline = l.bottomBaseline[slot]

        // Borde del bloque al que se alinean etiqueta y valor (derecho en la
        // franja izquierda, izquierdo en la derecha).
        val edge: Float
        if (g.plateMode) {
            labelPaint.textSize = l.bottomLabelSize
            labelPaint.letterSpacing = sTheme.detail.labelTracking
            labelPaint.color = sTheme.typography.labelColor
            val blockW = max(labelPaint.measureText(label), totalW)
            // Icono en el lado exterior: bujía a la izquierda; gota y surtidor a la derecha.
            val icon = when (slot) {
                0 -> Icon.SPARK_PLUG
                2 -> Icon.FUEL_DROP
                3 -> Icon.FUEL_PUMP
                else -> null
            }
            val iconW = if (icon == null) 0f else l.bottomIconSize + l.bottomIconGap
            val left = g.bottomZones[slot].centerX() - (blockW + iconW) / 2f
            val blockLeft = if (slot == 0) left + iconW else left
            edge = if (alignRight) blockLeft + blockW else blockLeft
            if (slot == CONS_SLOT) {
                // EST. CONS. centrada sobre su valor: alineada a la izquierda
                // quedaba pegada a la esquina superior de la caja.
                labelPaint.textAlign = Paint.Align.CENTER
                c.drawText(label, blockLeft + blockW / 2f, l.bottomLabelBaseline[slot], labelPaint)
            } else {
                labelPaint.textAlign = if (alignRight) Paint.Align.RIGHT else Paint.Align.LEFT
                c.drawText(label, edge, l.bottomLabelBaseline[slot], labelPaint)
            }
            if (icon != null) {
                val size = l.bottomIconSize
                val iconX = if (slot == 0) left else blockLeft + blockW + l.bottomIconGap
                val iconColor = if (slot == 0) Color.rgb(200, 200, 206) else Color.rgb(226, 226, 230)
                DashboardIcons.draw(c, icon, iconX, baseline - size, size, iconColor, glow = false, weight = ICON_WEIGHT)
            }
        } else {
            edge = l.bottomAnchor[slot]
        }

        val x0 = if (alignRight) edge - totalW else edge
        drawNumber(c, text, x0, baseline, numberPaint, Paint.Align.LEFT)
        if (showUnit) {
            numberPaint.textAlign = Paint.Align.LEFT
            c.drawText(unit, x0 + valueW + gap, baseline, unitP)
        }
    }

    private fun drawTop(c: Canvas, g: Geometry, s: TelemetrySnapshot) {
        val minute = System.currentTimeMillis() / 60_000L
        if (minute != clockMinute) {
            // Una vez por minuto, no por frame.
            clockMinute = minute
            clockText = LocalTime.now().format(CLOCK_FORMAT)
        }
        numberPaint.textAlign = Paint.Align.CENTER
        numberPaint.color = WHITE
        // Brillo blanco muy suave, centrado (sin desplazamiento).
        numberPaint.setShadowLayer(6f, 0f, 0f, Color.argb(60, 255, 255, 255))
        val topSize = dTheme.typography.topSize
        buf.clear().append(clockText)
        fit(numberPaint, buf, topSize, g.clock.width() - 50f)
        drawCentered(c, buf, g.clock.centerX() - 6f, g.clock.centerY(), numberPaint)

        if (s.ambientTemp.isNaN()) {
            buf.clear().append(DashFormat.NO_DATA)
        } else {
            DashFormat.oneDecimal(s.ambientTemp, buf).append(" °C")
        }
        numberPaint.color = if (s.ambientTemp.isNaN()) NO_DATA_GRAY else WHITE
        fit(numberPaint, buf, topSize, g.temp.width() - 50f)
        drawCentered(c, buf, g.temp.centerX() + 6f, g.temp.centerY(), numberPaint)
        numberPaint.clearShadowLayer()
    }

    /** Solo cuando NO hay datos en vivo: dice por qué (buscando, sin conexión, simulación...). */
    private fun drawStatusBanner(c: Canvas, g: Geometry, link: LinkState) {
        val bg = when (link) {
            LinkState.LIVE -> return
            LinkState.SIMULATION -> ORANGE
            LinkState.SEARCHING, LinkState.CONNECTING, LinkState.RECONNECTING, LinkState.NO_ECU_DATA -> Color.rgb(34, 34, 38)
            LinkState.NO_CONNECTION, LinkState.BLUETOOTH_OFF, LinkState.NO_PERMISSION -> ALERT
        }
        val fg = when (link) {
            LinkState.SIMULATION -> Color.BLACK
            LinkState.RECONNECTING, LinkState.NO_ECU_DATA -> ORANGE
            LinkState.NO_CONNECTION, LinkState.BLUETOOTH_OFF, LinkState.NO_PERMISSION -> Color.WHITE
            else -> WHITE
        }
        numberPaint.textAlign = Paint.Align.CENTER
        numberPaint.color = fg
        fit(numberPaint, link.label, 18f, g.cx - g.clock.right - 40f)
        val half = numberPaint.measureText(link.label) / 2f + 18f
        // Cajetín con chaflanes a 45° (nada redondeado).
        val l = g.cx - half
        val r = g.cx + half
        val t = BANNER_CY - 15f
        val b = BANNER_CY + 15f
        val cut = 10f
        bannerPath.reset()
        bannerPath.moveTo(l + cut, t)
        bannerPath.lineTo(r, t)
        bannerPath.lineTo(r, b - cut)
        bannerPath.lineTo(r - cut, b)
        bannerPath.lineTo(l, b)
        bannerPath.lineTo(l, t + cut)
        bannerPath.close()
        shapePaint.shader = null
        shapePaint.color = bg
        c.drawPath(bannerPath, shapePaint)
        drawCentered(c, link.label, g.cx, BANNER_CY, numberPaint)
    }

    /** Solo en builds de debug: relación rpm/km/h para calibrar GearEstimator. */
    private fun drawDebug(c: Canvas, s: TelemetrySnapshot) {
        unitPaint.textAlign = Paint.Align.LEFT
        unitPaint.textSize = 12f
        unitPaint.color = Color.YELLOW
        if (s.link == LinkState.SIMULATION) {
            buf.clear().append("SIM_OK")
        } else {
            buf.clear().append("R:")
            DashFormat.oneDecimal(s.debugGearRatio, buf2)
            buf.append(buf2).append(" RAW:").append(s.debugRawResponse)
        }
        c.drawText(buf.chars, 0, buf.length, M, DESIGN_H - 2f, unitPaint)
        unitPaint.color = UNIT
    }

    /**
     * Modo calibración (pantalla de ajuste, debug): contornos de todas las
     * zonas y del cuentavueltas sobre el frame, para cuadrarlos con la placa
     * moviendo los sliders (con la capa de cebolla si hace falta).
     * - Cian: celdas, reloj y temperatura. Verde: barras.
     * - Amarillo: mitades de la franja inferior. Magenta: velocidad, marcha y logo.
     * - Naranja: surco (variante A). Azul: banda metálica (variante B).
     * - Rojo: arco activo. Verde: radio de los números. Blanco: centro y
     *   rayos de inicio y fin de la escala.
     * Sin reservas: solo usa la geometría y pinceles ya creados.
     */
    private fun drawCalibration(canvas: Canvas, a: Rect, g: Geometry) {
        val p = calibPaint
        canvas.save()
        canvas.translate(a.left.toFloat(), a.top.toFloat())
        designSpace(canvas, g)
        p.strokeWidth = CALIB_LINE_PX * onePx

        p.color = CALIB_CYAN
        for (i in 0 until 6) canvas.drawRect(g.cell(i), p)
        canvas.drawRect(g.clock, p)
        canvas.drawRect(g.temp, p)
        p.color = CALIB_GREEN
        for (i in 0 until 6) canvas.drawRect(g.bars[i], p)
        p.color = CALIB_YELLOW
        for (i in 0 until 4) canvas.drawRect(g.bottomZones[i], p)
        p.color = CALIB_MAGENTA
        canvas.drawRect(g.speedZone, p)
        canvas.drawRect(g.gearZone, p)
        canvas.drawRect(g.logoZone, p)

        // Cuentavueltas, en sus coordenadas locales.
        canvas.translate(g.gcx, g.cy)
        canvas.scale(g.k, g.k)
        p.strokeWidth = CALIB_LINE_PX * gaugePx
        if (g.plateMode) {
            // Bordes reales (perfil de la placa), en toda la vuelta.
            val pt = sTheme.plate
            p.color = CALIB_ORANGE
            calibEdge(canvas, g, pt.grooveInner / PLATE_LOCAL, pt.grooveInnerLift, p)
            calibEdge(canvas, g, pt.grooveOuter / PLATE_LOCAL, pt.grooveOuterLift, p)
            p.color = CALIB_BLUE
            calibEdge(canvas, g, pt.bandInner / PLATE_LOCAL, pt.bandInnerLift, p)
            calibEdge(canvas, g, pt.bandOuter / PLATE_LOCAL, pt.bandOuterLift, p)
            p.color = CALIB_GREEN
            calibEdge(canvas, g, g.scaleRadius, g.liftNumbers, p)
            p.color = CALIB_RED
            profileEdge(edgePath, g, g.startDeg, g.sweepDeg, g.gInner, g.liftIn)
            canvas.drawPath(edgePath, p)
            profileEdge(edgePath, g, g.startDeg, g.sweepDeg, g.gOuter, g.liftOut)
            canvas.drawPath(edgePath, p)
        } else {
            p.color = CALIB_RED
            arc(canvas, g.gInner, g.startDeg, g.sweepDeg, p)
            arc(canvas, g.gOuter, g.startDeg, g.sweepDeg, p)
        }
        p.color = Color.WHITE
        val ray = g.gOuter + CALIB_RAY_EXTRA
        radialLine(canvas, g, 0f, 0f, ray, p, NO_LIFT, NO_LIFT)
        radialLine(canvas, g, RpmScale.MAX_RPM, 0f, ray, p, NO_LIFT, NO_LIFT)
        canvas.drawLine(-CALIB_CROSS, 0f, CALIB_CROSS, 0f, p)
        canvas.drawLine(0f, -CALIB_CROSS, 0f, CALIB_CROSS, p)
        canvas.restore()
    }

    /** Calibración: un borde de la placa en toda la vuelta. */
    private fun calibEdge(canvas: Canvas, g: Geometry, r: Float, lift: Float, p: Paint) {
        profileEdge(edgePath, g, 0f, 360f, r, lift)
        canvas.drawPath(edgePath, p)
    }

    /** Overlay de métricas (activable desde la pantalla de ajuste): FPS, medias y p95. */
    private fun drawMetricsOverlay(canvas: Canvas, a: Rect, g: Geometry) {
        canvas.save()
        canvas.translate(a.left.toFloat(), a.top.toFloat())
        designSpace(canvas, g)
        tmpRect.set(g.cx - 230f, 40f, g.cx + 230f, 98f)
        shapePaint.shader = null
        shapePaint.color = Color.argb(200, 0, 0, 0)
        canvas.drawRect(tmpRect, shapePaint)
        overlayPaint.textSize = 16f
        overlayPaint.textAlign = Paint.Align.LEFT
        overlayPaint.color = Color.rgb(120, 255, 140)
        val m = metrics
        buf.clear().append("FPS ").appendFixed(m.fps, 1)
            .append("   total ").appendFixed(m.totalAvg, 1).append(" ms  p95 ").appendFixed(m.totalP95, 1)
        canvas.drawText(buf.chars, 0, buf.length, tmpRect.left + 12f, tmpRect.top + 23f, overlayPaint)
        buf.clear().append("est ").appendFixed(m.staticAvg, 1).append('/').appendFixed(m.staticP95, 1)
            .append("  din ").appendFixed(m.dynamicAvg, 1).append('/').appendFixed(m.dynamicP95, 1)
            .append("  bloom ").appendFixed(m.bloomAvg, 1).append('/').appendFixed(m.bloomP95, 1)
        canvas.drawText(buf.chars, 0, buf.length, tmpRect.left + 12f, tmpRect.top + 47f, overlayPaint)
        canvas.restore()
    }

    // ------------------------------------------------------------------
    // Utilidades
    // ------------------------------------------------------------------

    /**
     * Separador en diagonal de la franja inferior: dos tramos de neón de
     * apoyo con un hueco en el centro (muesca) y, en los bordes del hueco,
     * dos remates cortos grises perpendiculares.
     */
    private fun slantedDivider(c: Canvas, x: Float) {
        val d = sTheme.detail
        val x0 = x + 6f
        val y0 = BOTTOM_TOP + 18f
        val x1 = x - 6f
        val y1 = BOTTOM_BOTTOM - 18f
        val len = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
        val ux = (x1 - x0) / len
        val uy = (y1 - y0) / len
        val mx = (x0 + x1) / 2f
        val my = (y0 + y1) / 2f
        val half = d.notchGap / 2f
        if (half <= 0f) {
            neonPath(c, Path().apply { moveTo(x0, y0); lineTo(x1, y1) }, secondary = true)
            return
        }
        neonPath(c, Path().apply {
            moveTo(x0, y0)
            lineTo(mx - ux * half, my - uy * half)
            moveTo(mx + ux * half, my + uy * half)
            lineTo(x1, y1)
        }, secondary = true)
        if (d.notchSize > 0f) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = designLine(2f)
                color = sTheme.typography.labelColor
            }
            val nx = -uy * d.notchSize / 2f
            val ny = ux * d.notchSize / 2f
            for (s in floatArrayOf(-1f, 1f)) {
                val ex = mx + s * ux * half
                val ey = my + s * uy * half
                c.drawLine(ex - nx, ey - ny, ex + nx, ey + ny, p)
            }
        }
    }

    private fun arc(c: Canvas, radius: Float, start: Float, sweep: Float, p: Paint) {
        tmpRect.set(-radius, -radius, radius, radius)
        c.drawArc(tmpRect, start, sweep, false, p)
    }

    /**
     * Línea radial del cuentavueltas (coordenadas locales, centro en 0,0).
     * [r1] y [r2] son radios "de arriba"; en la placa cada extremo se cierra
     * según la forma del anillo con su lift ([lift1], [lift2]; por defecto, los
     * bordes del arco activo).
     */
    private fun radialLine(
        c: Canvas, g: Geometry, rpm: Float, r1: Float, r2: Float, p: Paint,
        lift1: Float = g.liftIn, lift2: Float = g.liftOut,
    ) {
        val a = Math.toRadians(g.angleFor(rpm).toDouble())
        val ca = cos(a).toFloat()
        val sa = sin(a).toFloat()
        val q1 = r1 - g.shrink(sa, lift1)
        val q2 = r2 - g.shrink(sa, lift2)
        c.drawLine(q1 * ca, q1 * sa, q2 * ca, q2 * sa, p)
    }

    /**
     * Tramo del arco activo de [start] a [start] + [sweep] grados con el
     * pincel [p]. Procedural: drawArc con el trazo del pincel. Placa: relleno
     * entre los dos bordes reales del surco o de la banda (que no son
     * círculos), [grow] más ancho por cada lado. Sin reservas (trazado reutilizado).
     */
    private fun bandArc(c: Canvas, g: Geometry, start: Float, sweep: Float, p: Paint, grow: Float = 0f) {
        if (!g.plateMode) {
            c.drawArc(arcRect, start, sweep, false, p)
            return
        }
        if (sweep <= 0f) return
        val path = bandPath
        path.reset()
        val n = profileSteps(sweep)
        for (i in 0..n) profilePoint(path, g, start + sweep * i / n, g.gOuter + grow, g.liftOut, i == 0)
        for (i in n downTo 0) profilePoint(path, g, start + sweep * i / n, g.gInner - grow, g.liftIn, false)
        path.close()
        val style = p.style
        p.style = Paint.Style.FILL
        c.drawPath(path, p)
        p.style = style
    }

    /** Borde de la placa (abierto) de radio de arriba [r] y [lift], de [start] a [start] + [sweep] grados. */
    private fun profileEdge(path: Path, g: Geometry, start: Float, sweep: Float, r: Float, lift: Float) {
        path.reset()
        if (sweep <= 0f) return
        val n = profileSteps(sweep)
        for (i in 0..n) profilePoint(path, g, start + sweep * i / n, r, lift, i == 0)
    }

    private fun profileSteps(sweep: Float) = max(2, (sweep / PROFILE_STEP_DEG).roundToInt())

    private fun profilePoint(path: Path, g: Geometry, deg: Float, r: Float, lift: Float, first: Boolean) {
        val a = Math.toRadians(deg.toDouble())
        val ca = cos(a).toFloat()
        val sa = sin(a).toFloat()
        val q = r - g.shrink(sa, lift)
        if (first) path.moveTo(q * ca, q * sa) else path.lineTo(q * ca, q * sa)
    }

    /**
     * Panel encajado en su placa-marco (doble contorno), con la luz desde
     * arriba: sombra proyectada hacia abajo, relleno con degradado vertical,
     * filos claros arriba y oscuros abajo, bisel de 1 px y un destello blanco
     * corto en los chaflanes superiores. El neón rojo intenso va SOLO en el
     * chaflán exterior superior (acento de esquina); la línea superior que
     * sigue, atenuada, se desvanece a lo largo del borde ([topLine]).
     */
    private fun drawPanel(
        c: Canvas, path: Path, bounds: RectF, outerLeft: Boolean,
        outerCut: Float, leftTopCut: Float, rightTopCut: Float, topLine: Boolean = true,
    ) {
        val panel = sTheme.panel
        val light = sTheme.light
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 0, 0, 0)
            maskFilter = BlurMaskFilter(7f, BlurMaskFilter.Blur.NORMAL)
        }
        c.save()
        c.translate(0f, 5f)
        c.drawPath(path, shadow)
        c.restore()

        // Placa-marco exterior: el mismo contorno, frameGapPx más grande,
        // con su propio filo (el relleno del panel tapa la mitad interior).
        val gap = light.frameGapPx * onePx
        if (gap > 0f) {
            val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeJoin = Paint.Join.MITER
                strokeMiter = 8f
                strokeWidth = 2f * gap + 2f * designLine(FRAME_EDGE_PX)
                shader = litGradient(bounds, panel.edgeColor, light.edgeLift * 1.5f)
            }
            c.drawPath(path, frame)
            frame.shader = null
            frame.color = light.frameColor
            frame.strokeWidth = 2f * gap
            c.drawPath(path, frame)
        }

        val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        fill.shader = LinearGradient(0f, bounds.top, 0f, bounds.bottom, panel.topColor, panel.bottomColor, Shader.TileMode.CLAMP)
        c.drawPath(path, fill)

        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.MITER
            strokeWidth = designLine(1.5f)
            shader = litGradient(bounds, panel.edgeColor, light.edgeLift)
        }
        c.drawPath(path, stroke)
        stroke.shader = null
        stroke.strokeWidth = designLine(1f)
        stroke.color = Color.argb(alpha255(panel.bevelAlpha), 255, 255, 255)
        c.drawLine(bounds.left + leftTopCut, bounds.top + stroke.strokeWidth, bounds.right - rightTopCut, bounds.top + stroke.strokeWidth, stroke)

        val x = if (outerLeft) bounds.left else bounds.right
        val dir = if (outerLeft) 1f else -1f
        neonLine(c, x, bounds.top + outerCut, x + dir * outerCut, bounds.top, fade = false)
        if (topLine) {
            neonLine(
                c, x + dir * outerCut, bounds.top, x + dir * (outerCut + bounds.width() * sTheme.neon.fadeShare), bounds.top,
                fade = true, secondary = true,
            )
        }

        // Destellos de la luz cenital en los chaflanes superiores.
        if (leftTopCut > 0f) glint(c, bounds.left, bounds.top + leftTopCut, bounds.left + leftTopCut, bounds.top)
        if (rightTopCut > 0f) glint(c, bounds.right - rightTopCut, bounds.top, bounds.right, bounds.top + rightTopCut)
    }

    /**
     * Grosor de un trazo fino en unidades de diseño: [px] píxeles reales,
     * nunca menos de detail.minLinePx (lo más fino se lo come la compresión
     * de vídeo de Android Auto).
     */
    private fun designLine(px: Float) = max(px, sTheme.detail.minLinePx) * onePx

    /** Igual que [designLine], en unidades locales del cuentavueltas. */
    private fun gaugeLine(px: Float) = max(px, sTheme.detail.minLinePx) * gaugePx

    /** Degradado vertical para filos: más claro arriba (le da la luz) y más oscuro abajo. */
    private fun litGradient(bounds: RectF, base: Int, lift: Float): Shader = LinearGradient(
        0f, bounds.top, 0f, bounds.bottom,
        lerpColor(base, Color.WHITE, lift), lerpColor(base, Color.BLACK, sTheme.light.downShade),
        Shader.TileMode.CLAMP,
    )

    /** Destello blanco corto, centrado en el tramo (x0,y0)-(x1,y1) y desvanecido por los dos extremos. */
    private fun glint(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float) {
        val light = sTheme.light
        val dx = x1 - x0
        val dy = y1 - y0
        val len = sqrt(dx * dx + dy * dy)
        val half = min(light.glintLength, len) / 2f
        if (half <= 0f || light.glintAlpha <= 0f) return
        val mx = (x0 + x1) / 2f
        val my = (y0 + y1) / 2f
        val ux = dx / len * half
        val uy = dy / len * half
        val white = Color.argb(alpha255(light.glintAlpha), 255, 255, 255)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = designLine(GLINT_WIDTH_PX)
            shader = LinearGradient(
                mx - ux, my - uy, mx + ux, my + uy,
                intArrayOf(withAlpha(white, 0), white, withAlpha(white, 0)), null, Shader.TileMode.CLAMP,
            )
        }
        c.drawLine(mx - ux, my - uy, mx + ux, my + uy, p)
    }

    /** Factor de alfa y de grosor del neón: 1 en los acentos; light.secondary* en el resto. */
    private fun neonAlpha(secondary: Boolean) = if (secondary) sTheme.light.secondaryRed else 1f
    private fun neonWidth(secondary: Boolean) = if (secondary) sTheme.light.secondaryWidth else 1f

    private fun scaleAlpha(color: Int, k: Float) = withAlpha(color, (Color.alpha(color) * k).roundToInt().coerceIn(0, 255))

    /** El color con R, G y B multiplicados por [k] (para sumarlo: k < 1 ilumina menos). Alfa intacto. */
    private fun scaleRgb(color: Int, k: Float): Int {
        if (k == 1f) return color
        fun ch(v: Int) = (v * k).roundToInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), ch(Color.red(color)), ch(Color.green(color)), ch(Color.blue(color)))
    }

    /**
     * Mezcla aditiva (se suma a lo que hay debajo) o normal. Solo al crear
     * shaders o la capa estática, no por frame.
     */
    private fun setAdditive(p: Paint, on: Boolean) {
        if (Build.VERSION.SDK_INT >= 29) {
            p.blendMode = if (on) BlendMode.PLUS else null
        } else {
            p.xfermode = if (on) ADD_MODE else null
        }
    }

    /**
     * Neón rojo en 3 pasadas: halo a la capa emisiva (se desenfoca con el
     * bloom), cuerpo y núcleo. [px] es el tamaño de un píxel real en las
     * coordenadas actuales. [secondary]: rojo de apoyo (barridos, arcos,
     * líneas), con menos intensidad y grosor que los acentos.
     */
    private fun neonPath(c: Canvas, path: Path, px: Float = onePx, glow: Canvas? = staticGlow, secondary: Boolean = false) {
        val neon = sTheme.neon
        val a = neonAlpha(secondary)
        val w = neonWidth(secondary) * px
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.MITER
            strokeCap = Paint.Cap.BUTT
        }
        fun pass(canvas: Canvas, color: Int, width: Float) {
            // Grosor 0 en Android es una línea de 1 px, no "nada".
            if (width <= 0f) return
            p.color = scaleAlpha(color, a)
            p.strokeWidth = width
            canvas.drawPath(path, p)
        }
        glow?.let { pass(it, neon.haloColor, neon.haloWidthPx * w) }
        pass(c, neon.bodyColor, neon.bodyWidthPx * w)
        pass(c, neon.coreColor, neon.coreWidthPx * w)
    }

    /** Tramo de neón; si [fade], cada pasada se desvanece de 100 % a 0 % a lo largo del trazo. */
    private fun neonLine(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, fade: Boolean, secondary: Boolean = false) {
        val neon = sTheme.neon
        val a = neonAlpha(secondary)
        val w = neonWidth(secondary) * onePx
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            // Remate cuadrado: el chaflán y sus tramos se tocan sin hueco y sin redondeo.
            strokeCap = Paint.Cap.SQUARE
        }
        fun pass(canvas: Canvas, color: Int, width: Float) {
            if (width <= 0f) return
            val col = scaleAlpha(color, a)
            p.strokeWidth = width
            if (fade) {
                p.shader = LinearGradient(x0, y0, x1, y1, col, withAlpha(col, 0), Shader.TileMode.CLAMP)
            } else {
                p.shader = null
                p.color = col
            }
            canvas.drawLine(x0, y0, x1, y1, p)
        }
        staticGlow?.let { pass(it, neon.haloColor, neon.haloWidthPx * w) }
        pass(c, neon.bodyColor, neon.bodyWidthPx * w)
        pass(c, neon.coreColor, neon.coreWidthPx * w)
    }

    private val carbonTile: Bitmap by lazy { makeCarbonTile() }

    /** Baldosa de ruido monocromo (semilla fija: el grano no cambia entre capas estáticas). */
    private val grainTile: Bitmap by lazy { makeGrainTile() }

    /**
     * Grano: ruido monocromo a detail.grainAlpha sobre toda la capa estática,
     * en píxeles reales de detail.grainSizePx (sin suavizar). Solo al
     * construir la capa estática, nunca por frame.
     */
    private fun applyGrain(bmp: Bitmap) {
        val d = sTheme.detail
        if (d.grainAlpha <= 0f) return
        val size = max(1f, d.grainSizePx.roundToInt().toFloat())
        val p = Paint().apply {
            shader = BitmapShader(grainTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                setLocalMatrix(Matrix().apply { setScale(size, size) })
            }
            alpha = alpha255(d.grainAlpha)
        }
        Canvas(bmp).drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), p)
    }

    private fun makeGrainTile(): Bitmap {
        val n = GRAIN_TILE
        val rnd = java.util.Random(GRAIN_SEED)
        val px = IntArray(n * n) { val v = rnd.nextInt(256); Color.rgb(v, v, v) }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    private fun carbonPaint(alpha: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = BitmapShader(carbonTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        this.alpha = alpha
    }

    /** Tejido de fibra de carbono (sarga 2×2) en una baldosa de 16×16 que se repite. */
    private fun makeCarbonTile(): Bitmap {
        val size = 16
        val half = size / 2f
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint()
        for (i in 0..1) for (j in 0..1) {
            val l = i * half
            val t = j * half
            val horizontal = (i + j) % 2 == 0
            p.shader = if (horizontal) {
                LinearGradient(l, t, l, t + half, Color.rgb(60, 60, 64), Color.rgb(8, 8, 8), Shader.TileMode.CLAMP)
            } else {
                LinearGradient(l, t, l + half, t, Color.rgb(50, 50, 54), Color.rgb(6, 6, 6), Shader.TileMode.CLAMP)
            }
            c.drawRect(l, t, l + half, t + half, p)
        }
        return bmp
    }

    private fun fit(p: Paint, text: String, size: Float, maxW: Float) {
        p.textSize = size
        val w = p.measureText(text)
        if (w > maxW && w > 0f) p.textSize = size * maxW / w
    }

    private fun fit(p: Paint, text: TextBuf, size: Float, maxW: Float) {
        p.textSize = size
        val w = numberWidth(text, p)
        if (w > maxW && w > 0f) p.textSize = size * maxW / w
    }

    private fun drawCentered(c: Canvas, text: String, x: Float, cy: Float, p: Paint) {
        p.getFontMetrics(fm)
        c.drawText(text, x, cy - (fm.ascent + fm.descent) / 2f, p)
    }

    /** Número centrado en (x, cy), con cifras de ancho fijo. */
    private fun drawCentered(c: Canvas, text: TextBuf, x: Float, cy: Float, p: Paint) {
        p.getFontMetrics(fm)
        drawNumber(c, text, x, cy - (fm.ascent + fm.descent) / 2f, p, Paint.Align.CENTER)
    }

    // ------------------------------------------------------------------
    // Cifras de ancho fijo. Chakra Petch no trae cifras tabulares (no tiene
    // la función OpenType "tnum"), así que cada dígito se dibuja centrado en
    // una celda del ancho MEDIO de los dígitos: los números no bailan al
    // cambiar (el ancho de un número solo depende de cuántas cifras tiene) y
    // un "111" no queda tan espaciado como con el ancho máximo. El resto de
    // caracteres (punto, signo, °) llevan su ancho.
    // ------------------------------------------------------------------

    /** Ancho medio de los dígitos con el tamaño actual de [p]. */
    private fun digitCell(p: Paint): Float {
        var w = 0f
        for (i in DIGITS.indices) w += p.measureText(DIGITS, i, 1)
        return w / DIGITS.size
    }

    private fun numberWidth(text: TextBuf, p: Paint): Float {
        val cell = digitCell(p)
        var w = 0f
        for (i in 0 until text.length) {
            val ch = text.chars[i]
            w += if (ch in '0'..'9') cell else p.measureText(text.chars, i, 1)
        }
        return w
    }

    /** Dibuja [text] con cifras de ancho fijo; [x] es el borde o el centro según [align]. */
    private fun drawNumber(c: Canvas, text: TextBuf, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val cell = digitCell(p)
        var w = 0f
        for (i in 0 until text.length) {
            val ch = text.chars[i]
            w += if (ch in '0'..'9') cell else p.measureText(text.chars, i, 1)
        }
        var cx = when (align) {
            Paint.Align.LEFT -> x
            Paint.Align.CENTER -> x - w / 2f
            Paint.Align.RIGHT -> x - w
        }
        val saved = p.textAlign
        p.textAlign = Paint.Align.CENTER
        for (i in 0 until text.length) {
            val ch = text.chars[i]
            val cw = if (ch in '0'..'9') cell else p.measureText(text.chars, i, 1)
            c.drawText(text.chars, i, 1, cx + cw / 2f, y, p)
            cx += cw
        }
        p.textAlign = saved
    }

    private fun textPaint(tf: Typeface, color: Int) =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = tf
            this.color = color
            // Cifras tabulares si la fuente las trae; si no (Chakra Petch), drawNumber.
            fontFeatureSettings = "tnum"
        }

    companion object {
        const val DESIGN_W = 1000f
        const val DESIGN_H = 560f

        /** Debounce de la regeneración de la capa estática al cambiar el tema. */
        const val STATIC_DEBOUNCE_MS = 150L

        /** Logo de la marca para el panel inferior, sin escalar por densidad (es grande). */
        fun loadLogo(res: Resources): Bitmap? = try {
            BitmapFactory.decodeResource(res, R.drawable.seat_logo, BitmapFactory.Options().apply { inScaled = false })
        } catch (_: Exception) {
            null
        }

        private const val BLOOM_DOWNSCALE = 4

        /**
         * Placa pre-renderizada de la capa estática, sin escalar por densidad
         * (inScaled = false) y en ARGB_8888. Se decodifica una vez; el
         * renderer la escala al tamaño de la superficie. Null si falla.
         */
        fun loadPlate(res: Resources): Bitmap? = try {
            BitmapFactory.decodeResource(
                res, R.drawable.dashboard_plate,
                BitmapFactory.Options().apply {
                    inScaled = false
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        } catch (_: Exception) {
            null
        }

        /** Tamaño de referencia de la placa (px): sus medidas en PlateTheme y PlateZonesTheme son sobre él. */
        private const val PLATE_W = 2400f
        private const val PLATE_H = 1080f

        /**
         * Píxeles de la placa por unidad local del cuentavueltas: con la placa
         * a 2400×1080, una unidad local mide lo mismo que una de diseño (1080/560).
         */
        private const val PLATE_LOCAL = PLATE_H / DESIGN_H

        /** Placa: parte del alto de cada mitad de la franja inferior que puede ocupar su bloque. */
        private const val BOTTOM_BLOCK_SHARE = 0.8f

        /** Paso (grados) con el que se recorren los bordes de la placa al dibujar el arco. */
        private const val PROFILE_STEP_DEG = 1.5f

        /** Lift que no cierra nunca (radios sin deformar). */
        private const val NO_LIFT = -1f

        /** Suma (mezcla aditiva) antes de API 29. */
        private val ADD_MODE = PorterDuffXfermode(PorterDuff.Mode.ADD)
        private val MULTIPLY_MODE = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)

        // Modo calibración: grosor (px reales), colores y medidas (unidades locales).
        private const val CALIB_LINE_PX = 2f
        private const val CALIB_RAY_EXTRA = 40f
        private const val CALIB_CROSS = 12f
        private val CALIB_CYAN = Color.rgb(0, 229, 255)
        private val CALIB_GREEN = Color.rgb(60, 255, 120)
        private val CALIB_YELLOW = Color.rgb(255, 230, 0)
        private val CALIB_MAGENTA = Color.rgb(255, 60, 220)
        private val CALIB_ORANGE = Color.rgb(255, 150, 0)
        private val CALIB_BLUE = Color.rgb(80, 140, 255)
        private val CALIB_RED = Color.rgb(255, 40, 40)

        // Disposición general (unidades de diseño).
        private const val M = 18f
        private const val PANEL_TOP = 88f
        private const val PANEL_H = 92f
        private const val PANEL_GAP = 14f
        private const val TOP_Y = 10f
        private const val TOP_H = 56f
        private const val TOP_W = 232f
        private const val BANNER_CY = 24f

        private const val GAUGE_TOP = 12f
        private const val GAUGE_SIDE_GAP = 12f
        private const val COS_30 = 0.8660254f
        private const val SQRT_2 = 1.4142135f

        /** Lado de la baldosa de grano (en celdas) y su semilla. */
        private const val GRAIN_TILE = 128
        private const val GRAIN_SEED = 20261202L

        // Cuentavueltas en coordenadas locales (centro en 0,0, tamaño base).
        private const val G_R = 176f
        private const val BEZEL_START = 120f
        private const val BEZEL_SWEEP = 300f
        /** Margen a cada lado de la velocidad dentro de su cajetín. */
        private const val SPEED_SIDE_PAD = 12f

        /** Radio del anillo interior que rodea la marcha. */
        private const val GEAR_RING_R = G_R - 78f
        private const val SPEED_TOP = 92f
        private const val SPEED_BOTTOM = 170f
        private const val SPEED_TOP_HALF = 62f
        private const val SPEED_BOTTOM_HALF = 100f

        // Franja inferior.
        private const val BOTTOM_TOP = 432f
        private const val BOTTOM_BOTTOM = 548f
        private const val NOTCH_BOTTOM = 100f
        private const val LOGO_H = 48f

        /** Espacio libre mínimo entre los datos de la franja inferior (si no cabe, se encogen). */
        private const val BOTTOM_MIN_GAP = 24f

        /** Margen del primer dato de la franja inferior respecto a su borde exterior. */
        private const val BOTTOM_OUTER_PAD = 10f

        /** Aire entre el bloque de una celda y su chaflán interior. */
        private const val INNER_PAD = 8f

        // Etiquetas de la franja inferior (en mayúsculas, como las de las celdas).
        private const val LABEL_IGN = "IGN TIMING"
        private const val LABEL_LAMBDA = "LAMBDA"
        private const val LABEL_CONS = "EST. CONS."
        private const val LABEL_RANGE = "RANGE"

        /** Aire entre el bloque etiqueta + valor y la barra de su celda. */
        private const val CELL_TEXT_BOTTOM_GAP = 2f

        /** Línea base del "PEAK" de la celda de G-Force. */
        private const val PEAK_BASELINE = 86f

        /** Separación entre la etiqueta y las cifras del valor. */
        private const val LABEL_GAP = 6f

        /** Separación entre un valor y su unidad. */
        private const val UNIT_GAP = 5f

        // Luz y capas (grosores en píxeles reales; el resto de valores, en LightTheme).
        private const val FRAME_EDGE_PX = 1.2f
        private const val GLINT_WIDTH_PX = 2f

        /** Sombra interior de la carcasa del cuentavueltas: desplazamiento hacia abajo y desenfoque (unidades locales). */
        private const val HOUSING_SHADOW_DY = 8f
        private const val HOUSING_SHADOW_BLUR = 6f

        /** Brillos especulares del bisel: ángulo central (270 = arriba), amplitud y fuerza relativa. */
        private val SPECULAR_DEG = floatArrayOf(232f, 290f)
        private val SPECULAR_SPAN = floatArrayOf(14f, 8f)
        private val SPECULAR_ALPHA = floatArrayOf(1f, 0.7f)

        /** Margen del icono respecto al borde exterior de su panel o franja. */
        private const val OUTER_PAD = 16f


        private val DIGITS = "0123456789".toCharArray()

        // Iconos con trazo fino; su alto es el de las cifras del valor (× layout.iconScale).
        private const val ICON_GAP = 10f
        private const val ICON_WEIGHT = 0.07f
        /** Hueco de la franja inferior del consumo medio (EST. CONS.). */
        private const val CONS_SLOT = 2

        private const val BAR_H = 7f
        private const val BAR_TOP = 74f
        private const val GFORCE_CELL = 5

        /** Brillo de las barras: crecimiento en unidades y alfa, de fuera adentro; ~2 veces el grosor. */
        private val BAR_GLOW_GROW = floatArrayOf(7f, 4.5f, 2f)
        private val BAR_GLOW_ALPHA = intArrayOf(14, 30, 60)

        private const val RPM_SMOOTHING = 0.35f
        private const val BLINK_MS = 90L
        private const val LAMBDA_FUEL_CUT = 1.5f

        private val CLOCK_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

        private val WHITE = Color.rgb(244, 244, 246)
        private val UNIT = Color.rgb(0x8A, 0x8A, 0x90)
        private val NO_DATA_GRAY = Color.rgb(104, 104, 110)
        private val ORANGE = Color.rgb(255, 138, 26)
        private val ALERT = Color.rgb(255, 59, 59)

        // Refrigerante, admisión, carga | boost, pedal, G-force.
        private val CELL_ICONS = listOf(Icon.COOLANT, Icon.INTAKE, Icon.LOAD, Icon.BOOST, Icon.PEDAL, Icon.TARGET)
        private val CELL_ICON_COLORS = listOf(
            Color.rgb(57, 166, 255), Color.rgb(226, 226, 230), Color.rgb(255, 154, 46),
            Color.rgb(220, 220, 224), Color.rgb(226, 226, 230), Color.rgb(140, 140, 146),
        )
        private val BAR_COLORS = listOf(
            Color.rgb(21, 101, 255) to Color.rgb(42, 212, 255),
            Color.rgb(15, 179, 155) to Color.rgb(59, 242, 214),
            Color.rgb(255, 106, 0) to Color.rgb(255, 179, 33),
            Color.rgb(123, 31, 224) to Color.rgb(197, 75, 255),
            Color.rgb(196, 16, 28) to Color.rgb(255, 58, 58),
        )


        private fun alpha255(fraction: Float) = (fraction * 255f).roundToInt().coerceIn(0, 255)

        private fun withAlpha(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

        private fun lerpColor(a: Int, b: Int, t: Float): Int {
            val k = t.coerceIn(0f, 1f)
            return Color.rgb(
                (Color.red(a) + (Color.red(b) - Color.red(a)) * k).roundToInt(),
                (Color.green(a) + (Color.green(b) - Color.green(a)) * k).roundToInt(),
                (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).roundToInt(),
            )
        }

        /**
         * Rectángulo con esquinas cortadas a 45°: [cutLeft] en el lado izquierdo y
         * [cutRight] en el derecho, acotados para que nunca se crucen.
         */
        private fun chamfer(r: RectF, cutLeftWanted: Float, cutRightWanted: Float) = Path().apply {
            val limit = min(r.height(), r.width()) / 2f - 1f
            val cutLeft = cutLeftWanted.coerceIn(0f, limit)
            val cutRight = cutRightWanted.coerceIn(0f, limit)
            moveTo(r.left + cutLeft, r.top)
            lineTo(r.right - cutRight, r.top)
            lineTo(r.right, r.top + cutRight)
            lineTo(r.right, r.bottom - cutRight)
            lineTo(r.right - cutRight, r.bottom)
            lineTo(r.left + cutLeft, r.bottom)
            lineTo(r.left, r.bottom - cutLeft)
            lineTo(r.left, r.top + cutLeft)
            close()
        }

        /** Barra hexagonal horizontal (puntas a izquierda y derecha) de semialto [half]. */
        private fun hexBar(x0: Float, x1: Float, cy: Float, half: Float) = Path().apply {
            moveTo(x0, cy)
            lineTo(x0 + half, cy - half)
            lineTo(x1 - half, cy - half)
            lineTo(x1, cy)
            lineTo(x1 - half, cy + half)
            lineTo(x0 + half, cy + half)
            close()
        }
    }
}
