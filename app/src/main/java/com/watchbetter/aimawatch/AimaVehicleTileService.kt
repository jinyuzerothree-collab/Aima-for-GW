package com.watchbetter.aimawatch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.ByteArrayOutputStream

/**
 * 小组件配色方案（默认爱玛主题渐变暗粉；可在车辆设置页随时切换并即时刷新）。
 */
enum class TileTheme(
    val id: String,
    val label: String,
    val gradTop: Int,
    val gradBottom: Int,
    val activeAccent: Int,
    val inactiveAccent: Int,
    val swatchColor: Int
) {
    AIMA_PINK(
        id = "aima_pink",
        label = "爱玛粉",
        gradTop = 0xFF5D2D3D.toInt(),
        gradBottom = 0xFF391A25.toInt(),
        activeAccent = 0xFFE6497B.toInt(),
        inactiveAccent = 0xFF7A4858.toInt(),
        swatchColor = 0xFFE6497B.toInt()
    ),
    SAMSUNG_BLUE(
        id = "samsung_blue",
        label = "三星蓝",
        gradTop = 0xFF353D54.toInt(),
        gradBottom = 0xFF212636.toInt(),
        activeAccent = 0xFF3B82F6.toInt(),
        inactiveAccent = 0xFF525E7A.toInt(),
        swatchColor = 0xFF3B82F6.toInt()
    ),
    DARK_GRAY(
        id = "dark_gray",
        label = "原厂灰",
        gradTop = 0xFF262930.toInt(),
        gradBottom = 0xFF17171A.toInt(),
        activeAccent = 0xFFA8C7FA.toInt(),
        inactiveAccent = 0xFF474C57.toInt(),
        swatchColor = 0xFF5A606E.toInt()
    ),
    WARM_AMBER(
        id = "warm_amber",
        label = "暖琥珀",
        gradTop = 0xFF57351D.toInt(),
        gradBottom = 0xFF331E10.toInt(),
        activeAccent = 0xFFF59E0B.toInt(),
        inactiveAccent = 0xFF7D5433.toInt(),
        swatchColor = 0xFFF59E0B.toInt()
    );

    companion object {
        private const val PREFS = "aima_tile_state"
        private const val KEY_THEME = "tile_theme"

        fun current(ctx: Context): TileTheme {
            val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_THEME, AIMA_PINK.id)
            return entries.firstOrNull { it.id == saved } ?: AIMA_PINK
        }

        fun save(ctx: Context, theme: TileTheme) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_THEME, theme.id).apply()
            AimaVehicleTileService.requestRefreshAll(ctx)
        }
    }
}

/** 三段式轨道的当前激活段：BEEP（左·响铃）/ LOCK（中·上锁，默认居中）/ POWER（右·开启） */
enum class TileSegment { BEEP, LOCK, POWER }

/**
 * 三星 One UI 8 Watch 原生模块化小组件（严格按图 1 耳机控制器比例 + 图 2 渐变粉底）：
 * - 2×1（170×66dp）：纯状态卡（车图 + 车名 + 状态/电量），点按直达驾驶页。
 * - 2×2（190×138dp）：
 *   顶部：居中车名 `雪糕電動`，左右切换状态/未连车操作时短暂显示对应状态文字；
 *   中间：146×24dp 半透明细轨 + 左右两端同心小圆点（16dp，距端边 4dp）+ 50dp 居中突出大圆钮（纯白极简图标）；
 *   底部：严格居中极简小字百分比（`80%` / `--%`）。
 */
open class AimaVehicleTileService : TileService() {

    protected open val isLargeLayout: Boolean = false
    protected open val isHeroCardLayout: Boolean = false

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        when (requestParams.currentState.lastClickableId) {
            CLICK_SEG_BEEP -> TileBleController.triggerBeep(applicationContext)
            CLICK_SEG_LOCK -> TileBleController.triggerLock(applicationContext)
            CLICK_SEG_POWER -> TileBleController.triggerPowerOn(applicationContext)
            CLICK_HERO_TOGGLE -> TileBleController.toggleLockOrPower(applicationContext)
        }

