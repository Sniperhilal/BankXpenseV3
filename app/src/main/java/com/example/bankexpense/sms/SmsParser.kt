package com.example.bankexpense.sms

import com.example.bankexpense.data.TransactionEntity

object SmsParser {

    fun normalize(s: String): String = s.lowercase().replace(" ", "").replace("-", "").replace("_", "").trim()

    fun isAllowedSender(sender: String, allowedList: List<String>): Boolean {
        if (allowedList.isEmpty()) return false
        val normSender = normalize(sender)
        return allowedList.any { allowed ->
            val normAllowed = normalize(allowed)
            normAllowed.isNotEmpty() && (normSender.contains(normAllowed) || normAllowed.contains(normSender))
        }
    }

    fun parse(smsBody: String, sender: String, smsTimestamp: Long): TransactionEntity? {
        val text = smsBody.trim()
        val lower = text.lowercase()

        // Ignore OTP / Promo / Non-bank messages
        val ignoreWords = listOf("otp", "one time password", "رمز التحقق", "كود التحقق", "عرض الشحن", "هدية", "وحدات", "دقائق", "مبروك")
        if (ignoreWords.any { it in lower }) return null

        val txIndicators = listOf(
            "successful transaction", "transaction", "purchase", "withdrawn", "withdrawal",
            "spent", "payment", "ipn", "instapay", "instant payment", "transfer",
            "credit card", "debit card", "خصم", "شراء", "سحب", "تحويل", "مدفوعات", "فاتورة"
        )
        if (txIndicators.none { it in lower }) return null

        val beforeBalance = text.split(Regex("available\\\\s+bal|رصيدك|balance|الرصيد", RegexOption.IGNORE_CASE)).firstOrNull() ?: text

        val currencyPattern = """(EGP|USD|EUR|SAR|AED|GBP|KWD|QAR|CAD|AUD|جنيه|دولار|ريال|درهم)"""
        val amountRegex = Regex("""$currencyPattern\\s*([0-9]{1,3}(?:,[0-9]{3})*(?:\\.[0-9]{1,2})?|[0-9]+(?:[.,][0-9]{1,2})?)""", RegexOption.IGNORE_CASE)
        val revAmountRegex = Regex("""([0-9]{1,3}(?:,[0-9]{3})*(?:\\.[0-9]{1,2})?|[0-9]+(?:[.,][0-9]{1,2})?)\\s*$currencyPattern""", RegexOption.IGNORE_CASE)

        val fwdMatch = amountRegex.find(beforeBalance)
        val revMatch = if (fwdMatch == null) revAmountRegex.find(beforeBalance) else null
        val match = fwdMatch ?: revMatch ?: return null

        val rawNum = if (fwdMatch != null) match.groupValues[2] else match.groupValues[1]
        val rawCurr = if (fwdMatch != null) match.groupValues[1] else match.groupValues[2]

        val cleanedNum = if (rawNum.contains(",") && rawNum.contains(".")) rawNum.replace(",", "")
        else rawNum.replace(",", ".")
        val amount = cleanedNum.toDoubleOrNull() ?: return null
        if (amount <= 0.0) return null

        val currency = when (rawCurr.lowercase()) {
            "جنيه" -> "EGP"
            "دولار" -> "USD"
            "ريال" -> "SAR"
            "درهم" -> "AED"
            else -> rawCurr.uppercase()
        }

        val balRegex = Regex("""available\\s+bal\\.?\\s*(EGP|USD|EUR|SAR|AED|GBP|KWD|QAR|CAD|AUD)?\\s*([0-9]+(?:[.,][0-9]{1,2})?)""", RegexOption.IGNORE_CASE)
        val availableBalance = balRegex.find(text)?.groupValues?.get(2)?.replace(",", ".")?.toDoubleOrNull()

        val isIpn = listOf("ipn", "instapay", "instant payment", "transfer", "تحويل", "فوري", "انستاباي").any { it in lower } &&
                !lower.contains("credit card") && !lower.contains("debit card")

        val cardRegex = Regex("""(Credit|Debit|Prepaid)?\\s*Card\\s*([*Xx]+)?(\\d{4})""", RegexOption.IGNORE_CASE)
        val cardMatch = cardRegex.find(text) ?: Regex("""[*Xx]{2,}(\\d{4})""").find(text)

        val cardType: String
        val cardNumber: String
        val isCredit: Boolean

        if (isIpn) {
            cardType = "IPN TRANSFER"
            cardNumber = ""
            isCredit = false
        } else if (cardMatch != null) {
            val rawType = cardMatch.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: if (lower.contains("credit")) "Credit" else "Debit"
            val last4 = cardMatch.groupValues.lastOrNull { it.length == 4 && it.all(Char::isDigit) } ?: ""
            isCredit = rawType.equals("Credit", true) || lower.contains("credit card")
            cardType = if (isCredit) "Credit Card" else "Debit Card"
            cardNumber = if (last4.isNotEmpty()) "****$last4" else ""
        } else {
            if (lower.contains("credit")) {
                isCredit = true
                cardType = "Credit Card"
                cardNumber = ""
            } else if (lower.contains("debit")) {
                isCredit = false
                cardType = "Debit Card"
                cardNumber = ""
            } else {
                isCredit = false
                cardType = "IPN TRANSFER"
                cardNumber = ""
            }
        }

        val merchant = if (isIpn) "" else {
            Regex("""@([^\\s,]+)""").find(text)?.groupValues?.get(1)?.trim()
                ?: Regex("""(?:at|لدى|في)\\s+([A-Za-z0-9_\\-\\u0600-\\u06FF]+)""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.trim()
                ?: ""
        }

        return TransactionEntity(
            bankName = sender.trim(),
            cardType = cardType,
            cardNumber = cardNumber,
            isCredit = isCredit,
            amount = amount,
            currency = currency,
            merchant = merchant,
            isOnline = false,
            mainCategory = "",
            subCategory = "",
            availableBalance = availableBalance,
            smsBody = text,
            timestamp = smsTimestamp,
            isManual = false
        )
    }
}