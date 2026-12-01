package com.kyy.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.graphics.Rect
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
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
    private const val RUNNER_DESC = "android.view.IRemoteAnimationRunner"
    private const val FINISH_DESC = "android.view.IRemoteAnimationFinishedCallback"

    private data class Spec(
        val icon: Rect?, val screen: Rect, val cornerPx: Float, val durationMs: Long
    )

    @Volatile private var spec: Spec? = null

    fun available(activity: Activity): Boolean = RootManager.canUseRemoteAnimation(activity)

    /** Подготовить параметры следующего запуска. Возвращает false, если RemoteAnimation недоступен. */
    fun arm(activity: Activity, icon: Rect?, cornerPx: Float, durationMs: Long): Boolean {
        if (!available(activity)) return false
        val dm = activity.resources.displayMetrics
        val screen = Rect(0, 0, dm.widthPixels, dm.heightPixels)
        val safeIcon = icon?.let {
            Rect(
                it.left.coerceIn(0, screen.width()), it.top.coerceIn(0, screen.height()),
                it.right.coerceIn(0, screen.width()), it.bottom.coerceIn(0, screen.height())
            )
        } ?: Rect(screen.centerX(), screen.centerY(), screen.centerX(), screen.centerY())
        spec = Spec(safeIcon, screen, cornerPx, durationMs.coerceIn(160L, 900L))
        return true
    }

    fun disarm() { spec = null }

    /** ActivityOptions для startActivity или null, если hidden API недоступен. */
    fun activityOptions(activity: Activity): Bundle? {
        val s = spec ?: return null
        return runCatching {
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
                } ?: return@runCatching null
            val args = arrayOfNulls<Any>(ctor.parameterTypes.size)
            args[0] = proxy
            args[1] = s.durationMs
            args[2] = 0L
            if (args.size > 3) args[3] = false
            val adapter = ctor.newInstance(*args)
            val make = ActivityOptions::class.java.methods.firstOrNull {
                it.name == "makeRemoteAnimation" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0].isAssignableFrom(adapterCls)
            } ?: return@runCatching null
            val opts = make.invoke(null, adapter) as ActivityOptions
            opts.toBundle()
        }.getOrNull()
    }

    /** Обычный системный fallback: раскрытие из прямоугольника иконки. */
    fun fallbackOptions(activity: Activity, icon: Rect?): Bundle? = runCatching {
        if (icon == null || icon.width() <= 0 || icon.height() <= 0) return@runCatching null
        ActivityOptions.makeClipRevealAnimation(
            activity.window.decorView,
            icon.left, icon.top, icon.width(), icon.height()
        ).toBundle()
    }.getOrNull()

    private fun readTargets(data: Parcel): Array<Any>? = runCatching {
        @Suppress("UNCHECKED_CAST")
        val creator = Class.forName("android.view.RemoteAnimationTarget")
            .getField("CREATOR").get(null) as Parcelable.Creator<Any>
        data.createTypedArray(creator) as? Array<Any>
    }.getOrNull()

    private fun field(obj: Any, name: String): Any? =
        runCatching { obj.javaClass.getField(name).get(obj) }.getOrNull()

    private class Target(val leash: SurfaceControl, val mode: Int, val endX: Float, val endY: Float)

    private class Runner(private val spec: Spec) : Binder() {
        private val done = AtomicBoolean(false)
        @Volatile private var finished: IBinder? = null
        private var anim: android.animation.ValueAnimator? = null

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = try {
            when (code) {
                IBinder.INTERFACE_TRANSACTION -> { reply?.writeString(RUNNER_DESC); true }
                1 -> {
                    data.enforceInterface(RUNNER_DESC)
                    data.readInt() // transit
                    val apps = readTargets(data)
                    val wallpapers = readTargets(data)
                    finished = data.readStrongBinder()
                    play(apps, wallpapers)
                    true
                }
                2 -> {
                    data.enforceInterface(RUNNER_DESC)
                    cancel()
                    true
                }
                else -> super.onTransact(code, data, reply, flags)
            }
        } catch (_: Throwable) {
            finishOnce()
            true
        }

        fun startFromProxy(args: Array<Any?>?) {
            if (args == null || args.size < 4) return
            @Suppress("UNCHECKED_CAST")
            finished = args[3] as? IBinder
            @Suppress("UNCHECKED_CAST")
            play(args[1] as? Array<Any>, args[2] as? Array<Any>)
        }

        private fun play(apps: Array<Any>?, wallpapers: Array<Any>?) {
            val targets = apps.orEmpty().mapNotNull { t ->
                val leash = field(t, "leash") as? SurfaceControl ?: return@mapNotNull null
                val mode = (field(t, "mode") as? Int) ?: 2
                val pos = field(t, "position") as? android.graphics.Point
                Target(leash, mode, pos?.x?.toFloat() ?: 0f, pos?.y?.toFloat() ?: 0f)
            }
            val walls = wallpapers.orEmpty().mapNotNull { field(it, "leash") as? SurfaceControl }
            if (targets.isEmpty()) { finishOnce(); return }
            Handler(Looper.getMainLooper()).post {
                val screen = spec.screen
                val icon = spec.icon ?: screen
                val baseScaleX = (icon.width().toFloat() / max(1, screen.width())).coerceIn(0.02f, 1f)
                val baseScaleY = (icon.height().toFloat() / max(1, screen.height())).coerceIn(0.02f, 1f)
                val endCorner = spec.cornerPx
                val startCorner = min(icon.width(), icon.height()) * 0.28f
                val interp = PathInterpolator(0.2f, 0f, 0f, 1f)
                val va = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = spec.durationMs
                    interpolator = interp
                }
                anim = va
                val tx = SurfaceControl.Transaction()
                va.addUpdateListener {
                    val t = it.animatedValue as Float
                    val e = it.animatedFraction
                    targets.forEach { target ->
                        if (target.mode == 0) {
                            val sx = baseScaleX + (1f - baseScaleX) * t
                            val sy = baseScaleY + (1f - baseScaleY) * t
                            val x = icon.left + (target.endX - icon.left) * t
                            val y = icon.top + (target.endY - icon.top) * t
                            runCatching { tx.setScale(target.leash, sx, sy) }
                            runCatching { tx.setPosition(target.leash, x, y) }
                            runCatching {
                                val rad = startCorner + (endCorner - startCorner) * t
                                tx.javaClass.getMethod(
                                    "setCornerRadius", SurfaceControl::class.java, Float::class.javaPrimitiveType
                                ).invoke(tx, target.leash, rad)
                            }
                            runCatching { tx.setAlpha(target.leash, (t * 8f).coerceIn(0f, 1f)) }
                        } else {
                            runCatching { tx.setAlpha(target.leash, 1f - t) }
                        }
                    }
                    walls.forEach { w ->
                        runCatching { tx.setScale(w, 1f + 0.03f * e, 1f + 0.03f * e) }
                        runCatching { tx.setAlpha(w, 1f - 0.12f * e) }
                    }
                    runCatching { tx.apply() }
                }
                va.addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        runCatching { tx.close() }
                        finishOnce()
                    }
                    override fun onAnimationCancel(animation: android.animation.Animator) {
                        runCatching { tx.close() }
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
            val cb = finished ?: return
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(FINISH_DESC)
                cb.transact(1, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: Throwable) {
            } finally {
                data.recycle()
            }
        }
    }
}
