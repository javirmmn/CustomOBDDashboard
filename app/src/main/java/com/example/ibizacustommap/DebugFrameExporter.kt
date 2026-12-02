package com.example.ibizacustommap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Depuración: dibuja un frame con datos simulados en un bitmap de 2400×1080
 * (la pantalla 20:9 de referencia) y lo guarda en PNG, para comparar con
 * `docs/design/referencia.webp` sin pasar por el coche.
 *
 * Guarda en `getExternalFilesDir(null)`:
 * - `debug_frame.png`: el frame completo, con el tema actual (por defecto, la placa).
 * - `debug_frame_placa_A.png` / `debug_frame_placa_B.png`: la placa con el arco
 *   en el surco (A) o iluminando la banda metálica (B).
 * - `debug_frame_calibracion.png`: con los contornos del modo calibración.
 * - `debug_frame_procedural.png`: el diseño dibujado por código, para comparar.
 * - `debug_bloom.png`: solo la capa de bloom (1/4 de resolución), para
 *   comprobar que los brillos caen donde deben.
 *
 * Para sacarlos del móvil o del emulador:
 * `adb pull /sdcard/Android/data/com.javirmmn.customobddashboard/files/debug_frame.png`
 */
object DebugFrameExporter {

    const val WIDTH = 2400
    const val HEIGHT = 1080

    private const val TAG = "DebugFrame"
    private const val DIGIT_FRAMES = 4

    /** Recortes 1:1 del frame de 2400×1080: nombre → x, y, ancho, alto (píxeles). */
    private val CROPS = listOf(
        "panel" to intArrayOf(0, 130, 740, 260),
        "bisel" to intArrayOf(680, 0, 1040, 240),
    )

    /**
     * Los mismos valores que la imagen de referencia, para compararlas 1:1.
     * 142 km/h en 4ª son ≈4230 rpm con las relaciones reales de la caja.
     */
    fun referenceSnapshot() = TelemetrySnapshot(
        speedKmh = 142f,
        gearDisplay = "4",
        rpm = 142f * 29.8f,
        oilTemp = 87f,
        oilTempFromCoolant = true,
        turboPressure = 0.8f,
        intakeTemp = 32f,
        throttlePercent = 98f,
        throttleIsPedal = true,
        lambda = 1.0f,
        engineLoad = 64f,
        gForce = 0.3f,
        ignitionTiming = 18f,
        debugRawResponse = "REF",
        debugGearRatio = Float.NaN,
        link = LinkState.LIVE,
        gForcePeak = 0.9f,
        ambientTemp = 22.5f,
        fuelConsumption = 6.8f,
        rangeKm = 410f,
    )

    /**
     * Fuentes candidatas (Google Fonts, OFL): nombre de carpeta → ajustes de
     * fuente variable para números y etiquetas ("" en fuentes estáticas, que
     * traen ya su grosor en el fichero).
     */
    private val FONT_CANDIDATES = listOf(
        "titillium" to ("" to ""),
        "exo2" to ("'wght' 700" to "'wght' 500"),
        "saira" to ("'wght' 700" to "'wght' 500"),
        "chakra" to ("" to ""),
    )

    /** Vueltas para los frames en la zona roja (por debajo del corte, LIMIT_RPM, que hace parpadear todo el arco). */
    private const val RED_ZONE_RPM = 5800f

    /** Tick del simulador en 4ª a ~149 km/h (≈4400 rpm). */
    const val SIM_TICK = 2.72f

