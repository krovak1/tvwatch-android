package cz.marek.tvwatch

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle

class MainActivity : ComponentActivity() {
    private val vm: AppVM by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { TVTheme(vm.prefs.theme) { App(vm, onPip = { enterPip() }) } }
    }

    /** Některé televize a boxy PiP nemají; volání by tam aplikaci shodilo. */
    private val hasPip by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }

    private fun pipParams(): PictureInPictureParams {
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setAutoEnterEnabled(vm.current != null)
            b.setSeamlessResizeEnabled(true)
        }
        return b.build()
    }

    fun enterPip() {
        if (vm.current != null && hasPip) runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onResume() {
        super.onResume()
        // Android 12+: automatický vstup do PiP při odchodu z aplikace
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && hasPip) runCatching { setPictureInPictureParams(pipParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 8–11: vstup do PiP při stisku Domů
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && vm.playing) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        vm.inPip = isInPictureInPictureMode
        // Okno PiP zavřené křížkem: aktivita je už jen CREATED (zastavená) – přehrávání zastavit
        if (!isInPictureInPictureMode && lifecycle.currentState == Lifecycle.State.CREATED) vm.player.pause()
    }

    override fun onStart() {
        super.onStart()
        vm.foreground = true
        vm.syncSoon(800)          // po návratu do aplikace hned zjistit, co je nového na serveru
    }

    override fun onStop() {
        super.onStop()
        vm.foreground = false
        // Do PiP se aktivita jen pozastaví (onStop nepřijde). Když onStop přijde, aplikace zmizela
        // (Domů, zámek, zavření PiP křížkem) → přehrávání se zastaví, nehraje se dál na pozadí.
        vm.savePos()
        vm.player.pause()
    }
}
