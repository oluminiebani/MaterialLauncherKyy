package com.kyy.launcher

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.max
import kotlin.math.min

/**
 * Liquid Glass: одна настройка. refract (0..100) задаёт силу всего эффекта сразу: изгиб обоев на кромке,
 * лёгкую радужную окантовку и «жидкое» искажение внутри. Блики, ширина линзы, насыщенность и свет подобраны
 * один раз и не настраиваются. Вторая настройка, прозрачность, живёт отдельно (через альфу подкраски).
 */
class LiquidParams(val edge: Int, val bend: Int, val refract: Int)

/** Тема «Liquid Glass»: всё в стекле, без плашек Material. */
fun glassUi() = prefs.uiStyle == "glass"

/** Подложка внутренних плиток на стеклянных панелях; в Material остаётся цвет темы. */
fun glassFill(c: Color): Color = if (glassUi()) Color.White.copy(alpha = .12f) else c

fun folderLiquid() = LiquidParams(prefs.glassEdge, prefs.glassBend, if (prefs.glassRefractOn) prefs.glassRefract else 0)

fun dockLiquid() = folderLiquid()

/** Шейдер использует RuntimeShader, он есть с Android 13. */
fun liquidSupported() = Build.VERSION.SDK_INT >= 33

/**
 * AGSL: плашка со скруглёнными углами. У кромки обои «загибаются» как через толстую линзу (точка выборки
 * смещается вдоль нормали), каждый цвет чуть по-своему, внутри плавная волна, середина слегка увеличена.
 * Поверх: тонкая светлая кромка по всему контуру, яркие блики сверху-слева и снизу-справа, мягкий блик сверху.
 */
private const val LIQUID_AGSL = """
uniform shader wall;
uniform float2 size;
uniform float2 origin;
uniform float2 off;
uniform float scl;
uniform float radius;
uniform float edge;   // размытие у краёв, 0..1
uniform float bend;   // деформация (изгиб) объектов у краёв, 0..1
uniform float fx;     // рефракция: радужная кайма, увеличение, жидкая волна; 0 = выключена
uniform float bevel;
uniform float dens;
uniform float4 tint;

float sdRR(float2 p, float2 hs, float r) {
    float2 q = abs(p) - hs + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}

float3 W(float2 sp) {
    return float3(wall.eval((sp - off) / scl).rgb);
}

float3 B(float2 sp, float rad) {
    float3 c = W(sp) * 2.0;
    c += W(sp + float2(rad, 0.0));
    c += W(sp - float2(rad, 0.0));
    c += W(sp + float2(0.0, rad));
    c += W(sp - float2(0.0, rad));
    return c / 6.0;
}

half4 main(float2 fc) {
    float2 hs = size * 0.5;
    float2 p = fc - hs;
    float rr = min(radius, min(hs.x, hs.y));
    float sd = sdRR(p, hs, rr);
    float d = max(-sd, 0.0);

    float e = 1.0;
    float2 g = float2(
        sdRR(p + float2(e, 0.0), hs, rr) - sdRR(p - float2(e, 0.0), hs, rr),
        sdRR(p + float2(0.0, e), hs, rr) - sdRR(p - float2(0.0, e), hs, rr));
    float gl = length(g);
    float2 n = gl > 0.0001 ? g / gl : float2(0.0, -1.0);

    // профиль линзы: 1 на кромке, 0 в глубине
    float t = clamp(1.0 - d / bevel, 0.0, 1.0);
    float prof = pow(t * t * (3.0 - 2.0 * t), 1.4);

    float2 sp = origin + fc;
    float2 center = origin + hs;
    // рефракция включена: середина увеличена, внутри плавная жидкая волна
    sp = center + (sp - center) * (1.0 - 0.30 * fx * (1.0 - prof));
    float k = 1.0 / dens;
    float2 w = float2(
        sin(fc.y * k * 0.034 + sin(fc.x * k * 0.021) * 2.2),
        cos(fc.x * k * 0.030 + sin(fc.y * k * 0.019) * 2.2));
    sp += w * fx * 20.0 * dens * (0.5 + 0.5 * (1.0 - prof));

    // изгиб и размытие только у краёв; в глубине картинка без искажений и без размытия
    float amt = bevel * (0.9 * bend + 0.8 * fx) * prof;
    float frost = 6.0 * edge * dens * prof;
    float3 col;
    if (fx > 0.001) {
        // радужное расщепление цветов на кромке
        float dd = fx * (amt * 0.18 + 2.5 * dens * prof);
        col = float3(
            B(sp + n * (amt + dd), frost).r,
            B(sp + n * amt, frost).g,
            B(sp + n * (amt - dd), frost).b);
    } else {
        col = B(sp + n * amt, frost);
    }

    // насыщенность и контраст только ближе к краю, середина остаётся как есть
    float l = dot(col, float3(0.299, 0.587, 0.114));
    float3 graded = mix(float3(l), col, 1.35);
    graded = (graded - 0.5) * 1.12 + 0.53;
    col = mix(col, graded, prof * 0.8);
    col = mix(col, tint.rgb, tint.a);

    // свет сверху-слева: тонкая кромка по всему контуру, ярче по свету и в противоположном углу
    float ndl = dot(n, normalize(float2(-0.7, -0.7)));
    float ln = exp(-d / (1.1 * dens));
    float wide = exp(-d / (bevel * 0.30));
    float s1 = pow(max(ndl, 0.0), 2.2);
    float s2 = pow(max(-ndl, 0.0), 2.2) * 0.7;
    float rim = ln * (0.35 + 0.9 * (s1 + s2));
    float glow = (s1 * 0.5 + s2 * 0.35) * wide * 0.28;
    // тёмный край линзы чуть глубже кромки
    float dk = (d - bevel * 0.22) / (bevel * 0.12);
    float inner = exp(-0.5 * dk * dk);
    col *= 1.0 - 0.28 * inner * (0.5 + 0.5 * max(-ndl, 0.0));
    float sheen = clamp((0.55 - fc.y / size.y) / 0.55, 0.0, 1.0) * 0.05;
    col += float3(rim + glow + sheen);

    // сглаженный внешний край
    float a = clamp(0.5 - sd, 0.0, 1.0);
    return half4(half3(clamp(col, 0.0, 1.0) * a), half(a));
}
"""

