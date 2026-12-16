package org.siloserver.silo.common.iptv.di

import android.content.Context
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.core.Koin
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvRedactor
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvScopeProvider
import org.siloserver.silo.common.iptv.IptvScopeSource
import org.siloserver.silo.common.iptv.store.IptvDatabase
import org.siloserver.silo.common.iptv.store.IptvSecretBox
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.store.KeystoreIptvSecretBox
import org.siloserver.silo.common.iptv.sync.IptvHttp
import org.siloserver.silo.common.iptv.sync.IptvRefreshScheduler
import org.siloserver.silo.common.iptv.sync.IptvRefreshWorker

/** The coroutine scope IPTV background work runs in (SupervisorJob: one failure never cancels the rest). */
val IPTV_SCOPE = named("iptvScope")

/**
 * The last line of defence of [IPTV_SCOPE]: an exception nobody caught (an
 * unreadable `iptv.db`, a Keystore failure) is logged instead of reaching the
 * thread's uncaught-exception handler, which would crash the app at every start.
 */
val iptvExceptionHandler = CoroutineExceptionHandler { _, e -> IptvLog.w("background work failed (${IptvRedactor.describe(e)})") }

/**
 * Fork: device-side IPTV (sources, guides, Live TV, VOD) for both apps. Needs
 * `TokenManager`, `ServerRegistry` and `IdentityTransitionBarrier` from the
 * app's modules. After `startKoin`, call [startIptv].
 */
val iptvModule = module {
    includes(iptvPlayerModule)
    includes(iptvRecordingModule)
    single<CoroutineScope>(IPTV_SCOPE) { CoroutineScope(SupervisorJob() + Dispatchers.Default + iptvExceptionHandler) }
    single<IptvSecretBox> { KeystoreIptvSecretBox() }
    single { IptvDatabase(androidContext()) }
    single { IptvStore(get(), get()) }
    single { IptvHttp() }
    single { IptvScopeProvider(get(), get(), get()) }
    single<IptvScopeSource> { get<IptvScopeProvider>() }
    single { IptvRefreshScheduler(get(), get(), get(IPTV_SCOPE)) }
    single { IptvRepository(androidContext(), get(), get(), get(), get(), get(IPTV_SCOPE)) }
}

/**
 * Start IPTV after Koin: follow the active profile, start the late refresh
 * scheduler and schedule the 6-hourly background refresh (only when the
 * device has a source; cancelled otherwise). Safe to call once
 * per process; failures are logged, never thrown.
 */
fun startIptv(koin: Koin, context: Context) {
    runCatching {
        val scope = koin.get<CoroutineScope>(IPTV_SCOPE)
        koin.get<IptvScopeProvider>().start(scope)
        koin.get<IptvRepository>().start()
        startIptvRecording(koin, context)
        // The 6-hourly refresh only while the device has a source (any profile); otherwise make sure it is gone.
        val store = koin.get<IptvStore>()
        scope.launch(Dispatchers.IO) {
            val count = try {
                store.sourceCount()
            } catch (e: Exception) {
                IptvLog.w("sources not counted (${IptvRedactor.describe(e)})")
                return@launch
            }
            IptvRefreshWorker.setScheduled(context, count > 0)
        }
    }.onFailure { IptvLog.w("not started (${IptvRedactor.describe(it)})") }
}
