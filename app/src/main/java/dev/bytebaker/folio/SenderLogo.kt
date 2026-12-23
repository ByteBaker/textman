package dev.bytebaker.folio

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

// Only exact headers listed for the logo owner in the public sender register.
@DrawableRes
internal fun senderLogo(address: String): Int? = when (registeredSenderId(address)) {
    "ATMSBI", "CBSSBI", "SBIPSG" -> R.drawable.sender_sbi
    "JIOAPP", "JIOBAL", "JIOFBR", "JIOINF", "JIONET", "JIONEW", "JIOSVC", "JPRIME" -> R.drawable.sender_jio
    "BPAYTM", "FPAYTM", "IPAYTM", "PAYTMC", "PAYTMH", "VPAYTM" -> R.drawable.sender_paytm
    else -> null
}

@Composable
internal fun SenderLogo(address: String, fallback: @Composable () -> Unit) {
    val image = senderLogo(address)
    if (image == null) {
        fallback()
    } else {
        Box(Modifier.size(40.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
            Image(painterResource(image), contentDescription = null, Modifier.padding(6.dp))
        }
    }
}
