package com.starksky16.formatfactory

import android.app.Application
import com.starksky16.formatfactory.di.appModule
import com.starksky16.formatfactory.service.ForegroundNotifier
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.context.GlobalContext

/// 应用入口：初始化 Koin 依赖图与通知通道。
class FormatFactoryApp : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@FormatFactoryApp)
            modules(appModule)
        }
        GlobalContext.get().get<ForegroundNotifier>().init()
    }
}
