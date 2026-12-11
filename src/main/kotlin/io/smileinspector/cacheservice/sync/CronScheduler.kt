package io.smileinspector.cacheservice.sync

import com.cronutils.model.CronType
import com.cronutils.model.definition.CronDefinitionBuilder
import com.cronutils.model.time.ExecutionTime
import com.cronutils.parser.CronParser
import io.ktor.util.logging.KtorSimpleLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime

class CronScheduler(
    private val scope: CoroutineScope,
    private val zoneId: ZoneId = ZoneId.systemDefault()
) {
    private val def = CronDefinitionBuilder.instanceDefinitionFor(CronType.SPRING)
    private val parser = CronParser(def)
    private val log = KtorSimpleLogger(this.javaClass.simpleName)

    fun schedule(name: String, cron: String, action: suspend () -> Unit): Job {
        val cronExpr = parser.parse(cron)
        cronExpr.validate()
        val exec = ExecutionTime.forCron(cronExpr)

        return scope.launch {
            while (isActive) {
                val now = ZonedDateTime.now(zoneId)
                val next = exec.nextExecution(now).orElse(null)
                if (next == null) {
                    delay(10_000) // Check every 10 sec
                    continue
                }
                val delayMillis = Duration.between(now, next).toMillis()
                if (delayMillis > 0) delay(delayMillis)
                try {
                    action()
                } catch (e: Throwable) {
                    log.error("Error while executing cron $name ($cron)", e)
                }
            }
        }
    }
}