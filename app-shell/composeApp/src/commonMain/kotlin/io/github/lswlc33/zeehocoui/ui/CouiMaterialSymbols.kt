package io.github.lswlc33.zeehocoui.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Material Symbols（Outlined 风格）按名直转的 Compose 图标；路径取自官方
 * google/material-design-icons symbols/web/<name>/materialsymbolsoutlined/<name>_24px.svg
 * （2026-11-28 版本），逐字节未改写，只把「0 -960 960 960」视口整组平移进 ImageVector
 * 的 0..960 视口。VehicleScooter 是单独绘制的固定 24dp 车辆侧影。
 * 颜色由调用方 tint 注入，这里不给默认语义色。
 */
public object CouiMaterialSymbols {
    private const val VIEWPORT = 960f

    /** Seated electric scooter: equal wheels, low footboard, seat, fork and handlebar. */
    val VehicleScooter: ImageVector by lazy {
        ImageVector.Builder(
            name = "CouiMaterialSymbols.VehicleScooter",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Both wheels have radius 2.6; fixed cubic coordinates avoid SVG parsing.
                moveTo(7.6f, 17.5f)
                curveTo(7.6f, 18.936f, 6.436f, 20.1f, 5f, 20.1f)
                curveTo(3.564f, 20.1f, 2.4f, 18.936f, 2.4f, 17.5f)
                curveTo(2.4f, 16.064f, 3.564f, 14.9f, 5f, 14.9f)
                curveTo(6.436f, 14.9f, 7.6f, 16.064f, 7.6f, 17.5f)
                close()
                moveTo(21.6f, 17.5f)
                curveTo(21.6f, 18.936f, 20.436f, 20.1f, 19f, 20.1f)
                curveTo(17.564f, 20.1f, 16.4f, 18.936f, 16.4f, 17.5f)
                curveTo(16.4f, 16.064f, 17.564f, 14.9f, 19f, 14.9f)
                curveTo(20.436f, 14.9f, 21.6f, 16.064f, 21.6f, 17.5f)
                close()

                // Rear body drops into the footboard, leaving the step-through opening clear.
                moveTo(2.9f, 14f)
                curveTo(3.6f, 12.5f, 4.8f, 11.75f, 6.3f, 11.75f)
                horizontalLineTo(8.75f)
                lineTo(10.25f, 15.25f)
                horizontalLineTo(14.5f)
                lineTo(17.3f, 9.25f)
                moveTo(3.75f, 9.75f)
                horizontalLineTo(9.5f)
                moveTo(6.5f, 9.75f)
                verticalLineTo(11.75f)

                moveTo(14f, 5.5f)
                horizontalLineTo(16.5f)
                lineTo(19f, 17.5f)
            }
        }.build()
    }

    private fun symbol(name: String, vararg paths: String): ImageVector = ImageVector.Builder(
        name = "CouiMaterialSymbols.$name",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = VIEWPORT,
        viewportHeight = VIEWPORT,
    ).apply {
        // 官方视口是 y ∈ [-960, 0]，整组下移 960 对齐 0..960；路径数据保持原样。
        group(translationX = 0f, translationY = VIEWPORT) {
            for (data in paths) addPath(
                pathData = addPathNodes(data),
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            )
        }
    }.build()

    val BikeScooter: ImageVector by lazy { symbol("BikeScooter", "M0-200v-80h164q11-68 56.5-119T332-470l-58-250H120v-80h154q27 0 49.5 17.5T352-738l78 338h-30q-66 0-113 47t-47 113v40H0Zm400 80q-50 0-85-35t-35-85q0-50 35-85t85-35q50 0 85 35t35 85q0 50-35 85t-85 35Zm0-80q17 0 28.5-11.5T440-240q0-17-11.5-28.5T400-280q-17 0-28.5 11.5T360-240q0 17 11.5 28.5T400-200Zm360-40q-72 0-126.5-44.5T564-400h-94l-18-80h112q5-23 13.5-43t22.5-37H434l-18-80h226l-44-120H494v-80h104q26 0 46.5 14t29.5 38l54 146h32q83 0 141.5 58.5T960-442q0 85-58.5 143.5T760-240Zm0-80q51 0 85.5-35t34.5-85q0-51-34.5-85.5T760-560h-4l40 106-76 28-38-106q-20 17-31 40t-11 52q0 50 34.5 85t85.5 35Zm-360 80Zm360-200Z") }
    val Settings: ImageVector by lazy { symbol("Settings", "m370-80-16-128q-13-5-24.5-12T307-235l-119 50L78-375l103-78q-1-7-1-13.5v-27q0-6.5 1-13.5L78-585l110-190 119 50q11-8 23-15t24-12l16-128h220l16 128q13 5 24.5 12t22.5 15l119-50 110 190-103 78q1 7 1 13.5v27q0 6.5-2 13.5l103 78-110 190-118-50q-11 8-23 15t-24 12L590-80H370Zm70-80h79l14-106q31-8 57.5-23.5T639-327l99 41 39-68-86-65q5-14 7-29.5t2-31.5q0-16-2-31.5t-7-29.5l86-65-39-68-99 42q-22-23-48.5-38.5T533-694l-13-106h-79l-14 106q-31 8-57.5 23.5T321-633l-99-41-39 68 86 64q-5 15-7 30t-2 32q0 16 2 31t7 30l-86 65 39 68 99-42q22 23 48.5 38.5T427-266l13 106Zm42-180q58 0 99-41t41-99q0-58-41-99t-99-41q-59 0-99.5 41T342-480q0 58 40.5 99t99.5 41Zm-2-140Z") }
    val ConversionPath: ImageVector by lazy { symbol("ConversionPath", "M760-120q-39 0-70-22.5T647-200H440q-66 0-113-47t-47-113q0-66 47-113t113-47h80q33 0 56.5-23.5T600-600q0-33-23.5-56.5T520-680H313q-13 35-43.5 57.5T200-600q-50 0-85-35t-35-85q0-50 35-85t85-35q39 0 69.5 22.5T313-760h207q66 0 113 47t47 113q0 66-47 113t-113 47h-80q-33 0-56.5 23.5T360-360q0 33 23.5 56.5T440-280h207q13-35 43.5-57.5T760-360q50 0 85 35t35 85q0 50-35 85t-85 35ZM200-680q17 0 28.5-11.5T240-720q0-17-11.5-28.5T200-760q-17 0-28.5 11.5T160-720q0 17 11.5 28.5T200-680Z") }
    val Key: ImageVector by lazy { symbol("Key", "M280-400q-33 0-56.5-23.5T200-480q0-33 23.5-56.5T280-560q33 0 56.5 23.5T360-480q0 33-23.5 56.5T280-400Zm0 160q-100 0-170-70T40-480q0-100 70-170t170-70q67 0 121.5 33t86.5 87h352l120 120-180 180-80-60-80 60-85-60h-47q-32 54-86.5 87T280-240Zm0-80q56 0 98.5-34t56.5-86h125l58 41 82-61 71 55 75-75-40-40H435q-14-52-56.5-86T280-640q-66 0-113 47t-47 113q0 66 47 113t113 47Z") }
    val CarGear: ImageVector by lazy { symbol("CarGear", "M160-120q-17 0-28.5-11.5T120-160v-320l84-240q6-18 21.5-29t34.5-11h223q-2 10-2.5 19.5T480-720q0 11 .5 20.5T483-680H274l-42 120h309q33 37 79 58.5T720-480H200v200h560v-204q21-4 41-11t39-18v353q0 17-11.5 28.5T800-120h-40q-17 0-28.5-11.5T720-160v-40H240v40q0 17-11.5 28.5T200-120h-40Zm533-440-11-47q-11-4-21.5-10T641-631l-46 15-27-46 35-34q-2-12-2-24t2-24l-35-32 27-46 45 13q9-8 19.5-14t22.5-10l11-47h53l12 46q12 5 22.5 11t19.5 14l45-13 27 46-34 32q2 12 2.5 24.5T838-695l34 32-26 46-46-14q-9 8-20 14t-22 10l-12 47h-53Zm27-100q25 0 42.5-17.5T780-720q0-25-17.5-42.5T720-780q-25 0-42.5 17.5T660-720q0 25 17.5 42.5T720-660ZM200-480v200-200Zm100 160q25 0 42.5-17.5T360-380q0-25-17.5-42.5T300-440q-25 0-42.5 17.5T240-380q0 25 17.5 42.5T300-320Zm360 0q25 0 42.5-17.5T720-380q0-25-17.5-42.5T660-440q-25 0-42.5 17.5T600-380q0 25 17.5 42.5T660-320Z") }
    val AssistantNavigation: ImageVector by lazy { symbol("AssistantNavigation", "m319-280 161-73 161 73 15-15-176-425-176 425 15 15ZM480-80q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q134 0 227-93t93-227q0-134-93-227t-227-93q-134 0-227 93t-93 227q0 134 93 227t227 93Zm0-320Z") }
    val ShieldLock: ImageVector by lazy { symbol("ShieldLock", "M480-80q-139-35-229.5-159.5T160-516v-244l320-120 320 120v244q0 152-90.5 276.5T480-80Zm0-84q104-33 172-132t68-220v-189l-240-90-240 90v189q0 121 68 220t172 132Zm0-316Zm-80 160h160q17 0 28.5-11.5T600-360v-120q0-17-11.5-28.5T560-520v-40q0-33-23.5-56.5T480-640q-33 0-56.5 23.5T400-560v40q-17 0-28.5 11.5T360-480v120q0 17 11.5 28.5T400-320Zm40-200v-40q0-17 11.5-28.5T480-600q17 0 28.5 11.5T520-560v40h-80Z") }
    val Accessible: ImageVector by lazy { symbol("Accessible", "M480-720q-33 0-56.5-23.5T400-800q0-33 23.5-56.5T480-880q33 0 56.5 23.5T560-800q0 33-23.5 56.5T480-720ZM680-80v-200H480q-33 0-56.5-23.5T400-360v-240q0-33 23.5-56.5T480-680q24 0 41.5 10.5T559-636q55 66 99.5 90.5T760-520v80q-53 0-107-23t-93-55v138h120q33 0 56.5 23.5T760-300v220h-80Zm-280 0q-83 0-141.5-58.5T200-280q0-72 45.5-127T360-476v82q-35 14-57.5 44.5T280-280q0 50 35 85t85 35q39 0 69.5-22.5T514-240h82q-14 69-69 114.5T400-80Z") }
    val Lightstrip: ImageVector by lazy { symbol("Lightstrip", "M200-80q-50 0-85-35t-35-85v-200q0-32 20.5-57t50.5-37l270-106H80v-280h680q50 0 85 35t35 85v224q0 38-21.5 69T801-423l-174 63h253v280H200Zm0-80h600v-120H200q-11 0-20.5-1.5T160-286v86q0 17 11.5 28.5T200-160Zm600-513v-87q0-17-11.5-28.5T760-800H160v120h600q11 0 20.5 2t19.5 5ZM200-360h192l381-138q12-5 19.5-15t7.5-23v-24q0-17-11.5-28.5T760-600H642L180-420q-8 3-14 9.5t-6 14.5q0 16 12 26t28 10Zm48.5-358.5Q240-727 240-740t8.5-21.5Q257-770 270-770t21.5 8.5Q300-753 300-740t-8.5 21.5Q283-710 270-710t-21.5-8.5Zm0 520Q240-207 240-220t8.5-21.5Q257-250 270-250t21.5 8.5Q300-233 300-220t-8.5 21.5Q283-190 270-190t-21.5-8.5Zm40-190Q280-397 280-410t8.5-21.5Q297-440 310-440t21.5 8.5Q340-423 340-410t-8.5 21.5Q323-380 310-380t-21.5-8.5Zm170-330Q450-727 450-740t8.5-21.5Q467-770 480-770t21.5 8.5Q510-753 510-740t-8.5 21.5Q493-710 480-710t-21.5-8.5Zm0 270Q450-457 450-470t8.5-21.5Q467-500 480-500t21.5 8.5Q510-483 510-470t-8.5 21.5Q493-440 480-440t-21.5-8.5Zm0 250Q450-207 450-220t8.5-21.5Q467-250 480-250t21.5 8.5Q510-233 510-220t-8.5 21.5Q493-190 480-190t-21.5-8.5Zm160-310Q610-517 610-530t8.5-21.5Q627-560 640-560t21.5 8.5Q670-543 670-530t-8.5 21.5Q653-500 640-500t-21.5-8.5Zm50-210Q660-727 660-740t8.5-21.5Q677-770 690-770t21.5 8.5Q720-753 720-740t-8.5 21.5Q703-710 690-710t-21.5-8.5Zm0 520Q660-207 660-220t8.5-21.5Q677-250 690-250t21.5 8.5Q720-233 720-220t-8.5 21.5Q703-190 690-190t-21.5-8.5Z") }
    val TireRepair: ImageVector by lazy { symbol("TireRepair", "M760-640q-17 0-28.5-11.5T720-680q0-8 3.5-15.5T732-708q12-12 55-27l43-15q-8 23-15 43-6 17-13.5 33T788-652q-5 5-12.5 8.5T760-640ZM160-120q-33 0-56.5-23.5T80-200v-560q0-33 23.5-56.5T160-840h240q33 0 56.5 23.5T480-760v327q9-3 19-5t21-2q50 0 85 35t35 85v80q0 17 11.5 28.5T680-200q17 0 28.5-11.5T720-240v-200h-40v-57q-54-23-87-72t-33-111q0-83 58.5-141.5T760-880q83 0 141.5 58.5T960-680q0 62-33 111t-87 72v57h-40v200q0 50-35 85t-85 35q-50 0-85-35t-35-85v-80q0-17-11.5-28.5T520-360q-17 0-28.5 11.5T480-320v120q0 33-23.5 56.5T400-120H160Zm600-440q50 0 85-35t35-85q0-50-35-85t-85-35q-50 0-85 35t-35 85q0 50 35 85t85 35ZM160-200h240v-80l-80 80v-113l80-80v-87l-80 80v-113l80-80v-87l-80 80v-113l47-47H193l47 47v113l-80-80v87l80 80v113l-80-80v87l80 80v113l-80-80v80Zm120-280Z") }
    val Speed4Progress: ImageVector by lazy { symbol("Speed4Progress", "M375-280q-43-38-55.5-96.5T343-486q23-33 64-84t89-110h-16q-117 0-198.5 81.5T200-400q0 32 5.5 62.5T227-280h148ZM204-160q-22 0-40.5-9.5T134-198q-26-47-40-97.5T80-400q0-83 31.5-156T197-683q54-54 127-85.5T480-800q23 0 46 3t46 8l-53 72q-10-2-19.5-2.5T480-720q-134 0-227 93t-93 227q0 42 11.5 82.5T204-240h551q22-36 33-77t11-83q0-66-25.5-126T700-631l21-87q75 57 116.5 140.5T879-400q1 54-13 105t-41 97q-11 19-29.5 28.5T755-160H204Zm243-168q32 14 64.5 1.5T554-372q29-97 52.5-194T649-762q-63 79-122.5 159T409-440q-20 29-8 63t46 49Zm32-73Z") }
    val EvStation: ImageVector by lazy { symbol("EvStation", "m340-200 100-160h-60v-120L280-320h60v120ZM240-560h240v-200H240v200Zm0 360h240v-280H240v280Zm-80 80v-640q0-33 23.5-56.5T240-840h240q33 0 56.5 23.5T560-760v280h50q29 0 49.5 20.5T680-410v185q0 17 14 31t31 14q18 0 31.5-14t13.5-31v-375h-10q-17 0-28.5-11.5T720-640v-80h20v-60h40v60h40v-60h40v60h20v80q0 17-11.5 28.5T840-600h-10v375q0 42-30.5 73.5T725-120q-43 0-74-31.5T620-225v-185q0-5-2.5-7.5T610-420h-50v300H160Zm320-80H240h240Z") }
}
