package com.empresa.vaultdrive.ui.splash

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.empresa.vaultdrive.core.security.Prefs
import com.empresa.vaultdrive.core.session.TokenManager
import com.empresa.vaultdrive.ui.auth.AuthActivity
import com.empresa.vaultdrive.ui.browser.BrowserActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class SplashActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)

        lifecycleScope.launch {
            val start = System.currentTimeMillis()

            // Inicializar MSAL con timeout
            var msalReady = false
            TokenManager.init(this@SplashActivity) { msalReady = true }
            val deadline = System.currentTimeMillis() + 5_000
            while (!msalReady && System.currentTimeMillis() < deadline) delay(50)

            // Esperar mínimo 1.2s para splash
            val elapsed = System.currentTimeMillis() - start
            if (elapsed < 1_200) delay(1_200 - elapsed)

            // Intentar renovar token silenciosamente aunque haya expirado
            val dest = try {
                if (Prefs.isTokenValid()) {
                    // Token local válido → ir al browser
                    BrowserActivity::class.java
                } else {
                    // Intentar silent con MSAL (puede que haya sesión activa)
                    val refreshed = TokenManager.refreshSilently()
                    if (refreshed != null) BrowserActivity::class.java
                    else AuthActivity::class.java
                }
            } catch (e: Exception) {
                AuthActivity::class.java
            }

            startActivity(Intent(this@SplashActivity, dest))
            finish()
        }
    }
}