        val theme = TileTheme.current(applicationContext)
        val state = TileBleController.snapshot(applicationContext)
        val layout = when {
            isHeroCardLayout -> build2x2HeroCard(state, theme)
            isLargeLayout -> build2x2ThreeSeg(state, theme)
            else -> build2x1StatusLayout(state, theme)
        }

        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion("${RESOURCES_PREFIX}_${theme.id}")
            .setFreshnessIntervalMillis(60_000L)
            .setTileTimeline(
                TimelineBuilders.Timeline.Builder()
                    .addTimelineEntry(
                        TimelineBuilders.TimelineEntry.Builder()
                            .setLayout(
                                LayoutElementBuilders.Layout.Builder()
                                    .setRoot(layout)
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )
            .build()

        return Futures.immediateFuture(tile)
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> {
        val theme = TileTheme.current(applicationContext)
        val bgId = if (isLargeLayout) RES_BG_2X2 else RES_BG_2X1
        val bgRes = if (isLargeLayout) {
            buildGradientPillResource(380, 276, 132f, theme.gradTop, theme.gradBottom)
        } else {
            buildGradientPillResource(340, 132, 66f, theme.gradTop, theme.gradBottom)
        }

        return Futures.immediateFuture(
            ResourceBuilders.Resources.Builder()
                .setVersion("${RESOURCES_PREFIX}_${theme.id}")
                .addIdToImageMapping(bgId, bgRes)
                .addIdToImageMapping(RES_BELL_ICON, buildWhiteVectorIcon(TileSegment.BEEP))
                .addIdToImageMapping(RES_LOCK_ICON, buildWhiteVectorIcon(TileSegment.LOCK))
                .addIdToImageMapping(RES_POWER_ICON, buildWhiteVectorIcon(TileSegment.POWER))
                .addIdToImageMapping(
                    RES_VEHICLE_IMG,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_vehicle_user)
                                .build()
                        )
                        .build()
                )
                .build()
        )
    }

