package com.nanji.comfyworkbench.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* 由 tools/gen_tokens.py 从 design/tokens.json 生成，请勿手改。 */

internal object WbColorTokens {
    object Light {
        val Bg = Color(0xFFF2F2F7)
        val PageTop = Color(0xFFF8F8FC)
        val Surface = Color(0xFFFFFFFF)
        val Surface2 = Color(0xFFF7F7FA)
        val Surface3 = Color(0xFFECECF0)
        val Line = Color(0x243C3C43)
        val LineStrong = Color(0x383C3C43)
        val Text = Color(0xFF111114)
        val Text2 = Color(0xFF62626A)
        val Text3 = Color(0xFF92929A)
        val TextStrong = Color(0xFF383840)
        val Primary = Color(0xFF0A7CFF)
        val PrimaryDeep = Color(0xFF0067E6)
        val PrimarySoft = Color(0xFFE9F3FF)
        val PrimaryInk = Color(0xFF174B96)
        val Ok = Color(0xFF2DB65C)
        val OkSoft = Color(0xFFE9F8EE)
        val OkInk = Color(0xFF167C3B)
        val Warn = Color(0xFFF08B21)
        val WarnSoft = Color(0xFFFFF3E5)
        val WarnInk = Color(0xFF91530D)
        val Danger = Color(0xFFFF453A)
        val DangerSoft = Color(0xFFFFF0EF)
        val DangerInk = Color(0xFFC62D25)
        val Purple = Color(0xFF625BF6)
        val PurpleSoft = Color(0xFFEEEDFF)
        val PurpleInk = Color(0xFF5149D2)
        val Fill = Color(0xFFEFEFF3)
        val FillStrong = Color(0xFFE9E9EE)
        val Sheet = Color(0xFFF8F8FB)
        val Scrim = Color(0x61101218)
        val Handle = Color(0xFFC7C7CC)
        val Track = Color(0xFFE8EDF5)
        val Placeholder = Color(0xFFA0A0A8)
        val ChipSelectedBg = Color(0xFF111114)
        val ChipSelectedFg = Color(0xFFFFFFFF)
        val SegmentPill = Color(0xFFFFFFFF)
        val SwitchOff = Color(0xFFD1D1D6)
        val FrostTop = Color(0xFFFFFFFF)
        val FrostBottom = Color(0xFFFDFDFF)
        val LgTint = Color(0x52FFFFFF)
        val LgStrong = Color(0x75FFFFFF)
        val LgEdge = Color(0xF2FFFFFF)
        val LgStroke = Color(0xA8FFFFFF)
        val LgSpec = Color(0xBDFFFFFF)
        val LgCaustic = Color(0x52FFFFFF)
        val LgChromaL = Color(0x33FF5C48)
        val LgChromaR = Color(0x3D4696FF)
    }

    object Dark {
        val Bg = Color(0xFF0F0F12)
        val PageTop = Color(0xFF17171B)
        val Surface = Color(0xFF1C1C1E)
        val Surface2 = Color(0xFF242428)
        val Surface3 = Color(0xFF303036)
        val Line = Color(0x2EFFFFFF)
        val LineStrong = Color(0x47FFFFFF)
        val Text = Color(0xFFF2F2F7)
        val Text2 = Color(0xFFA1A1AA)
        val Text3 = Color(0xFF7C7C86)
        val TextStrong = Color(0xFFE5E5EA)
        val Primary = Color(0xFF3D9BFF)
        val PrimaryDeep = Color(0xFF66B6FF)
        val PrimarySoft = Color(0xFF152A44)
        val PrimaryInk = Color(0xFF8CC4FF)
        val Ok = Color(0xFF34C759)
        val OkSoft = Color(0xFF17331F)
        val OkInk = Color(0xFF4CD97B)
        val Warn = Color(0xFFFF9F0A)
        val WarnSoft = Color(0xFF3A2A16)
        val WarnInk = Color(0xFFFFB454)
        val Danger = Color(0xFFFF5B50)
        val DangerSoft = Color(0xFF3A1E1C)
        val DangerInk = Color(0xFFFF6961)
        val Purple = Color(0xFF8B85FF)
        val PurpleSoft = Color(0xFF24224A)
        val PurpleInk = Color(0xFFA9A4FF)
        val Fill = Color(0xFF2E2E33)
        val FillStrong = Color(0xFF35353B)
        val Sheet = Color(0xFF1C1C20)
        val Scrim = Color(0x99000000)
        val Handle = Color(0xFF4A4A52)
        val Track = Color(0xFF2E3038)
        val Placeholder = Color(0xFF7E7E88)
        val ChipSelectedBg = Color(0xFFE5E5EA)
        val ChipSelectedFg = Color(0xFF111114)
        val SegmentPill = Color(0xFF3A3A40)
        val SwitchOff = Color(0xFF3A3A40)
        val FrostTop = Color(0xFF232327)
        val FrostBottom = Color(0xFF1C1C20)
        val LgTint = Color(0x7542485A)
        val LgStrong = Color(0xA34E566A)
        val LgEdge = Color(0x7AFFFFFF)
        val LgStroke = Color(0x38FFFFFF)
        val LgSpec = Color(0x42FFFFFF)
        val LgCaustic = Color(0x24FFFFFF)
        val LgChromaL = Color(0x33FF6050)
        val LgChromaR = Color(0x3D5AA0FF)
    }
}

internal object WbSpacing {
    val Space1 = 4.dp
    val Space2 = 8.dp
    val Space3 = 12.dp
    val Space4 = 16.dp
    val Space5 = 20.dp
    val Space6 = 24.dp
    val Space7 = 32.dp
}

internal object WbRadius {
    val Sm = 10.dp
    val Md = 14.dp
    val Lg = 18.dp
    val Xl = 22.dp
    val Pill = 999.dp
}

internal object WbTypeTokens {
    val DisplaySize = 28.sp
    val DisplayLineHeight = 34.sp
    const val DisplayWeight = 800
    val TitleSize = 20.sp
    val TitleLineHeight = 26.sp
    const val TitleWeight = 700
    val HeadlineSize = 15.sp
    val HeadlineLineHeight = 20.sp
    const val HeadlineWeight = 700
    val BodySize = 14.sp
    val BodyLineHeight = 22.sp
    const val BodyWeight = 400
    val CalloutSize = 12.5.sp
    val CalloutLineHeight = 18.sp
    const val CalloutWeight = 400
    val CaptionSize = 11.sp
    val CaptionLineHeight = 15.sp
    const val CaptionWeight = 500
    val MonoSize = 12.sp
    val MonoLineHeight = 18.sp
    const val MonoWeight = 400
}

internal object WbMotionTokens {
    const val FastMs = 140
    const val BaseMs = 220
    const val SpringDamping = 0.5f
    const val SpringStiffness = 300f
}
