# Waypoint

Waypoint is a Kotlin/Jetpack Compose travel GIS for inspecting a bundled OpenStreetMap-derived SQLite database without a network connection, API key, account, telemetry, or Google mapping service.

## Build and run

The production database is deliberately not packaged. Install the small APK, download `travel-world.sqlite` to Downloads, start Waypoint, and use **Select database file**. It is copied to `getExternalFilesDir(null)/world/travel-world.sqlite` and validated once.

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
```

On import, Waypoint checks external app-specific storage, streams to `.part`, calculates SHA-256 in the same pass, performs bounded SQLite/schema validation, then atomically renames it. Later starts reuse the imported file without copying or rehashing.

Manual device test: install the APK, download `travel-world.sqlite` to Downloads, open Waypoint, select the file, wait for validation, then test the map. You may delete the Downloads copy after success. Install a later debug APK as an update and confirm the imported database remains available.

## Architecture

- `core/database/world`: immutable source resolution, atomic installation, read-only validation, direct SQLite queries.
- `core/database/user`: independent Room database for trips, stops, connections, links, and visited entities.
- `core/geometry`: JTS WKB decoding and bounded GeoJSON serialization.
- `feature/map`: MapLibre Compose local-style visualization with viewport-bounded geometry loading.

The base style is `res/raw/world_style.json`; it contains no URLs, tiles, sprites, glyphs, or other remote resources.

## Current limitations

- Full device installation and map rendering have not yet been validated in this workspace because they require copying the 2.18 GiB asset to a device.
- Search, trip editing, and visited tracking have schema foundations but their complete UI workflows remain next work.
- The pipeline lacks a settlement longitude/latitude index, so viewport settlement queries currently scan the table.

See [ARCHITECTURE.md](ARCHITECTURE.md), [DATABASE_RECOMMENDATIONS.md](DATABASE_RECOMMENDATIONS.md), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), and [IMPLEMENTATION_STATUS.md](IMPLEMENTATION_STATUS.md).
