package com.comestones.mastercardview

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.LocalDate
import java.util.Locale

private const val JOB_ID = 1
private const val CHECK = "com.comestones.mastercardview.CHECK"
private const val MANUAL = "manual"
private const val REFRESH = "com.comestones.mastercardview.REFRESH"
private const val PERIOD = "com.comestones.mastercardview.PERIOD"

private val Context.provider get() = ComponentName(this, RateWidget::class.java)
private val Context.widgets get() = AppWidgetManager.getInstance(this)
private val Context.jobs get() = getSystemService(JobScheduler::class.java)!!
private val Context.alarms get() = getSystemService(AlarmManager::class.java)!!
private val Context.store get() = File(noBackupFilesDir, "daily")
private val Context.staging get() = File(noBackupFilesDir, "daily.new")

private fun Context.readRates(): Rates = try {
    // All cache transactions run serially on the application main thread.
    // A partial write can only be left by an interrupted process.
    staging.delete()
    val file = store
    if (file.length() in 8L..256L) Rates.decode(Files.readAllBytes(file.toPath())) else Rates()
} catch (_: IOException) {
    Rates()
} catch (_: IllegalArgumentException) {
    Rates()
}

private fun Context.saveRates(rates: Rates) {
    val pending = staging
    try {
        Files.write(pending.toPath(), rates.encode())
        Files.move(pending.toPath(), store.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } catch (_: IOException) {
        // Keep displaying the valid in-memory result if storage is full.
    } finally {
        pending.delete()
    }
}

class MainActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val requested = try {
            widgets.isRequestPinAppWidgetSupported && widgets.requestPinAppWidget(provider, null, null)
        } catch (_: IllegalStateException) {
            false
        }
        if (!requested) {
            Toast.makeText(this, "长按桌面，在微件中选择 Mastercard 汇率", Toast.LENGTH_LONG).show()
        }
        finish()
    }
}

class RateWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        context.checkIfDue()
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            CHECK, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED -> context.checkIfDue()
            REFRESH -> context.requestUpdate(context.readRates(), true)
            PERIOD -> {
                if (context.widgets.getAppWidgetIds(context.provider).isEmpty()) return
                val rates = context.readRates()
                if (rates.quotes.isEmpty()) {
                    context.requestUpdate(rates, true)
                } else {
                    rates.week = !rates.week
                    context.saveRates(rates)
                    context.display(rates)
                }
            }
            else -> super.onReceive(context, intent)
        }
    }

    override fun onDisabled(context: Context) {
        context.alarms.cancel(context.command(CHECK))
        context.jobs.cancel(JOB_ID)
        context.store.delete()
        context.staging.delete()
    }
}

// The same PendingIntent replaces its previous alarm, including after a manual refresh.
private fun Context.planNext(schedule: CheckSchedule, rates: Rates) {
    alarms.setWindow(AlarmManager.RTC_WAKEUP, schedule.nextMillis(rates), 15 * 60_000L, command(CHECK))
}

private fun Context.checkIfDue() {
    if (widgets.getAppWidgetIds(provider).isEmpty()) return
    val rates = readRates()
    val schedule = CheckSchedule()
    // Schedule before starting I/O so a failed or stopped job cannot break the chain.
    planNext(schedule, rates)
    if (schedule.due(rates)) requestUpdate(rates, false) else display(rates)
}

