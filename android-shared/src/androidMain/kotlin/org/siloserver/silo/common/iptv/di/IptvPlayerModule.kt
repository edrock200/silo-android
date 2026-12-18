package org.siloserver.silo.common.iptv.di

import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.siloserver.silo.common.iptv.player.IptvLivePlayerViewModel
import org.siloserver.silo.common.iptv.player.IptvVodPlayerViewModel
import org.siloserver.silo.common.iptv.player.multiview.IptvMultiviewViewModel

/** Fork: the IPTV live, VOD/recording and multiview players (view models shared by phone and TV). */
val iptvPlayerModule = module {
    viewModel { IptvLivePlayerViewModel(androidContext(), get(), get()) }
    viewModel { IptvVodPlayerViewModel(androidContext(), get(), get(), get(IPTV_SCOPE)) }
    viewModel { IptvMultiviewViewModel(androidContext(), get(), get(), get(IPTV_SCOPE)) }
}
