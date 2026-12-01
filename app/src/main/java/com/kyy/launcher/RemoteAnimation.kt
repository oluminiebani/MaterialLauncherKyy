package com.kyy.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.graphics.Point
import android.graphics.Rect
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import android.util.Log
import android.view.SurfaceControl
import android.view.animation.PathInterpolator
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Мост к скрытому RemoteAnimation API.
 *
 * Сам лаунчер не может регистрировать IRemoteAnimationRunner, если он не
 * установлен как priv-app с android.permission.CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS.
 * Поэтому здесь:
 *  1) через reflection создаётся RemoteAnimationAdapter поверх собственного Binder;
 *  2) Binder принимает RemoteAnimationTarget[] от system_server;
 *  3) поверх leashes проигрывается морфинг «иконка → окно приложения».
 *
 * Любая ошибка (нет разрешения, изменился hidden API, старый Android) приводит
 * к null, и вызывающий код использует makeClipRevealAnimation / makeScaleUpAnimation.
 */
object RemoteAnimation {
    private const val TAG = "MLKRemote"
    private const val RUNNER_DESC = "android.view.IRemoteAnimationRunner"
    private const val FINISH_DESC = "android.view.IRemoteAnimationFinishedCallback"

    private data class Spec(
        val icon: Rect?, val screen: Rect, val cornerPx: Float,
        val startIconCornerPx: Float, val durationMs: Long
    )

    @Volatile private var spec: Spec? = null

    private val setCornerRadius: java.lang.reflect.Method? by lazy {
        runCatching {
            SurfaceControl.Transaction::class.java.getMethod(
                "setCornerRadius", SurfaceControl::class.java, Float::class.javaPrimitiveType
            )
        }.getOrNull()
    }

    fun available(activity: Activity): Boolean = RootManager.canUseRemoteAnimation(activity)

    /** Подготовить параметры следующего запуска. Возвращает false, если RemoteAnimation недоступен. */
    fun arm(
        activity: Activity,
        icon: Rect?,
        cornerPx: Float,
        startIconCornerPx: Float,
        durationMs: Long
    ): Boolean {
        if (!available(activity)) return false
        val dm = activity.resources.displayMetrics
        val screen = Rect(0, 0, dm.widthPixels, dm.heightPixels)
        val safeIcon = icon?.let {
            Rect(
                it.left.coerceIn(0, screen.width()), it.top.coerceIn(0, screen.height()),
                it.right.coerceIn(0, screen.width()), it.bottom.coerceIn(0, screen.height())
            )
        } ?: Rect(screen.centerX(), screen.centerY(), screen.centerX(), screen.centerY())
        spec = Spec(
            safeIcon, screen, cornerPx,
            startIconCornerPx.coerceAtLeast(0f),
            durationMs.coerceIn(160L, 900L)
        )
        Log.d(
            TAG,
            "arm icon=$safeIcon screen=$screen corner=$cornerPx " +
                "startCorner=$startIconCornerPx dur=${spec?.durationMs}"
        )
        return true
    }

    fun disarm() { spec = null }

