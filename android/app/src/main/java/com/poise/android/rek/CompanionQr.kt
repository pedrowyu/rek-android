package com.poise.android.rek

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Local QR, containing the exact same one-use invite as the manual flow.
 * No URL redirects, network decoding, or persistent image files. */
internal object CompanionQr {
    fun matrix(invite: CompanionInvite): BitMatrix = QRCodeWriter().encode(
        invite.encode(),BarcodeFormat.QR_CODE,512,512,mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 4))
    fun bitmap(invite: CompanionInvite): Bitmap {
        val qr = matrix(invite)
        val colors = IntArray(qr.width*qr.height) { i ->
            if (qr[i % qr.width,i / qr.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        return Bitmap.createBitmap(colors,qr.width,qr.height,Bitmap.Config.ARGB_8888)
    }
}

@Composable
internal fun CompanionInviteQr(invite: CompanionInvite,seconds: Long,t: (String,String) -> String) {
    var show by remember(invite) { mutableStateOf(false) }
    ActionButton(t("Mostrar QR privado","Show private QR"),Modifier.fillMaxWidth(),
        enabled = seconds > 0) { show = true }
    if (show && seconds > 0) Dialog(onDismissRequest = { show = false },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        val bitmap = remember(invite) { runCatching { CompanionQr.bitmap(invite) }.getOrNull() }
        Column(Modifier.fillMaxWidth().background(Rek.Card,RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),horizontalAlignment = Alignment.CenterHorizontally) {
            SectionTitle(t("Pareamento REK Companion","REK Companion pairing"))
            Text(t("Convite privado · ","Private invitation · ")+seconds+" s",color = Rek.Accent,fontSize = 13.sp)
            if (bitmap != null) Image(bitmap.asImageBitmap(),t("QR de convite privado","Private invitation QR"),
                modifier = Modifier.fillMaxWidth().aspectRatio(1f).background(Color.White),contentScale = ContentScale.Fit)
            else Text(t("QR indisponível. Use o convite manual.","QR unavailable. Use the manual invitation."),
                color = Rek.Amber,fontSize = 12.sp)
            Text(t("Escaneie no Companion. Aprove a solicitação neste aparelho. Não compartilhe o QR publicamente.",
                "Scan in Companion. Approve the request on this device. Do not share the QR publicly."),
                color = Rek.Sub,fontSize = 12.sp)
            ActionButton(t("Fechar QR","Close QR"),Modifier.fillMaxWidth()) { show = false }
        }
    }
}