private fun Context.requestUpdate(rates: Rates, manual: Boolean) {
    if (widgets.getAppWidgetIds(provider).isEmpty()) return
    if (jobs.getPendingJob(JOB_ID) == null || manual) {
        val job = JobInfo.Builder(JOB_ID, ComponentName(this, FetchJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        if (manual) {
            job.setExtras(PersistableBundle().apply { putBoolean(MANUAL, true) })
            job.setOverrideDeadline(0)
        }
        if (jobs.schedule(job.build()) != JobScheduler.RESULT_SUCCESS) {
            display(rates, failed = true)
            return
        }
    }
    display(rates, loading = manual)
}

class FetchJob : JobService() {
    private var running: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (widgets.getAppWidgetIds(provider).isEmpty()) return false
        // A job may have been waiting for connectivity across multiple slots or midnight.
        val current = readRates()
        val start = CheckSchedule()
        planNext(start, current)
        if (!params.extras.getBoolean(MANUAL) && !start.due(current)) return false
        val main = Handler(Looper.getMainLooper())
        running = Thread {
            val worker = Thread.currentThread()
            val rows = try {
                Kylc.fetch()
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
            main.post {
                if (running !== worker) return@post
                running = null
                try {
                    if (widgets.getAppWidgetIds(provider).isEmpty()) return@post
                    // Read again after the network call to preserve any period change.
                    val old = readRates()
                    val now = CheckSchedule()
                    val fresh = try {
                        rows?.let { old.merge(it, now.day, now.slot) }
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                    val result = fresh ?: if (old.checkedDay <= now.day) {
                        Rates(old.quotes, old.week, now.day, now.slot)
                    } else old
                    if (old.checkedDay != result.checkedDay || old.checkedSlot != result.checkedSlot ||
                        old.quotes != result.quotes) {
                        saveRates(result)
                    }
                    planNext(now, result)
                    display(result, failed = fresh == null)
                } finally {
                    jobFinished(params, false)
                }
            }
        }.also { it.start() }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.interrupt()
        running = null
        // Keep the next scheduled check instead of adding system backoff retries.
        return false
    }
}

private fun Context.command(action: String) = PendingIntent.getBroadcast(
    this, 0, Intent(this, RateWidget::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE
)

private fun Context.display(rates: Rates, loading: Boolean = false, failed: Boolean = false) {
    val view = RemoteViews(packageName, R.layout.widget)
    val source = Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE))
    view.setOnClickPendingIntent(R.id.quote, PendingIntent.getActivity(this, 0, source, PendingIntent.FLAG_IMMUTABLE))
    view.setOnClickPendingIntent(R.id.refresh, command(REFRESH))
    view.setOnClickPendingIntent(R.id.history, command(PERIOD))
    val change = rates.change()
    view.setViewVisibility(R.id.delta, if (change == null) View.GONE else View.VISIBLE)
    if (change != null) {
        view.setTextViewText(R.id.delta, change)
        view.setContentDescription(R.id.delta, "较前一日 $change")
    }
    if (rates.quotes.isEmpty()) {
        view.setTextViewText(R.id.rate, if (failed) "暂未获取" else "等待联网")
        view.setTextViewText(R.id.date, "点此重试")
        view.setImageViewBitmap(R.id.chart, null)
    } else {
        val date = LocalDate.ofEpochDay(rates.quotes.lastKey().toLong())
        val stamp = String.format(Locale.US, "%02d/%02d", date.monthValue, date.dayOfMonth)
        val period = if (rates.week) "近 7 天" else "近 1 个月"
        val label = when {
            failed -> "缓存 $stamp"
            loading -> "刷新中"
            else -> "截至 $stamp"
        }
        view.setTextViewText(R.id.rate, rates.rateText())
        view.setTextViewText(R.id.range, "$period ⇄")
        view.setTextViewText(R.id.date, label)
        view.setContentDescription(R.id.history, "$period 走势，$label，点击切换周期")
        view.setImageViewBitmap(R.id.chart, graph(rates.visible(), resources.displayMetrics.density))
    }
    val manager = widgets
    val ids = manager.getAppWidgetIds(provider)
    if (ids.isNotEmpty()) manager.updateAppWidget(ids, view)
}

// The launcher applies the current system tint. Only alpha is painted into the image.
private fun graph(rows: Map<Int, Int>, density: Float): Bitmap {
    val bitmap = Bitmap.createBitmap((150 * density).toInt(), (50 * density).toInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.scale(density, density)
    val first = rows.keys.first()
    val last = rows.keys.last()
    val min = rows.values.minOrNull()!!
    val max = rows.values.maxOrNull()!!
    val path = Path()
    var endY = 25f
    for ((day, rate) in rows) {
        val x = if (first == last) 143f else 2f + 141f * (day - first) / (last - first)
        val y = if (max == min) 25f else 6f + 37f * (max - rate) / (max - min)
        if (day == first) path.moveTo(x, y) else path.lineTo(x, y)
        endY = y
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (first != last) {
        val area = Path(path)
        area.lineTo(143f, 50f)
        area.lineTo(2f, 50f)
        area.close()
        paint.shader = LinearGradient(0f, 4f, 0f, 50f, 0x33000000, 0, Shader.TileMode.CLAMP)
        canvas.drawPath(area, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = 2.2f
        canvas.drawPath(path, paint)
    }
    paint.style = Paint.Style.FILL
    paint.alpha = 42
    canvas.drawCircle(143f, endY, 6.7f, paint)
    paint.alpha = 255
    canvas.drawCircle(143f, endY, 3.4f, paint)
    return bitmap
}