    /** 用原生 Canvas 绘制极简纯白抗锯齿图标（One UI 8 风格，替代杂色手机图标） */
    private fun buildWhiteVectorIcon(kind: TileSegment): ResourceBuilders.ImageResource {
        val sz = 96
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 8.5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        when (kind) {
            TileSegment.LOCK -> {
                // 复刻图 1 三星耳机控制器风格：精致纤细双层波纹弧 + 更小巧自然的纯白核心
                val waveOuter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0x66FFFFFF
                    style = Paint.Style.STROKE
                    strokeWidth = 5.4f
                    strokeCap = Paint.Cap.ROUND
                }
                val waveInner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xB8FFFFFF.toInt()
                    style = Paint.Style.STROKE
                    strokeWidth = 6.0f
                    strokeCap = Paint.Cap.ROUND
                }
                c.drawArc(RectF(15f, 15f, 81f, 81f), 200f, 140f, false, waveOuter)
                c.drawArc(RectF(26f, 26f, 70f, 70f), 194f, 152f, false, waveInner)
                c.drawCircle(48f, 48f, 9.8f, fill)
                val base = Path().apply {
                    moveTo(31f, 73f)
                    cubicTo(31f, 62f, 38f, 58f, 48f, 58f)
                    cubicTo(58f, 58f, 65f, 62f, 65f, 73f)
                    cubicTo(65f, 76f, 62f, 78f, 57f, 78f)
                    lineTo(39f, 78f)
                    cubicTo(34f, 78f, 31f, 76f, 31f, 73f)
                    close()
                }
                c.drawPath(base, fill)
            }
            TileSegment.POWER -> {
                // 极简纯白圆头电源键（270° 粗弧 + 顶部竖线）
                val pStroke = Paint(stroke).apply { strokeWidth = 9.5f }
                c.drawArc(RectF(21f, 23f, 75f, 77f), -52f, 284f, false, pStroke)
                c.drawLine(48f, 14f, 48f, 44f, pStroke)
            }
            TileSegment.BEEP -> {
                // 极简纯白铃铛 + 顶部小环 + 底部铃舌
                c.drawCircle(48f, 18f, 5f, fill)
                val body = Path().apply {
                    moveTo(48f, 22f)
                    cubicTo(31f, 22f, 26f, 35f, 26f, 52f)
                    lineTo(20f, 66f)
                    lineTo(76f, 66f)
                    lineTo(70f, 52f)
                    cubicTo(70f, 35f, 65f, 22f, 48f, 22f)
                    close()
                }
                c.drawPath(body, fill)
                c.drawRoundRect(RectF(19f, 62f, 77f, 70f), 4f, 4f, fill)
                c.drawArc(RectF(39f, 68f, 57f, 84f), 0f, 180f, true, fill)
            }
        }

        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bmp.recycle()

        return ResourceBuilders.ImageResource.Builder()
            .setInlineResource(
                ResourceBuilders.InlineImageResource.Builder()
                    .setData(baos.toByteArray())
                    .setWidthPx(sz)
                    .setHeightPx(sz)
                    .setFormat(ResourceBuilders.IMAGE_FORMAT_UNDEFINED)
                    .build()
            )
            .build()
    }

    /** 原生 Canvas 渲染带圆角的柔和渐变卡片底图（PNG InlineImageResource） */
    private fun buildGradientPillResource(
        widthPx: Int,
        heightPx: Int,
        radiusPx: Float,
        topColor: Int,
        bottomColor: Int
    ): ResourceBuilders.ImageResource {
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, heightPx.toFloat(),
                topColor, bottomColor,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(
            RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()),
            radiusPx,
            radiusPx,
            paint
        )
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bmp.recycle()

        return ResourceBuilders.ImageResource.Builder()
            .setInlineResource(
                ResourceBuilders.InlineImageResource.Builder()
                    .setData(baos.toByteArray())
                    .setWidthPx(widthPx)
                    .setHeightPx(heightPx)
                    .setFormat(ResourceBuilders.IMAGE_FORMAT_UNDEFINED)
                    .build()
            )
            .build()
    }

    private fun openRideAction(mac: String): ActionBuilders.LaunchAction {
        val activityBuilder = ActionBuilders.AndroidActivity.Builder()
            .setPackageName(packageName)
            .setClassName(MainActivity::class.java.name)
            .addKeyToExtraMapping(
                MainActivity.EXTRA_OPEN_RIDE,
                ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build()
            )
        if (mac.isNotEmpty()) {
            activityBuilder.addKeyToExtraMapping(
                MainActivity.EXTRA_OPEN_MAC,
                ActionBuilders.AndroidStringExtra.Builder().setValue(mac).build()
            )
        }
        return ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(activityBuilder.build())
            .build()
    }

    private fun batteryLabel(s: TileUiState): String =
        if (s.battery in 0..100) "${s.battery}%" else "--%"

    /** 2×1 半高状态卡：170×66dp 渐变胶囊底 + 车图 + 车名与状态 */
    private fun build2x1StatusLayout(
        s: TileUiState,
        theme: TileTheme
    ): LayoutElementBuilders.LayoutElement {
        val subText = when {
            s.bannerText != null -> s.bannerText
            s.connected && s.battery in 0..100 -> "已连接 · ${s.battery}%"
            s.connected -> "已连接"
            s.battery in 0..100 -> "${s.battery}%"
            else -> "未连接"
        }

        val contentRow = LayoutElementBuilders.Row.Builder()
            .setWidth(expand())
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setPadding(
                        ModifiersBuilders.Padding.Builder()
                            .setStart(dp(14f))
                            .setEnd(dp(14f))
                            .build()
                    )
                    .build()
            )
            .addContent(
                LayoutElementBuilders.Image.Builder()
                    .setResourceId(RES_VEHICLE_IMG)
                    .setWidth(dp(64f))
                    .setHeight(dp(40f))
                    .setContentScaleMode(LayoutElementBuilders.CONTENT_SCALE_MODE_FIT)
                    .build()
            )
            .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(8f)).build())
            .addContent(
                LayoutElementBuilders.Column.Builder()
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
                    .addContent(
                        LayoutElementBuilders.Text.Builder()
                            .setText(s.vehicleName)
                            .setMaxLines(1)
                            .setFontStyle(
                                LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(sp(14f))
                                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                    .setColor(argb(0xFFFFFFFF.toInt()))
                                    .build()
                            )
                            .build()
                    )
                    .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(2f)).build())
                    .addContent(
                        LayoutElementBuilders.Text.Builder()
                            .setText(subText)
                            .setMaxLines(1)
                            .setFontStyle(
                                LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(sp(11f))
                                    .setColor(argb(if (s.connected) theme.activeAccent else 0xD8FFFFFF.toInt()))
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )
            .build()

        val card = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(170f))
            .setHeight(dp(66f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(
                        ModifiersBuilders.Clickable.Builder()
                            .setId(CLICK_OPEN_APP)
                            .setOnClick(openRideAction(s.vehicleMac))
                            .build()
                    )
                    .build()
            )
            .addContent(
                LayoutElementBuilders.Image.Builder()
                    .setResourceId(RES_BG_2X1)
                    .setWidth(dp(170f))
                    .setHeight(dp(66f))
                    .setContentScaleMode(LayoutElementBuilders.CONTENT_SCALE_MODE_FILL_BOUNDS)
                    .build()
            )
            .addContent(contentRow)
            .build()

        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(card)
            .build()
    }

    /**
     * 2×2 大卡片（严格复刻图 1 三星耳机控制器几何与居中比例）：
     * - 顶部：严格居中显示 `雪糕電動`，左右切换状态或未连车操作时短暂切换为状态文字（等待连接…/响铃/上锁/开启等）。
     * - 中间：146×24dp 半透明细轨，左右端点严格贴在轨道两端内侧（4dp 同心），大圆钮 50dp 默认严格居中。
     * - 底部：严格居中极简小字百分比（`80%` / `--%`）。
     */
    private fun build2x2ThreeSeg(
        s: TileUiState,
        theme: TileTheme
    ): LayoutElementBuilders.LayoutElement {
        val openAppClickable = ModifiersBuilders.Clickable.Builder()
            .setId(CLICK_OPEN_APP)
            .setOnClick(openRideAction(s.vehicleMac))
            .build()

        // 顶部：严格居中（平时显示车名，切换状态或等待连接时短暂显示反馈）
        val topTextStr = s.bannerText ?: s.vehicleName
        val topHeader = LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(openAppClickable)
                    .build()
            )
            .addContent(
                LayoutElementBuilders.Text.Builder()
                    .setText(topTextStr)
                    .setMaxLines(1)
                    .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
                    .setFontStyle(
                        LayoutElementBuilders.FontStyle.Builder()
                            .setSize(sp(14f))
                            .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                            .setColor(argb(0xFFFFFFFF.toInt()))
                            .build()
                    )
                    .build()
            )
            .build()

        // 中间：精确三层对齐的 146dp 轨道 + 50dp 大圆钮
        val track = buildThreeSegTrack(s, theme)

        // 底部：严格居中极简小字电量（对齐图 1 底部 L·R 100% 位置）
        val bottomBattery = LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(openAppClickable)
                    .build()
            )
            .addContent(
                LayoutElementBuilders.Text.Builder()
                    .setText(batteryLabel(s))
                    .setMaxLines(1)
                    .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
                    .setFontStyle(
                        LayoutElementBuilders.FontStyle.Builder()
                            .setSize(sp(11f))
                            .setColor(argb(0xD0FFFFFF.toInt()))
                            .build()
                    )
                    .build()
            )
            .build()

        val innerCol = LayoutElementBuilders.Column.Builder()
            .setWidth(dp(168f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(topHeader)
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(12f)).build())
            .addContent(track)
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(10f)).build())
            .addContent(bottomBattery)
            .build()

        val card = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(190f))
            .setHeight(dp(138f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                LayoutElementBuilders.Image.Builder()
                    .setResourceId(RES_BG_2X2)
                    .setWidth(dp(190f))
                    .setHeight(dp(138f))
                    .setContentScaleMode(LayoutElementBuilders.CONTENT_SCALE_MODE_FILL_BOUNDS)
                    .build()
            )
            .addContent(innerCol)
            .build()

        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(card)
            .build()
    }

    /**
     * 精确三层绝对对齐轨道（宽 148dp × 高 50dp）：
     * - 底层：148×24dp 半透明细胶囊（radius 12dp）
     * - 左层（HORIZONTAL_ALIGN_START）：非激活时小圆点 16dp 距左端 4dp 同心；激活时 50dp 大圆钮
     * - 中层（HORIZONTAL_ALIGN_CENTER）：100% 数学居中（默认 50dp 大圆钮 + 纯白极简锁头）
     * - 右层（HORIZONTAL_ALIGN_END）：非激活时小圆点 16dp 距右端 4dp 同心；激活时 50dp 大圆钮
     */
    private fun buildThreeSegTrack(
        s: TileUiState,
        theme: TileTheme
    ): LayoutElementBuilders.LayoutElement {
        val trackWidth = 164f
        val bar = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(trackWidth))
            .setHeight(dp(20f))
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(0x40FFFFFF))
                            .setCorner(
                                ModifiersBuilders.Corner.Builder()
                                    .setRadius(dp(10f))
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )
            .build()

        fun bigCircle(iconRes: String, clickId: String): LayoutElementBuilders.LayoutElement =
            LayoutElementBuilders.Box.Builder()
                .setWidth(dp(42f))
                .setHeight(dp(42f))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(
                    ModifiersBuilders.Modifiers.Builder()
                        .setBackground(
                            ModifiersBuilders.Background.Builder()
                                .setColor(argb(theme.activeAccent))
                                .setCorner(
                                    ModifiersBuilders.Corner.Builder()
                                        .setRadius(dp(21f))
                                        .build()
                                )
                                .build()
                        )
                        .setClickable(
                            ModifiersBuilders.Clickable.Builder()
                                .setId(clickId)
                                .setOnClick(ActionBuilders.LoadAction.Builder().build())
                                .build()
                        )
                        .build()
                )
                .addContent(
                    LayoutElementBuilders.Image.Builder()
                        .setResourceId(iconRes)
                        .setWidth(dp(20f))
                        .setHeight(dp(20f))
                        .setContentScaleMode(LayoutElementBuilders.CONTENT_SCALE_MODE_FIT)
                        .build()
                )
                .build()

        fun endDot(align: Int, startPad: Float, endPad: Float, clickId: String): LayoutElementBuilders.LayoutElement =
            LayoutElementBuilders.Box.Builder()
                .setWidth(dp(44f))
                .setHeight(dp(42f))
                .setHorizontalAlignment(align)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(
                    ModifiersBuilders.Modifiers.Builder()
                        .setPadding(
                            ModifiersBuilders.Padding.Builder()
                                .setStart(dp(startPad))
                                .setEnd(dp(endPad))
                                .build()
                        )
                        .setClickable(
                            ModifiersBuilders.Clickable.Builder()
                                .setId(clickId)
                                .setOnClick(ActionBuilders.LoadAction.Builder().build())
                                .build()
                        )
                        .build()
                )
                .addContent(
                    LayoutElementBuilders.Box.Builder()
                        .setWidth(dp(14f))
                        .setHeight(dp(14f))
                        .setModifiers(
                            ModifiersBuilders.Modifiers.Builder()
                                .setBackground(
                                    ModifiersBuilders.Background.Builder()
                                        .setColor(argb(0xCCFFFFFF.toInt()))
                                        .setCorner(
                                            ModifiersBuilders.Corner.Builder()
                                                .setRadius(dp(7f))
                                                .build()
                                        )
                                        .build()
                                )
                                .build()
                        )
                        .build()
                )
                .build()

        val activeSeg = s.activeSegment

        val leftLayer = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(trackWidth))
            .setHeight(dp(42f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                if (activeSeg == TileSegment.BEEP) bigCircle(RES_BELL_ICON, CLICK_SEG_BEEP)
                else endDot(LayoutElementBuilders.HORIZONTAL_ALIGN_START, 3f, 0f, CLICK_SEG_BEEP)
            )
            .build()

        val centerLayer = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(trackWidth))
            .setHeight(dp(42f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                if (activeSeg == TileSegment.LOCK) bigCircle(RES_LOCK_ICON, CLICK_SEG_LOCK)
                else endDot(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER, 0f, 0f, CLICK_SEG_LOCK)
            )
            .build()

        val rightLayer = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(trackWidth))
            .setHeight(dp(42f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_END)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                if (activeSeg == TileSegment.POWER) bigCircle(RES_POWER_ICON, CLICK_SEG_POWER)
                else endDot(LayoutElementBuilders.HORIZONTAL_ALIGN_END, 0f, 3f, CLICK_SEG_POWER)
            )
            .build()

        return LayoutElementBuilders.Box.Builder()
            .setWidth(dp(trackWidth))
            .setHeight(dp(42f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(bar)
            .addContent(leftLayer)
            .addContent(centerLayer)
            .addContent(rightLayer)
            .build()
    }

    /**
     * 2×2 车图卡片（用当前渐变底 + 半透明细轨 + 纯白矢量大圆钮风格重构）：
     * - 上半区：左上实车图（70×44dp）+ 右上车名（或短暂状态反馈）与电量百分比（点按直达驾驶页）
     * - 下半区：同款半透明细胶囊轨道（142×24dp）+ 42dp 突出大圆钮（左设防波纹弧 / 右纯白电源），点击两端切换开关机
     */
    private fun build2x2HeroCard(
        s: TileUiState,
        theme: TileTheme
    ): LayoutElementBuilders.LayoutElement {
        val openAppClickable = ModifiersBuilders.Clickable.Builder()
            .setId(CLICK_OPEN_APP)
            .setOnClick(openRideAction(s.vehicleMac))
            .build()

        val titleStr = s.bannerText ?: s.vehicleName
        val subStr = when {
            s.connected && s.battery in 0..100 -> "已连接 · ${s.battery}%"
            s.connected -> "已连接"
            s.battery in 0..100 -> "${s.battery}%"
            else -> "--%"
        }

        val topRow = LayoutElementBuilders.Row.Builder()
            .setWidth(dp(146f))
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(openAppClickable)
                    .build()
            )
            .addContent(
                LayoutElementBuilders.Image.Builder()
                    .setResourceId(RES_VEHICLE_IMG)
                    .setWidth(dp(70f))
                    .setHeight(dp(44f))
                    .setContentScaleMode(LayoutElementBuilders.CONTENT_SCALE_MODE_FIT)
                    .build()
            )
            .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(8f)).build())
            .addContent(
                LayoutElementBuilders.Column.Builder()
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
                    .addContent(
                        LayoutElementBuilders.Text.Builder()
                            .setText(titleStr)
                            .setMaxLines(1)
                            .setFontStyle(
                                LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(sp(13.5f))
                                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                    .setColor(argb(0xFFFFFFFF.toInt()))
                                    .build()
                            )
                            .build()
                    )
                    .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(2f)).build())
                    .addContent(
                        LayoutElementBuilders.Text.Builder()
                            .setText(subStr)
                            .setMaxLines(1)
                            .setFontStyle(
                                LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(sp(11f))
                                    .setColor(argb(0xD0FFFFFF.toInt()))
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )
            .build()

        // 底部两段式同风格轨道（左=设防波纹弧 / 右=开启电源）
        val trackW = 142f
        val bar = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(trackW))
            .setHeight(dp(22f))
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(0x40FFFFFF))
                            .setCorner(
                                ModifiersBuilders.Corner.Builder()
                                    .setRadius(dp(11f))
                                    .build()
                            )
                            .build()
                    )
                    .setClickable(
                        ModifiersBuilders.Clickable.Builder()
                            .setId(CLICK_HERO_TOGGLE)
                            .setOnClick(ActionBuilders.LoadAction.Builder().build())
                            .build()
                    )
                    .build()
            )
            .build()

        val isPowerOn = s.activeSegment == TileSegment.POWER

        fun heroCircle(iconRes: String, color: Int, clickId: String): LayoutElementBuilders.LayoutElement =
            LayoutElementBuilders.Box.Builder()
                .setWidth(dp(42f))
                .setHeight(dp(42f))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(
                    ModifiersBuilders.Modifiers.Builder()
                        .setBackground(
                            ModifiersBuilders.Background.Builder()
                                .setColor(argb(color))
                                .setCorner(
                                    ModifiersBuilders.Corner.Builder()
                                        .setRadius(dp(21f))
                                        .build()
                                )
                                .build()
                        )
                        .setClickable(
                            ModifiersBuilders.Clickable.Builder()
                                .setId(clickId)
                                .setOnClick(ActionBuilders.LoadAction.Builder().build())
                                .build()
                        )
                        .build()
                )
                .addContent(
                    LayoutElementBuilders.Image.Builder()
                        .setResourceId(iconRes)
                        .setWidth(dp(22f))
                        .setHeight(dp(22f))
                        .setContentScaleMode(LayoutElementBuilders.CONTENT_SCALE_MODE_FIT)
                        .build()
                )
                .build()

        fun heroDot(align: Int, startPad: Float, endPad: Float, clickId: String): LayoutElementBuilders.LayoutElement =
            LayoutElementBuilders.Box.Builder()
                .setWidth(dp(44f))
                .setHeight(dp(42f))
                .setHorizontalAlignment(align)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(
                    ModifiersBuilders.Modifiers.Builder()
                        .setPadding(
                            ModifiersBuilders.Padding.Builder()
                                .setStart(dp(startPad))
                                .setEnd(dp(endPad))
                                .build()
                        )
                        .setClickable(
                            ModifiersBuilders.Clickable.Builder()
                                .setId(clickId)
                                .setOnClick(ActionBuilders.LoadAction.Builder().build())
                                .build()
                        )
                        .build()
                )
                .addContent(
                    LayoutElementBuilders.Box.Builder()
                        .setWidth(dp(14f))
                        .setHeight(dp(14f))
                        .setModifiers(
                            ModifiersBuilders.Modifiers.Builder()
                                .setBackground(
                                    ModifiersBuilders.Background.Builder()
                                        .setColor(argb(0xCCFFFFFF.toInt()))
                                        .setCorner(
                                            ModifiersBuilders.Corner.Builder()
                                                .setRadius(dp(7f))
                                                .build()
                                        )
                                        .build()
                                )
                                .build()
                        )
                        .build()
                )
                .build()

        val leftLayer = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(trackW))
            .setHeight(dp(42f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                if (!isPowerOn) heroCircle(RES_LOCK_ICON, theme.activeAccent, CLICK_HERO_TOGGLE)
                else heroDot(LayoutElementBuilders.HORIZONTAL_ALIGN_START, 4f, 0f, CLICK_SEG_LOCK)
            )
            .build()

        val rightLayer = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(trackW))
            .setHeight(dp(42f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_END)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                if (isPowerOn) heroCircle(RES_POWER_ICON, theme.activeAccent, CLICK_HERO_TOGGLE)
                else heroDot(LayoutElementBuilders.HORIZONTAL_ALIGN_END, 0f, 4f, CLICK_SEG_POWER)
            )
            .build()

        val bottomTrack = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(trackW))
            .setHeight(dp(42f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(bar)
            .addContent(leftLayer)
            .addContent(rightLayer)
            .build()

        val innerCol = LayoutElementBuilders.Column.Builder()
            .setWidth(dp(152f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(topRow)
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(10f)).build())
            .addContent(bottomTrack)
            .build()

        val card = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(190f))
            .setHeight(dp(138f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                LayoutElementBuilders.Image.Builder()
                    .setResourceId(RES_BG_2X2)
                    .setWidth(dp(190f))
                    .setHeight(dp(138f))
                    .setContentScaleMode(LayoutElementBuilders.CONTENT_SCALE_MODE_FILL_BOUNDS)
                    .build()
            )
            .addContent(innerCol)
            .build()

        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(card)
            .build()
    }

    companion object {
        private const val RESOURCES_PREFIX = "v10"
        private const val RES_BG_2X1 = "aima_bg_2x1"
        private const val RES_BG_2X2 = "aima_bg_2x2"
        private const val RES_VEHICLE_IMG = "aima_vehicle_img"
        private const val RES_BELL_ICON = "aima_bell_vec"
        private const val RES_LOCK_ICON = "aima_lock_vec"
        private const val RES_POWER_ICON = "aima_power_vec"
        private const val CLICK_SEG_BEEP = "seg_beep"
        private const val CLICK_SEG_LOCK = "seg_lock"
        private const val CLICK_SEG_POWER = "seg_power"
        private const val CLICK_HERO_TOGGLE = "hero_toggle"
        private const val CLICK_OPEN_APP = "open_app"

        fun requestRefreshAll(ctx: Context) {
            runCatching {
                val updater = getUpdater(ctx)
                updater.requestUpdate(AimaVehicleTileService::class.java)
                updater.requestUpdate(AimaVehicleTile2x2Service::class.java)
                updater.requestUpdate(AimaVehicleHeroTile2x2Service::class.java)
            }
        }
    }
}

