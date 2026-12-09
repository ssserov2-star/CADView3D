package com.cadview3d.app

data class FormatInfo(val extensions: String, val description: String, val suffixes: List<String>)

object FormatRegistry {
    val formats = listOf(
        FormatInfo("STEP / STP", "CAD-тела и сборки", listOf("step", "stp")),
        FormatInfo("IGES / IGS", "CAD-поверхности", listOf("iges", "igs")),
        FormatInfo("STL", "Треугольная сетка", listOf("stl")),
        FormatInfo("3MF", "Модель для 3D-печати", listOf("3mf")),
        FormatInfo("SCAD", "Исходник OpenSCAD", listOf("scad")),
        FormatInfo("OBJ", "Геометрия и материалы", listOf("obj")),
        FormatInfo("DXF", "2D-чертёж", listOf("dxf")),
        FormatInfo("GLB / GLTF", "3D-сцена", listOf("glb", "gltf")),
        FormatInfo("PLY", "Полигональная сетка", listOf("ply"))
    )

    fun labelFor(fileName: String): String {
        val suffix = fileName.substringAfterLast('.', "").lowercase()
        return formats.firstOrNull { suffix in it.suffixes }?.extensions
            ?: if (suffix.isBlank()) "Неизвестный формат" else suffix.uppercase()
    }
}
