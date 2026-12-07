package com.hdn.adsmodule.ads.banner

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.google.ads.mediation.admob.AdMobAdapter
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.OnPaidEventListener

import androidx.core.view.isNotEmpty
import com.hdn.adsmodule.R
import com.hdn.adsmodule.ads.AdUnitParser
import com.hdn.adsmodule.ads.AdsController
import com.hdn.adsmodule.ads.AdsIdConfig
import com.hdn.adsmodule.ads.AdsManager
import com.hdn.adsmodule.model.AdValue
import com.hdn.adsmodule.model.BannerMargin
import com.hdn.adsmodule.model.AdsLog
import com.hdn.adsmodule.model._enum.BannerType

object BannerAds {
    private fun getBannerIdDefault(bannerType: BannerType): List<String> =
        when (bannerType) {
            BannerType.COLLAPSIBLE -> {
                AdUnitParser.parse(
                    if (AdsController.isDebug)
                        AdsIdConfig.Debug.BANNER
                    else
                        AdsIdConfig.Remote.BANNER_COLLAPSIBLE,

                    if (AdsController.isDebug)
                        AdsIdConfig.Debug.BANNER
                    else
                        AdsIdConfig.Release.BANNER_COLLAPSIBLE
                )
            }

            BannerType.NORMAL -> {
                AdUnitParser.parse(
                    if (AdsController.isDebug)
                        AdsIdConfig.Debug.BANNER
                    else
                        AdsIdConfig.Remote.BANNER,

                    if (AdsController.isDebug)
                        AdsIdConfig.Debug.BANNER
                    else
                        AdsIdConfig.Release.BANNER
                )
            }
        }

    /** Banner NORMAL đã load, dùng lại giữa các màn. */
    private class CachedBanner(val view: AdView, var loaded: Boolean)

    // Cache theo kích thước AdSize (dp, rộng x cao): mỗi size giữ AdView riêng, tránh dùng lại AdView
    // to hơn container (bị cắt) hay sai size (50 vs 250). Cùng size thì vẫn dùng chung giữa các màn.
    private val normalBanners = mutableMapOf<Pair<Int, Int>, CachedBanner>()

    private val AdSize.key get() = width to height

    private fun getAdRequest(type: BannerType): AdRequest = when (type) {
        BannerType.NORMAL -> AdRequest.Builder().build()
        BannerType.COLLAPSIBLE -> AdRequest.Builder()
            .addNetworkExtrasBundle(
                AdMobAdapter::class.java,
                Bundle().apply { putString("collapsible", "bottom") }
            )
            .build()
    }

