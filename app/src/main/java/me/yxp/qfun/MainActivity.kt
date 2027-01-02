package me.yxp.qfun

import android.content.Intent
import android.os.Bundle
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider
import me.yxp.qfun.activity.BaseComposeActivity
import me.yxp.qfun.ui.feature.home.HomeScreen
import me.yxp.qfun.ui.feature.home.HomeViewModel
import me.yxp.qfun.utils.net.SocialConfigManager

class MainActivity : BaseComposeActivity() {

    private val viewModel by lazy { ViewModelProvider(this)[HomeViewModel::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setQFunContent {
            HomeScreen(
                versionName = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE,
                isActivated = viewModel.isActivated,
                frameworkInfo = viewModel.frameworkInfo,
                isIconVisible = viewModel.isIconVisible,
                showHideConfirm = viewModel.showHideConfirmDialog,
                themeMode = themeMode,
                onThemeModeSelect = ::applyThemeMode,
                backgroundMode = backgroundMode,
                customBgPreview = customBgBitmap,
                onBackgroundModeSelect = ::applyBackgroundMode,
                onPickCustomBackground = ::startPickCustomBackground,
                styleConfig = styleConfig,
                onStyleConfigChange = ::applyStyleConfig,
                onToggleIconClick = { viewModel.onToggleIconClick(this) },
                onDismissHideConfirm = viewModel::dismissHideConfirm,
                onConfirmHideIcon = { viewModel.confirmHideIcon(this) },
                onTelegramClick = { openUrl(SocialConfigManager.telegramUrl) },
                onGithubClick = { openUrl(SocialConfigManager.githubRepo) },
                onQQGroupClick = { openUrl(SocialConfigManager.qqGroupUrl) }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshStatus(this)
    }

    private fun openUrl(url: String) =
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
}
