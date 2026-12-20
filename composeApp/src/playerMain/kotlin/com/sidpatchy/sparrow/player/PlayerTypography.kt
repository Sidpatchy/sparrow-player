package com.sidpatchy.sparrow.player

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import org.jetbrains.compose.resources.Font

@Composable
internal fun playerTypography(): Typography {
    val inter = FontFamily(
        Font(Res.font.inter_regular, FontWeight.Normal),
        Font(Res.font.inter_medium, FontWeight.Medium),
        Font(Res.font.inter_semibold, FontWeight.SemiBold),
        Font(Res.font.inter_bold, FontWeight.Bold),
    )
    return remember(inter) {
        Typography(
            fontFamily = inter,
            bodyLarge = TextStyle(fontFamily = inter, fontSize = 17.sp, lineHeight = 22.sp),
            bodyMedium = TextStyle(fontFamily = inter, fontSize = 15.sp, lineHeight = 20.sp),
            bodySmall = TextStyle(fontFamily = inter, fontSize = 11.sp, lineHeight = 14.sp),
        )
    }
}
