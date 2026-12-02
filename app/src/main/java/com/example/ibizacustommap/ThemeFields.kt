package com.example.ibizacustommap

import java.util.Locale

/** Tipo de un parámetro del tema: decide el control de la pantalla de ajuste y cómo se escribe. */
enum class FieldKind { FLOAT, INT, COLOR }

/** Grupo de parámetros: una propiedad de [DashTheme] y su data class. */
class ThemeGroup(val property: String, val className: String, val title: String)

/**
 * Un parámetro del tema. [static] indica que afecta a la capa estática del
 * renderer (al cambiar hay que regenerar el bitmap de fondo). Los valores
 * viajan como Double para que quepan Float, Int y colores ARGB sin perder nada.
 */
class ThemeField(
    val group: ThemeGroup,
    val name: String,
    val kind: FieldKind,
    val min: Float,
    val max: Float,
    val static: Boolean,
    val get: (DashTheme) -> Double,
    val set: (DashTheme, Double) -> DashTheme,
) {
    val key: String = "${group.property}.$name"
}

/**
 * Registro de TODOS los parámetros visuales: única fuente de verdad para la
 * pantalla de ajuste (sliders y colores), los presets (JSON), el código
 * exportado y la separación estático/dinámico del renderer.
 */
object ThemeFields {

    val BLOOM = ThemeGroup("bloom", "BloomTheme", "Bloom")
    val NEON = ThemeGroup("neon", "NeonTheme", "Neón rojo")
    val PANEL = ThemeGroup("panel", "PanelTheme", "Paneles")
    val BACKGROUND = ThemeGroup("background", "BackgroundTheme", "Fondo")
    val ARC = ThemeGroup("arc", "ArcTheme", "Arco RPM")
    val GEAR = ThemeGroup("gear", "GearTheme", "Marcha")
    val TYPOGRAPHY = ThemeGroup("typography", "TypographyTheme", "Tipografía")
    val LAYOUT = ThemeGroup("layout", "LayoutTheme", "Composición")
    val LIGHT = ThemeGroup("light", "LightTheme", "Luz y capas")
    val DETAIL = ThemeGroup("detail", "DetailTheme", "Detalle y grano")
    val PLATE = ThemeGroup("plate", "PlateTheme", "Placa y cuentavueltas")
    val ZONES = ThemeGroup("zones", "PlateZonesTheme", "Zonas de la placa")

    val groups = listOf(BLOOM, NEON, PANEL, BACKGROUND, ARC, GEAR, TYPOGRAPHY, LAYOUT, LIGHT, DETAIL, PLATE, ZONES)

