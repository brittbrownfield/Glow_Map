package app.glowmap.car

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import app.glowmap.Glow

/** Android Auto's way into the app. */
class GlowCarAppService : CarAppService() {

  // the app isn't from the Play Store, so any Android Auto host may show it
  override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

  @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
  override fun onCreateSession(): Session =
    object : Session() {
      override fun onCreateScreen(intent: Intent): Screen {
        val state = Glow.state(carContext)
        val granted =
          ContextCompat.checkSelfPermission(carContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) state.startLocation()
        else state.message = "Open Glow Map on your phone once to allow location"
        return NavScreen(carContext, state)
      }
    }
}
