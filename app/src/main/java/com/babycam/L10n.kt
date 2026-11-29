package com.babycam

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.babycam.pairing.InvalidQrException

/** The languages the app can be switched to; null [tag] follows the phone's language. */
enum class AppLanguage(val tag: String?, @StringRes val label: Int) {
    SYSTEM(null, R.string.language_system),
    ENGLISH("en", R.string.language_en),
    GERMAN("de", R.string.language_de),
    ARABIC("ar", R.string.language_ar);

    companion object {
        /** The language picked in the app (needs an activity to exist on Android 13+). */
        fun current(): AppLanguage {
            val tag = AppCompatDelegate.getApplicationLocales()[0]?.language ?: return SYSTEM
            return entries.firstOrNull { it.tag == tag } ?: SYSTEM
        }

        /**
         * Switches the whole app. Android 13+ stores the choice itself (and shows it in system settings);
         * on Android 12 AppCompat stores it. Open screens are recreated in the new language and direction.
         */
        fun set(language: AppLanguage) {
            AppCompatDelegate.setApplicationLocales(
                language.tag?.let { LocaleListCompat.forLanguageTags(it) } ?: LocaleListCompat.getEmptyLocaleList()
            )
        }
    }
}

/**
 * Strings for code that runs outside the screens (services, notifications, WebRTC callbacks),
 * in the language picked in the app.
 */
object L10n {
    @Volatile
    private var app: Context? = null

    @Volatile
    private var cached: Pair<String, Context>? = null

    fun init(ctx: Context) {
        app = ctx.applicationContext
    }

    /**
     * Android 13+ applies the per-app language to the whole process, so the application context already
     * has it. On Android 12 only AppCompat activities get it, so build a context in that language here.
     */
    fun context(): Context {
        val base = app ?: error("L10n.init() not called")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val locales = AppCompatDelegate.getApplicationLocales()
        if (locales.isEmpty) return base
        val tags = locales.toLanguageTags()
        cached?.let { (t, c) -> if (t == tags) return c }
        val config = Configuration(base.resources.configuration).apply { setLocales(LocaleList.forLanguageTags(tags)) }
        return base.createConfigurationContext(config).also { cached = tags to it }
    }

    fun str(@StringRes id: Int, vararg args: Any): String = context().getString(id, *args)

    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String =
        context().resources.getQuantityString(id, count, *args)
}

/** Text for a rejected pairing QR code. */
@get:StringRes
val InvalidQrException.Reason.text: Int
    get() = when (this) {
        InvalidQrException.Reason.NOT_BABYCAM -> R.string.qr_not_babycam
        InvalidQrException.Reason.UNREADABLE -> R.string.qr_unreadable
        InvalidQrException.Reason.INCOMPATIBLE -> R.string.qr_incompatible
        InvalidQrException.Reason.BAD_ID -> R.string.qr_bad_id
        InvalidQrException.Reason.BAD_PORT -> R.string.qr_bad_port
        InvalidQrException.Reason.NOT_LAN -> R.string.qr_not_lan
        InvalidQrException.Reason.BAD_SECRET -> R.string.qr_bad_secret
    }
