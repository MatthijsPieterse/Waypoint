package com.example.waypoint.core.geometry

data class GeoJsonFeature(val geometry: GeoJsonGeometry, val properties: Map<String, String?>)

object GeoJsonFeatureCollectionWriter {
    fun write(features: List<GeoJsonFeature>): String = buildString(features.size * 96) {
        append("{\"type\":\"FeatureCollection\",\"features\":[")
        features.forEachIndexed { index, feature ->
            if (index > 0) append(',')
            append("{\"type\":\"Feature\",\"properties\":{")
            feature.properties.entries.forEachIndexed { propertyIndex, (key, value) ->
                if (propertyIndex > 0) append(',')
                appendQuoted(key).append(':')
                if (value == null) append("null") else appendQuoted(value)
            }
            append("},\"geometry\":").append(GeoJsonWriter.geometry(feature.geometry)).append('}')
        }
        append("]}")
    }
    private fun StringBuilder.appendQuoted(value: String): StringBuilder = append('"').append(value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")).append('"')
}
