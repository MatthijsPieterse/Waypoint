package com.example.waypoint.core.database.world

import java.io.File
import java.security.MessageDigest

/** Explicit runtime contracts.  v4 is intentionally not a six-layer v3 extension. */
sealed interface WorldMapManifest {
    val formatVersion: Int
    val pmtiles: ArtifactIdentity
    val runtimeSqlite: ArtifactIdentity
    val validationStatus: String
    val minimumZoom: Int
    val maximumZoom: Int
    val layers: Set<String>
    val layerRanges: Map<String, IntRange>

    data class V3(
        override val pmtiles: ArtifactIdentity, override val runtimeSqlite: ArtifactIdentity,
        override val validationStatus: String, override val minimumZoom: Int, override val maximumZoom: Int,
        override val layers: Set<String>, override val layerRanges: Map<String, IntRange>,
    ) : WorldMapManifest { override val formatVersion = 3 }

    data class V4(
        override val pmtiles: ArtifactIdentity, override val runtimeSqlite: ArtifactIdentity,
        override val validationStatus: String, override val minimumZoom: Int, override val maximumZoom: Int,
        override val layers: Set<String>, override val layerRanges: Map<String, IntRange>,
        val schemaName: String, val bounds: List<Double>, val layerContract: ArtifactIdentity?, val attribution: Map<String, String>, val consumerCompatibilityVersion: Int?, val semanticArtifactVersion: String?, val semanticSchemaVersion: Int?, val semanticApplicationId: Int?, val pmtilesVersion: Int?,
    ) : WorldMapManifest { override val formatVersion = 4 }

    data class ArtifactIdentity(val filename: String, val bytes: Long, val sha256: String)

