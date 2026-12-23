package com.maxspeech.android.ui.plan

import com.maxspeech.android.R
import com.maxspeech.android.data.AppLocale
import androidx.compose.ui.res.stringResource
import com.maxspeech.android.ui.components.Ico
import com.maxspeech.android.ui.components.MsIcon
import com.maxspeech.android.ui.components.MsIconButton
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxspeech.android.data.PlanStatus
import com.maxspeech.android.data.PlanTier
import com.maxspeech.android.ui.theme.DisplayHero
import com.maxspeech.android.ui.theme.DisplayLarge
import com.maxspeech.android.ui.theme.LocalMsColors
import com.maxspeech.android.ui.theme.msBackdrop

private val PerkGreen = Color(0xFF22C55E)

/** What each plan gets, as enforced in code (weekly words, take cap, multilingual gate, Max history sync). */
@Composable
private fun perks(tier: PlanTier): List<Pair<String, Boolean>> = listOf(
    stringResource(R.string.perk_words, "%,d".format(AppLocale.forNumbers(), tier.weeklyLimit)) to true,
    stringResource(R.string.perk_minutes, tier.maxTakeMs(local = false) / 60_000) to true,
    stringResource(R.string.perk_cleanup) to true,
    stringResource(R.string.perk_fast) to tier.fastSpeech,
    stringResource(R.string.perk_multi) to (tier != PlanTier.Free),
    stringResource(R.string.perk_sync) to (tier == PlanTier.Max),
)

@Composable
fun PlanScreen(
    plan: PlanStatus,
    onBack: () -> Unit,
    onUpgrade: (PlanTier) -> Unit,
    onManage: () -> Unit,
    onRefresh: () -> Unit,
) {
    val c = LocalMsColors.current
    LaunchedEffect(Unit) { onRefresh() }
    Column(
        Modifier
            .fillMaxSize()
            .msBackdrop(c)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 8.dp, bottom = 120.dp),
    ) {
        Row(Modifier.offset(x = (-12).dp), verticalAlignment = Alignment.CenterVertically) {
            MsIconButton(Ico.Back, stringResource(R.string.back), onBack)
            Text(stringResource(R.string.plan_title), style = DisplayLarge, color = c.text)
        }
        Spacer(Modifier.height(16.dp))

        UsageCard(plan)
        Spacer(Modifier.height(22.dp))

        Text(stringResource(R.string.plan_plans), color = c.textDim, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
        // Two columns per row: compact cards that never stretch across a wide phone.
        // Starter ($3) is no longer sold; only someone already on it still sees it.
        val tiers = PlanTier.entries.filter { it != PlanTier.Starter || plan.tier == PlanTier.Starter }
        tiers.chunked(2).forEach { pair ->
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                pair.forEach { tier ->
                    TierCard(
                        tier = tier,
                        current = tier == plan.tier,
                        upgrade = tier.ordinal > plan.tier.ordinal,
                        onClick = { onUpgrade(tier) },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
        }

        if (plan.tier != PlanTier.Free) {
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, c.hairline, RoundedCornerShape(14.dp))
                    .clickable(onClick = onManage)
                    .padding(vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.plan_manage), color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
        }
        Text(
            stringResource(R.string.plan_payments),
            color = c.textDim,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 14.dp),
        )
    }
}

/** Starter, Pro and Max are names; only "Free" is translated. */
@Composable
private fun tierName(tier: PlanTier): String = if (tier == PlanTier.Free) stringResource(R.string.plan_free) else tier.label

@Composable
fun UsageCard(plan: PlanStatus, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val c = LocalMsColors.current
    val frac = (plan.wordsUsed.toFloat() / plan.weeklyLimit.coerceAtLeast(1)).coerceIn(0f, 1f)
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(20.dp),
    ) {
        Text(stringResource(R.string.home_words, "%,d".format(AppLocale.forNumbers(), plan.wordsUsed)), style = DisplayHero, color = c.turquoise)
        Text(stringResource(R.string.plan_week), color = c.textDim, fontSize = 14.sp)
        Spacer(Modifier.height(14.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(c.surface2),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(frac)
                    .fillMaxHeight()
                    .background(if (frac >= 0.9f) c.orange else c.turquoise),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.plan_usage, "%,d".format(AppLocale.forNumbers(), plan.wordsUsed), "%,d".format(AppLocale.forNumbers(), plan.weeklyLimit)),
                color = c.textDim,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                tierName(plan.tier) + if (onClick != null) " ›" else "",
                color = c.text,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun TierCard(
    tier: PlanTier,
    current: Boolean,
    upgrade: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMsColors.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .clip(shape)
            .background(c.surface)
            .border(if (current) 1.5.dp else 1.dp, if (current) c.turquoise else c.hairline, shape)
            .padding(12.dp),
    ) {
        // Fixed height so the "Current" chip doesn't push this card's price below its neighbour's.
        Row(Modifier.height(22.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tierName(tier), color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (current) {
                Text(
                    stringResource(R.string.plan_current),
                    color = c.turquoise,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.turquoise.copy(alpha = 0.14f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 6.dp, bottom = 8.dp)) {
            Text("$${tier.priceUsd}", color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(
                " " + stringResource(if (tier.priceUsd == 0) R.string.plan_forever else R.string.plan_month),
                color = c.textDim,
                fontSize = 11.sp,
                modifier = Modifier.padding(bottom = 3.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            perks(tier).forEach { (label, included) -> PerkRow(label, included) }
        }
        Spacer(Modifier.height(10.dp))
        when {
            upgrade -> Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(c.turquoise)
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.plan_upgrade), color = c.onAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            current -> Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(c.turquoise.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.plan_current_long), color = c.turquoise, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            else -> Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun PerkRow(label: String, included: Boolean) {
    val c = LocalMsColors.current
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier
                .padding(top = 1.dp)
                .size(15.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (included) PerkGreen.copy(alpha = 0.16f) else c.surface2),
            contentAlignment = Alignment.Center,
        ) {
            MsIcon(
                if (included) Ico.Check else Ico.Close,
                if (included) PerkGreen else c.textDim,
                Modifier.size(10.dp),
                stringResource(if (included) R.string.perk_yes else R.string.perk_no),
            )
        }
        Text(
            label,
            color = if (included) c.text else c.textDim.copy(alpha = 0.7f),
            fontSize = 11.sp,
            lineHeight = 14.sp,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}
