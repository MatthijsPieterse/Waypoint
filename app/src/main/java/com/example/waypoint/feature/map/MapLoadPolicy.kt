package com.example.waypoint.feature.map
object MapLoadPolicy { fun budget(layer:MapLayer, zoom:Double=3.2):Int = when { zoom<5 -> when(layer){MapLayer.RIVERS->900;MapLayer.SETTLEMENTS->600;else->700}; zoom<8 -> when(layer){MapLayer.RIVERS->3000;MapLayer.SETTLEMENTS->1800;else->1800}; else -> 6000 } }
