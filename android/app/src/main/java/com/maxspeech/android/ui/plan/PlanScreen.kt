package com.maxspeech.android.ui.plan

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
private fun perks(tier: PlanTier): List<Pair<String, Boolean>> = listOf(
    "%,d words / week".format(tier.weeklyLimit) to true,
    "Up to ${tier.maxTakeMs(local = false) / 60_000} min per recording" to true,
    "AI cleanup" to true,
    "Maximus Fast Speech, works offline" to tier.fastSpeech,
    "Multilingual dictation" to (tier != PlanTier.Free),
    "Cloud history sync" to (tier == PlanTier.Max),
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
        IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text)
        }
        Text("Plan & billing", style = DisplayLarge, color = c.text)
        Spacer(Modifier.height(16.dp))

        UsageCard(plan)
        Spacer(Modifier.height(22.dp))

        Text("Plans", color = c.textDim, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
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
                Text("Manage subscription", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
        }
        Text(
            "Payments are handled securely by Stripe on maxspeech.vercel.app. Your plan updates here automatically after checkout.",
            color = c.textDim,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 14.dp),
        )
    }
}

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
        Text("%,d words".format(plan.wordsUsed), style = DisplayHero, color = c.turquoise)
        Text("spoken this week", color = c.textDim, fontSize = 14.sp)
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
                "%,d of %,d · resets Monday".format(plan.wordsUsed, plan.weeklyLimit),
                color = c.textDim,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                plan.tier.label + if (onClick != null) " ›" else "",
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
            Text(tier.label, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (current) {
                Text(
                    "Current",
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
                if (tier.priceUsd == 0) " forever" else " /mo",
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
                Text("Upgrade", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            current -> Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(c.turquoise.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Text("Current plan", color = c.turquoise, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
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
            Icon(
                if (included) Icons.Filled.Check else Icons.Filled.Close,
                contentDescription = if (included) "Included" else "Not included",
                tint = if (included) PerkGreen else c.textDim,
                modifier = Modifier.size(10.dp),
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
