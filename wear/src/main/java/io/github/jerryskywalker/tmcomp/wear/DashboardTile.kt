package io.github.jerryskywalker.tmcomp.wear

import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import io.github.jerryskywalker.tmcomp.core.DeviceStorage
import io.github.jerryskywalker.tmcomp.core.SyncPerf
import java.time.Instant

class DashboardTile : TileService() {
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest) =
        ready(buildTile())

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest) =
        ready(Resources.Builder().setVersion(RESOURCE_VERSION).build())

    private fun buildTile(): Tile {
        SyncPerf.mark("tile-render")
        val storage = DeviceStorage(this)
        val view = storage.read<WatchView>(WATCH_VIEW) ?: WatchView()
        val (content, refreshMillis) = view.tilePlan(storage.read<String>(TILE_RING_PROVIDER), Instant.now())

        val open = ModifiersBuilders.Clickable.Builder()
            .setId("open-dashboard")
            .setOnClick(ActionBuilders.LaunchAction.Builder().setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder().setPackageName(packageName)
                    .setClassName(MainActivity::class.java.name).build()).build())
            .build()
        val text = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(line("Tokens · 今天", 12f))
            .addContent(line(content.today, 23f))
            .addContent(line("本月 " + content.month, 13f))
        content.quota?.let { text.addContent(line(it, 11f)) }
        content.annotations.forEach { text.addContent(line(it, 10f)) }
        text.addContent(line(content.status, 10f))
            .addContent(line("打开看板 ›", 12f, ModifiersBuilders.Modifiers.Builder().setClickable(open).build()))
        val layout = LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(text.build()).build()
        return Tile.Builder().setResourcesVersion(RESOURCE_VERSION)
            .setFreshnessIntervalMillis(refreshMillis).setTileTimeline(Timeline.fromLayoutElement(layout)).build()
    }

    private fun line(label: String, size: Float, modifiers: ModifiersBuilders.Modifiers? = null) =
        LayoutElementBuilders.Text.Builder().setText(label).setMaxLines(1).also { text ->
            modifiers?.let { text.setModifiers(it) }
        }.setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(DimensionBuilders.sp(size))
            .setColor(argb(0xffc7e1ff.toInt())).build()).build()

    private fun <T> ready(value: T) = CallbackToFutureAdapter.getFuture<T> { result ->
        result.set(value)
        "Token Monitor Tile"
    }

    private companion object { const val RESOURCE_VERSION = "1" }
}
