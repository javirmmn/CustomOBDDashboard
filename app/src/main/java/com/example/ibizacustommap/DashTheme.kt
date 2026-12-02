package com.example.ibizacustommap

// Parámetros visuales del salpicadero. Este fichero lo genera ThemeFields.kotlinSource
// (botón Exportar de la pantalla de ajuste del diseño, solo en debug): para fijar
// un diseño afinado, sustituye este fichero entero por el código exportado.

data class DashTheme(
    val bloom: BloomTheme = BloomTheme(),
    val neon: NeonTheme = NeonTheme(),
    val panel: PanelTheme = PanelTheme(),
    val background: BackgroundTheme = BackgroundTheme(),
    val arc: ArcTheme = ArcTheme(),
    val gear: GearTheme = GearTheme(),
    val typography: TypographyTheme = TypographyTheme(),
    val layout: LayoutTheme = LayoutTheme(),
    val light: LightTheme = LightTheme(),
    val detail: DetailTheme = DetailTheme(),
    val plate: PlateTheme = PlateTheme(),
    val zones: PlateZonesTheme = PlateZonesTheme(),
)

data class BloomTheme(
    val threshold: Float = 1.0f,
    val knee: Float = 0.0f,
    val intensity: Float = 0.0f,
    val radius: Int = 5,
    val passes: Int = 2,
)

data class NeonTheme(
    val haloWidthPx: Float = 10.471429f,
    val bodyWidthPx: Float = 10.0f,
    val coreWidthPx: Float = 0.0f,
    val haloColor: Int = 0xFFFF1020.toInt(),
    val bodyColor: Int = 0xFFFF1A2A.toInt(),
    val coreColor: Int = 0xFFFFB0B8.toInt(),
    val fadeShare: Float = 0.79931587f,
)

data class PanelTheme(
    val topColor: Int = 0xFF0E0E11.toInt(),
    val bottomColor: Int = 0xFF060608.toInt(),
    val edgeColor: Int = 0xFF26262C.toInt(),
    val bevelAlpha: Float = 0.5f,
    val plateColor: Int = 0xFF121216.toInt(),
    val plateBevelAlpha: Float = 0.5f,
    val chamferOuter: Float = 18.0f,
    val chamferInner: Float = 30.0f,
)

data class BackgroundTheme(
    val baseColor: Int = 0xFF050506.toInt(),
    val centerColor: Int = 0xFF0F0F11.toInt(),
    val vignette: Float = 0.0f,
    val textureAlpha: Float = 0.21514413f,
)

data class ArcTheme(
    val bandWidth: Float = 19.091732f,
    val litStartColor: Int = 0xFF4A4A50.toInt(),
    val litEndColor: Int = 0xFFB8B8BE.toInt(),
    val dimStartColor: Int = 0xFF222226.toInt(),
    val dimEndColor: Int = 0xFF3E3E44.toInt(),
    val specularAlpha: Float = 1.0f,
    val needleWidthPx: Float = 4.9500413f,
    val redInnerColor: Int = 0xFF5A0008.toInt(),
    val redOuterColor: Int = 0xFFFF1A2A.toInt(),
    val redIdleInnerColor: Int = 0xFF380006.toInt(),
    val redIdleOuterColor: Int = 0xFFB4101E.toInt(),
)

data class GearTheme(
    val heightShare: Float = 0.45f,
    val haloRadius: Float = 9.424248f,
    val haloIntensity: Float = 0.7907686f,
    val haloColor: Int = 0xFFFF111B.toInt(),
)

data class TypographyTheme(
    val valueCapShare: Float = 0.4f,
    val labelScale: Float = 0.35f,
    val unitScale: Float = 0.45f,
    val labelColor: Int = 0xFF8E8E96.toInt(),
    val speedSize: Float = 58.5f,
    val topSize: Float = 25.2f,
    val scaleNumberSize: Float = 23.0f,
)

data class LayoutTheme(
    val columnMin: Float = 230.1135f,
    val columnMax: Float = 334.03607f,
    val gaugeHeightShare: Float = 0.9082585f,
    val iconScale: Float = 1.0f,
)

data class LightTheme(
    val bezelLight: Int = 0xFFE4E4E8.toInt(),
    val bezelDark: Int = 0xFF18181B.toInt(),
    val bezelSpecular: Float = 0.9f,
    val glintAlpha: Float = 0.75f,
    val glintLength: Float = 16.0f,
    val edgeLift: Float = 0.16f,
    val downShade: Float = 0.6f,
    val secondaryRed: Float = 0.5f,
    val secondaryWidth: Float = 0.5f,
    val frameColor: Int = 0xFF0B0B0D.toInt(),
    val frameGapPx: Float = 6.0f,
    val housingMargin: Float = 8.0f,
    val housingShadow: Float = 0.85f,
)