/** 2×2 三段控车大横条（左响铃 / 中波纹弧设防 / 右开启） */
class AimaVehicleTile2x2Service : AimaVehicleTileService() {
    override val isLargeLayout: Boolean = true
}

/** 2×2 车图控车卡（左上实车图 + 右上车名电量 + 底部同风格两段开关轨） */
class AimaVehicleHeroTile2x2Service : AimaVehicleTileService() {
    override val isLargeLayout: Boolean = true
    override val isHeroCardLayout: Boolean = true
}

data class TileUiState(
    val vehicleName: String,
    val vehicleMac: String,
    val connected: Boolean,
    val activeSegment: TileSegment,
    val battery: Int,
    val bannerText: String?
)

/**
 * 小组件后台 BLE 三段式控车桥接器：
 * - 左：响铃寻车（CMD_BEEP=1，2.5s 后回位）
 * - 中：上锁设防（若已开启先断电再上锁）
 * - 右：开启上电（CMD_POWER=1）
 * - 顶部常驻车名，左右切换或未连车操作时短暂显示对应状态文字（3s 后恢复车名）。
 */
object TileBleController {
    private const val TAG = "AimaTile"
    private const val PREFS = "aima_tile_state"
    private const val KEY_POWER_ON = "power_on"
    private const val KEY_LOCKED = "locked"
    private const val KEY_BATTERY = "battery"

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var busy = false
    @Volatile private var connected = false
    @Volatile private var ringing = false
    @Volatile private var bannerText: String? = null
    private var bleClient: AimaBleClient? = null
    private var timeoutRunnable: Runnable? = null
    private var bannerClearRunnable: Runnable? = null
    private var ringResetRunnable: Runnable? = null
    private var disconnectRunnable: Runnable? = null