/**
 * Слой «жидкого стекла» по размеру плашки. boundsLeft/Top — положение плашки в окне (px), bmp — копия обоев (WallSnap).
 * tint/tintAlpha — цвет и плотность подкраски (из «Прозрачности»).
 */
@RequiresApi(33)
@Composable
fun LiquidGlassLayer(
    modifier: Modifier, shape: Shape, bmp: Bitmap,
    boundsLeft: Float, boundsTop: Float,
    p: LiquidParams, tint: Color, tintAlpha: Float
) {
    val ctx = LocalContext.current
    val dm = ctx.resources.displayMetrics
    val density = LocalDensity.current
    val shader = remember { RuntimeShader(LIQUID_AGSL) }
    val bmpShader = remember(bmp) { BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    val brush = remember(shader) { ShaderBrush(shader) }
    Box(
        modifier.drawBehind {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@drawBehind
            val sw = dm.widthPixels.toFloat()
            val sh = dm.heightPixels.toFloat()
            // обои на экране растянуты как ContentScale.Crop
            val scl = max(sw / bmp.width, sh / bmp.height)
            val offX = (sw - bmp.width * scl) / 2f
            val offY = (sh - bmp.height * scl) / 2f
            val r = when (val o = shape.createOutline(size, layoutDirection, density)) {
                is Outline.Rounded -> o.roundRect.topLeftCornerRadius.x
                is Outline.Rectangle -> 0f
                else -> min(w, h) * 0.3f   // сложные формы: кромка по скруглённому прямоугольнику
            }
            val dens = this.density
            shader.setInputShader("wall", bmpShader)
            shader.setFloatUniform("size", w, h)
            shader.setFloatUniform("origin", boundsLeft, boundsTop)
            shader.setFloatUniform("off", offX, offY)
            shader.setFloatUniform("scl", scl)
            shader.setFloatUniform("radius", r)
            shader.setFloatUniform("edge", p.edge / 100f)
            shader.setFloatUniform("bend", p.bend / 100f)
            shader.setFloatUniform("fx", p.refract / 100f)
            shader.setFloatUniform("bevel", (min(w, h) * 0.42f).coerceIn(16f * dens, 44f * dens))
            shader.setFloatUniform("dens", dens)
            shader.setFloatUniform("tint", tint.red, tint.green, tint.blue, tintAlpha)
            drawRect(brush)
        }
    ) {}
}

/**
 * Размытый фон для окон в теме Liquid Glass (меню приложений, настройки). Рисует ту же картинку, что преломляет стекло,
 * сильно размытую и затемнённую; сквозь него не просвечивает рабочий стол.
 */
@Composable
fun GlassBackdrop(modifier: Modifier = Modifier, dim: Float = .45f) {
    val ctx = LocalContext.current
    val v = (ctx as? MainActivity)?.resume?.intValue ?: 0
    val bmp = remember(v, WallSnap.revision) { WallSnap.get(ctx, v) }
    val blurOk = Build.VERSION.SDK_INT >= 31
    Box(modifier.background(Color.Black)) {
        if (bmp != null) Image(
            bmp.asImageBitmap(), null,
            Modifier.fillMaxSize().then(if (blurOk) Modifier.blur(28.dp) else Modifier)
                .graphicsLayer { scaleX = 1.12f; scaleY = 1.12f },
            contentScale = ContentScale.Crop
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (blurOk) dim else .8f)))
    }
}

/** В теме Liquid Glass плашка из настоящего стекла, иначе обычная плашка цвета. */
@Composable
fun GlassOr(
    shape: Shape, color: Color, modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit
) {
    if (glassUi()) GlassPlate(
        shape, color, true, prefs.glassTransp, 0, "mono_black", modifier, contentAlignment, folderLiquid(), content
    ) else Box(modifier.clip(shape).background(color), contentAlignment = contentAlignment, content = content)
}
