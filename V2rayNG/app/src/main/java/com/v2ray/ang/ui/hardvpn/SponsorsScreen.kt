package com.v2ray.ang.ui.hardvpn

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R

/** People and companies that support the project, and how to become one of them. */
@Composable
fun SponsorsScreen(onBack: () -> Unit) {
    val openLink = rememberLinkOpener()
    val contactUrl = stringResource(R.string.hv_url_contact)

    HardVpnPage {
        ScreenHeader(
            title = stringResource(R.string.hv_sponsors),
            subtitle = stringResource(R.string.hv_sponsors_subtitle),
            onBack = onBack,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SponsorCard(
                photo = R.drawable.sponsor_ehsan_kazemi,
                name = "Ehsan Kazemi",
                account = "@kazemiom",
                onClick = { openLink(AppConfig.SPONSOR_INSTAGRAM_URL) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(2) { FreeSponsorSlot(Modifier.weight(1f)) }
            }
            HardVpnCard(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    DrawIcon(AppIcon.Heart, Gold, Modifier.size(28.dp))
                    Text(
                        text = stringResource(R.string.hv_sponsors_invite_title),
                        color = Color.White,
                        fontSize = 17.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.hv_sponsors_invite_body),
                        color = Muted,
                        fontSize = 14.sp,
                        lineHeight = 23.sp,
                        textAlign = TextAlign.Center,
                    )
                    PrimaryButton(
                        text = stringResource(R.string.hv_sponsors_contact),
                        onClick = { openLink(contactUrl) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun SponsorCard(@DrawableRes photo: Int, name: String, account: String, onClick: () -> Unit) {
    HardVpnCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Image(
                painter = painterResource(photo),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(84.dp)
                    .border(2.dp, Gold, CircleShape)
                    .padding(4.dp)
                    .clip(CircleShape),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = name, color = Color.White, fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                Text(text = stringResource(R.string.hv_sponsor_role), color = Gold, fontSize = 13.sp, lineHeight = 20.sp)
                Text(
                    text = stringResource(R.string.hv_sponsor_instagram, "\u2066$account\u2069"),
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
            }
            DrawIcon(AppIcon.Chevron, Muted, Modifier.size(18.dp))
        }
    }
}

/** Keeps the place of a future sponsor. */
@Composable
private fun FreeSponsorSlot(modifier: Modifier = Modifier) {
    val outline = Muted.copy(alpha = 0.45f)
    Column(
        modifier = modifier
            .drawBehind {
                drawRoundRect(
                    color = outline,
                    cornerRadius = CornerRadius(20.dp.toPx()),
                    style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))),
                )
            }
            .padding(vertical = 24.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DrawIcon(AppIcon.Plus, Muted, Modifier.size(24.dp))
        Text(
            text = stringResource(R.string.hv_sponsors_free),
            color = Muted,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
        )
    }
}