    companion object {
        private fun value(text: String, key: String): String? = Regex("\\\"$key\\\"\\s*:\\s*\\\"([^\\\"]*)\\\"").find(text)?.groupValues?.get(1)
        private fun number(text: String, key: String): Long? = Regex("\\\"$key\\\"\\s*:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull()
        private fun objectBody(text: String, key: String): String? {
            val start = Regex("\\\"$key\\\"\\s*:\\s*\\{").find(text)?.range?.last?.plus(1) ?: return null
            var depth = 1; var quoted = false; var escaped = false
            for (i in start until text.length) {
                val c = text[i]
                if (quoted) { if (!escaped && c == '\\') escaped = true else { if (!escaped && c == '\"') quoted = false; escaped = false }; continue }
                when (c) { '\"' -> quoted = true; '{' -> depth++; '}' -> if (--depth == 0) return text.substring(start, i) }
            }
            return null
        }
        private fun stringArray(text: String, key: String): Set<String> = Regex("\\\"$key\\\"\\s*:\\s*\\[([^]]*)]", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1)
            ?.let { Regex("\\\"([^\\\"]+)\\\"").findAll(it).map { m -> m.groupValues[1] }.toSet() } ?: emptySet()
        private fun ranges(text: String): Map<String, IntRange> = Regex("\\\"([^\\\"]+)\\\"\\s*:\\s*\\{[^{}]*?\\\"(?:minimum_zoom|minzoom)\\\"\\s*:\\s*(\\d+)[^{}]*?\\\"(?:maximum_zoom|maxzoom)\\\"\\s*:\\s*(\\d+)", RegexOption.DOT_MATCHES_ALL)
            .findAll(text).associate { it.groupValues[1] to (it.groupValues[2].toInt()..it.groupValues[3].toInt()) }

        fun parse(text: String): WorldMapManifest {
            val version = number(text, "format_version")?.toInt() ?: throw WorldDatabaseException("Map manifest is missing format_version.")
            return when (version) {
                3 -> parseV3(text)
                4 -> parseV4(text)
                else -> throw WorldDatabaseException("Unsupported map manifest version $version.")
            }
        }
        private fun parseV3(text: String): V3 {
            fun req(k: String) = value(text, k) ?: throw WorldDatabaseException("Map manifest is missing '$k'.")
            fun num(k: String) = number(text, k) ?: throw WorldDatabaseException("Map manifest is missing '$k'.")
            val sqlite = objectBody(text, "source_sqlite") ?: ""
            val sqliteName = value(text, "source_sqlite_filename") ?: value(sqlite, "path")?.replace('\\', '/')?.substringAfterLast('/') ?: throw WorldDatabaseException("Map manifest is missing source SQLite identity.")
            val sqliteBytes = number(text, "source_sqlite_bytes") ?: number(sqlite, "bytes") ?: throw WorldDatabaseException("Map manifest is missing source SQLite size.")
            val sqliteHash = value(text, "source_sqlite_sha256") ?: value(sqlite, "sha256") ?: throw WorldDatabaseException("Map manifest is missing source SQLite checksum.")
            val layerBody = objectBody(text, "basemap_schema") ?: text
            val layers = stringArray(layerBody, "layers").ifEmpty { stringArray(text, "layers") }
            val parsedRanges = ranges(text)
            return V3(ArtifactIdentity(req("pmtiles_filename"), num("pmtiles_bytes"), req("pmtiles_sha256")), ArtifactIdentity(sqliteName, sqliteBytes, sqliteHash), req("validation_status"), (number(text,"minimum_zoom") ?: parsedRanges.values.minOfOrNull { it.first }?.toLong() ?: 0).toInt(), (number(text,"maximum_zoom") ?: parsedRanges.values.maxOfOrNull { it.last }?.toLong() ?: 14).toInt(), layers, parsedRanges)
        }
        private fun parseV4(text: String): V4 {
            val pm = objectBody(text, "basemap_pmtiles") ?: throw WorldDatabaseException("Format-4 manifest is missing basemap_pmtiles.")
            val db = objectBody(text, "runtime_sqlite") ?: throw WorldDatabaseException("Format-4 manifest is missing runtime_sqlite.")
            fun identity(body: String) = ArtifactIdentity(value(body,"filename") ?: throw WorldDatabaseException("Artifact filename missing."), number(body,"bytes") ?: throw WorldDatabaseException("Artifact bytes missing."), value(body,"sha256") ?: throw WorldDatabaseException("Artifact checksum missing."))
            val schema = objectBody(text, "basemap_schema") ?: throw WorldDatabaseException("Format-4 manifest is missing basemap_schema.")
            val layers = stringArray(schema, "emitted_layers")
            val ranges = ranges(objectBody(schema,"per_layer_zoom_ranges") ?: "")
            val bounds = Regex("\\\"bounds\\\"\\s*:\\s*\\[([^]]+)]").find(objectBody(text, "package") ?: pm)?.groupValues?.get(1)?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() } ?: emptyList()
            val contract = objectBody(schema,"layer_contract")?.let(::identity)
            val attribution = objectBody(text,"attribution")?.let { body -> Regex("\\\"([^\\\"]+)\\\"\\s*:\\s*\\\"([^\\\"]*)\\\"").findAll(body).associate { it.groupValues[1] to it.groupValues[2] } } ?: emptyMap()
            val databaseSchema = objectBody(text, "database_schema") ?: ""
            return V4(identity(pm), identity(db), value(text,"validation_status") ?: "", (number(text,"min_zoom") ?: 0).toInt(), (number(text,"max_zoom") ?: 14).toInt(), layers, ranges, value(schema,"schema_name") ?: "", bounds, contract, attribution, number(databaseSchema,"consumer_compatibility_version")?.toInt(), value(db,"database_version"), number(db,"schema_version")?.toInt(), number(db,"application_id")?.toInt(), number(pm,"pmtiles_version")?.toInt())
        }
    }
}

