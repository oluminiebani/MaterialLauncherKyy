package com.kyy.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Небольшой менеджер root-сессий.
 *
 * Работает с любым `su` (KernelSU, Magisk, APatch, SuperSU): команды выполняются
 * в отдельном процессе на Dispatchers.IO, поэтому UI-поток никогда не блокируется.
 * Для одноразовых операций (проверка прав, settings put) этого достаточно, а
 * отсутствие libsu убирает лишнюю зависимость и проблемы с её репозиторием.
 */
object RootManager {
    enum class Status { UNKNOWN, CHECKING, GRANTED, DENIED, NOT_ROOT }

    data class State(
        val status: Status = Status.UNKNOWN,
        val manager: String = "",
        val privileged: Boolean = false,
        val message: String = "",
        val checkedAt: Long = 0L
    )

    data class ShellResult(val code: Int, val out: String, val err: String) {
        val ok: Boolean get() = code == 0
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private const val REMOTE_PERMISSION = "android.permission.CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS"

    private val managers = linkedMapOf(
        "me.weishu.kernelsu" to "KernelSU",
        "com.rifsxd.ksunext" to "KernelSU Next",
        "com.topjohnwu.magisk" to "Magisk",
        "io.github.vvb2060.magisk" to "Magisk Alpha",
        "me.bmax.apatch" to "APatch"
    )

    /** Инициализация без запроса root: только определяем менеджер и наличие привилегии. */
    fun init(ctx: Context) {
        _state.value = State(
            status = Status.UNKNOWN,
            manager = detectManager(ctx),
            privileged = hasRemotePermission(ctx),
            message = "Проверьте root-права",
            checkedAt = System.currentTimeMillis()
        )
        if (prefs.rootEnabled) scope.launch { request() }
    }

    fun managerLabel(installed: Collection<String>): String {
        for (p in installed) managers[p]?.let { return it }
        return ""
    }

    fun detectManager(ctx: Context): String {
        val installed = runCatching {
            ctx.packageManager.getInstalledPackages(0).map { it.packageName }.toSet()
        }.getOrDefault(emptySet())
        managerLabel(installed).takeIf { it.isNotEmpty() }?.let { return it }
        return if (findSu() != null) "su" else "не обнаружен"
    }

