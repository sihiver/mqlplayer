package com.sihiver.mqltv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.sihiver.mqltv.repository.AuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Animated Splash Screen for MQLTV.
 * Displays a cinematic TV-optimized entrance animation of the MQLTV logo,
 * glowing neon ambient effects, and a modern progress indicator.
 *
 * Transitions smoothly to MainActivity (if logged in) or LoginActivity (if not).
 * Remote D-pad (OK / Back) allows instant skip.
 */
class SplashActivity : FragmentActivity() {

    private lateinit var rootLayout: FrameLayout
    private lateinit var ambientGlow: View
    private lateinit var contentContainer: View
    private lateinit var logoView: ImageView
    private lateinit var subtitleView: TextView
    private lateinit var loadingContainer: FrameLayout
    private lateinit var loadingThumb: View
    private lateinit var versionView: TextView

    private val activeAnimators = mutableListOf<Animator>()
    private var isNavigating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                proceedToNextScreen()
            }
        })

        rootLayout = findViewById(R.id.splash_root)
        ambientGlow = findViewById(R.id.splash_ambient_glow)
        contentContainer = findViewById(R.id.splash_content_container)
        logoView = findViewById(R.id.splash_logo)
        subtitleView = findViewById(R.id.splash_subtitle)
        loadingContainer = findViewById(R.id.splash_loading_container)
        loadingThumb = findViewById(R.id.splash_loading_thumb)
        versionView = findViewById(R.id.splash_version)

        // Set version text dynamically from PackageManager
        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (_: Exception) {
            "1.0.16"
        }
        versionView.text = "MQLTV · v$versionName"

        // Background initialization
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                TimeSync.syncAsync(applicationContext)
            } catch (_: Exception) {}
            try {
                if (com.sihiver.mqltv.repository.AuthRepository.isLoggedIn(applicationContext)) {
                    com.sihiver.mqltv.repository.ChannelRepository
                        .warmUpOrRevalidateAsync(applicationContext, force = false)
                }
            } catch (_: Exception) {}
        }

        // Start entrance animations
        startSplashAnimation()

        // Schedule automatic navigation after ~1900ms
        lifecycleScope.launch {
            delay(1900)
            if (!isNavigating && !isFinishing && !isDestroyed) {
                proceedToNextScreen()
            }
        }
    }

    private fun startSplashAnimation() {
        // Initial view states
        ambientGlow.alpha = 0f
        ambientGlow.scaleX = 0.7f
        ambientGlow.scaleY = 0.7f

        logoView.alpha = 0f
        logoView.scaleX = 0.82f
        logoView.scaleY = 0.82f
        logoView.translationY = 24f

        subtitleView.alpha = 0f
        subtitleView.translationY = 14f

        loadingContainer.alpha = 0f
        versionView.alpha = 0f

        // 1. Ambient Glow entrance
        val glowFade = ObjectAnimator.ofFloat(ambientGlow, View.ALPHA, 0f, 0.65f).apply {
            duration = 750
            interpolator = DecelerateInterpolator()
        }
        val glowScaleX = ObjectAnimator.ofFloat(ambientGlow, View.SCALE_X, 0.7f, 1.0f).apply {
            duration = 850
            interpolator = DecelerateInterpolator()
        }
        val glowScaleY = ObjectAnimator.ofFloat(ambientGlow, View.SCALE_Y, 0.7f, 1.0f).apply {
            duration = 850
            interpolator = DecelerateInterpolator()
        }

        // 2. Logo entrance (punchy overshoot)
        val logoFade = ObjectAnimator.ofFloat(logoView, View.ALPHA, 0f, 1f).apply {
            startDelay = 100
            duration = 650
            interpolator = DecelerateInterpolator()
        }
        val logoScaleX = ObjectAnimator.ofFloat(logoView, View.SCALE_X, 0.82f, 1.0f).apply {
            startDelay = 100
            duration = 800
            interpolator = OvershootInterpolator(0.7f)
        }
        val logoScaleY = ObjectAnimator.ofFloat(logoView, View.SCALE_Y, 0.82f, 1.0f).apply {
            startDelay = 100
            duration = 800
            interpolator = OvershootInterpolator(0.7f)
        }
        val logoTransY = ObjectAnimator.ofFloat(logoView, View.TRANSLATION_Y, 24f, 0f).apply {
            startDelay = 100
            duration = 800
            interpolator = DecelerateInterpolator()
        }

        // 3. Subtitle entrance
        val subFade = ObjectAnimator.ofFloat(subtitleView, View.ALPHA, 0f, 1f).apply {
            startDelay = 500
            duration = 450
            interpolator = DecelerateInterpolator()
        }
        val subTransY = ObjectAnimator.ofFloat(subtitleView, View.TRANSLATION_Y, 14f, 0f).apply {
            startDelay = 500
            duration = 450
            interpolator = DecelerateInterpolator()
        }

        // 4. Loading bar and version entrance
        val loaderFade = ObjectAnimator.ofFloat(loadingContainer, View.ALPHA, 0f, 1f).apply {
            startDelay = 600
            duration = 400
        }
        val verFade = ObjectAnimator.ofFloat(versionView, View.ALPHA, 0f, 0.35f).apply {
            startDelay = 700
            duration = 400
        }

        // 5. Loading thumb sweep
        val density = resources.displayMetrics.density
        val maxTravel = 120f * density // 180dp track - 60dp thumb = 120dp travel
        val thumbSweep = ObjectAnimator.ofFloat(loadingThumb, View.TRANSLATION_X, 0f, maxTravel).apply {
            duration = 900
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
        }

        val entranceSet = AnimatorSet().apply {
            playTogether(
                glowFade, glowScaleX, glowScaleY,
                logoFade, logoScaleX, logoScaleY, logoTransY,
                subFade, subTransY,
                loaderFade, verFade,
                thumbSweep
            )
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!isNavigating && !isFinishing) {
                        startBreathingLoop()
                    }
                }
            })
        }

        activeAnimators.add(entranceSet)
        entranceSet.start()
    }

    private fun startBreathingLoop() {
        val glowBreath = ObjectAnimator.ofFloat(ambientGlow, View.ALPHA, 0.45f, 0.70f).apply {
            duration = 1400
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
        }
        val logoBreathX = ObjectAnimator.ofFloat(logoView, View.SCALE_X, 1.0f, 1.025f).apply {
            duration = 1400
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
        }
        val logoBreathY = ObjectAnimator.ofFloat(logoView, View.SCALE_Y, 1.0f, 1.025f).apply {
            duration = 1400
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
        }

        val loopSet = AnimatorSet().apply {
            playTogether(glowBreath, logoBreathX, logoBreathY)
        }
        activeAnimators.add(loopSet)
        loopSet.start()
    }

    private fun proceedToNextScreen() {
        if (isNavigating || isFinishing || isDestroyed) return
        isNavigating = true

        activeAnimators.forEach { it.cancel() }
        activeAnimators.clear()

        contentContainer.animate()
            .alpha(0f)
            .scaleX(1.05f)
            .scaleY(1.05f)
            .setDuration(220)
            .start()

        ambientGlow.animate()
            .alpha(0f)
            .setDuration(180)
            .start()

        versionView.animate()
            .alpha(0f)
            .setDuration(150)
            .start()

        rootLayout.postDelayed({
            navigateTarget()
        }, 220)
    }

    private fun navigateTarget() {
        if (isFinishing || isDestroyed) return

        val isLoggedIn = AuthRepository.isLoggedIn(this)
        val targetIntent = if (isLoggedIn) {
            Intent(this, MainActivity::class.java)
        } else {
            Intent(this, LoginActivity::class.java)
        }

        targetIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val transitionOptions = ActivityOptions.makeCustomAnimation(
            this,
            android.R.anim.fade_in,
            android.R.anim.fade_out
        ).toBundle()
        startActivity(targetIntent, transitionOptions)
        finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_SPACE -> {
                proceedToNextScreen()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        super.onDestroy()
        activeAnimators.forEach { it.cancel() }
        activeAnimators.clear()
    }
}

