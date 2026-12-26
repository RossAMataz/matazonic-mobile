package com.matazonic.mobile

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// The same themes as Matazonic for TV.

data class Palette(
    val name: String,
    val bg: Color,
    val panel: Color,
    val panelHi: Color,
    val accent: Color,
    val onAccent: Color,
    val accent2: Color,
    val highlight: Color,
    val muted: Color,
    val ink: Color,
    val wordmark: Brush,
    val backdrop: Brush? = null,
    val dark: Boolean = true,
    val backdropImage: Int? = null,
)

object Themes {
    val retro = Palette(
        "Retro", Color(0xA60B0420), Color(0xFF1C0D3A), Color(0xFF2B1555),
        Color(0xFFFF2975), Color.White, Color(0xFFFF6AD5), Color(0xFF7EE8FF), Color(0xFFB7A8D6), Color.White,
        Brush.verticalGradient(0f to Color.White, 0.46f to Color(0xFF7EE8FF), 0.54f to Color(0xFFFF6AD5), 1f to Color(0xFFB94CFF)),
        backdropImage = R.drawable.bg_retro,
    )
    val dark = Palette(
        "Dark", Color(0xB8121212), Color(0xFF1F1F1F), Color(0xFF2E2E2E),
        Color(0xFFFFFFFF), Color(0xFF121212), Color(0xFFD0D0D0), Color(0xFF9EC1FF), Color(0xFFA7A7A7), Color.White,
        Brush.verticalGradient(listOf(Color.White, Color(0xFFBDBDBD))),
        backdropImage = R.drawable.bg_dark,
    )
    val light = Palette(
        "Light", Color(0xB8F3F3F7), Color(0xFFFFFFFF), Color(0xFFE3E3EC),
        Color(0xFF5B3DF5), Color.White, Color(0xFF8A2BE2), Color(0xFF5B3DF5), Color(0xFF5E5E6E), Color(0xFF15151C),
        Brush.verticalGradient(listOf(Color(0xFF5B3DF5), Color(0xFFD6336C))), dark = false,
        backdropImage = R.drawable.bg_light,
    )
    val cool = Palette(
        "Cool", Color(0xA606141F), Color(0xFF0E2433), Color(0xFF16364A),
        Color(0xFF2EC4F1), Color(0xFF00121C), Color(0xFF3DDBD9), Color(0xFF8DEBFF), Color(0xFF8FB3C4), Color.White,
        Brush.verticalGradient(listOf(Color(0xFFE6FBFF), Color(0xFF2EC4F1), Color(0xFF3DDBD9))),
        backdropImage = R.drawable.bg_cool,
    )
    val warm = Palette(
        "Warm", Color(0xA61A0F0A), Color(0xFF2A1A12), Color(0xFF3B2519),
        Color(0xFFFF8A3D), Color(0xFF1A0F0A), Color(0xFFFFC56B), Color(0xFFFFC56B), Color(0xFFC9A88F), Color(0xFFFFF4EA),
        Brush.verticalGradient(listOf(Color(0xFFFFE3B0), Color(0xFFFF8A3D), Color(0xFFE0453A))),
        backdropImage = R.drawable.bg_warm,
    )
    val glass = Palette(
        "Glass", Color(0x990E1024), Color(0x1FFFFFFF), Color(0x38FFFFFF),
        Color(0xFFFFFFFF), Color(0xFF1A1030), Color(0xFFFFD6A5), Color(0xFFFFD6A5), Color(0xFFE6DDF0), Color.White,
        Brush.verticalGradient(listOf(Color.White, Color(0xFFFFD6A5))),
        backdropImage = R.drawable.bg_glass,
    )
    val suzi = Palette(
        "Suzi Mode", Color(0xB01E1108), Color(0xCC2B1A0C), Color(0xE6452A14),
        Color(0xFFFF3E9A), Color.White, Color(0xFFF2C14E), Color(0xFFFFD27A), Color(0xFFEBD3AE), Color(0xFFFFF6E8),
        Brush.verticalGradient(listOf(Color(0xFFFFE08A), Color(0xFFF2C14E), Color(0xFFFF3E9A))),
        backdropImage = R.drawable.leopard,
    )
    val spoti = Palette(
        "Spoti", Color(0xA60C1410), Color(0xFF15241B), Color(0xFF1F3628),
        Color(0xFF1ED760), Color(0xFF07130B), Color(0xFF7CF0A6), Color(0xFFA8F5C4), Color(0xFF9DB8A6), Color.White,
        Brush.verticalGradient(listOf(Color(0xFFC8FFD9), Color(0xFF1ED760))),
        backdropImage = R.drawable.bg_spoti,
    )
    val applify = Palette(
        "Applify", Color(0xA60A0506), Color(0xFF1E0C0F), Color(0xFF3A1419),
        Color(0xFFFA2D48), Color.White, Color(0xFFFF6F7F), Color(0xFFFF9AA6), Color(0xFFBFA0A4), Color.White,
        Brush.verticalGradient(listOf(Color.White, Color(0xFFFF6F7F), Color(0xFFFA2D48))),
        backdropImage = R.drawable.bg_applify,
    )
    val bhoys = Palette(
        "Bhoys", Color(0xCC03311B), Color(0xE6064A2A), Color(0xF20A6A3C),
        Color.White, Color(0xFF00703C), Color(0xFFE8FFF1), Color(0xFF7DFFB0), Color(0xFFCDE8D8), Color.White,
        Brush.verticalGradient(listOf(Color.White, Color(0xFFB9F5CF))),
        backdropImage = R.drawable.bg_bhoys,
    )
    val xmas = Palette(
        "Xmas", Color(0xA00A1A14), Color(0xCC0F2E22), Color(0xE61F4D37),
        Color(0xFFE53935), Color.White, Color(0xFFFFC857), Color(0xFFFFD27A), Color(0xFFD6E5DA), Color.White,
        Brush.verticalGradient(listOf(Color.White, Color(0xFFFFD27A), Color(0xFFE53935))),
        backdropImage = R.drawable.xmas,
    )
    /** A game-show dungeon: slime green and loot gold in the torchlight. */
    val dungeon = Palette(
        "Loot Run", Color(0xB00D0B14), Color(0xFF1C1826), Color(0xFF302740),
        Color(0xFF8CF53C), Color(0xFF0D1605), Color(0xFFFFC53D), Color(0xFFFFD873), Color(0xFFB9B0CC), Color.White,
        Brush.verticalGradient(listOf(Color(0xFFFFF0B0), Color(0xFFFFC53D), Color(0xFF8CF53C))),
        backdropImage = R.drawable.bg_dungeon,
    )
    /** Rust-red canyons under a gold sky. */
    val redplanet = Palette(
        "Red Dawn", Color(0xB8140506), Color(0xFF2A0C0C), Color(0xFF451413),
        Color(0xFFE5342B), Color.White, Color(0xFFF0B94A), Color(0xFFFFCF70), Color(0xFFD6AEA2), Color(0xFFFFF5EC),
        Brush.verticalGradient(listOf(Color(0xFFFFE9B8), Color(0xFFF0B94A), Color(0xFFE5342B))),
        backdropImage = R.drawable.bg_redplanet,
    )
    /** Roses and briars by starlight. */
    val thorns = Palette(
        "Thorns & Stars", Color(0x990A0A1E), Color(0xFF161534), Color(0xFF262350),
        Color(0xFFD9507F), Color(0xFF14060D), Color(0xFFB7A2FF), Color(0xFFD5C8FF), Color(0xFFB3B0D2), Color.White,
        Brush.verticalGradient(listOf(Color.White, Color(0xFFD5C8FF), Color(0xFFF08BAE))),
        backdropImage = R.drawable.bg_thorns,
    )

    val all = listOf(retro, dark, light, cool, warm, glass, suzi, spoti, applify, bhoys, xmas, dungeon, redplanet, thorns)
    fun byName(name: String) = all.firstOrNull { it.name == name } ?: retro
}