data class DetailTheme(
    val minLinePx: Float = 2.0f,
    val minorTickColor: Int = 0xFF84848C.toInt(),
    val minorTickLength: Float = 7.0f,
    val frameLineOffset: Float = 4.0f,
    val frameLineAlpha: Float = 0.3f,
    val notchGap: Float = 10.0f,
    val notchSize: Float = 6.0f,
    val labelTracking: Float = 0.08f,
    val grainAlpha: Float = 0.03f,
    val grainSizePx: Float = 2.0f,
)

data class PlateTheme(
    val usePlate: Int = 1,
    val arcVariant: Int = 0,
    val gaugeCx: Float = 1200.0f,
    val gaugeCy: Float = 518.0f,
    val grooveInner: Float = 317.0f,
    val grooveOuter: Float = 404.0f,
    val grooveArcWidth: Float = 50.0f,
    val bandInner: Float = 409.0f,
    val bandOuter: Float = 449.0f,
    val squashPx: Float = 42.0f,
    val grooveInnerLift: Float = 0.31f,
    val grooveOuterLift: Float = 0.14f,
    val bandInnerLift: Float = 0.14f,
    val bandOuterLift: Float = -0.1f,
    val scaleRadius: Float = 262.0f,
    val scaleRadiusB: Float = 360.0f,
    val startDeg: Float = 140.0f,
    val sweepDeg: Float = 260.0f,
    val additiveGain: Float = 0.55f,
    val zonePad: Float = 30.0f,
    val cellTextPad: Float = 64.0f,
    val cellTextScale: Float = 0.88f,
    val scaleNumberScale: Float = 0.85f,
    val rpmGradient: Int = 2,
    val rpmWhiteColor: Int = 0xFFFFFFFF.toInt(),
    val rpmWarmColor: Int = 0xFFFFBF9F.toInt(),
    val rpmOrangeColor: Int = 0xFFFF7800.toInt(),
    val rpmRedColor: Int = 0xFFFF3232.toInt(),
    val rpmWarmAt: Float = 4000.0f,
    val rpmOrangeAt: Float = 4500.0f,
    val rpmGainB: Float = 0.6f,
    val scaleEndInsetDeg: Float = 6.0f,
    val barInnerPad: Float = 60.0f,
    val gearScale: Float = 1.15f,
)

data class PlateZonesTheme(
    val cell1L: Float = 0.0208f,
    val cell1T: Float = 0.1741f,
    val cell1R: Float = 0.3125f,
    val cell1B: Float = 0.3556f,
    val cell2L: Float = 0.0208f,
    val cell2T: Float = 0.3852f,
    val cell2R: Float = 0.2867f,
    val cell2B: Float = 0.5648f,
    val cell3L: Float = 0.0208f,
    val cell3T: Float = 0.5944f,
    val cell3R: Float = 0.3125f,
    val cell3B: Float = 0.7685f,
    val cell4L: Float = 0.6875f,
    val cell4T: Float = 0.1741f,
    val cell4R: Float = 0.9792f,
    val cell4B: Float = 0.3556f,
    val cell5L: Float = 0.7133f,
    val cell5T: Float = 0.3852f,
    val cell5R: Float = 0.9792f,
    val cell5B: Float = 0.5648f,
    val cell6L: Float = 0.6875f,
    val cell6T: Float = 0.5944f,
    val cell6R: Float = 0.9792f,
    val cell6B: Float = 0.7685f,
    val clockL: Float = 0.05f,
    val clockT: Float = 0.0259f,
    val clockR: Float = 0.2f,
    val clockB: Float = 0.113f,
    val tempL: Float = 0.8f,
    val tempT: Float = 0.0259f,
    val tempR: Float = 0.95f,
    val tempB: Float = 0.113f,
    val bottom1L: Float = 0.0292f,
    val bottom1T: Float = 0.8333f,
    val bottom1R: Float = 0.1729f,
    val bottom1B: Float = 0.9259f,
    val bottom2L: Float = 0.1875f,
    val bottom2T: Float = 0.8333f,
    val bottom2R: Float = 0.34f,
    val bottom2B: Float = 0.9259f,
    val bottom3L: Float = 0.66f,
    val bottom3T: Float = 0.8333f,
    val bottom3R: Float = 0.8271f,
    val bottom3B: Float = 0.9259f,
    val bottom4L: Float = 0.8417f,
    val bottom4T: Float = 0.8333f,
    val bottom4R: Float = 0.975f,
    val bottom4B: Float = 0.9259f,
    val speedL: Float = 0.4333f,
    val speedT: Float = 0.6019f,
    val speedR: Float = 0.5667f,
    val speedB: Float = 0.7639f,
    val gearL: Float = 0.4167f,
    val gearT: Float = 0.2176f,
    val gearR: Float = 0.5833f,
    val gearB: Float = 0.588f,
    val logoL: Float = 0.4583f,
    val logoT: Float = 0.8444f,
    val logoR: Float = 0.5417f,
    val logoB: Float = 0.963f,
)
