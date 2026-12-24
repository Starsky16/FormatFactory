package com.starksky16.formatfactory.di

import com.starksky16.formatfactory.data.AppDatabase
import com.starksky16.formatfactory.data.AppPrefs
import com.starksky16.formatfactory.data.FileStore
import com.starksky16.formatfactory.data.HistoryRepository
import com.starksky16.formatfactory.data.ManagePermission
import com.starksky16.formatfactory.data.StorageRepository
import com.starksky16.formatfactory.data.UnlockRepository
import com.starksky16.formatfactory.service.ForegroundNotifier
import com.starksky16.formatfactory.service.TaskQueue
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

/// Koin 依赖图：替代 Riverpod 的 ProviderScope。
val appModule = module {
    single { StorageRepository(androidContext()) }
    single { ManagePermission(androidContext(), get()) }
    single { FileStore(androidContext(), get(), get()) }
    single { AppPrefs(androidContext()) }
    single { UnlockRepository() }
    single { AppDatabase.create(androidContext()) }
    single { HistoryRepository(get<AppDatabase>().historyDao()) }
    single { ForegroundNotifier(androidContext(), get()) }
    single {
        TaskQueue(
            appPrefs = get(),
            storage = get(),
            unlockRepository = get(),
            history = get(),
            notifier = get(),
        )
    }
}
