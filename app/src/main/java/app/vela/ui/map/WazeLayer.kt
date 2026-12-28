package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import app.vela.core.net.waze.WazeAlert
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

internal object WazeLayer {
    private const val SOURCE = "vela-waze-alerts-src"
    private const val LAYER = MapLayerOrder.WAZE_ALERTS
    private const val POLICE_IMAGE = "vela-waze-police-shield"
    private const val CRASH_IMAGE = "vela-waze-crash-triangle"
    private const val HAZARD_IMAGE = "vela-waze-hazard-cone"
    private const val CAMERA_IMAGE = "vela-waze-camera"
    private const val CONSTRUCTION_IMAGE = "vela-waze-construction"
    private const val CLOSURE_IMAGE = "vela-waze-closure"

    fun update(style: Style, alerts: List<WazeAlert>, nowMillis: Long = System.currentTimeMillis()) {
        val visible = alerts.filter { it.isVisible(nowMillis) }
        android.util.Log.i("WazeRT", "update: features=${visible.size}")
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
                        Expression.literal(HAZARD_IMAGE),
                        Expression.stop("POLICE", Expression.literal(POLICE_IMAGE)),
                        Expression.stop("CRASH", Expression.literal(CRASH_IMAGE)),
                        Expression.stop("CAMERA", Expression.literal(CAMERA_IMAGE)),
                        Expression.stop("CONSTRUCTION", Expression.literal(CONSTRUCTION_IMAGE)),
                        Expression.stop("CLOSURE", Expression.literal(CLOSURE_IMAGE)),
                    ),
                ),
                PropertyFactory.iconOpacity(Expression.toNumber(Expression.get("opacity"))),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconSize(
                    Expression.interpolate(
                        Expression.linear(),
                        Expression.zoom(),
                        Expression.stop(8f, 0.55f),
                        Expression.stop(13f, 0.85f),
                        Expression.stop(18f, 1.2f),
                    ),
                ),
                PropertyFactory.textField(
                    Expression.match(
                        Expression.get("kind"),
                        Expression.literal(""),
                        Expression.stop("POLICE", Expression.toString(Expression.get("thumbs"))),
                    ),
                ),
                PropertyFactory.textSize(12f),
                PropertyFactory.textColor("#FFFFFFFF"),
                PropertyFactory.textHaloColor("#FF174EA6"),
                PropertyFactory.textHaloWidth(0.8f),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.textIgnorePlacement(true),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_CENTER),
            )
            style.place(layer, MapLayerOrder.wazeAlerts(StyleStack(style)))
            android.util.Log.i("WazeRT", "layer installed")
        }
        val features = visible.map { alert ->
            val kind = alert.kind?.name ?: "HAZARD"
            Feature.fromGeometry(Point.fromLngLat(alert.location.lng, alert.location.lat)).apply {
                addStringProperty("uuid", alert.uuid)
                addStringProperty("kind", kind)
                addNumberProperty("thumbs", alert.thumbsUp)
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
        mapOf(
            POLICE_IMAGE to KindIcon.POLICE,
            CRASH_IMAGE to KindIcon.CRASH,
            HAZARD_IMAGE to KindIcon.HAZARD,
            CAMERA_IMAGE to KindIcon.CAMERA,
            CONSTRUCTION_IMAGE to KindIcon.CONSTRUCTION,
            CLOSURE_IMAGE to KindIcon.CLOSURE,
        ).forEach { (name, kind) ->
            if (style.getImage(name) == null) style.addImage(name, icon(kind))
        }
    }

    private enum class KindIcon { POLICE, CRASH, HAZARD, CAMERA, CONSTRUCTION, CLOSURE }

    private fun icon(kind: KindIcon): Bitmap {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        fun stroke(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = width
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val cx = size / 2f
        when (kind) {
            KindIcon.POLICE -> {
                val shield = Path().apply {
                    moveTo(18f, 16f); lineTo(48f, 7f); lineTo(78f, 16f); lineTo(75f, 55f)
                    lineTo(48f, 88f); lineTo(21f, 55f); close()
                }
                canvas.drawPath(shield, fill(0xff1769d2.toInt()))
                canvas.drawPath(shield, stroke(0xffffffff.toInt(), 5f))
            }
            KindIcon.CRASH -> {
                val triangle = Path().apply {
                    moveTo(cx, 6f); lineTo(91f, 86f); lineTo(5f, 86f); close()
                }
                canvas.drawPath(triangle, fill(0xffd9272e.toInt()))
                canvas.drawPath(triangle, stroke(0xffffffff.toInt(), 5f))
                canvas.drawRoundRect(44f, 29f, 52f, 59f, 4f, 4f, fill(0xffffffff.toInt()))
                canvas.drawCircle(cx, 70f, 4f, fill(0xffffffff.toInt()))
            }
            KindIcon.HAZARD -> {
                val cone = Path().apply {
                    moveTo(42f, 10f); lineTo(54f, 10f); lineTo(75f, 77f); lineTo(21f, 77f); close()
                }
                canvas.drawPath(cone, fill(0xfff07818.toInt()))
                canvas.drawPath(cone, stroke(0xff7d390d.toInt(), 3f))
                canvas.drawPath(Path().apply { moveTo(32f, 43f); lineTo(64f, 43f) }, stroke(0xffffffff.toInt(), 8f))
                canvas.drawRoundRect(12f, 77f, 84f, 89f, 4f, 4f, fill(0xff333a42.toInt()))
            }
            KindIcon.CAMERA -> {
                canvas.drawRoundRect(10f, 27f, 86f, 74f, 9f, 9f, fill(0xff273746.toInt()))
                canvas.drawRoundRect(18f, 19f, 47f, 32f, 4f, 4f, fill(0xff273746.toInt()))
                canvas.drawCircle(cx, 50f, 18f, fill(0xffc7d6e0.toInt()))
                canvas.drawCircle(cx, 50f, 11f, fill(0xff263238.toInt()))
                canvas.drawCircle(69f, 36f, 4f, fill(0xffffd54f.toInt()))
            }
            KindIcon.CONSTRUCTION -> {
                canvas.drawRoundRect(10f, 27f, 86f, 78f, 5f, 5f, fill(0xffffa000.toInt()))
                val stripe = stroke(0xff4a3210.toInt(), 9f)
                canvas.drawLine(18f, 69f, 45f, 33f, stripe)
                canvas.drawLine(46f, 72f, 74f, 34f, stripe)
                canvas.drawRoundRect(6f, 78f, 90f, 89f, 4f, 4f, fill(0xff4a3210.toInt()))
            }
            KindIcon.CLOSURE -> {
                canvas.drawRoundRect(9f, 37f, 87f, 61f, 7f, 7f, fill(0xffb3261e.toInt()))
                canvas.drawPath(
                    Path().apply { moveTo(29f, 29f); lineTo(67f, 67f); moveTo(67f, 29f); lineTo(29f, 67f) },
                    stroke(0xffffffff.toInt(), 9f),
                )
            }
        }
        return bitmap
    }
}