    val all: List<ThemeField> = listOf(
        float(BLOOM, "threshold", 0f, 1f, false, { it.bloom.threshold }) { t, v -> t.copy(bloom = t.bloom.copy(threshold = v)) },
        float(BLOOM, "knee", 0f, 1f, false, { it.bloom.knee }) { t, v -> t.copy(bloom = t.bloom.copy(knee = v)) },
        float(BLOOM, "intensity", 0f, 2f, false, { it.bloom.intensity }) { t, v -> t.copy(bloom = t.bloom.copy(intensity = v)) },
        int(BLOOM, "radius", 1, 12, false, { it.bloom.radius }) { t, v -> t.copy(bloom = t.bloom.copy(radius = v)) },
        int(BLOOM, "passes", 1, 5, false, { it.bloom.passes }) { t, v -> t.copy(bloom = t.bloom.copy(passes = v)) },

        float(NEON, "haloWidthPx", 0f, 30f, true, { it.neon.haloWidthPx }) { t, v -> t.copy(neon = t.neon.copy(haloWidthPx = v)) },
        float(NEON, "bodyWidthPx", 0f, 10f, true, { it.neon.bodyWidthPx }) { t, v -> t.copy(neon = t.neon.copy(bodyWidthPx = v)) },
        float(NEON, "coreWidthPx", 0f, 5f, true, { it.neon.coreWidthPx }) { t, v -> t.copy(neon = t.neon.copy(coreWidthPx = v)) },
        color(NEON, "haloColor", true, { it.neon.haloColor }) { t, v -> t.copy(neon = t.neon.copy(haloColor = v)) },
        color(NEON, "bodyColor", true, { it.neon.bodyColor }) { t, v -> t.copy(neon = t.neon.copy(bodyColor = v)) },
        color(NEON, "coreColor", true, { it.neon.coreColor }) { t, v -> t.copy(neon = t.neon.copy(coreColor = v)) },
        float(NEON, "fadeShare", 0f, 1f, true, { it.neon.fadeShare }) { t, v -> t.copy(neon = t.neon.copy(fadeShare = v)) },

        color(PANEL, "topColor", true, { it.panel.topColor }) { t, v -> t.copy(panel = t.panel.copy(topColor = v)) },
        color(PANEL, "bottomColor", true, { it.panel.bottomColor }) { t, v -> t.copy(panel = t.panel.copy(bottomColor = v)) },
        color(PANEL, "edgeColor", true, { it.panel.edgeColor }) { t, v -> t.copy(panel = t.panel.copy(edgeColor = v)) },
        float(PANEL, "bevelAlpha", 0f, 0.5f, true, { it.panel.bevelAlpha }) { t, v -> t.copy(panel = t.panel.copy(bevelAlpha = v)) },
        color(PANEL, "plateColor", true, { it.panel.plateColor }) { t, v -> t.copy(panel = t.panel.copy(plateColor = v)) },
        float(PANEL, "plateBevelAlpha", 0f, 0.5f, true, { it.panel.plateBevelAlpha }) { t, v -> t.copy(panel = t.panel.copy(plateBevelAlpha = v)) },
        float(PANEL, "chamferOuter", 0f, 40f, true, { it.panel.chamferOuter }) { t, v -> t.copy(panel = t.panel.copy(chamferOuter = v)) },
        float(PANEL, "chamferInner", 0f, 46f, true, { it.panel.chamferInner }) { t, v -> t.copy(panel = t.panel.copy(chamferInner = v)) },

        color(BACKGROUND, "baseColor", true, { it.background.baseColor }) { t, v -> t.copy(background = t.background.copy(baseColor = v)) },
        color(BACKGROUND, "centerColor", true, { it.background.centerColor }) { t, v -> t.copy(background = t.background.copy(centerColor = v)) },
        float(BACKGROUND, "vignette", 0f, 1f, true, { it.background.vignette }) { t, v -> t.copy(background = t.background.copy(vignette = v)) },
        float(BACKGROUND, "textureAlpha", 0f, 0.3f, true, { it.background.textureAlpha }) { t, v -> t.copy(background = t.background.copy(textureAlpha = v)) },

        float(ARC, "bandWidth", 6f, 40f, true, { it.arc.bandWidth }) { t, v -> t.copy(arc = t.arc.copy(bandWidth = v)) },
        color(ARC, "litStartColor", false, { it.arc.litStartColor }) { t, v -> t.copy(arc = t.arc.copy(litStartColor = v)) },
        color(ARC, "litEndColor", false, { it.arc.litEndColor }) { t, v -> t.copy(arc = t.arc.copy(litEndColor = v)) },
        color(ARC, "dimStartColor", true, { it.arc.dimStartColor }) { t, v -> t.copy(arc = t.arc.copy(dimStartColor = v)) },
        color(ARC, "dimEndColor", true, { it.arc.dimEndColor }) { t, v -> t.copy(arc = t.arc.copy(dimEndColor = v)) },
        float(ARC, "specularAlpha", 0f, 1f, false, { it.arc.specularAlpha }) { t, v -> t.copy(arc = t.arc.copy(specularAlpha = v)) },
        float(ARC, "needleWidthPx", 1f, 12f, false, { it.arc.needleWidthPx }) { t, v -> t.copy(arc = t.arc.copy(needleWidthPx = v)) },
        color(ARC, "redInnerColor", false, { it.arc.redInnerColor }) { t, v -> t.copy(arc = t.arc.copy(redInnerColor = v)) },
        color(ARC, "redOuterColor", false, { it.arc.redOuterColor }) { t, v -> t.copy(arc = t.arc.copy(redOuterColor = v)) },
        color(ARC, "redIdleInnerColor", true, { it.arc.redIdleInnerColor }) { t, v -> t.copy(arc = t.arc.copy(redIdleInnerColor = v)) },
        color(ARC, "redIdleOuterColor", true, { it.arc.redIdleOuterColor }) { t, v -> t.copy(arc = t.arc.copy(redIdleOuterColor = v)) },

        float(GEAR, "heightShare", 0.2f, 0.8f, false, { it.gear.heightShare }) { t, v -> t.copy(gear = t.gear.copy(heightShare = v)) },
        float(GEAR, "haloRadius", 0f, 30f, false, { it.gear.haloRadius }) { t, v -> t.copy(gear = t.gear.copy(haloRadius = v)) },
        float(GEAR, "haloIntensity", 0f, 1f, false, { it.gear.haloIntensity }) { t, v -> t.copy(gear = t.gear.copy(haloIntensity = v)) },
        color(GEAR, "haloColor", false, { it.gear.haloColor }) { t, v -> t.copy(gear = t.gear.copy(haloColor = v)) },

        float(TYPOGRAPHY, "valueCapShare", 0.2f, 0.6f, true, { it.typography.valueCapShare }) { t, v -> t.copy(typography = t.typography.copy(valueCapShare = v)) },
        float(TYPOGRAPHY, "labelScale", 0.2f, 1f, true, { it.typography.labelScale }) { t, v -> t.copy(typography = t.typography.copy(labelScale = v)) },
        float(TYPOGRAPHY, "unitScale", 0.2f, 1f, true, { it.typography.unitScale }) { t, v -> t.copy(typography = t.typography.copy(unitScale = v)) },
        color(TYPOGRAPHY, "labelColor", true, { it.typography.labelColor }) { t, v -> t.copy(typography = t.typography.copy(labelColor = v)) },
        float(TYPOGRAPHY, "speedSize", 20f, 90f, false, { it.typography.speedSize }) { t, v -> t.copy(typography = t.typography.copy(speedSize = v)) },
        float(TYPOGRAPHY, "topSize", 10f, 40f, false, { it.typography.topSize }) { t, v -> t.copy(typography = t.typography.copy(topSize = v)) },
        float(TYPOGRAPHY, "scaleNumberSize", 12f, 40f, true, { it.typography.scaleNumberSize }) { t, v -> t.copy(typography = t.typography.copy(scaleNumberSize = v)) },

        float(LAYOUT, "columnMin", 120f, 340f, true, { it.layout.columnMin }) { t, v -> t.copy(layout = t.layout.copy(columnMin = v)) },
        float(LAYOUT, "columnMax", 160f, 400f, true, { it.layout.columnMax }) { t, v -> t.copy(layout = t.layout.copy(columnMax = v)) },
        float(LAYOUT, "gaugeHeightShare", 0.6f, 1f, true, { it.layout.gaugeHeightShare }) { t, v -> t.copy(layout = t.layout.copy(gaugeHeightShare = v)) },
        float(LAYOUT, "iconScale", 0.5f, 2f, true, { it.layout.iconScale }) { t, v -> t.copy(layout = t.layout.copy(iconScale = v)) },

        color(LIGHT, "bezelLight", true, { it.light.bezelLight }) { t, v -> t.copy(light = t.light.copy(bezelLight = v)) },
        color(LIGHT, "bezelDark", true, { it.light.bezelDark }) { t, v -> t.copy(light = t.light.copy(bezelDark = v)) },
        float(LIGHT, "bezelSpecular", 0f, 1f, true, { it.light.bezelSpecular }) { t, v -> t.copy(light = t.light.copy(bezelSpecular = v)) },
        float(LIGHT, "glintAlpha", 0f, 1f, true, { it.light.glintAlpha }) { t, v -> t.copy(light = t.light.copy(glintAlpha = v)) },
        float(LIGHT, "glintLength", 0f, 60f, true, { it.light.glintLength }) { t, v -> t.copy(light = t.light.copy(glintLength = v)) },
        float(LIGHT, "edgeLift", 0f, 1f, true, { it.light.edgeLift }) { t, v -> t.copy(light = t.light.copy(edgeLift = v)) },
        float(LIGHT, "downShade", 0f, 1f, true, { it.light.downShade }) { t, v -> t.copy(light = t.light.copy(downShade = v)) },
        float(LIGHT, "secondaryRed", 0f, 1f, true, { it.light.secondaryRed }) { t, v -> t.copy(light = t.light.copy(secondaryRed = v)) },
        float(LIGHT, "secondaryWidth", 0f, 1f, true, { it.light.secondaryWidth }) { t, v -> t.copy(light = t.light.copy(secondaryWidth = v)) },
        color(LIGHT, "frameColor", true, { it.light.frameColor }) { t, v -> t.copy(light = t.light.copy(frameColor = v)) },
        float(LIGHT, "frameGapPx", 0f, 14f, true, { it.light.frameGapPx }) { t, v -> t.copy(light = t.light.copy(frameGapPx = v)) },
        float(LIGHT, "housingMargin", 0f, 30f, true, { it.light.housingMargin }) { t, v -> t.copy(light = t.light.copy(housingMargin = v)) },
        float(LIGHT, "housingShadow", 0f, 1f, true, { it.light.housingShadow }) { t, v -> t.copy(light = t.light.copy(housingShadow = v)) },

        float(DETAIL, "minLinePx", 1f, 4f, true, { it.detail.minLinePx }) { t, v -> t.copy(detail = t.detail.copy(minLinePx = v)) },
        color(DETAIL, "minorTickColor", true, { it.detail.minorTickColor }) { t, v -> t.copy(detail = t.detail.copy(minorTickColor = v)) },
        float(DETAIL, "minorTickLength", 2f, 14f, true, { it.detail.minorTickLength }) { t, v -> t.copy(detail = t.detail.copy(minorTickLength = v)) },
        float(DETAIL, "frameLineOffset", 0f, 12f, true, { it.detail.frameLineOffset }) { t, v -> t.copy(detail = t.detail.copy(frameLineOffset = v)) },
        float(DETAIL, "frameLineAlpha", 0f, 1f, true, { it.detail.frameLineAlpha }) { t, v -> t.copy(detail = t.detail.copy(frameLineAlpha = v)) },
        float(DETAIL, "notchGap", 0f, 24f, true, { it.detail.notchGap }) { t, v -> t.copy(detail = t.detail.copy(notchGap = v)) },
        float(DETAIL, "notchSize", 0f, 14f, true, { it.detail.notchSize }) { t, v -> t.copy(detail = t.detail.copy(notchSize = v)) },
        float(DETAIL, "labelTracking", 0f, 0.3f, true, { it.detail.labelTracking }) { t, v -> t.copy(detail = t.detail.copy(labelTracking = v)) },
        float(DETAIL, "grainAlpha", 0f, 0.1f, true, { it.detail.grainAlpha }) { t, v -> t.copy(detail = t.detail.copy(grainAlpha = v)) },
        float(DETAIL, "grainSizePx", 1f, 4f, true, { it.detail.grainSizePx }) { t, v -> t.copy(detail = t.detail.copy(grainSizePx = v)) },

        int(PLATE, "usePlate", 0, 1, true, { it.plate.usePlate }) { t, v -> t.copy(plate = t.plate.copy(usePlate = v)) },
        int(PLATE, "arcVariant", 0, 1, true, { it.plate.arcVariant }) { t, v -> t.copy(plate = t.plate.copy(arcVariant = v)) },
        float(PLATE, "gaugeCx", 900f, 1500f, true, { it.plate.gaugeCx }) { t, v -> t.copy(plate = t.plate.copy(gaugeCx = v)) },
        float(PLATE, "gaugeCy", 300f, 700f, true, { it.plate.gaugeCy }) { t, v -> t.copy(plate = t.plate.copy(gaugeCy = v)) },
        float(PLATE, "grooveInner", 200f, 500f, true, { it.plate.grooveInner }) { t, v -> t.copy(plate = t.plate.copy(grooveInner = v)) },
        float(PLATE, "grooveOuter", 200f, 500f, true, { it.plate.grooveOuter }) { t, v -> t.copy(plate = t.plate.copy(grooveOuter = v)) },
        float(PLATE, "grooveArcWidth", 10f, 120f, true, { it.plate.grooveArcWidth }) { t, v -> t.copy(plate = t.plate.copy(grooveArcWidth = v)) },
        float(PLATE, "bandInner", 250f, 520f, true, { it.plate.bandInner }) { t, v -> t.copy(plate = t.plate.copy(bandInner = v)) },
        float(PLATE, "bandOuter", 250f, 520f, true, { it.plate.bandOuter }) { t, v -> t.copy(plate = t.plate.copy(bandOuter = v)) },
        float(PLATE, "squashPx", 0f, 120f, true, { it.plate.squashPx }) { t, v -> t.copy(plate = t.plate.copy(squashPx = v)) },
        float(PLATE, "grooveInnerLift", -0.5f, 0.8f, true, { it.plate.grooveInnerLift }) { t, v -> t.copy(plate = t.plate.copy(grooveInnerLift = v)) },
        float(PLATE, "grooveOuterLift", -0.5f, 0.8f, true, { it.plate.grooveOuterLift }) { t, v -> t.copy(plate = t.plate.copy(grooveOuterLift = v)) },
        float(PLATE, "bandInnerLift", -0.5f, 0.8f, true, { it.plate.bandInnerLift }) { t, v -> t.copy(plate = t.plate.copy(bandInnerLift = v)) },
        float(PLATE, "bandOuterLift", -0.5f, 0.8f, true, { it.plate.bandOuterLift }) { t, v -> t.copy(plate = t.plate.copy(bandOuterLift = v)) },
        float(PLATE, "scaleRadius", 150f, 500f, true, { it.plate.scaleRadius }) { t, v -> t.copy(plate = t.plate.copy(scaleRadius = v)) },
        float(PLATE, "scaleRadiusB", 150f, 500f, true, { it.plate.scaleRadiusB }) { t, v -> t.copy(plate = t.plate.copy(scaleRadiusB = v)) },
        float(PLATE, "startDeg", 90f, 180f, true, { it.plate.startDeg }) { t, v -> t.copy(plate = t.plate.copy(startDeg = v)) },
        float(PLATE, "sweepDeg", 180f, 330f, true, { it.plate.sweepDeg }) { t, v -> t.copy(plate = t.plate.copy(sweepDeg = v)) },
        float(PLATE, "additiveGain", 0f, 1.5f, true, { it.plate.additiveGain }) { t, v -> t.copy(plate = t.plate.copy(additiveGain = v)) },
        float(PLATE, "zonePad", 0f, 80f, true, { it.plate.zonePad }) { t, v -> t.copy(plate = t.plate.copy(zonePad = v)) },
        float(PLATE, "cellTextPad", 0f, 160f, true, { it.plate.cellTextPad }) { t, v -> t.copy(plate = t.plate.copy(cellTextPad = v)) },
        float(PLATE, "cellTextScale", 0.5f, 1.2f, true, { it.plate.cellTextScale }) { t, v -> t.copy(plate = t.plate.copy(cellTextScale = v)) },
        float(PLATE, "scaleNumberScale", 0.5f, 1.5f, true, { it.plate.scaleNumberScale }) { t, v -> t.copy(plate = t.plate.copy(scaleNumberScale = v)) },
        int(PLATE, "rpmGradient", 0, 2, false, { it.plate.rpmGradient }) { t, v -> t.copy(plate = t.plate.copy(rpmGradient = v)) },
        color(PLATE, "rpmWhiteColor", false, { it.plate.rpmWhiteColor }) { t, v -> t.copy(plate = t.plate.copy(rpmWhiteColor = v)) },
        color(PLATE, "rpmWarmColor", false, { it.plate.rpmWarmColor }) { t, v -> t.copy(plate = t.plate.copy(rpmWarmColor = v)) },
        color(PLATE, "rpmOrangeColor", false, { it.plate.rpmOrangeColor }) { t, v -> t.copy(plate = t.plate.copy(rpmOrangeColor = v)) },
        color(PLATE, "rpmRedColor", false, { it.plate.rpmRedColor }) { t, v -> t.copy(plate = t.plate.copy(rpmRedColor = v)) },
        float(PLATE, "rpmWarmAt", 0f, 7000f, false, { it.plate.rpmWarmAt }) { t, v -> t.copy(plate = t.plate.copy(rpmWarmAt = v)) },
        float(PLATE, "rpmOrangeAt", 0f, 7000f, false, { it.plate.rpmOrangeAt }) { t, v -> t.copy(plate = t.plate.copy(rpmOrangeAt = v)) },
        float(PLATE, "rpmGainB", 0f, 1.5f, false, { it.plate.rpmGainB }) { t, v -> t.copy(plate = t.plate.copy(rpmGainB = v)) },
        float(PLATE, "scaleEndInsetDeg", 0f, 20f, true, { it.plate.scaleEndInsetDeg }) { t, v -> t.copy(plate = t.plate.copy(scaleEndInsetDeg = v)) },
        float(PLATE, "barInnerPad", 0f, 160f, true, { it.plate.barInnerPad }) { t, v -> t.copy(plate = t.plate.copy(barInnerPad = v)) },
        float(PLATE, "barOuterPad", 0f, 160f, true, { it.plate.barOuterPad }) { t, v -> t.copy(plate = t.plate.copy(barOuterPad = v)) },
        float(PLATE, "barLift", -40f, 60f, true, { it.plate.barLift }) { t, v -> t.copy(plate = t.plate.copy(barLift = v)) },
        float(PLATE, "gearScale", 0.5f, 1.6f, false, { it.plate.gearScale }) { t, v -> t.copy(plate = t.plate.copy(gearScale = v)) },
        float(ZONES, "cell1L", 0f, 1f, true, { it.zones.cell1L }) { t, v -> t.copy(zones = t.zones.copy(cell1L = v)) },
        float(ZONES, "cell1T", 0f, 1f, true, { it.zones.cell1T }) { t, v -> t.copy(zones = t.zones.copy(cell1T = v)) },
        float(ZONES, "cell1R", 0f, 1f, true, { it.zones.cell1R }) { t, v -> t.copy(zones = t.zones.copy(cell1R = v)) },
        float(ZONES, "cell1B", 0f, 1f, true, { it.zones.cell1B }) { t, v -> t.copy(zones = t.zones.copy(cell1B = v)) },
        float(ZONES, "cell2L", 0f, 1f, true, { it.zones.cell2L }) { t, v -> t.copy(zones = t.zones.copy(cell2L = v)) },
        float(ZONES, "cell2T", 0f, 1f, true, { it.zones.cell2T }) { t, v -> t.copy(zones = t.zones.copy(cell2T = v)) },
        float(ZONES, "cell2R", 0f, 1f, true, { it.zones.cell2R }) { t, v -> t.copy(zones = t.zones.copy(cell2R = v)) },
        float(ZONES, "cell2B", 0f, 1f, true, { it.zones.cell2B }) { t, v -> t.copy(zones = t.zones.copy(cell2B = v)) },
        float(ZONES, "cell3L", 0f, 1f, true, { it.zones.cell3L }) { t, v -> t.copy(zones = t.zones.copy(cell3L = v)) },
        float(ZONES, "cell3T", 0f, 1f, true, { it.zones.cell3T }) { t, v -> t.copy(zones = t.zones.copy(cell3T = v)) },
        float(ZONES, "cell3R", 0f, 1f, true, { it.zones.cell3R }) { t, v -> t.copy(zones = t.zones.copy(cell3R = v)) },
        float(ZONES, "cell3B", 0f, 1f, true, { it.zones.cell3B }) { t, v -> t.copy(zones = t.zones.copy(cell3B = v)) },
        float(ZONES, "cell4L", 0f, 1f, true, { it.zones.cell4L }) { t, v -> t.copy(zones = t.zones.copy(cell4L = v)) },
        float(ZONES, "cell4T", 0f, 1f, true, { it.zones.cell4T }) { t, v -> t.copy(zones = t.zones.copy(cell4T = v)) },
        float(ZONES, "cell4R", 0f, 1f, true, { it.zones.cell4R }) { t, v -> t.copy(zones = t.zones.copy(cell4R = v)) },
        float(ZONES, "cell4B", 0f, 1f, true, { it.zones.cell4B }) { t, v -> t.copy(zones = t.zones.copy(cell4B = v)) },
        float(ZONES, "cell5L", 0f, 1f, true, { it.zones.cell5L }) { t, v -> t.copy(zones = t.zones.copy(cell5L = v)) },
        float(ZONES, "cell5T", 0f, 1f, true, { it.zones.cell5T }) { t, v -> t.copy(zones = t.zones.copy(cell5T = v)) },
        float(ZONES, "cell5R", 0f, 1f, true, { it.zones.cell5R }) { t, v -> t.copy(zones = t.zones.copy(cell5R = v)) },
        float(ZONES, "cell5B", 0f, 1f, true, { it.zones.cell5B }) { t, v -> t.copy(zones = t.zones.copy(cell5B = v)) },
        float(ZONES, "cell6L", 0f, 1f, true, { it.zones.cell6L }) { t, v -> t.copy(zones = t.zones.copy(cell6L = v)) },
        float(ZONES, "cell6T", 0f, 1f, true, { it.zones.cell6T }) { t, v -> t.copy(zones = t.zones.copy(cell6T = v)) },
        float(ZONES, "cell6R", 0f, 1f, true, { it.zones.cell6R }) { t, v -> t.copy(zones = t.zones.copy(cell6R = v)) },
        float(ZONES, "cell6B", 0f, 1f, true, { it.zones.cell6B }) { t, v -> t.copy(zones = t.zones.copy(cell6B = v)) },
        float(ZONES, "clockL", 0f, 1f, true, { it.zones.clockL }) { t, v -> t.copy(zones = t.zones.copy(clockL = v)) },
        float(ZONES, "clockT", 0f, 1f, true, { it.zones.clockT }) { t, v -> t.copy(zones = t.zones.copy(clockT = v)) },
        float(ZONES, "clockR", 0f, 1f, true, { it.zones.clockR }) { t, v -> t.copy(zones = t.zones.copy(clockR = v)) },
        float(ZONES, "clockB", 0f, 1f, true, { it.zones.clockB }) { t, v -> t.copy(zones = t.zones.copy(clockB = v)) },
        float(ZONES, "tempL", 0f, 1f, true, { it.zones.tempL }) { t, v -> t.copy(zones = t.zones.copy(tempL = v)) },
        float(ZONES, "tempT", 0f, 1f, true, { it.zones.tempT }) { t, v -> t.copy(zones = t.zones.copy(tempT = v)) },
        float(ZONES, "tempR", 0f, 1f, true, { it.zones.tempR }) { t, v -> t.copy(zones = t.zones.copy(tempR = v)) },
        float(ZONES, "tempB", 0f, 1f, true, { it.zones.tempB }) { t, v -> t.copy(zones = t.zones.copy(tempB = v)) },
        float(ZONES, "bottom1L", 0f, 1f, true, { it.zones.bottom1L }) { t, v -> t.copy(zones = t.zones.copy(bottom1L = v)) },
        float(ZONES, "bottom1T", 0f, 1f, true, { it.zones.bottom1T }) { t, v -> t.copy(zones = t.zones.copy(bottom1T = v)) },
        float(ZONES, "bottom1R", 0f, 1f, true, { it.zones.bottom1R }) { t, v -> t.copy(zones = t.zones.copy(bottom1R = v)) },
        float(ZONES, "bottom1B", 0f, 1f, true, { it.zones.bottom1B }) { t, v -> t.copy(zones = t.zones.copy(bottom1B = v)) },
        float(ZONES, "bottom2L", 0f, 1f, true, { it.zones.bottom2L }) { t, v -> t.copy(zones = t.zones.copy(bottom2L = v)) },
        float(ZONES, "bottom2T", 0f, 1f, true, { it.zones.bottom2T }) { t, v -> t.copy(zones = t.zones.copy(bottom2T = v)) },
        float(ZONES, "bottom2R", 0f, 1f, true, { it.zones.bottom2R }) { t, v -> t.copy(zones = t.zones.copy(bottom2R = v)) },
        float(ZONES, "bottom2B", 0f, 1f, true, { it.zones.bottom2B }) { t, v -> t.copy(zones = t.zones.copy(bottom2B = v)) },
        float(ZONES, "bottom3L", 0f, 1f, true, { it.zones.bottom3L }) { t, v -> t.copy(zones = t.zones.copy(bottom3L = v)) },
        float(ZONES, "bottom3T", 0f, 1f, true, { it.zones.bottom3T }) { t, v -> t.copy(zones = t.zones.copy(bottom3T = v)) },
        float(ZONES, "bottom3R", 0f, 1f, true, { it.zones.bottom3R }) { t, v -> t.copy(zones = t.zones.copy(bottom3R = v)) },
        float(ZONES, "bottom3B", 0f, 1f, true, { it.zones.bottom3B }) { t, v -> t.copy(zones = t.zones.copy(bottom3B = v)) },
        float(ZONES, "bottom4L", 0f, 1f, true, { it.zones.bottom4L }) { t, v -> t.copy(zones = t.zones.copy(bottom4L = v)) },
        float(ZONES, "bottom4T", 0f, 1f, true, { it.zones.bottom4T }) { t, v -> t.copy(zones = t.zones.copy(bottom4T = v)) },
        float(ZONES, "bottom4R", 0f, 1f, true, { it.zones.bottom4R }) { t, v -> t.copy(zones = t.zones.copy(bottom4R = v)) },
        float(ZONES, "bottom4B", 0f, 1f, true, { it.zones.bottom4B }) { t, v -> t.copy(zones = t.zones.copy(bottom4B = v)) },
        float(ZONES, "speedL", 0f, 1f, true, { it.zones.speedL }) { t, v -> t.copy(zones = t.zones.copy(speedL = v)) },
        float(ZONES, "speedT", 0f, 1f, true, { it.zones.speedT }) { t, v -> t.copy(zones = t.zones.copy(speedT = v)) },
        float(ZONES, "speedR", 0f, 1f, true, { it.zones.speedR }) { t, v -> t.copy(zones = t.zones.copy(speedR = v)) },
        float(ZONES, "speedB", 0f, 1f, true, { it.zones.speedB }) { t, v -> t.copy(zones = t.zones.copy(speedB = v)) },
        float(ZONES, "gearL", 0f, 1f, true, { it.zones.gearL }) { t, v -> t.copy(zones = t.zones.copy(gearL = v)) },
        float(ZONES, "gearT", 0f, 1f, true, { it.zones.gearT }) { t, v -> t.copy(zones = t.zones.copy(gearT = v)) },
        float(ZONES, "gearR", 0f, 1f, true, { it.zones.gearR }) { t, v -> t.copy(zones = t.zones.copy(gearR = v)) },
        float(ZONES, "gearB", 0f, 1f, true, { it.zones.gearB }) { t, v -> t.copy(zones = t.zones.copy(gearB = v)) },
        float(ZONES, "logoL", 0f, 1f, true, { it.zones.logoL }) { t, v -> t.copy(zones = t.zones.copy(logoL = v)) },
        float(ZONES, "logoT", 0f, 1f, true, { it.zones.logoT }) { t, v -> t.copy(zones = t.zones.copy(logoT = v)) },
        float(ZONES, "logoR", 0f, 1f, true, { it.zones.logoR }) { t, v -> t.copy(zones = t.zones.copy(logoR = v)) },
        float(ZONES, "logoB", 0f, 1f, true, { it.zones.logoB }) { t, v -> t.copy(zones = t.zones.copy(logoB = v)) },
    )

