package org.siloserver.silo.common.iptv.di

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import org.koin.android.ext.koin.androidContext
import org.koin.core.Koin
import org.koin.dsl.module
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvRedactor
import org.siloserver.silo.common.iptv.record.IptvRecorder
import org.siloserver.silo.common.iptv.record.IptvRecordingForeground
import org.siloserver.silo.common.iptv.record.IptvSeriesRules
import org.siloserver.silo.common.iptv.remind.IptvReminderScheduler
import org.siloserver.silo.common.iptv.sync.IptvRefreshScheduler

/**
 * Fork: IPTV recording (recorder, series rules, background service) and
 * programme reminders. Included by [iptvModule]; started by [startIptv].
 */
val iptvRecordingModule = module {
    single { IptvRecorder(androidContext(), get(), get(), get(), get(IPTV_SCOPE)) }
    single { IptvSeriesRules(get(), get(), get()) }
    single { IptvRecordingForeground(androidContext(), get()) }
    single { IptvReminderScheduler(androidContext(), get(), get(IPTV_SCOPE)) }
}

/** Start the recorder (restore, arm), series rules, the background service hook and reminders. */
internal fun startIptvRecording(koin: Koin, context: Context) {
    runCatching {
        val scope = koin.get<CoroutineScope>(IPTV_SCOPE)
        val recorder = koin.get<IptvRecorder>()
        recorder.start()
        koin.get<IptvSeriesRules>().start(koin.get<IptvRefreshScheduler>(), scope)
        (context.applicationContext as? Application)?.let { koin.get<IptvRecordingForeground>().install(it, scope) }
        koin.get<IptvReminderScheduler>().start()
    }.onFailure { IptvLog.w("recording not started (${IptvRedactor.describe(it)})") }
}
