package org.fossify.messages.forwarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtpClassifierTest {

    // --- Real SIM 2 (Mobily) OTP patterns ---

    @Test fun msegatArabicLoginOtp() {
        val r = OtpClassifier.classify("MSEGAT.COM", "رمز التحقق للدخول هو 4821")
        assertTrue(r.isOtp)
        assertEquals("4821", r.extractedCode)
    }

    @Test fun msegatEnglishOtp() {
        val r = OtpClassifier.classify("MSEGAT.COM", "OTP verification code is 9134")
        assertTrue(r.isOtp)
        assertEquals("9134", r.extractedCode)
    }

    @Test fun amazonAwsSixDigitOtp() {
        val r = OtpClassifier.classify(
            "Amazon",
            "Your Amazon Web Services verification code is: 739204. This code will expire in 2 minutes."
        )
        assertTrue(r.isOtp)
        assertEquals("739204", r.extractedCode)
    }

    @Test fun acesVerificationCode() {
        val r = OtpClassifier.classify("ACES", "Verification Code: 5512")
        assertTrue(r.isOtp)
        assertEquals("5512", r.extractedCode)
    }

    @Test fun qAppEmojiVerificationCode() {
        val r = OtpClassifier.classify("Q-App", "🛒 Your verification code: 6042")
        assertTrue(r.isOtp)
        assertEquals("6042", r.extractedCode)
    }

    @Test fun keetaLoginWithRetrieverHash() {
        val r = OtpClassifier.classify(
            "Keeta",
            "[Keeta]Verification code: 3389 (login) To keep your account safe, never share your code with anyone else. 1i0N7QGEUDy"
        )
        assertTrue(r.isOtp)
        assertEquals("3389", r.extractedCode)
    }

    @Test fun msegatPasswordResetLink() {
        val r = OtpClassifier.classify(
            "MSEGAT.COM",
            "Hello AcmeCorp,\nWe received a request to reset the password for your account.\nClick Here : https://example.com/reset?t=abc"
        )
        assertFalse(r.isOtp)
        assertEquals(MatchKind.PASSWORD_RESET_LINK, r.matchKind)
        assertNull(r.extractedCode)
    }

    // --- Real SIM 1 (Lebara) OTP edge cases ---

    @Test fun alRajhiOtpWithCardEndingAndDate() {
        val r = OtpClassifier.classify(
            "AlRajhiBank",
            "Do not disclose your OTP to ANYONE\nCode:841920\nCard:*7712\nAmount:EGP 0.00\nAt:WE-FBB-Post\nDate:26/12/19 00:45"
        )
        assertTrue(r.isOtp)
        assertEquals("841920", r.extractedCode)
    }

    @Test fun alRajhiBillsPaymentOtpOverridesWeakKeyword() {
        val r = OtpClassifier.classify(
            "AlRajhiBank",
            "One Time Password\nCode: 4920\nReason:Bills Payment - Mubasher App"
        )
        assertTrue(r.isOtp)
        assertEquals("4920", r.extractedCode)
    }

    @Test fun absherArabicFraudWarningNotBlockedByPromoFilter() {
        val r = OtpClassifier.classify(
            "Absher",
            "رمز التأكيد 5913 للدخول على تطبيق أبشر\nتمرير الرمز يعرضك للاحتيال"
        )
        assertTrue(r.isOtp)
        assertEquals("5913", r.extractedCode)
    }

    @Test fun moiGovSaArabicOtp() {
        val r = OtpClassifier.classify(
            "MOI.GOV.SA",
            "رمز التحقق: 2468\nمشاركة رمز التحقق يعرضك للاحتيال"
        )
        assertTrue(r.isOtp)
        assertEquals("2468", r.extractedCode)
    }

    @Test fun samaArabicOtp() {
        val r = OtpClassifier.classify(
            "SAMA",
            "رمز التحقق: 617283 لإتمام: التحقق من رقم الجوال في البوابة الموحّدة للخدمات الإلكترونية.\nمشاركة رمز التحقق يعرضك للاحتيال."
        )
        assertTrue(r.isOtp)
        assertEquals("617283", r.extractedCode)
    }

    @Test fun googleArabicCodeBeforeKeyword() {
        val r = OtpClassifier.classify(
            "Google",
            "904812 هو رمز إثبات الهوية لملفك التجاري على Google. ستنتهي صلاحية هذا الرمز خلال 30 دقيقة."
        )
        assertTrue(r.isOtp)
        assertEquals("904812", r.extractedCode)
    }

    @Test fun authenticaCodeBeforeKeyword() {
        val r = OtpClassifier.classify(
            "Authentica",
            "312456 is your verification code. For your security, do not share this code."
        )
        assertTrue(r.isOtp)
        assertEquals("312456", r.extractedCode)
    }

    @Test fun jtExpressWithTrackingAndPhone() {
        val r = OtpClassifier.classify(
            "J&T EXPRESS",
            "Dear Customer, your parcel JTE123456789012 from Demo Store is out for delivery, if need please call +966-501234567.Your sign-in OTP is: 654321 Thanks!"
        )
        assertTrue(r.isOtp)
        assertEquals("654321", r.extractedCode)
    }

    @Test fun sallaArabicActivationCode() {
        val r = OtpClassifier.classify(
            "Salla",
            "كود التفعيل الخاص بك: 7812\nاحرص على عدم مشاركته لتستمتع بتسوّق آمن."
        )
        assertTrue(r.isOtp)
        assertEquals("7812", r.extractedCode)
    }

    @Test fun tamimiAlRamzPattern() {
        val r = OtpClassifier.classify(
            "TAMIMIMARKT",
            "الرمز 4321\nبانضمامك لثماري، توافق على الشروط والأحكام وسياسة الخصوصية"
        )
        assertTrue(r.isOtp)
        assertEquals("4321", r.extractedCode)
    }

    @Test fun arabicIndicDigitsNormalized() {
        val r = OtpClassifier.classify("MSEGAT.COM", "رمز التحقق الخاص بك هو ٤٨٢٩")
        assertTrue(r.isOtp)
        assertEquals("4829", r.extractedCode)
    }

    @Test fun hyphenatedThreeThreeCode() {
        val r = OtpClassifier.classify("Microsoft", "Your security code is 123-456. Do not share.")
        assertTrue(r.isOtp)
        assertEquals("123456", r.extractedCode)
    }

    @Test fun googlePrefixGCode() {
        val r = OtpClassifier.classify("Google", "G-829104 is your Google verification code.")
        assertTrue(r.isOtp)
        assertEquals("G-829104", r.extractedCode)
    }

    @Test fun uberCodeWithUnsubscribePhone() {
        val r = OtpClassifier.classify(
            "Uber",
            "(Uber) Your code: 9918. Never share this code with anyone. Reply STOP ALL to +1 415-555-0199 to unsubscribe. qlRnn4A1sbt"
        )
        assertTrue(r.isOtp)
        assertEquals("9918", r.extractedCode)
    }

    @Test fun kuduSenderHasOtp() {
        val r = OtpClassifier.classify("KUDU OTP", "Use code 518293 to use Kudu app")
        assertTrue(r.isOtp)
        assertEquals("518293", r.extractedCode)
    }

    @Test fun yahooSixDigitOtp() {
        val r = OtpClassifier.classify(
            "Yahoo",
            "Yahoo: Your verification code is 774210. We'll NEVER call or text you for this code. DO NOT share it."
        )
        assertTrue(r.isOtp)
        assertEquals("774210", r.extractedCode)
    }

    // --- False-positive traps (MUST return isOtp == false) ---

    @Test fun rejectMobilyDataUsage() {
        val r = OtpClassifier.classify(
            "Mobily",
            "Dear Customer, you have consumed 80% of your 50000 MB data on your package for the current month."
        )
        assertFalse(r.isOtp)
    }

    @Test fun rejectMobilyEnglishInvoice() {
        val r = OtpClassifier.classify(
            "Mobily",
            "Dear Mobily Business Customer, kindly note that your mobile services invoice for December 2026 has been issued with a total due amount of SAR 350."
        )
        assertFalse(r.isOtp)
    }

    @Test fun rejectMobilyArabicInvoice() {
        val r = OtpClassifier.classify(
            "Mobily",
            "عزيزي عميل موبايلي أعمال، تم إصدار فاتورة خدمات الموبايل لشهر ديسمبر 2026 بمبلغ إجمالي مستحق 350 ريال سعودي."
        )
        assertFalse(r.isOtp)
    }

    @Test fun rejectMissedCallAlert() {
        val r = OtpClassifier.classify(
            "+966534911745",
            "Dear Customer, You have \u200E4\u200F missed call(s) from the number \u200E+966501234567\u200F Last call on: 14:41 15/12/2026"
        )
        assertFalse(r.isOtp)
    }

    @Test fun rejectCivilDefWeatherAlert() {
        val r = OtpClassifier.classify(
            "CivilDef",
            "تشير التوقعات الواردة من المركز الوطني للأرصاد إلى هطول أمطار بمشيئة الله على الرياض يوم الخميس ( 03 / 12 / 2026 )."
        )
        assertFalse(r.isOtp)
    }

    @Test fun rejectMbcDreamContest() {
        val r = OtpClassifier.classify(
            "650444",
            "MBC DREAM: $1,000,000 ON 24/12 — YOU could become a MILLIONAIRE! By continuing, you confirm that you are over 18."
        )
        assertFalse(r.isOtp)
    }

    @Test fun rejectRedtagAdPromoWithArabicCodeWord() {
        val r = OtpClassifier.classify(
            "REDTAG-AD",
            "1000 نقطة إضافية + خصم٢٠٪ على٢٠٠ريال+ كود123456789 صالحة١٠يوماً تطبق الشروط"
        )
        assertFalse(r.isOtp)
        assertTrue(r.isAdSender)
    }

    @Test fun rejectAlRajhiCardActivatedConfirmation() {
        val r = OtpClassifier.classify(
            "AlRajhiBank",
            "تم تفعيل بطاقتك Digital Cashback Prepaid المنتهية بـ 4821 بنجاح. إذا لم تطلب التفعيل تواصل مع الهاتف المصرفي 920003344"
        )
        assertFalse(r.isOtp)
    }

    @Test fun rejectMsegatSenderIdConfirmation() {
        val r = OtpClassifier.classify(
            "MSEGAT.COM",
            "Dear Company Your account has been added with 1 SenderID(s) Thank you for using MSEGAT"
        )
        assertFalse(r.isOtp)
    }
}