    fun hasRemotePermission(ctx: Context): Boolean = try {
        ctx.packageManager.checkPermission(REMOTE_PERMISSION, ctx.packageName) == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    /**
     * Проверка/запрос прав. При ask=true система покажет диалог KernelSU/Magisk.
     * Таймаут большой: пользователь может не сразу нажать «Разрешить».
     */
    suspend fun request(): State = mutex.withLock {
        val ctx = App.ctx
        _state.value = _state.value.copy(status = Status.CHECKING, message = "Запрос root-прав…")
        val manager = detectManager(ctx)
        val privileged = hasRemotePermission(ctx)
        val r = execLocked("id", 90_000)
        val granted = r.ok && r.out.contains("uid=0")
        val state = State(
            status = if (granted) Status.GRANTED else Status.DENIED,
            manager = manager,
            privileged = privileged,
            message = when {
                granted && privileged -> "Root и привилегии RemoteAnimation доступны"
                granted -> "Root есть. Для RemoteAnimation установите magisk-модуль"
                r.err.isNotBlank() -> r.err.lineSequence().firstOrNull()?.take(120) ?: "Доступ запрещён"
                else -> "Нет root-доступа"
            },
            checkedAt = System.currentTimeMillis()
        )
        _state.value = state
        state
    }

    /** Лёгкая проверка без запроса диалога: используется при открытии настроек. */
    suspend fun refresh(): State = mutex.withLock {
        val ctx = App.ctx
        val manager = detectManager(ctx)
        val privileged = hasRemotePermission(ctx)
        val hasSu = findSu() != null
        val current = _state.value
        val state = if (current.status == Status.GRANTED) {
            val r = execLocked("id", 5_000)
            current.copy(
                status = if (r.ok && r.out.contains("uid=0")) Status.GRANTED else Status.DENIED,
                manager = manager, privileged = privileged,
                message = if (r.ok) "Доступ предоставлен" else "Доступ потерян",
                checkedAt = System.currentTimeMillis()
            )
        } else {
            State(
                if (hasSu) Status.UNKNOWN else Status.NOT_ROOT,
                manager, privileged,
                if (hasSu) "Нажмите «Выдать root-права»" else "su не найден: нет KernelSU/Magisk/APatch",
                System.currentTimeMillis()
            )
        }
        _state.value = state
        state
    }

    /** Применяет синхронную скорость системных анимаций и запоминает исходные значения. */
    suspend fun applySystemAnimationTuning(scalePercent: Int = prefs.rootAnimScale): ShellResult = mutex.withLock {
        val ctx = App.ctx
        systemHelper()?.let { helper ->
            return@withLock execLocked("$helper apply ${scalePercent.coerceIn(50, 150)}")
        }
        val saved = ctx.getSharedPreferences("root_tuning", Context.MODE_PRIVATE)
        if (!saved.getBoolean("saved", false)) {
            val w = getGlobalLocked("window_animation_scale")
            val t = getGlobalLocked("transition_animation_scale")
            val a = getGlobalLocked("animator_duration_scale")
            saved.edit()
                .putString("window", w)
                .putString("transition", t)
                .putString("animator", a)
                .putBoolean("saved", true)
                .apply()
        }
        val s = (scalePercent.coerceIn(50, 150) / 100f).toString()
        execLocked(
            "settings put global window_animation_scale $s; " +
                "settings put global transition_animation_scale $s; " +
                "settings put global animator_duration_scale $s"
        )
    }

    /** Возвращает системные animation scale к значениям до первого включения root-режима. */
    suspend fun restoreAnimationTuning(): ShellResult = mutex.withLock {
        val ctx = App.ctx
        systemHelper()?.let { helper ->
            return@withLock execLocked("$helper restore")
        }
        val saved = ctx.getSharedPreferences("root_tuning", Context.MODE_PRIVATE)
        if (!saved.getBoolean("saved", false)) return@withLock ShellResult(0, "already restored", "")
        val w = saved.getString("window", "1.0").orEmpty()
        val t = saved.getString("transition", "1.0").orEmpty()
        val a = saved.getString("animator", "1.0").orEmpty()
        val cmd = buildString {
            append(putOrDelete("window_animation_scale", w)).append("; ")
            append(putOrDelete("transition_animation_scale", t)).append("; ")
            append(putOrDelete("animator_duration_scale", a))
        }
        val r = execLocked(cmd)
        if (r.ok) saved.edit().clear().apply()
        r
    }

    fun canUseRemoteAnimation(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= 29 &&
            prefs.rootEnabled && prefs.rootSystemAnims && prefs.rootRemoteAnim &&
            hasRemotePermission(ctx)

    /** Выполнить произвольную команду от root (для диагностики/будущих расширений). */
    suspend fun exec(cmd: String, timeoutMs: Long = 15_000): ShellResult =
        withContext(Dispatchers.IO) { execLocked(cmd, timeoutMs) }

    private fun putOrDelete(key: String, value: String): String {
        val v = value.trim()
        return if (v.isEmpty() || v == "null") "settings delete global $key"
        else "settings put global $key $v"
    }

    private fun getGlobalLocked(key: String): String {
        val r = execLocked("settings get global $key", 8_000)
        return if (r.ok) r.out.trim() else "1.0"
    }

    private fun systemHelper(): String? =
        listOf("/system/bin/mlk-sysanim", "/system/xbin/mlk-sysanim")
            .firstOrNull { File(it).exists() }

    private fun findSu(): String? {
        val paths = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
            "/debug_ramdisk/su", "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su"
        )
        paths.firstOrNull { File(it).exists() }?.let { return it }
        val path = System.getenv("PATH").orEmpty().split(':')
        for (dir in path) {
            if (dir.isNotBlank() && File(dir, "su").exists()) return File(dir, "su").absolutePath
        }
        return null
    }

    private fun execLocked(cmd: String, timeoutMs: Long = 15_000): ShellResult {
        val su = findSu() ?: "su"
        val process = try {
            ProcessBuilder(su, "-c", cmd).start()
        } catch (t: Throwable) {
            return ShellResult(-1, "", t.message ?: "su недоступен")
        }
        return try {
            val finished = process.waitFor(timeoutMs.coerceAtLeast(1_000), TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                ShellResult(-2, "", "Таймаут root-команды")
            } else {
                val out = runCatching { process.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
                val err = runCatching { process.errorStream.bufferedReader().use { it.readText() } }.getOrDefault("")
                ShellResult(process.exitValue(), out, err)
            }
        } catch (t: Throwable) {
            runCatching { process.destroyForcibly() }
            ShellResult(-3, "", t.message ?: "Ошибка root-команды")
        }
    }
}
