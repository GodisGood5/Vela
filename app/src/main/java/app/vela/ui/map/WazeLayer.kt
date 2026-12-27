package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import app.vela.core.net.waze.WazeAlert
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

internal object WazeLayer {
    private const val SOURCE = "vela-waze-alerts-src"
    private const val LAYER = MapLayerOrder.WAZE_ALERTS
    private const val POLICE_IMAGE = "vela-waze-police"
    private const val CRASH_IMAGE = "vela-waze-crash"
    private const val HAZARD_IMAGE = "vela-waze-hazard"

    fun update(style: Style, alerts: List<WazeAlert>, nowMillis: Long = System.currentTimeMillis()) {
        val visible = alerts.filter { it.isVisible(nowMillis) }
        if (visible.isEmpty()) {
            remove(style)
            return
        }
        if (style.getSource(SOURCE) == null) style.addSource(GeoJsonSource(SOURCE))
        addIcons(style)
        if (style.getLayer(LAYER) == null) {
            val layer = SymbolLayer(LAYER, SOURCE).withProperties(
                PropertyFactory.iconImage(
                    Expression.match(
                        Expression.get("kind"),
                        Expression.literal("police"), Expression.literal(POLICE_IMAGE),
                        Expression.literal("crash"), Expression.literal(CRASH_IMAGE),
                        Expression.literal(HAZARD_IMAGE),
                    ),
                ),
                PropertyFactory.iconOpacity(Expression.toNumber(Expression.get("opacity"))),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconSize(0.9f),
            )
            style.place(layer, MapLayerOrder.wazeAlerts(StyleStack(style)))
        }
        val features = visible.map { alert ->
            val kind = when (alert.kind) {
                WazeAlert.Kind.POLICE -> "police"
                WazeAlert.Kind.CRASH -> "crash"
                else -> "hazard"
            }
            Feature.fromGeometry(Point.fromLngLat(alert.location.lng, alert.location.lat)).apply {
                addStringProperty("kind", kind)
                addNumberProperty("opacity", alert.opacity(nowMillis).toDouble())
            }
        }
        style.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    fun remove(style: Style) {
        style.getLayer(LAYER)?.let { style.removeLayer(it) }
        style.getSource(SOURCE)?.let { style.removeSource(it) }
    }

    private fun addIcons(style: Style) {
        if (style.getImage(POLICE_IMAGE) == null) style.addImage(POLICE_IMAGE, icon("P", 0xff2878d0.toInt()))
        if (style.getImage(CRASH_IMAGE) == null) style.addImage(CRASH_IMAGE, icon("!", 0xffd43b35.toInt()))
        if (style.getImage(HAZARD_IMAGE) == null) style.addImage(HAZARD_IMAGE, icon("!", 0xffe99b22.toInt()))
    }

    private fun icon(label: String, color: Int): Bitmap {
        val size = 72
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = 0xffffffff.toInt()
        canvas.drawCircle(size / 2f, size / 2f, 31f, paint)
        paint.color = color
        canvas.drawCircle(size / 2f, size / 2f, 27f, paint)
        paint.color = 0xffffffff.toInt()
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = if (label == "P") 31f else 38f
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        canvas.drawText(label, size / 2f, size / 2f + 13f, paint)
        return bitmap
    }
}