    fun fieldsOf(group: ThemeGroup) = all.filter { it.group === group }

    /** Valores de los campos que afectan a la capa estática: si cambian, hay que regenerarla. */
    fun staticKey(t: DashTheme): DoubleArray {
        val statics = all.filter { it.static }
        return DoubleArray(statics.size) { statics[it].get(t) }
    }

    // ------------------------------------------------------------------
    // JSON plano para los presets: {"bloom.threshold":0.6,...}
    // ------------------------------------------------------------------

    fun toJson(t: DashTheme): String = buildString {
        append('{')
        all.forEachIndexed { i, f ->
            if (i > 0) append(',')
            append('"').append(f.key).append("\":").append(jsonValue(f, f.get(t)))
        }
        append('}')
    }

    /** Lee un preset. Lo que falte o no se entienda se queda con el valor de [base]. */
    fun fromJson(json: String, base: DashTheme = DashTheme()): DashTheme {
        val values = HashMap<String, Double>()
        for (m in JSON_ENTRY.findAll(json)) {
            m.groupValues[2].toDoubleOrNull()?.let { values[m.groupValues[1]] = it }
        }
        var t = base
        for (f in all) {
            val v = values[f.key] ?: continue
            t = f.set(t, v.coerceIn(f.min.toDouble(), f.max.toDouble()).takeIf { f.kind != FieldKind.COLOR } ?: v)
        }
        return t
    }