    /**
     * Devuelve el PNG del frame de referencia, o null si no hay almacenamiento.
     * Guarda también `debug_frame_sim.png` (modo simulación, con su franja).
     * No llamar desde el hilo principal.
     */
    fun export(context: Context): File? {
        val dir = context.getExternalFilesDir(null) ?: return null
        val logo = DashboardRenderer.loadLogo(context.resources)
        // Una sola copia de la placa (10 MB) para todos los renderers.
        val plate = DashboardRenderer.loadPlate(context.resources)
        fun renderer(
            theme: DashTheme? = null,
            calibration: Boolean = false,
            typefaces: DashTypefaces = DashTypefaces.load(context.resources),
        ) = DashboardRenderer(
            logo, debugOverlay = false,
            themeSource = theme?.let { MutableStateFlow(it) } ?: ThemeStore.theme,
            typefaces = typefaces, plate = plate,
            calibrationOverlay = MutableStateFlow(calibration),
        )
        val base = ThemeStore.theme.value
        fun withPlate(usePlate: Int, arcVariant: Int) =
            base.copy(plate = base.plate.copy(usePlate = usePlate, arcVariant = arcVariant))

        // En vivo (sin la franja SIMULACIÓN) y sin chivato de debug, como se vería en el coche.
        val out = File(dir, "debug_frame.png")
        val reference = renderer()
        val frame = render(reference, referenceSnapshot())
        save(frame, out)
        reference.lastBloom?.let { save(it, File(dir, "debug_bloom.png")) }

        // Placa con las dos variantes del arco, modo calibración y, para
        // comparar, el diseño procedural.
        save(render(renderer(withPlate(1, 0)), referenceSnapshot()), File(dir, "debug_frame_placa_A.png"))
        save(render(renderer(withPlate(1, 1)), referenceSnapshot()), File(dir, "debug_frame_placa_B.png"))
        save(render(renderer(calibration = true), referenceSnapshot()), File(dir, "debug_frame_calibracion.png"))
        // En la zona roja (que con la placa solo aparece al llegar a ella).
        val red = referenceSnapshot().copy(rpm = RED_ZONE_RPM)
        save(render(renderer(withPlate(1, 0)), red), File(dir, "debug_frame_placa_A_rojo.png"))
        save(render(renderer(withPlate(1, 1)), red), File(dir, "debug_frame_placa_B_rojo.png"))
        save(render(renderer(withPlate(0, base.plate.arcVariant)), referenceSnapshot()), File(dir, "debug_frame_procedural.png"))

        // Recortes a tamaño real (1:1) para revisar el detalle fino: un panel
        // lateral con su placa y el bisel superior del cuentavueltas.
        for ((name, r) in CROPS) {
            save(Bitmap.createBitmap(frame, r[0], r[1], r[2], r[3]), File(dir, "debug_crop_$name.png"))
        }

        save(render(renderer(), DashboardSimulator.at(SIM_TICK)), File(dir, "debug_frame_sim.png"))

        // Prueba de cifras: 4 frames seguidos de la simulación rápida, a la
        // mitad de tamaño y apilados, para ver que los números no se mueven.
        val digits = renderer()
        val strip = Bitmap.createBitmap(WIDTH / 2, HEIGHT / 2 * DIGIT_FRAMES, Bitmap.Config.ARGB_8888)
        val stripCanvas = Canvas(strip)
        for (k in 0 until DIGIT_FRAMES) {
            val frame = render(digits, DashboardSimulator.fast(k * 0.05f))
            stripCanvas.drawBitmap(
                frame, null,
                android.graphics.RectF(0f, (HEIGHT / 2 * k).toFloat(), (WIDTH / 2).toFloat(), (HEIGHT / 2 * (k + 1)).toFloat()),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG),
            )
        }
        save(strip, File(dir, "debug_digits.png"))

        // Candidatas de fuente (solo si se han copiado al almacenamiento interno,
        // files/fonts/<nombre>/, p. ej. con `adb shell run-as`): un frame
        // completo con cada una, para elegir comparando.
        for ((name, axes) in FONT_CANDIDATES) {
            val folder = File(context.filesDir, "fonts/$name")
            val number = File(folder, "number.ttf")
            val label = File(folder, "label.ttf")
            if (!number.exists() || !label.exists()) continue
            val typefaces = DashTypefaces.fromFiles(number, axes.first, label, axes.second)
            save(
                render(renderer(typefaces = typefaces), referenceSnapshot()),
                File(dir, "debug_font_$name.png"),
            )
        }

        Log.i(TAG, "Frames de depuración guardados en ${dir.absolutePath}")
        return out
    }

    private fun render(renderer: DashboardRenderer, snapshot: TelemetrySnapshot): Bitmap {
        val frame = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        renderer.draw(Canvas(frame), WIDTH, HEIGHT, snapshot, nowMs = 0L)
        return frame
    }

    private fun save(bitmap: Bitmap, file: File) {
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
