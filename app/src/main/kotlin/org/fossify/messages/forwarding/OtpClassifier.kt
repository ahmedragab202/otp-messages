package org.fossify.messages.forwarding

import java.util.Locale

enum class MatchKind {
    OTP,
    PASSWORD_RESET_LINK,
    NONE
}

data class ClassificationResult(
    val matchKind: MatchKind,
    val isOtp: Boolean,
    val score: Int,
    val extractedCode: String?,
    val reason: String,
    val isAdSender: Boolean
)

/**
 * Pure-Kotlin bilingual (English + Arabic) OTP classifier tuned against
 * real Saudi carrier / banking / gov / SaaS SMS patterns (Mobily, Lebara,
 * MSEGAT, AWS, AlRajhi, Absher, MOI, SAMA, Google, Yahoo, Keeta, Uber, etc.).
 *
 * Zero Android framework imports so it is directly JVM-unit-testable.
 */
object OtpClassifier {

    private val BIDI_CONTROL_REGEX = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u061C\\uFEFF]")
    private val AD_SENDER_REGEX = Regex("(?i)(?:^|[-_\\s])AD$|(?i)PayAD$")
    private val URL_REGEX = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

    private val STRONG_POSITIVE_PATTERNS = listOf(
        Regex("\\botp\\b", RegexOption.IGNORE_CASE),
        Regex("\\bone[-\\s]?time\\s*(?:password|passcode|code|pin)\\b", RegexOption.IGNORE_CASE),
        Regex("\\bverification\\s*code\\b", RegexOption.IGNORE_CASE),
        Regex("\\bsecurity\\s*code\\b", RegexOption.IGNORE_CASE),
        Regex("\\blogin\\s*code\\b", RegexOption.IGNORE_CASE),
        Regex("\\bsign[-\\s]?in\\s*(?:code|otp)\\b", RegexOption.IGNORE_CASE),
        Regex("\\bconfirmation\\s*code\\b", RegexOption.IGNORE_CASE),
        Regex("\\bauth(?:entication)?\\s*code\\b", RegexOption.IGNORE_CASE),
        Regex("\\baccess\\s*code\\b", RegexOption.IGNORE_CASE),
        Regex("\\bpasscode\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:2fa|mfa)\\b", RegexOption.IGNORE_CASE),
        Regex("\\btemp(?:orary)?\\s*(?:code|password|pin)\\b", RegexOption.IGNORE_CASE),
        Regex("\\buse\\s+code\\s+\\d{4,8}\\b", RegexOption.IGNORE_CASE),
        Regex("رمز\\s*(?:التحقق|التأكيد|التفعيل|الأمان|الامان|إثبات\\s*الهوية|اثبات\\s*الهوية|الدخول|سري|مؤقت|المرور)"),
        Regex("كود\\s*(?:التفعيل|التحقق|الدخول|الأمان|الامان|التأكيد)"),
        Regex("كلمة\\s*(?:المرور|السر)\\s*المؤقتة"),
        Regex("الرقم\\s*السري\\s*المؤقت"),
        Regex("رمزك"),
        Regex("(?<![\\u0621-\\u064A])الرمز(?:\\s*[:\\-]|\\s+\\d)")
    )

    private val MEDIUM_POSITIVE_PATTERNS = listOf(
        Regex("\\b(?:verify|verification|code|pin|confirm(?:ation)?)\\b", RegexOption.IGNORE_CASE),
        Regex("\\bexpire[sd]?\\s+in\\s+\\d+", RegexOption.IGNORE_CASE),
        Regex("\\bdo\\s+not\\s+(?:share|disclose)\\b", RegexOption.IGNORE_CASE),
        Regex("\\bnever\\s+share\\b", RegexOption.IGNORE_CASE),
        Regex("يعرضك\\s*للاحتيال"),
        Regex("لا\\s*تشارك"),
        Regex("عدم\\s*مشاركته"),
        Regex("مشاركة\\s*رمز"),
        Regex("للتحقق"),
        Regex("لتسجيل\\s*الدخول")
    )

    // Hard non-OTP categories (missed calls, invoices, data usage, weather, contests, card-activated)
    private val HARD_NEGATIVE_PATTERNS = listOf(
        Regex("\\bmissed\\s+call\\(?s?\\)?\\b", RegexOption.IGNORE_CASE) to "missed_call",
        Regex("مكالمة\\s*فائتة") to "missed_call_ar",
        Regex("\\binvoice\\b", RegexOption.IGNORE_CASE) to "invoice",
        Regex("فاتورة") to "invoice_ar",
        Regex("مبلغ\\s*إجمالي\\s*مستحق") to "invoice_due_ar",
        Regex("\\bconsumed\\s+\\d+%\\b", RegexOption.IGNORE_CASE) to "data_usage",
        Regex("\\bMB\\s+data\\b", RegexOption.IGNORE_CASE) to "data_usage_mb",
        Regex("استهلاك") to "data_usage_ar",
        Regex("المركز\\s*الوطني\\s*للأرصاد") to "weather_alert",
        Regex("هطول\\s*أمطار") to "weather_alert_rain",
        Regex("\\bmillionaire\\b", RegexOption.IGNORE_CASE) to "contest",
        Regex("\\bdraw\\s+is\\s+in\\b", RegexOption.IGNORE_CASE) to "contest_draw",
        Regex("\\bup\\s+for\\s+grabs\\b", RegexOption.IGNORE_CASE) to "contest_promo",
        Regex("(?<![\\u0621-\\u064A])(?:اربح|مسابقة)(?![\\u0621-\\u064A])") to "contest_ar",
        Regex("تم\\s*تفعيل\\s*بطاقتك") to "card_activated",
        Regex("نشكرك\\s*على\\s*تفعيل\\s*بطاقتك") to "card_activated_thanks"
    )

    // Promo / marketing penalties — word-boundary safe for Arabic so "عرض" never matches "يعرضك"!
    private val PROMO_NEGATIVE_PATTERNS = listOf(
        Regex("(?<![\\u0621-\\u064A])(?:عروض|عرض|خصم|كوبون|قسيمة|كاش\\s*باك)(?![\\u0621-\\u064A])") to "promo_ar",
        Regex("\\b(?:promo|coupon|discount|voucher|cashback|offer|sale)\\b", RegexOption.IGNORE_CASE) to "promo_en"
    )

    private val PASSWORD_RESET_PATTERNS = listOf(
        Regex("\\breset\\s+(?:the\\s+|your\\s+|a\\s+)?password\\b", RegexOption.IGNORE_CASE),
        Regex("\\bpassword\\s+reset\\b", RegexOption.IGNORE_CASE),
        Regex("إعادة\\s*تعيين\\s*كلمة\\s*(?:المرور|السر)")
    )

    // Code candidates (evaluated on normalized ASCII text)
    private val PREFIX_CODE_REGEX = Regex("(?<![A-Za-z0-9])([A-Z]{1,3}-\\d{4,8})(?![0-9])")
    private val HYPHEN_CODE_REGEX = Regex("(?<![\\d\\-])(\\d{3}-\\d{3})(?![\\d\\-])")
    private val PLAIN_CODE_REGEX = Regex("(?<![\\d/\\-+*A-Za-z])(?<!\\d:)(\\d{4,8})(?![\\d/\\-A-Za-z])(?!:\\d)")

    private val PREFIX_REJECT_REGEX = Regex(
        "(?i)(?:\\b(?:sar|egp|usd|aed|eur|gbp|card|ending|order|ref|ticket|parcel|amount|at)\\b|[$£€]|ريال|جنيه|ر\\.س|المنتهية\\s*بـ?|بطاقة|رقم\\s*الطلب|رقم\\s*الخدمة)\\s*[:\\-*]?\\s*$"
    )
    private val SUFFIX_REJECT_REGEX = Regex(
        "(?i)^\\s*(?:%|٪|mb|gb|kb|sar|egp|usd|aed|eur|minutes?|mins?|seconds?|secs?|hours?|days?|ريال|ر\\.س|جنيه|دقائق|دقيقة|ثانية|ثوان|يوم|يوماً|يوما|نقطة|م(?![\\u0621-\\u064A]))"
    )
    private val PHONE_CONTEXT_REGEX = Regex("\\+\\s*\\d{1,3}[\\s\\-]*$")

    fun normalizeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val mapped = when (ch) {
                in '\u0660'..'\u0669' -> ('0' + (ch - '\u0660'))
                in '\u06F0'..'\u06F9' -> ('0' + (ch - '\u06F0'))
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    fun cleanText(input: String): String {
        return normalizeDigits(input).replace(BIDI_CONTROL_REGEX, "")
    }

    fun isAdSender(sender: String): Boolean {
        val trimmed = sender.trim()
        if (trimmed.isEmpty()) return false
        return AD_SENDER_REGEX.containsMatchIn(trimmed)
    }

    fun classify(sender: String, rawBody: String): ClassificationResult {
        val adSender = isAdSender(sender)
        val body = cleanText(rawBody)
        if (body.isBlank()) {
            return ClassificationResult(MatchKind.NONE, false, 0, null, "empty_body", adSender)
        }

        val strongMatches = mutableListOf<IntRange>()
        for (pat in STRONG_POSITIVE_PATTERNS) {
            pat.findAll(body).forEach { strongMatches.add(it.range) }
        }
        val mediumMatches = mutableListOf<IntRange>()
        for (pat in MEDIUM_POSITIVE_PATTERNS) {
            pat.findAll(body).forEach { mediumMatches.add(it.range) }
        }

        val isPasswordReset = PASSWORD_RESET_PATTERNS.any { it.containsMatchIn(body) } &&
            URL_REGEX.containsMatchIn(body)

        // Check negatives
        var hardNegHit: String? = null
        var negPenalty = 0
        for ((pat, label) in HARD_NEGATIVE_PATTERNS) {
            if (pat.containsMatchIn(body)) {
                hardNegHit = hardNegHit ?: label
                negPenalty += 8
            }
        }
        var promoHit: String? = null
        for ((pat, label) in PROMO_NEGATIVE_PATTERNS) {
            if (pat.containsMatchIn(body)) {
                promoHit = promoHit ?: label
                negPenalty += 5
            }
        }

        val senderIsOtp = sender.contains("OTP", ignoreCase = true)
        var score = (if (senderIsOtp) 3 else 0) +
            (if (strongMatches.isNotEmpty()) 5 + minOf(strongMatches.size - 1, 2) * 2 else 0) +
            minOf(mediumMatches.size, 3) * 2

        val extractedCode = extractBestCode(body, strongMatches, mediumMatches)

        // Apply penalties carefully: if a strong OTP anchor is explicitly present alongside a code,
        // keep a high score unless it's clearly a hard non-OTP (missed call / invoice / weather / card activated).
        val hasStrongAnchor = strongMatches.isNotEmpty() || senderIsOtp
        if (hasStrongAnchor && extractedCode != null) {
            // Only penalize hard non-OTP when there's no explicit OTP/رمز keyword overriding it
            if (hardNegHit != null && strongMatches.isEmpty()) {
                score -= negPenalty
            } else if (promoHit != null) {
                score -= 2 // light tie-breaker only
            }
        } else {
            score -= negPenalty
        }

        if (adSender && !hasStrongAnchor) {
            score -= 6
        }

        // Decision
        val isOtp = extractedCode != null && (
            (hasStrongAnchor && score >= 4 && hardNegHit != "missed_call" && hardNegHit != "weather_alert" && hardNegHit != "invoice" && hardNegHit != "invoice_ar" && hardNegHit != "card_activated" && hardNegHit != "card_activated_thanks") ||
                (!adSender && score >= 5 && hardNegHit == null)
            )

        return when {
            isOtp -> ClassificationResult(
                matchKind = MatchKind.OTP,
                isOtp = true,
                score = score,
                extractedCode = extractedCode,
                reason = buildReason(strongMatches.isNotEmpty(), mediumMatches.isNotEmpty(), senderIsOtp, hardNegHit, promoHit, adSender),
                isAdSender = adSender
            )
            isPasswordReset && !adSender -> ClassificationResult(
                matchKind = MatchKind.PASSWORD_RESET_LINK,
                isOtp = false,
                score = maxOf(score, 4),
                extractedCode = null,
                reason = "password_reset_link",
                isAdSender = adSender
            )
            else -> {
                val reason = when {
                    adSender -> "ad_sender"
                    hardNegHit != null -> "neg:$hardNegHit"
                    promoHit != null -> "neg:$promoHit"
                    extractedCode == null -> "no_valid_code"
                    else -> "low_score"
                }
                ClassificationResult(
                    matchKind = MatchKind.NONE,
                    isOtp = false,
                    score = score,
                    extractedCode = null,
                    reason = reason,
                    isAdSender = adSender
                )
            }
        }
    }

    private fun buildReason(
        hasStrong: Boolean,
        hasMedium: Boolean,
        senderOtp: Boolean,
        hardNeg: String?,
        promoNeg: String?,
        adSender: Boolean
    ): String {
        val parts = mutableListOf<String>()
        if (hasStrong) parts.add("strong_anchor")
        if (senderOtp) parts.add("sender_otp")
        if (hasMedium) parts.add("medium_anchor")
        if (hardNeg != null) parts.add("override:$hardNeg")
        if (promoNeg != null) parts.add("override:$promoNeg")
        if (adSender) parts.add("ad_override")
        return if (parts.isEmpty()) "matched" else parts.joinToString(",")
    }

    private data class Candidate(
        val normalized: String,
        val range: IntRange,
        val rankScore: Int
    )

    private fun extractBestCode(
        body: String,
        strongAnchors: List<IntRange>,
        mediumAnchors: List<IntRange>
    ): String? {
        val candidates = mutableListOf<Candidate>()
        val seenRanges = mutableSetOf<IntRange>()

        fun addCandidate(rawMatch: MatchResult, cleanValue: String, kindBonus: Int) {
            val range = rawMatch.range
            if (seenRanges.any { it.first <= range.last && range.first <= it.last }) return

            val prefixStart = maxOf(0, range.first - 24)
            val prefix = body.substring(prefixStart, range.first)
            val suffixEnd = minOf(body.length, range.last + 1 + 16)
            val suffix = body.substring(range.last + 1, suffixEnd)

            // Reject masked card endings (*1234), phone chunks (+966-...), currency amounts, years/units
            if (prefix.endsWith("*") || PHONE_CONTEXT_REGEX.containsMatchIn(prefix)) return
            if (PREFIX_REJECT_REGEX.containsMatchIn(prefix)) return
            if (SUFFIX_REJECT_REGEX.containsMatchIn(suffix)) return

            // Skip likely years when no strong anchor is immediately adjacent
            val numericOnly = cleanValue.filter { it.isDigit() }
            if (numericOnly.length == 4 && (numericOnly.startsWith("19") || numericOnly.startsWith("20"))) {
                val nearStrong = strongAnchors.any { distance(range, it) <= 12 }
                if (!nearStrong) return
            }

            // Compute distance to nearest anchor (searching both LEFT and RIGHT)
            val bestStrongDist = strongAnchors.minOfOrNull { distance(range, it) }
            val bestMediumDist = mediumAnchors.minOfOrNull { distance(range, it) }

            val proximityScore = when {
                bestStrongDist != null -> 1000 - minOf(bestStrongDist, 500)
                bestMediumDist != null -> 600 - minOf(bestMediumDist, 400)
                else -> 100
            }

            // Slight preference for 4-6 digit codes over 7-8 digits if distance ties
            val lengthBonus = when (numericOnly.length) {
                6 -> 6
                4 -> 5
                5 -> 4
                else -> 1
            }

            seenRanges.add(range)
            candidates.add(Candidate(cleanValue, range, proximityScore + kindBonus + lengthBonus))
        }

        // Priority order: prefix codes (G-123456), hyphenated 3-3 (123-456), plain 4-8 digits
        PREFIX_CODE_REGEX.findAll(body).forEach { m ->
            addCandidate(m, m.groupValues[1].uppercase(Locale.ROOT), 15)
        }
        HYPHEN_CODE_REGEX.findAll(body).forEach { m ->
            val digits = m.groupValues[1].replace("-", "")
            addCandidate(m, digits, 12)
        }
        PLAIN_CODE_REGEX.findAll(body).forEach { m ->
            addCandidate(m, m.groupValues[1], 0)
        }

        return candidates.maxByOrNull { it.rankScore }?.normalized
    }

    private fun distance(a: IntRange, b: IntRange): Int {
        return when {
            a.last < b.first -> b.first - a.last
            b.last < a.first -> a.first - b.last
            else -> 0
        }
    }

    fun maskCode(code: String?): String {
        if (code.isNullOrBlank()) return ""
        return if (code.length <= 2) "**"
        else "*".repeat(code.length - 2) + code.takeLast(2)
    }

    fun maskBody(body: String, code: String?): String {
        val compact = body.replace('\n', ' ').trim()
        val masked = if (!code.isNullOrBlank()) compact.replace(code, maskCode(code)) else compact
        return if (masked.length > 120) masked.take(117) + "…" else masked
    }
}