    private val JSON_ENTRY = Regex("\"([A-Za-z.]+)\"\\s*:\\s*(-?[0-9][0-9.eE+-]*)")

    private fun jsonValue(f: ThemeField, v: Double): String = when (f.kind) {
        FieldKind.FLOAT -> v.toFloat().toString()
        FieldKind.INT -> v.toInt().toString()
        FieldKind.COLOR -> (v.toLong() and 0xFFFFFFFFL).toString()
    }

    // ------------------------------------------------------------------
    // Código Kotlin: el mismo formato que DashTheme.kt, con los valores
    // actuales como valores por defecto.
    // ------------------------------------------------------------------

    fun kotlinSource(t: DashTheme): String = buildString {
        appendLine("package com.example.ibizacustommap")
        appendLine()
        appendLine("// Parámetros visuales del salpicadero. Este fichero lo genera ThemeFields.kotlinSource")
        appendLine("// (botón Exportar de la pantalla de ajuste del diseño, solo en debug): para fijar")
        appendLine("// un diseño afinado, sustituye este fichero entero por el código exportado.")
        appendLine()
        appendLine("data class DashTheme(")
        for (g in groups) appendLine("    val ${g.property}: ${g.className} = ${g.className}(),")
        appendLine(")")
        for (g in groups) {
            appendLine()
            appendLine("data class ${g.className}(")
            for (f in fieldsOf(g)) appendLine("    val ${f.name}: ${kotlinType(f)} = ${kotlinLiteral(f, f.get(t))},")
            appendLine(")")
        }
    }

