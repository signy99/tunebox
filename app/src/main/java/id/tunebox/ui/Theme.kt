package id.tunebox.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import id.tunebox.data.Prefs

/** Tiga tema Tunebox 1.0 (pilihan boss 18 Des 2026). */
enum class ThemeKind(val id: String, val label: String, val desc: String) {
    ELEGAN("elegan", "Premium Dark Elegan", "Charcoal + platinum, aksen ice blue"),
    GLASS("glass", "Glass Blur", "Cover lagu jadi latar blur, kartu kaca, aksen emas"),
    MINIMAL("minimal", "Minimal Putih", "Terang bersih, aksen teal"),
}

data class Palette(
    val bg: Color, val surface1: Color, val surface2: Color,
    val accent: Color, val accent2: Color,
    val textHi: Color, val textLo: Color, val outline: Color,
    val dark: Boolean, val serifTitle: Boolean, val glass: Boolean,
    // 1.0.1: permukaan kartu/chip eksplisit per tema supaya tidak ada
    // lagi warna bawaan Material (chip ungu lavender di screenshot boss).
    val card: Color, val chipBg: Color, val chipSelectedBg: Color,
    val chipSelectedFg: Color, val onAccent: Color,
    // 1.0.5: permukaan popup/dialog WAJIB buram (opaque) di semua tema.
    // Efek glass hanya kartu di layar; dialog translusen membuat teks
    // latar tembus dan tidak terbaca (bukti screenshot boss 18 Des).
    val dialogBg: Color,
)

// Elegan revisi boss 18 Des: BUKAN gold/cokelat/serif royal.
// Charcoal netral + platinum silver + satu aksen ice blue redup.
private val ELEGAN = Palette(
    bg = Color(0xFF0B0D0F), surface1 = Color(0xFF151A1F), surface2 = Color(0xFF1E242B),
    accent = Color(0xFF7FA8C9), accent2 = Color(0xFFE8ECF1),
    textHi = Color(0xFFE8ECF1), textLo = Color(0xFF98A2AD), outline = Color(0xFF2A313A),
    dark = true, serifTitle = false, glass = false,
    card = Color(0xFF151A1F), chipBg = Color(0xFF1A2027),
    chipSelectedBg = Color(0xFFB9CFE2), chipSelectedFg = Color(0xFF0B141C),
    onAccent = Color(0xFF0B141C), dialogBg = Color(0xFF171C22),
)
// Glass revisi boss 18 Des: monokrom netral, BUKAN pelangi. Satu aksen
// teal lembut hanya status aktif/seek/toggle.
private val GLASS = Palette(
    // Latar abu netral bergradasi (lihat AppBackground), kartu kaca
    // putih translusen di atasnya — bukan hitam flat.
    bg = Color(0xFF14100E), surface1 = Color(0x2EFFFFFF), surface2 = Color(0x1FFFFFFF),
    accent = Color(0xFFF2B04E), accent2 = Color(0xFFFFC978),
    textHi = Color(0xFFFFFFFF), textLo = Color(0xFFD8D2CC), outline = Color(0x40FFFFFF),
    dark = true, serifTitle = false, glass = true,
    card = Color(0x2BFFFFFF), chipBg = Color(0x26FFFFFF),
    chipSelectedBg = Color(0xFFF2B04E), chipSelectedFg = Color(0xFF1A1206),
    onAccent = Color(0xFF1A1206), dialogBg = Color(0xFF1C1F24),
)
private val MINIMAL = Palette(
    bg = Color(0xFFFFFFFF), surface1 = Color(0xFFFFFFFF), surface2 = Color(0xFFF4F5F6),
    accent = Color(0xFF14B8A6), accent2 = Color(0xFF0E7C86),
    textHi = Color(0xFF111111), textLo = Color(0xFF6E7276), outline = Color(0xFFE7E9EA),
    dark = false, serifTitle = false, glass = false,
    card = Color(0xFFFFFFFF), chipBg = Color(0xFFFFFFFF),
    chipSelectedBg = Color(0xFF111111), chipSelectedFg = Color(0xFFFFFFFF),
    onAccent = Color(0xFFFFFFFF), dialogBg = Color(0xFFFFFFFF),
)

object TuneTheme {
    var kind by mutableStateOf(ThemeKind.ELEGAN)
        private set

    val palette: Palette get() = when (kind) {
        ThemeKind.ELEGAN -> ELEGAN
        ThemeKind.GLASS -> GLASS
        ThemeKind.MINIMAL -> MINIMAL
    }

    fun load() {
        kind = ThemeKind.entries.firstOrNull { it.id == Prefs.themeId } ?: ThemeKind.ELEGAN
    }

    fun set(k: ThemeKind) {
        kind = k
        Prefs.themeId = k.id
    }
}

// Warna global dari palet aktif; dibaca saat komposisi sehingga ganti
// tema menggambar ulang seluruh UI.
val Bg: Color get() = TuneTheme.palette.bg
val Surface1: Color get() = TuneTheme.palette.surface1
val Surface2: Color get() = TuneTheme.palette.surface2
val Accent: Color get() = TuneTheme.palette.accent
val Accent2: Color get() = TuneTheme.palette.accent2
val TextHi: Color get() = TuneTheme.palette.textHi
val TextLo: Color get() = TuneTheme.palette.textLo
val Outline: Color get() = TuneTheme.palette.outline
val CardBg: Color get() = TuneTheme.palette.card
val ChipBg: Color get() = TuneTheme.palette.chipBg
val ChipSelectedBg: Color get() = TuneTheme.palette.chipSelectedBg
val ChipSelectedFg: Color get() = TuneTheme.palette.chipSelectedFg
val OnAccent: Color get() = TuneTheme.palette.onAccent
val DialogBg: Color get() = TuneTheme.palette.dialogBg

/** Aksen emas badge kualitas audio (mockup 1.1.0 disetujui boss). */
val GoldBadge = Color(0xFFE8B84B)

val TitleFont: FontFamily
    get() = if (TuneTheme.palette.serifTitle) FontFamily.Serif else FontFamily.Default

@Composable
fun TuneboxTheme(content: @Composable () -> Unit) {
    val p = TuneTheme.palette
    val base = if (p.dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = p.accent, onPrimary = p.onAccent,
        primaryContainer = p.chipSelectedBg, onPrimaryContainer = p.chipSelectedFg,
        secondary = p.accent, onSecondary = p.onAccent,
        secondaryContainer = p.chipSelectedBg, onSecondaryContainer = p.chipSelectedFg,
        tertiary = p.accent, onTertiary = p.onAccent,
        tertiaryContainer = p.chipSelectedBg, onTertiaryContainer = p.chipSelectedFg,
        background = p.bg, onBackground = p.textHi, surface = p.dialogBg,
        onSurface = p.textHi, surfaceVariant = p.dialogBg,
        onSurfaceVariant = p.textLo, outline = p.outline,
        outlineVariant = p.outline,
        surfaceContainer = p.dialogBg, surfaceContainerHigh = p.dialogBg,
        surfaceContainerHighest = p.dialogBg, surfaceContainerLow = p.dialogBg,
        surfaceContainerLowest = p.dialogBg, surfaceBright = p.dialogBg,
        surfaceDim = p.dialogBg, scrim = Color.Black.copy(alpha = 0.7f),
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
