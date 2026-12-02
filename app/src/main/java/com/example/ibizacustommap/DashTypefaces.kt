package com.example.ibizacustommap

import android.content.res.Resources
import android.graphics.Typeface
import java.io.File

/** Tipografía del salpicadero: una para los números y otra para las etiquetas. */
class DashTypefaces(val number: Typeface, val label: Typeface) {
    companion object {
        /**
         * Chakra Petch cursiva (Google Fonts, licencia OFL: assets/licenses/ChakraPetch-OFL.txt):
         * Bold Italic para los números y Medium Italic para las etiquetas.
         * Si no se pudiera cargar, la del sistema.
         */
        fun load(res: Resources): DashTypefaces = try {
            DashTypefaces(res.getFont(R.font.chakra_petch_bold_italic), res.getFont(R.font.chakra_petch_medium_italic))
        } catch (_: Exception) {
            system()
        }

        /** Roboto Black cursiva para los números y Roboto cursiva para las etiquetas (vienen con Android). */
        fun system() = DashTypefaces(
            Typeface.create("sans-serif-black", Typeface.ITALIC),
            Typeface.create("sans-serif", Typeface.ITALIC),
        )

        /**
         * Carga una fuente desde ficheros (solo para comparar candidatas en
         * debug). [numberAxes]/[labelAxes] son ajustes de fuente variable,
         * p. ej. "'wght' 700"; vacíos para fuentes estáticas.
         */
        fun fromFiles(number: File, numberAxes: String, label: File, labelAxes: String) = DashTypefaces(
            load(number, numberAxes),
            load(label, labelAxes),
        )

        private fun load(file: File, axes: String): Typeface {
            val builder = Typeface.Builder(file)
            if (axes.isNotEmpty()) builder.setFontVariationSettings(axes)
            return builder.build() ?: Typeface.DEFAULT
        }
    }
}