    private fun kotlinType(f: ThemeField) = when (f.kind) {
        FieldKind.FLOAT -> "Float"
        FieldKind.INT, FieldKind.COLOR -> "Int"
    }

    private fun kotlinLiteral(f: ThemeField, v: Double): String = when (f.kind) {
        FieldKind.FLOAT -> "${v.toFloat()}f"
        FieldKind.INT -> v.toInt().toString()
        FieldKind.COLOR -> String.format(Locale.ROOT, "0x%08X.toInt()", v.toLong() and 0xFFFFFFFFL)
    }

    // ------------------------------------------------------------------

    private fun float(
        g: ThemeGroup, name: String, min: Float, max: Float, static: Boolean,
        get: (DashTheme) -> Float, set: (DashTheme, Float) -> DashTheme,
    ) = ThemeField(g, name, FieldKind.FLOAT, min, max, static, { get(it).toDouble() }, { t, v -> set(t, v.toFloat()) })

    private fun int(
        g: ThemeGroup, name: String, min: Int, max: Int, static: Boolean,
        get: (DashTheme) -> Int, set: (DashTheme, Int) -> DashTheme,
    ) = ThemeField(g, name, FieldKind.INT, min.toFloat(), max.toFloat(), static, { get(it).toDouble() }, { t, v -> set(t, Math.round(v).toInt()) })

    private fun color(
        g: ThemeGroup, name: String, static: Boolean,
        get: (DashTheme) -> Int, set: (DashTheme, Int) -> DashTheme,
    ) = ThemeField(
        g, name, FieldKind.COLOR, 0f, 0f, static,
        { (get(it).toLong() and 0xFFFFFFFFL).toDouble() }, { t, v -> set(t, v.toLong().toInt()) },
    )
}