    /** Adaptive size theo bề rộng màn hình trừ margin start + end. */
    @JvmOverloads
    fun getAdSize(activity: Activity, margin: BannerMargin = BannerMargin.NONE): AdSize {
        val outMetrics = DisplayMetrics()
        activity.windowManager.defaultDisplay.getMetrics(outMetrics)
        val adWidth = (outMetrics.widthPixels / outMetrics.density).toInt() - margin.start - margin.end
        return AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, adWidth)
    }

    @SuppressLint("InflateParams")
    @JvmStatic
    fun createBannerView(
        activity: Activity,
        type: BannerType,
        adUnitIds: List<String> = getBannerIdDefault(type),
        margin: BannerMargin = BannerMargin.NONE,
        // null = adaptive theo bề rộng màn hình; truyền vào để dùng size cố định, vd AdSize.MEDIUM_RECTANGLE (300x250)
        adSize: AdSize? = null,
        onFinished: ((View) -> Unit)? = null,
    ): View {
        if (!AdsController.canShowAds()) {
            normalBanners.values.forEach { it.view.destroy() }
            normalBanners.clear()

            val emptyView = View(activity)
            emptyView.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0
            )
            onFinished?.invoke(emptyView)
            return emptyView
        }
        AdsManager.onAdsLog(
            AdsLog(
                if (type == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                "",
                AdsLog.Mess.CALL_SHOW,
                "",
                null
            )
        )
        val viewRoot =
            LayoutInflater.from(activity).inflate(R.layout.banner_ads, null, false)//loading layout
        if (!margin.isEmpty) {
            val density = activity.resources.displayMetrics.density
            viewRoot.layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = (margin.start * density).toInt()
                topMargin = (margin.top * density).toInt()
                marginEnd = (margin.end * density).toInt()
                bottomMargin = (margin.bottom * density).toInt()
            }
        }
        val adViewContainer: LinearLayout = viewRoot.findViewById(R.id.adView_container)
        val loadingText: View = viewRoot.findViewById(R.id.tv_loading)
        val loadingOverlay: View = viewRoot.findViewById(R.id.view_d)

        val bannerType = type

        val adSize = adSize ?: getAdSize(activity, margin)
        val idsToUse = adUnitIds.ifEmpty { getBannerIdDefault(bannerType) }
        loadingText.minimumHeight = adSize.getHeightInPixels(activity)

        if (bannerType == BannerType.NORMAL) {
            val cachedBanner = normalBanners[adSize.key]
            if (cachedBanner != null) {
                val cachedView = cachedBanner.view
                (cachedView.parent as? LinearLayout)?.removeView(cachedView)
                adViewContainer.removeAllViews()
                adViewContainer.addView(cachedView)
                if (cachedBanner.loaded || adViewContainer.isNotEmpty()) {
                    hideLoading(loadingText, loadingOverlay)
                    AdsManager.onAdsLog(
                        AdsLog(AdsLog.Type.BANNER, "", AdsLog.Action.SHOW, AdsLog.Mess.SHOW_SUCCESS, null)
                    )
                } else {
                    showLoading(loadingText, loadingOverlay)
                    AdsManager.onAdsLog(
                        AdsLog(AdsLog.Type.BANNER, "", AdsLog.Action.SHOW, AdsLog.Mess.SHOW_FAILED, null)
                    )
                }
            } else {
                AdsManager.onAdsLog(AdsLog(AdsLog.Type.BANNER, "", AdsLog.Action.CALL_LOAD, "", null))
                showLoading(loadingText, loadingOverlay)
                loadBannerByIndex(
                    activity = activity,
                    ids = idsToUse,
                    index = 0,
                    bannerType = bannerType,
                    adSize = adSize,
                    loadingText = loadingText,
                    loadingOverlay = loadingOverlay,
                    adViewContainer = adViewContainer
                )
            }
        } else {
            AdsManager.onAdsLog(AdsLog(AdsLog.Type.BANNER_COLLAPSIBLE, "", AdsLog.Action.CALL_LOAD, "", null))
            showLoading(loadingText, loadingOverlay)
            loadBannerByIndex(
                activity = activity,
                ids = idsToUse,
                index = 0,
                bannerType = bannerType,
                adSize = adSize,
                loadingText = loadingText,
                loadingOverlay = loadingOverlay,
                adViewContainer = adViewContainer
            )
        }

        onFinished?.invoke(viewRoot)
        return viewRoot
    }

    private fun loadBannerByIndex(
        activity: Activity,
        ids: List<String>,
        index: Int,
        bannerType: BannerType,
        adSize: AdSize,
        loadingText: View,
        loadingOverlay: View,
        adViewContainer: LinearLayout
    ) {
        if (index >= ids.size) {
            if (bannerType == BannerType.NORMAL) {
                normalBanners.remove(adSize.key)
            }
            hideLoading(loadingText, loadingOverlay)
            return
        }

        val bannerView = AdView(activity).apply {
            adUnitId = ids[index]
            setAdSize(adSize)
            AdsManager.onAdsLog(
                AdsLog(
                    if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                    adUnitId,
                    AdsLog.Action.LOAD,
                    AdsLog.Mess.START_LOAD,
                    null
                )
            )
            onPaidEventListener = OnPaidEventListener { adValue ->
                AdsManager.onAdsPair(
                    AdValue(
                        adValue,
                        responseInfo?.loadedAdapterResponseInfo
                    )
                )
            }

            adListener = object : AdListener() {
                /** True once this AdView has shown an ad; later failures are refreshes. */
                private var hasLoaded = false

                override fun onAdLoaded() {
                    hasLoaded = true
                    if (bannerType == BannerType.NORMAL) {
                        normalBanners[adSize.key] = CachedBanner(this@apply, loaded = true)
                    }
                    AdsManager.onAdsLog(
                        AdsLog(
                            if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                            adUnitId,
                            AdsLog.Action.LOAD,
                            AdsLog.Mess.LOAD_SUCCESS,
                            null
                        )
                    )
                    AdsManager.onAdsLog(
                        AdsLog(
                            if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                            "",
                            AdsLog.Action.SHOW,
                            AdsLog.Mess.SHOW_SUCCESS,
                            null
                        )
                    )
                    hideLoading(loadingText, loadingOverlay)
                }

                override fun onAdClicked() {
                    AdsManager.onAdsLog(
                        AdsLog(
                            if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                            adUnitId,
                            AdsLog.Action.ADS_CLICK,
                            AdsLog.Action.SHOW,
                            null
                        )
                    )
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    if (hasLoaded) {
                        // Refresh failed: AdMob keeps showing the last ad and retries on the
                        // next cycle, so keep this banner (and its cache entry) as it is.
                        AdsManager.onAdsLog(
                            AdsLog(
                                if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                                adUnitId,
                                AdsLog.Action.LOAD,
                                AdsLog.Mess.REFRESH_FAILED,
                                error
                            )
                        )
                        return
                    }
                    if (bannerType == BannerType.NORMAL) {
                        normalBanners.remove(adSize.key)
                    }
                    AdsManager.onAdsLog(
                        AdsLog(
                            if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                            adUnitId,
                            AdsLog.Action.LOAD,
                            AdsLog.Mess.LOAD_FAILED,
                            error
                        )
                    )
                    adViewContainer.removeView(this@apply)
                    loadBannerByIndex(
                        activity = activity,
                        ids = ids,
                        index = index + 1,
                        bannerType = bannerType,
                        adSize = adSize,
                        loadingText = loadingText,
                        loadingOverlay = loadingOverlay,
                        adViewContainer = adViewContainer
                    )
                }
            }
        }

        if (bannerType == BannerType.NORMAL && index == 0) {
            normalBanners[adSize.key] = CachedBanner(bannerView, loaded = false)
        }
        adViewContainer.addView(bannerView)

        bannerView.loadAd(getAdRequest(bannerType))
    }

    private fun showLoading(loadingText: View, loadingOverlay: View) {
        loadingText.visibility = View.VISIBLE
        loadingOverlay.visibility = View.VISIBLE
    }

    private fun hideLoading(loadingText: View, loadingOverlay: View) {
        loadingText.visibility = View.GONE
        loadingOverlay.visibility = View.GONE
    }
}