    fun snapshot(ctx: Context): TileUiState {
        val list = Garage.load(ctx)
        if (list.isEmpty()) Garage.importLegacy(ctx, list)
        val v = list.firstOrNull()
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val powerOn = prefs.getBoolean(KEY_POWER_ON, false)
        val battery = prefs.getInt(KEY_BATTERY, -1)

        val seg = when {
            ringing -> TileSegment.BEEP
            powerOn -> TileSegment.POWER
            else -> TileSegment.LOCK // 默认严格居中
        }

        return TileUiState(
            vehicleName = v?.name ?: "未配置车辆",
            vehicleMac = v?.mac ?: "",
            connected = connected,
            activeSegment = seg,
            battery = battery,
            bannerText = bannerText
        )
    }

    fun syncFromApp(
        ctx: Context,
        connected: Boolean? = null,
        powerOn: Boolean? = null,
        locked: Boolean? = null,
        battery: Int? = null
    ) {
        val appCtx = ctx.applicationContext
        val ed = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (powerOn != null) ed.putBoolean(KEY_POWER_ON, powerOn)
        if (locked != null) ed.putBoolean(KEY_LOCKED, locked)
        if (battery != null && battery in 0..100) ed.putInt(KEY_BATTERY, battery)
        ed.apply()
        if (connected != null) {
            this.connected = connected
            if (connected) showBanner(appCtx, "已连接", 2_500L)
        }
        AimaVehicleTileService.requestRefreshAll(appCtx)
    }

