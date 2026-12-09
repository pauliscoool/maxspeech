package com.maxspeech.android.data

import java.util.Calendar
import java.util.TimeZone

enum class PlanTier(val key: String, val label: String, val priceUsd: Int, val weeklyLimit: Int) {
    Free("free", "Free", 0, 1_500),
    Starter("starter", "Starter", 3, 4_500),
    Pro("pro", "Pro", 5, 10_000),
    Max("max", "Max", 10, 25_000);

    /** Longest single recording. Cloud: 5 min, 10 min on Pro and Max. On-device: 5 min (desktop `max_take_secs`). */
    fun maxTakeMs(local: Boolean): Long = if (!local && (this == Pro || this == Max)) 600_000L else 300_000L

    /** Maximus Fast Speech (the on-device engine) comes with any paid plan. */
    val fastSpeech: Boolean get() = this != Free

    companion object {
        fun parse(raw: String?): PlanTier = entries.firstOrNull { it.key == raw?.lowercase() } ?: Free
    }
}

data class PlanStatus(
    val tier: PlanTier,
    val wordsUsed: Int,
    val weekStartsAt: Long,
) {
    val weeklyLimit: Int get() = tier.weeklyLimit
    val wordsRemaining: Int get() = (weeklyLimit - wordsUsed).coerceAtLeast(0)
    val canDictate: Boolean get() = wordsUsed < weeklyLimit
    val priceUsd: Int get() = tier.priceUsd
}

/** Owner account gets Max without checkout (same rule as desktop planAccess.ts). */
private const val OWNER_EMAIL = "pauldimov5@gmail.com"

object PlanCalculator {
    fun weekStartUtc(now: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = now
        cal.firstDayOfWeek = Calendar.MONDAY
        val day = cal.get(Calendar.DAY_OF_WEEK)
        val diff = if (day == Calendar.SUNDAY) 6 else day - Calendar.MONDAY
        cal.add(Calendar.DAY_OF_YEAR, -diff)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun wordCount(text: String): Int =
        text.trim().split(Regex("\\s+")).count { it.isNotBlank() }

    fun from(user: AuthUser?, wordsUsed: Int): PlanStatus {
        val tier = when {
            user?.accessToken != null && user.email.trim().lowercase() == OWNER_EMAIL -> PlanTier.Max
            user?.local == true -> PlanTier.Free
            else -> PlanTier.parse(user?.planTier)
        }
        return PlanStatus(tier, wordsUsed, weekStartUtc())
    }
}
