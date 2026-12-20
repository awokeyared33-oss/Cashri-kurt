package com.example.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.R

/**
 * Primary top-level destinations represented inside the custom raised circular bottom navigation.
 */
enum class KJDestination(
  val route: String,
  @param:StringRes val labelRes: Int,
  val icon: ImageVector,
) {
  SALES(
    route = "sales",
    labelRes = R.string.nav_sales,
    icon = Icons.Rounded.Home,
  ),
  CART(
    route = "cart",
    labelRes = R.string.nav_cart,
    icon = Icons.Rounded.ShoppingCart,
  ),
  ORDERS(
    route = "orders",
    labelRes = R.string.nav_orders,
    icon = Icons.AutoMirrored.Rounded.ReceiptLong,
  ),
  SYNC(
    route = "sync",
    labelRes = R.string.nav_sync,
    icon = Icons.Rounded.Sync,
  ),
  PROFILE(
    route = "profile",
    labelRes = R.string.nav_profile,
    icon = Icons.Rounded.Person,
  );

  companion object {
    const val ROUTE_SALES = "sales"
    const val ROUTE_CART = "cart"
    const val ROUTE_ORDERS = "orders"
    const val ROUTE_SYNC = "sync"
    const val ROUTE_PROFILE = "profile"

    fun fromRoute(route: String?): KJDestination =
      entries.firstOrNull { it.route == route } ?: SALES
  }
}
