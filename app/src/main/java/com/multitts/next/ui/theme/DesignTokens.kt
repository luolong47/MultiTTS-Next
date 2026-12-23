package com.multitts.next.ui.theme

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object FintechTypography {
    val PageTitle = TextStyle(
        fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp
    )
    val DialogTitle = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
    val CardTitle = TextStyle(
        fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold
    )
    val Body = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal)
    val BodySemiBold = Body.copy(fontWeight = FontWeight.SemiBold)
    val Subhead = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal)
    val SubheadSemiBold = Subhead.copy(fontWeight = FontWeight.SemiBold)
    val Caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal)
    val CaptionSemiBold = Caption.copy(fontWeight = FontWeight.SemiBold)
    val Label = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Normal)
    val LabelSemiBold = Label.copy(fontWeight = FontWeight.SemiBold)
    val Micro = TextStyle(fontSize = 10.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold)
    val MicroMedium = Micro.copy(fontWeight = FontWeight.Medium)
    val Pill = TextStyle(fontSize = 9.5.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold)
    val SpecTag = TextStyle(fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.Medium)
    val MonoCaption = Caption.copy(fontFamily = FontFamily.Monospace)
}

object FintechSpacing {
    val None = 0.dp
    val Xs = 4.dp
    val Sm = 8.dp
    val Md = 12.dp
    val Lg = 16.dp
    val Page = 20.dp
}

object FintechRadii {
    val Tag = 6.dp
    val Control = 12.dp
    val Row = 16.dp
    val Card = 20.dp
    val Sheet = 28.dp
    val Dialog = Sheet
    val Pill = 99.dp
}

enum class ControlSize {
    Standard, Compact;

    val iconButton get() = if (this == Compact) 32.dp else 36.dp
    val icon get() = if (this == Compact) 16.dp else 18.dp
    val searchHeight get() = if (this == Compact) 36.dp else 42.dp
    val buttonHeight get() = if (this == Compact) 36.dp else 44.dp
    val switchWidth get() = if (this == Compact) 37.dp else 46.dp
    val switchHeight get() = if (this == Compact) 22.dp else 27.dp
}

object FintechStroke {
    val Hairline = 0.5.dp
    val Outline = 1.dp
    val Strong = 2.dp
}

object FintechElevation {
    val Low = 2.dp
    val Control = 4.dp
    val Card = 6.dp
    val Popup = 10.dp
    val RaisedCard = 8.dp
    val Sheet = 14.dp
    val Dialog = 24.dp
}

object FintechDimensions {
    val TouchTarget = 48.dp
    val CompactTouchTarget = 44.dp
    val RowMenuVisual = 30.dp
    val Avatar = 40.dp
    val SmallAvatar = 24.dp
    val IconSmall = 16.dp
    val Icon = 18.dp
    val WideMenuWidth = 152.dp
    val OptionsMenuMaxHeight = 240.dp
    const val EditorHeightFraction = 0.85f
    val ListBottomPadding = FintechSpacing.Page + FintechSpacing.Xs
}

object FintechMotion {
    fun <T> Snappy(): SpringSpec<T> = spring(dampingRatio = 0.82f, stiffness = 480f)
    fun <T> Smooth(): SpringSpec<T> = spring(dampingRatio = 0.84f, stiffness = 380f)
    fun <T> Gentle(): SpringSpec<T> = spring(dampingRatio = 0.72f, stiffness = 360f)

    fun <T> QuickFade(): TweenSpec<T> = tween(100)
    fun <T> FadeIn(): TweenSpec<T> = tween(180)
    fun <T> FadeOut(): TweenSpec<T> = tween(150)
    fun <T> Startup(): TweenSpec<T> = tween(400)
    fun <T> StartupFade(): TweenSpec<T> = tween(400, easing = LinearEasing)
    fun <T> EqualizerPulse(durationMillis: Int): TweenSpec<T> = tween(durationMillis, easing = LinearEasing)

    const val PressScale = 0.96f
    const val RowPressScale = 0.985f
    const val PanelPressScale = 0.99f
    const val CheckboxEnterScale = 0.92f
    const val SwitchPressScale = 0.94f
    const val DialogEnterScale = 0.72f
    const val DialogExitScale = 0.78f
    const val MenuEnterScale = 0.84f
    const val MenuExitScale = 0.88f
}
