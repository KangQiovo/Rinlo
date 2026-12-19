package io.github.kangqiovo.rinlo

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import io.github.kangqiovo.rinlo.ui.HomeIconShape
import io.github.kangqiovo.rinlo.ui.RinloThemeMode
import io.github.kangqiovo.rinlo.ui.R as Brand

/** Each shape has its own initial grid span. Resizing never changes the launcher component. */
class SquareHomeIcon : RinloHomeIconProvider()
class WideHomeIcon : RinloHomeIconProvider()
class TallHomeIcon : RinloHomeIconProvider()

abstract class RinloHomeIconProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isNotEmpty()) manager.updateAppWidget(ids, RinloHomeIcons.views(context))
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle,
    ) = onUpdate(context, manager, intArrayOf(appWidgetId))
}

internal object RinloHomeIcons {
    fun component(context: Context, shape: HomeIconShape) = ComponentName(context, when (shape) {
        HomeIconShape.SQUARE -> SquareHomeIcon::class.java
        HomeIconShape.WIDE -> WideHomeIcon::class.java
        HomeIconShape.TALL -> TallHomeIcon::class.java
    })

    fun pin(context: Context, shape: HomeIconShape): Boolean = try {
        val manager = AppWidgetManager.getInstance(context)
        manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(
            component(context, shape), Bundle().apply {
                putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, views(context))
            }, null,
        )
    } catch (_: RuntimeException) {
        // A launcher can reject the request even if it advertises support.
        false
    }

    fun refresh(context: Context) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val icons by lazy { views(context) }
        for (shape in HomeIconShape.entries) {
            try {
                val ids = manager.getAppWidgetIds(component(context, shape))
                if (ids.isNotEmpty()) manager.updateAppWidget(ids, icons)
            } catch (_: RuntimeException) {
                // A removed widget or a restarting launcher cannot block a theme change.
            }
        }
    }

    fun views(context: Context, theme: RinloThemeMode = AppearancePreferences(context).read().theme): RemoteViews {
        // For System keep qualified resources in the RemoteViews. The launcher can re-inflate
        // the correct day/night layers even when this process isn't running.
        val (background, mark) = when (theme) {
            RinloThemeMode.SYSTEM -> R.drawable.home_icon_plate to R.drawable.home_icon_mark
            RinloThemeMode.LIGHT -> Brand.drawable.rinlo_icon_background to Brand.drawable.rinlo_icon_foreground
            RinloThemeMode.DARK -> Brand.drawable.rinlo_icon_background_dark to Brand.drawable.rinlo_icon_foreground_dark
        }
        val open = Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))
        return RemoteViews(context.packageName, R.layout.rinlo_home_icon).apply {
            setImageViewResource(R.id.home_icon_plate, background)
            setImageViewResource(R.id.home_icon_mark, mark)
            setOnClickPendingIntent(android.R.id.background,
                PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
        }
    }
}