object WorldMapSetValidator {
    val openMapTilesLayers = setOf("boundary", "landcover", "park", "place", "transportation", "transportation_name", "water", "water_name", "waterway")
    fun validate(manifestFile: File, pmtilesFile: File, sqliteFile: File): WorldMapManifest {
        val m = WorldMapManifest.parse(manifestFile.readText())
        requireWorld(m.validationStatus == "validated" || m.validationStatus == "validated_with_documented_limitations", "Map manifest has unacceptable validation status.")
        // Candidates are staged under app-private names; their identity is established by the
        // selected slot plus exact size/hash. Final paths must use the declared filenames.
        fun stagedOrFinal(file: File, declared: String) = file.name == declared || file.name.endsWith(".candidate")
        requireWorld(stagedOrFinal(pmtilesFile, m.pmtiles.filename) && stagedOrFinal(sqliteFile, m.runtimeSqlite.filename), "Manifest runtime artifact filename does not match the proposed set.")
        requireWorld(pmtilesFile.length() == m.pmtiles.bytes, "PMTiles size does not match the manifest.")
        requireWorld(sqliteFile.length() == m.runtimeSqlite.bytes, "Semantic SQLite size does not match the manifest.")
        requireWorld(sha256(pmtilesFile).equals(m.pmtiles.sha256, true), "PMTiles checksum does not match the manifest.")
        requireWorld(sha256(sqliteFile).equals(m.runtimeSqlite.sha256, true), "Semantic SQLite checksum does not match the manifest.")
        val magic = pmtilesFile.inputStream().use { it.readHeader(8) }
        requireWorld(magic.contentEquals(byteArrayOf(0x50,0x4d,0x54,0x69,0x6c,0x65,0x73,0x03)), "PMTiles v3 header is invalid.")
        when (m) {
            is WorldMapManifest.V3 -> requireWorld(m.layers.containsAll(setOf("nations","admin_regions","settlements")), "Legacy format-3 layer contract is invalid.")
            is WorldMapManifest.V4 -> {
                requireWorld(m.schemaName == "OpenMapTiles" && m.layers == openMapTilesLayers, "Format-4 OpenMapTiles layer contract is invalid.")
                requireWorld(m.consumerCompatibilityVersion == 4, "Unsupported manifest consumer_compatibility_version ${m.consumerCompatibilityVersion}. Expected 4.")
                requireWorld(m.semanticArtifactVersion == SemanticSchemaContracts.ARTIFACT_VERSION, "Unsupported manifest semantic database_version ${m.semanticArtifactVersion}. Expected ${SemanticSchemaContracts.ARTIFACT_VERSION}.")
                requireWorld(m.semanticSchemaVersion == SemanticSchemaContracts.SQLITE_SCHEMA_VERSION, "Unsupported manifest semantic schema_version ${m.semanticSchemaVersion}. Expected ${SemanticSchemaContracts.SQLITE_SCHEMA_VERSION}.")
                requireWorld(m.semanticApplicationId == SemanticSchemaContracts.SQLITE_APPLICATION_ID, "Unsupported manifest semantic application_id ${m.semanticApplicationId}. Expected ${SemanticSchemaContracts.SQLITE_APPLICATION_ID}.")
                requireWorld(m.pmtilesVersion == 3, "Unsupported manifest PMTiles version ${m.pmtilesVersion}. Expected 3.")
                requireWorld(m.minimumZoom == 0 && m.maximumZoom == 14 && m.bounds.size == 4, "Format-4 PMTiles metadata is invalid.")
                requireWorld(m.layers.intersect(setOf("nations","admin_regions","settlements","rivers","land_cover")).isEmpty(), "Format-4 must not use the legacy six-layer contract.")
                requireWorld(m.attribution.containsKey("text") && m.attribution.containsKey("license_notes"), "Format-4 required attribution is missing.")
                WorldDatabaseValidator().validate(sqliteFile, fullIntegrity = true)
            }
        }
        return m
    }
    fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").also { digest -> file.inputStream().buffered(1024 * 1024).use { input -> val b=ByteArray(1024*1024); while(true){ val n=input.read(b); if(n<0) break; digest.update(b,0,n) } } }.digest().joinToString("") { "%02x".format(it) }
    private fun requireWorld(condition: Boolean, message: String) { if (!condition) throw WorldDatabaseException(message) }
}