    fun triggerBeep(ctx: Context) = runAction(ctx, TileSegment.BEEP)
    fun triggerLock(ctx: Context) = runAction(ctx, TileSegment.LOCK)
    fun triggerPowerOn(ctx: Context) = runAction(ctx, TileSegment.POWER)
    fun toggleLockOrPower(ctx: Context) {
        val powerOn = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_POWER_ON, false)
        runAction(ctx, if (powerOn) TileSegment.LOCK else TileSegment.POWER)
    }

    private fun showBanner(appCtx: Context, text: String, durationMs: Long = 3_000L) {
        bannerClearRunnable?.let { handler.removeCallbacks(it) }
        bannerText = text
        AimaVehicleTileService.requestRefreshAll(appCtx)
        if (durationMs > 0L) {
            val clear = Runnable {
                bannerText = null
                AimaVehicleTileService.requestRefreshAll(appCtx)
            }
            bannerClearRunnable = clear
            handler.postDelayed(clear, durationMs)
        }
    }

    private fun runAction(ctx: Context, target: TileSegment) {
        if (busy) return
        val appCtx = ctx.applicationContext
        val list = Garage.load(appCtx)
        if (list.isEmpty()) Garage.importLegacy(appCtx, list)
        val vehicle = list.firstOrNull()
        if (vehicle == null) {
            showBanner(appCtx, "请先导入车钥匙")
            return
        }

        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        busy = true
        disconnectRunnable?.let { handler.removeCallbacks(it) }
        timeoutRunnable?.let { handler.removeCallbacks(it) }

        val actionHint = when (target) {
            TileSegment.BEEP -> "响铃寻车"
            TileSegment.LOCK -> "上锁设防"
            TileSegment.POWER -> "开启车辆"
        }
        showBanner(appCtx, if (connected) actionHint else "等待连接…", 0L)

        val timeout = Runnable {
            if (busy) {
                Log.w(TAG, "Tile BLE action timeout")
                busy = false
                connected = false
                bleClient?.disconnect()
                showBanner(appCtx, "未搜到车辆", 3_000L)
            }
        }
        timeoutRunnable = timeout
        handler.postDelayed(timeout, 12_000L)

        var cmdSent = false
        fun sendTarget(c: AimaBleClient) {
            cmdSent = true
            when (target) {
                TileSegment.BEEP -> {
                    ringing = true
                    c.command(AimaProtocol.CMD_BEEP, 1)
                    ringResetRunnable?.let { handler.removeCallbacks(it) }
                    val r = Runnable {
                        ringing = false
                        AimaVehicleTileService.requestRefreshAll(appCtx)
                    }
                    ringResetRunnable = r
                    handler.postDelayed(r, 2_500L)
                }
                TileSegment.LOCK -> {
                    if (prefs.getBoolean(KEY_POWER_ON, false)) {
                        c.command(AimaProtocol.CMD_POWER, 0)
                        handler.postDelayed({ c.command(AimaProtocol.CMD_LOCK, 1) }, 220L)
                    } else {
                        c.command(AimaProtocol.CMD_LOCK, 1)
                    }
                }
                TileSegment.POWER -> {
                    c.command(AimaProtocol.CMD_POWER, 1)
                }
            }
        }

        val listener = object : AimaBleClient.Listener {
            override fun onState(state: Int, msg: String) {
                if (state == AimaBleClient.STATE_CONNECTED) {
                    connected = true
                    if (!cmdSent) {
                        Log.i(TAG, "Tile connected -> run $target")
                        bleClient?.let { sendTarget(it) }
                    }
                } else if (state == AimaBleClient.STATE_DISCONNECTED) {
                    connected = false
                    if (busy && !cmdSent && (msg.contains("蓝牙") || msg.contains("权限"))) {
                        finish(appCtx, msg)
                    } else {
                        AimaVehicleTileService.requestRefreshAll(appCtx)
                    }
                }
            }

            override fun onCommandResult(commandId: Int, ok: Boolean, msg: String) {
                when (target) {
                    TileSegment.BEEP -> if (commandId == AimaProtocol.CMD_BEEP) {
                        finish(appCtx, if (ok) "响铃中" else "寻车失败")
                    }
                    TileSegment.LOCK -> if (commandId == AimaProtocol.CMD_LOCK) {
                        if (ok) {
                            prefs.edit().putBoolean(KEY_POWER_ON, false).putBoolean(KEY_LOCKED, true).apply()
                            finish(appCtx, "已上锁")
                        } else {
                            finish(appCtx, "上锁失败")
                        }
                    }
                    TileSegment.POWER -> if (commandId == AimaProtocol.CMD_POWER) {
                        if (ok) {
                            prefs.edit().putBoolean(KEY_POWER_ON, true).putBoolean(KEY_LOCKED, false).apply()
                            finish(appCtx, "已开启")
                        } else {
                            finish(appCtx, "开启失败")
                        }
                    }
                }
            }

            override fun onQueryStatus(json: String) {
                runCatching {
                    val o = org.json.JSONObject(json)
                    val ed = prefs.edit()
                    if (o.has("power")) ed.putBoolean(KEY_POWER_ON, o.optInt("power", 0) != 0)
                    if (o.has("lock")) ed.putBoolean(KEY_LOCKED, o.optInt("lock", 0) != 0)
                    if (o.has("battery")) {
                        val b = o.optInt("battery", -1)
                        if (b in 0..100) ed.putInt(KEY_BATTERY, b)
                    }
                    ed.apply()
                    AimaVehicleTileService.requestRefreshAll(appCtx)
                }
            }

            override fun onRssi(rssi: Int) {}
        }

        val existing = bleClient?.takeIf { it.getState() == AimaBleClient.STATE_CONNECTED }
        if (existing != null) {
            connected = true
            sendTarget(existing)
            handler.postDelayed({
                if (busy) {
                    val doneText = when (target) {
                        TileSegment.BEEP -> "响铃中"
                        TileSegment.LOCK -> {
                            prefs.edit().putBoolean(KEY_POWER_ON, false).putBoolean(KEY_LOCKED, true).apply()
                            "已上锁"
                        }
                        TileSegment.POWER -> {
                            prefs.edit().putBoolean(KEY_POWER_ON, true).putBoolean(KEY_LOCKED, false).apply()
                            "已开启"
                        }
                    }
                    finish(appCtx, doneText)
                }
            }, 900L)
        } else {
            bleClient?.disconnect()
            val c = AimaBleClient(appCtx, listener)
            bleClient = c
            c.connect(vehicle)
        }
    }

    private fun finish(appCtx: Context, tip: String) {
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        busy = false
        showBanner(appCtx, tip, 3_000L)

        val disc = Runnable {
            if (!busy) {
                bleClient?.disconnect()
                connected = false
                AimaVehicleTileService.requestRefreshAll(appCtx)
            }
        }
        disconnectRunnable = disc
        handler.postDelayed(disc, 20_000L)
    }
}