    /** ActivityOptions для startActivity или null, если hidden API недоступен. */
    fun activityOptions(activity: Activity): Bundle? {
        val s = spec ?: return null
        return try {
            val adapterCls = Class.forName("android.view.RemoteAnimationAdapter")
            val runnerIface = Class.forName("android.view.IRemoteAnimationRunner")
            val binder = Runner(s)
            val proxy = Proxy.newProxyInstance(runnerIface.classLoader, arrayOf(runnerIface)) { _, method, args ->
                when (method.name) {
                    "asBinder" -> binder
                    "onAnimationStart" -> { binder.startFromProxy(args); null }
                    "onAnimationCancelled" -> { binder.cancel(); null }
                    "toString" -> "MaterialLauncherRemoteAnimationRunner"
                    "hashCode" -> System.identityHashCode(binder)
                    "equals" -> args?.firstOrNull() === binder
                    else -> null
                }
            }
            val ctor = adapterCls.constructors
                .filter { it.parameterTypes.size in 3..4 }
                .firstOrNull {
                    it.parameterTypes[0].isAssignableFrom(runnerIface) &&
                        it.parameterTypes[1] == Long::class.javaPrimitiveType &&
                        it.parameterTypes[2] == Long::class.javaPrimitiveType
                }
            if (ctor == null) {
                Log.w(TAG, "RemoteAnimationAdapter constructor not found")
                return null
            }
            val args = arrayOfNulls<Any>(ctor.parameterTypes.size)
            args[0] = proxy
            args[1] = s.durationMs
            args[2] = 0L
            if (args.size > 3) args[3] = false
            val adapter = ctor.newInstance(*args)
            val make = ActivityOptions::class.java.methods.firstOrNull {
                it.name == "makeRemoteAnimation" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0].isAssignableFrom(adapterCls)
            }
            if (make == null) {
                Log.w(TAG, "ActivityOptions.makeRemoteAnimation not found")
                return null
            }
            val opts = make.invoke(null, adapter) as ActivityOptions
            val bundle = opts.toBundle()
            Log.d(TAG, "activityOptions ok dur=${s.durationMs}")
            bundle
        } catch (t: Throwable) {
            Log.w(TAG, "activityOptions failed", t)
            null
        }
    }

    /** Обычный системный fallback: раскрытие из прямоугольника иконки. */
    fun fallbackOptions(activity: Activity, icon: Rect?): Bundle? = runCatching {
        if (icon == null || icon.width() <= 0 || icon.height() <= 0) return@runCatching null
        ActivityOptions.makeClipRevealAnimation(
            activity.window.decorView,
            icon.left, icon.top, icon.width(), icon.height()
        ).toBundle()
    }.onFailure { Log.w(TAG, "fallbackOptions failed", it) }.getOrNull()

    private fun readTargets(data: Parcel): Array<Any>? = runCatching {
        @Suppress("UNCHECKED_CAST")
        val creator = Class.forName("android.view.RemoteAnimationTarget")
            .getField("CREATOR").get(null) as Parcelable.Creator<Any>
        data.createTypedArray(creator) as? Array<Any>
    }.onFailure { Log.w(TAG, "readTargets failed", it) }.getOrNull()

    private fun field(obj: Any, name: String): Any? =
        runCatching { obj.javaClass.getField(name).get(obj) }.getOrNull()

    private class Target(
        val leash: SurfaceControl,
        val mode: Int,
        val endX: Float,
        val endY: Float,
        val localBounds: Rect?,
        val screenBounds: Rect?,
        val rotation: Int
    )

    private class Runner(private val spec: Spec) : Binder() {
        private val done = AtomicBoolean(false)
        @Volatile private var finished: IBinder? = null
        private var anim: android.animation.ValueAnimator? = null

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = try {
            when (code) {
                IBinder.INTERFACE_TRANSACTION -> { reply?.writeString(RUNNER_DESC); true }
                1 -> {
                    data.enforceInterface(RUNNER_DESC)
                    val sdk = Build.VERSION.SDK_INT
                    val transit = if (sdk >= 31) data.readInt() else 0
                    val apps = readTargets(data)
                    val wallpapers = if (sdk >= 30) readTargets(data) ?: emptyArray() else emptyArray()
                    val nonApps = if (sdk >= 31) readTargets(data) ?: emptyArray() else emptyArray()
                    finished = data.readStrongBinder()
                    Log.d(
                        TAG,
                        "onStart sdk=$sdk transit=$transit apps=${apps?.size ?: -1} " +
                            "walls=${wallpapers.size} nonApps=${nonApps.size} cb=${finished != null}"
                    )
                    play(apps, wallpapers)
                    true
                }
                2 -> {
                    data.enforceInterface(RUNNER_DESC)
                    Log.d(TAG, "onCancel")
                    cancel()
                    true
                }
                else -> super.onTransact(code, data, reply, flags)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "onTransact failed code=$code", t)
            finishOnce()
            true
        }

        fun startFromProxy(args: Array<Any?>?) {
            if (args == null) return
            when {
                args.size >= 5 -> {
                    finished = args[4] as? IBinder
                    play(args[1] as? Array<Any>, args[2] as? Array<Any>)
                }
                args.size == 3 -> {
                    finished = args[2] as? IBinder
                    play(args[0] as? Array<Any>, args[1] as? Array<Any>)
                }
                args.size >= 2 -> {
                    finished = args[1] as? IBinder
                    play(args[0] as? Array<Any>, null)
                }
                else -> finishOnce()
            }
        }

        private fun play(apps: Array<Any>?, wallpapers: Array<Any>?) {
            val targets = apps.orEmpty().mapNotNull { t ->
                val leash = field(t, "leash") as? SurfaceControl ?: return@mapNotNull null
                val mode = (field(t, "mode") as? Int) ?: 0
                val pos = field(t, "position") as? Point
                val local = (field(t, "localBounds") as? Rect)?.let { Rect(it) }
                val screenBounds = (field(t, "screenSpaceBounds") as? Rect)?.let { Rect(it) }
                val rotation = (field(t, "rotationChange") as? Int) ?: 0
                Target(
                    leash, mode,
                    pos?.x?.toFloat() ?: screenBounds?.left?.toFloat() ?: 0f,
                    pos?.y?.toFloat() ?: screenBounds?.top?.toFloat() ?: 0f,
                    local, screenBounds, rotation
                )
            }
            val walls = wallpapers.orEmpty().mapNotNull { field(it, "leash") as? SurfaceControl }
            if (targets.isEmpty()) {
                Log.w(TAG, "play: no targets")
                finishOnce()
                return
            }
            Log.d(TAG, "play targets=${targets.size} walls=${walls.size} icon=${spec.icon}")
            Handler(Looper.getMainLooper()).post {
                val screen = spec.screen
                val icon = spec.icon ?: screen
                val interp = PathInterpolator(0.2f, 0f, 0f, 1f)
                val va = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = spec.durationMs
                    interpolator = interp
                }
                anim = va
                var logged = false
                va.addUpdateListener {
                    val t = it.animatedValue as Float
                    val e = it.animatedFraction
                    val tx = SurfaceControl.Transaction()
                    try {
                        targets.forEach { target ->
                            val end = target.screenBounds ?: target.localBounds?.let {
                                Rect(it).apply {
                                    offset(target.endX.toInt(), target.endY.toInt())
                                }
                            } ?: screen
                            val endW = max(1, end.width())
                            val endH = max(1, end.height())
                            val crop = target.localBounds?.let {
                                Rect(it).apply { offsetTo(0, 0) }
                            } ?: Rect(0, 0, endW, endH)
                            runCatching { tx.setCrop(target.leash, crop) }

                            if (target.mode == 0) {
                                val baseSx = (icon.width().toFloat() / endW).coerceIn(0.02f, 1f)
                                val baseSy = (icon.height().toFloat() / endH).coerceIn(0.02f, 1f)
                                val sx = baseSx + (1f - baseSx) * t
                                val sy = baseSy + (1f - baseSy) * t
                                val x = icon.left + (end.left - icon.left) * t
                                val y = icon.top + (end.top - icon.top) * t
                                val maxCorner = min(endW, endH) / 2f
                                val startCorner = min(
                                    maxCorner,
                                    if (spec.startIconCornerPx > 0f)
                                        spec.startIconCornerPx / max(baseSx, 0.001f)
                                    else
                                        min(endW, endH) * 0.28f
                                )
                                val endCorner = spec.cornerPx.coerceIn(0f, maxCorner)
                                val rad = startCorner + (endCorner - startCorner) * t
                                runCatching { tx.setScale(target.leash, sx, sy) }
                                runCatching { tx.setPosition(target.leash, x, y) }
                                setCornerRadius?.let { m ->
                                    runCatching { m.invoke(tx, target.leash, rad) }
                                }
                                runCatching { tx.setAlpha(target.leash, (t * 6f).coerceIn(0f, 1f)) }
                                if (!logged) {
                                    Log.d(
                                        TAG,
                                        "morph end=$end local=${target.localBounds} pos=${target.endX},${target.endY} " +
                                            "startScale=${baseSx},${baseSy} rot=${target.rotation}"
                                    )
                                    logged = true
                                }
                            } else {
                                runCatching { tx.setAlpha(target.leash, 1f - t) }
                            }
                        }
                        walls.forEach { w ->
                            runCatching { tx.setScale(w, 1f + 0.03f * e, 1f + 0.03f * e) }
                            runCatching { tx.setAlpha(w, 1f - 0.12f * e) }
                        }
                        runCatching { tx.apply() }
                    } finally {
                        runCatching { tx.close() }
                    }
                }
                va.addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        Log.d(TAG, "animation end")
                        finishOnce()
                    }
                    override fun onAnimationCancel(animation: android.animation.Animator) {
                        Log.d(TAG, "animation cancel")
                        finishOnce()
                    }
                })
                va.start()
            }
        }

        fun cancel() {
            Handler(Looper.getMainLooper()).post {
                runCatching { anim?.cancel() }
                finishOnce()
            }
        }

        private fun finishOnce() {
            if (!done.compareAndSet(false, true)) return
            val cb = finished
            if (cb == null) {
                Log.w(TAG, "finishOnce: callback is null")
                return
            }
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(FINISH_DESC)
                cb.transact(1, data, null, IBinder.FLAG_ONEWAY)
                Log.d(TAG, "finishOnce sent")
            } catch (t: Throwable) {
                Log.w(TAG, "finishOnce failed", t)
            } finally {
                data.recycle()
            }
        }
    }
}
