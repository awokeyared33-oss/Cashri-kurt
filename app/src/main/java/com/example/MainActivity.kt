package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.data.auth.FailClosedOwnerAuthRepository
import com.example.data.auth.SessionManager
import com.example.data.cart.RoomCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.local.RoomSalesSummaryRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.security.KeystoreSessionStorage
import com.example.ui.navigation.KJAppRoot
import com.example.ui.theme.KurtJamboCashierTheme

class MainActivity : ComponentActivity() {
  private lateinit var sessionManager: SessionManager

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.light(
        scrim = Color.TRANSPARENT,
        darkScrim = Color.TRANSPARENT,
      ),
      navigationBarStyle = SystemBarStyle.light(
        scrim = Color.TRANSPARENT,
        darkScrim = Color.TRANSPARENT,
      ),
    )

    val database = KurtJamboDatabase.getInstance(applicationContext)
    val catalogRepository = RoomCatalogRepository(database.catalogDao())
    val salesSummaryRepository = RoomSalesSummaryRepository(database.catalogDao())
    val cartRepository = RoomCartRepository(database.cartDao())
    val saleRepository = RoomSaleRepository(
      saleDao = database.saleDao(),
      cartRepository = cartRepository,
      isDebugBuild = BuildConfig.DEBUG,
    )

    sessionManager = SessionManager(
      authRepository = FailClosedOwnerAuthRepository(),
      sessionStorage = KeystoreSessionStorage(applicationContext),
      isDebugBuild = BuildConfig.DEBUG,
    )
    sessionManager.restoreSession()

    setContent {
      KurtJamboCashierTheme {
        KJAppRoot(
          sessionManager = sessionManager,
          catalogRepository = catalogRepository,
          salesSummaryRepository = salesSummaryRepository,
          cartRepository = cartRepository,
          saleFinalizer = saleRepository,
        )
      }
    }
  }

  override fun onResume() {
    super.onResume()
    if (::sessionManager.isInitialized) {
      sessionManager.verifyActiveSession()
    }
  }
}
