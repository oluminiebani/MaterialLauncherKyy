package com.kyy.launcher

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

lateinit var prefs: Prefs

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        CustomFonts.init(this)
        ctx = applicationContext
        RootManager.init(this)
        LayoutBackup.init(this)
        LayoutBackup.restoreIfEmpty()   // раскладка вдруг оказалась пустой — вернуть из копии
    }

    companion object { lateinit var ctx: Context }
}

class StateProp<T : Any>(
    private val sp: SharedPreferences,
    private val key: String,
    private val def: T,
    private val sync: Boolean = false   // true — записать на диск сразу (commit), а не отложенно (apply): для раскладки иконок
) : ReadWriteProperty<Any?, T> {
    private val st = mutableStateOf(read())

    @Suppress("UNCHECKED_CAST")
    private fun read(): T = when (def) {
        is Boolean -> sp.getBoolean(key, def)
        is Int -> sp.getInt(key, def)
        else -> sp.getString(key, def as String) ?: def
    } as T

    override fun getValue(thisRef: Any?, property: KProperty<*>): T = st.value

    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        st.value = value
        val e = sp.edit()
        when (value) {
            is Boolean -> e.putBoolean(key, value)
            is Int -> e.putInt(key, value)
            else -> e.putString(key, value as String)
        }
        if (sync) e.commit() else e.apply()
    }
}

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
    var uiStyle by StateProp(sp, "uiStyle", "material")       // material: можно смешивать с Liquid Glass; glass: весь интерфейс в стекле
    var themeMode by StateProp(sp, "themeMode", "system")   // system/light/dark
    var accent by StateProp(sp, "accent", "system")         // system или имя из Palette
    var palette by StateProp(sp, "palette", "tonal")        // стиль палитры Material You
    var contrast by StateProp(sp, "contrast", 0)            // 0..100 %
    var corner by StateProp(sp, "corner", 100)              // скругление углов 0..100 %
    var font by StateProp(sp, "font", "rounded")            // system/rounded/serif/mono или custom:файл.ttf
    var weightBoost by StateProp(sp, "weightBoost", 100)    // 0/100/200
    var iconMode by StateProp(sp, "iconMode", "themed")     // original/themed
    var iconShape by StateProp(sp, "iconShape", "cookie")
    var squareCorner by StateProp(sp, "squareCorner", 8)    // скругление углов квадратной иконки, 0..50 % стороны
    var customShape by StateProp(sp, "customShape", "")     // нарисованная форма иконки: x,y;x,y;... (‰ стороны), см. CustomShape.kt
    var duoMode by StateProp(sp, "duoMode", "off")          // двухцветная палитра: off / same (у всех одинаково) / mix (часть иконок наоборот)
    var duoPlate by StateProp(sp, "duoPlate", "rgb:FF00E5CC")   // цвет плашки (rgb:AARRGGBB)
    var duoGlyph by StateProp(sp, "duoGlyph", "rgb:FF003B36")   // цвет значка
    var iconColor by StateProp(sp, "iconColor", "auto")     // auto, имя из Palette, mono_black/gray/white или rgb:AARRGGBB (свой цвет с прозрачностью)
    var iconSize by StateProp(sp, "iconSize", 56)
    // размер иконок в меню приложений; пока не задан отдельно, равен размеру на главном экране
    var drawerIconSize by StateProp(sp, "drawerIconSize", sp.getInt("iconSize", 56))
    var iconPack by StateProp(sp, "iconPack", "")           // пакет стороннего набора иконок, "" = системные
    var showLabels by StateProp(sp, "showLabels", true)
    var showSearch by StateProp(sp, "showSearch", false)
    var dockSize by StateProp(sp, "dockSize", 56)           // размер иконок в доке, dp
    var dockBg by StateProp(sp, "dockBg", true)             // фон дока
    var dockDim by StateProp(sp, "dockDim", 0)              // затемнение плашки дока, 0..100 %
    var dockBlur by StateProp(sp, "dockBlur", 0)            // размытие обоев под доком, 0..100 %
    // Liquid Glass дока (шейдер, Android 13+), те же ползунки, что у папок
    var dockGlass by StateProp(sp, "dockGlass", true)           // Liquid Glass для дока (Android 13+)
    var dockWidth by StateProp(sp, "dockWidth", 100)           // ширина плашки дока, % от экрана
    var dockRadius by StateProp(sp, "dockRadius", 36)          // скругление плашки дока, dp
    var homeCols by StateProp(sp, "homeCols", 4)
    var homeRows by StateProp(sp, "homeRows", 4)             // 0 = авто, иначе число рядов на главном экране (по умолчанию 4)
    var drawerCols by StateProp(sp, "drawerCols", 4)
    var drawerEnabled by StateProp(sp, "drawerEnabled", true)   // false — классический вид: меню приложений нет, все приложения лежат на рабочем столе
    var clockShapes by StateProp(sp, "clockShapes", "")         // форма встроенных часов: id:форма;... (id отрицательные)
    var animBlur by StateProp(sp, "animBlur", false)           // размытие фона во время анимации запуска (Android 12+)
    var animsEnabled by StateProp(sp, "animsEnabled", true) // общий выключатель всех анимаций
    var openAnim by StateProp(sp, "openAnim", true)
    var openDelay by StateProp(sp, "openDelay", 1000)       // пауза перед запуском приложения, мс
    var previewUnlock by StateProp(sp, "previewUnlock", false)
    var animCornerAuto by StateProp(sp, "animCornerAuto", true) // углы окна анимации запуска как у экрана телефона
    var animCorner by StateProp(sp, "animCorner", 32)       // свои углы окна анимации запуска, dp (когда animCornerAuto выключен)
    var animSpeed by StateProp(sp, "animSpeed", 100)        // 50..200 %, скорость пружины Pixel-анимации
    // Root-режим (KernelSU / Magisk): системные переходы и синхронизация анимаций
    var rootEnabled by StateProp(sp, "rootEnabled", false)       // общий выключатель root-интеграции
    var rootSystemAnims by StateProp(sp, "rootSystemAnims", true) // использовать системные анимации запуска
    var rootRemoteAnim by StateProp(sp, "rootRemoteAnim", false)  // RemoteAnimation через priv-app (нужен magisk-модуль)
    var rootTuneScales by StateProp(sp, "rootTuneScales", true)   // синхронизировать системные animation scale
    var rootAnimScale by StateProp(sp, "rootAnimScale", 100)     // 50..150 %, множитель системных анимаций
    var unlockAnim by StateProp(sp, "unlockAnim", true)
    var unlockStyle by StateProp(sp, "unlockStyle", "pixel") // pixel/normal
    var dock by StateProp(sp, "dock", "", sync = true)
    var dockInit by StateProp(sp, "dockInit", false, sync = true)
    var home by StateProp(sp, "home", "", sync = true)                    // устаревший список pkg|pkg, только для миграции
    var homeItems by StateProp(sp, "homeItems", "", sync = true)          // pkg,page,col,row,fx,fy;... (см. HomeGrid.kt)
    var homeCleared by StateProp(sp, "homeCleared", false, sync = true)   // пользователь сам нажал «Очистить главный»: пустую раскладку из копии не возвращаем
    var homeMigrated by StateProp(sp, "homeMigrated", false, sync = true)
    var folders by StateProp(sp, "folders", "", sync = true)                // id~название~pkg|pkg;... (см. Folders.kt)
    // единые настройки стекла (док, папки, поиск, меню, всплывающие окна)
    var glassTransp by StateProp(sp, "glassTransp", 70)       // 0..100 %, 100 = чистое стекло
    var glassEdge by StateProp(sp, "glassEdge", 60)           // размытие у краёв, 0..100
    var glassBend by StateProp(sp, "glassBend", 60)           // деформация (изгиб) у краёв, 0..100
    var glassRefractOn by StateProp(sp, "glassRefractOn", false) // отдельный тумблер: радужная рефракция
    var glassRefract by StateProp(sp, "glassRefract", 70)     // сила рефракции, 0..150
    var folderGlass by StateProp(sp, "folderGlass", true)           // Liquid Glass для папок; выключен: обычная плашка цвета темы
    var folderBlur by StateProp(sp, "folderBlur", 60)          // размытие обоев под прозрачной папкой, 0..100 %
    // Liquid Glass папок (шейдер, Android 13+): одна настройка, сила рефракции
    // свой экран блокировки: показывается после обычной разблокировки
    var lockEnabled by StateProp(sp, "lockEnabled", false)
    var lockClockX by StateProp(sp, "lockClockX", 500)       // центр часов, доли ширины экрана в ‰
    var lockClockY by StateProp(sp, "lockClockY", 230)       // центр часов, доли высоты экрана в ‰
    var lockClockScale by StateProp(sp, "lockClockScale", 100) // размер часов, 30..300 %
    var lockClockStyle by StateProp(sp, "lockClockStyle", "stack") // stack (столбиком, как на Pixel) / line
    var lockDate by StateProp(sp, "lockDate", true)
    var lockClockStretch by StateProp(sp, "lockClockStretch", 100) // растяжение цифр по высоте, 100..300 % (как на iOS 26)
    var drawerOrder by StateProp(sp, "drawerOrder", "")      // свой порядок иконок в меню приложений: pkg|pkg|... (пусто = по алфавиту)
    var lockClockGap by StateProp(sp, "lockClockGap", 70)    // расстояние между часами и минутами столбиком, 30..110 %
    var lockClockFont by StateProp(sp, "lockClockFont", "theme") // шрифт часов: theme (как в приложении), id пресета из LockClockFonts или custom:файл
    var lockFpX by StateProp(sp, "lockFpX", 500)             // центр отпечатка, доли ширины экрана в ‰
    var lockFpY by StateProp(sp, "lockFpY", 880)             // центр отпечатка, доли высоты экрана в ‰
    var lockHint by StateProp(sp, "lockHint", true)          // подпись над отпечатком («Коснитесь датчика или проведите вверх»)
    var lockFpStyle by StateProp(sp, "lockFpStyle", "pixel")   // вид значка отпечатка: pixel / rings / spiral (пока не выбрана своя картинка)
    var lockWBattery by StateProp(sp, "lockWBattery", false) // виджет «заряд батареи» под датой
    var lockWAlarm by StateProp(sp, "lockWAlarm", false)     // виджет «ближайший будильник» под датой
    var lockTorch by StateProp(sp, "lockTorch", false)       // кнопка фонарика в левом нижнем углу
    var lockCamera by StateProp(sp, "lockCamera", false)     // кнопка камеры в правом нижнем углу
    var lockFpImage by StateProp(sp, "lockFpImage", "")      // метка своей картинки на отпечатке ("" = стандартный значок)
    var lockFpFit by StateProp(sp, "lockFpFit", "fill")      // fill — заполнить круг (обрезать), fit — вписать целиком
    var lockScanMs by StateProp(sp, "lockScanMs", 450)       // сколько «сканируется» отпечаток, мс (визуально)
    var welcomeDone by StateProp(sp, "welcomeDone", false)   // экран приветствия показан
    var widgets by StateProp(sp, "widgets", "")
    var widgetRects by StateProp(sp, "widgetRects", "")      // id:x:y:w:h (dp);...
    var widgetPages by StateProp(sp, "widgetPages", "")      // id:страница;... (на какой странице стоит виджет)
    var qsbId by StateProp(sp, "qsbId", -1)
    var qsbAsked by StateProp(sp, "qsbAsked", false)
    var pageEffect by StateProp(sp, "pageEffect", "none")      // эффект листания страниц: none/cube/carousel/fade/zoom/flip
    var qsbStyle by StateProp(sp, "qsbStyle", "google")        // google — настоящий виджет Google, custom — своя строка поиска, которую можно настроить
    var qsbPlate by StateProp(sp, "qsbPlate", "solid")         // фон своей строки: solid / glass (Liquid Glass)
    var qsbTransp by StateProp(sp, "qsbTransp", 0)             // прозрачность, 0..100 % (у виджета Google — прозрачность всего виджета)
    var qsbBlur by StateProp(sp, "qsbBlur", 60)                // размытие обоев под прозрачной строкой, 0..100 %
    var qsbColor by StateProp(sp, "qsbColor", "auto")          // цвет своей строки: auto, имя из Palette, mono_*, hue:0..360
}

val Palette: Map<String, Long> = linkedMapOf(
    "blue" to 0xFF4285F4,
    "red" to 0xFFEA4335,
    "green" to 0xFF34A853,
    "yellow" to 0xFFFBBC04,
    "orange" to 0xFFFF7043,
    "purple" to 0xFF9C27B0,
    "pink" to 0xFFE91E63,
    "teal" to 0xFF009688,
    "gray" to 0xFF607D8B
)

fun String.addPkg(p: String) = (split("|").filter { it.isNotEmpty() && it != p } + p).joinToString("|")
fun String.delPkg(p: String) = split("|").filter { it.isNotEmpty() && it != p }.joinToString("|")
fun String.pkgs() = split("|").filter { it.isNotEmpty() }
