package dev.bytebaker.folio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderNamesTest {
    @Test fun exactAliasesKeepBrandsAndSimilarHeadersDistinct() {
        for ((address, name) in listOf(
            "JD-JIOCPN-P" to "Jio",
            "bx-jiopbs-s" to "Jio",
            "VK-JIOPBL" to "Jio",
            "JM-JIOMRT-S" to "Jio",
            "AZ-JIOTWW" to "JIOTWW",
            "AZ-CBSSBI" to "State Bank of India",
            "AZ-SBIGEN" to "SBI General Insurance",
            "AZ-AKASAA" to "Akasa Air",
            "AZ-ICICIO" to "ICICI Bank",
            "AZ-HPCLCC" to "HPCL",
            "AZ-HPCLIN" to "HPCLIN",
            "AZ-HDFCLI" to "HDFC Life",
            "AZ-HDFCBK" to "HDFC Bank",
            "AZ-DLDRCT" to "Delhivery",
            "AZ-SHPRKT-S" to "Shiprocket",
            "AZ-DTDCSP" to "DTDC",
            "AZ-XBINFO" to "Xpressbees",
            "AZ-bpaytm" to "Paytm",
            "AZ-EXCITE" to "Excitel",
            "AZ-LEOBIZ-S" to "Excitel",
            "AZ-TNCRMA" to "Croma",
            "AD-SPCOIN-S" to "Flipkart SuperCoins",
            "JM-RSHCLR" to "Royal Sundaram",
            "JX-ISATHI-G" to "Sanchar Saathi",
            "AZ-INDIGO" to "IndiGo",
            "AZ-Indigo" to "Indigo",
        )) {
            assertEquals(address, name, businessSenderName(address))
        }
    }

    @Test fun conversationAliasesRespectServiceAndHeaderBoundaries() {
        assertEquals("AX-ICICIB-T".senderKey("IN"), "JD-ICICIT-S".senderKey("IN"))
        assertEquals("AX-AKASA-T".senderKey("IN"), "VM-AKASAA-S".senderKey("IN"))
        assertEquals("AD-SPCOIN-S".senderKey("IN"), "AX-SPCOIN".senderKey("IN"))
        assertNotEquals("AD-SPCOIN-S".senderKey("IN"), "AX-FLPKRT".senderKey("IN"))
        assertEquals("JD-JIOCPN-P".senderKey("IN"), "MYJIO".senderKey("IN"))
        assertNotEquals("JD-JIOCPN-P".senderKey("IN"), "JM-JIOMRT-S".senderKey("IN"))
        for (unknown in listOf("AX-Indigo-S", "VM-ICICIP-T", "620016", "Unlisted")) {
            assertNull(unknown, businessConversationId(unknown))
        }
    }

    @Test fun unlistedHeadersGroupAcrossOperatorsAndTypesOnly() {
        val key = "AX-UNLIST-P".senderKey("IN")
        for (same in listOf("VM-UNLIST-S", "jd-UNLIST-t", "BZ-UNLIST", key)) assertEquals(same, key, same.senderKey("IN"))
        for (other in listOf("AX-Unlist-P", "AX-UNLISX-P", "UNLIST", "AX-UNLIST-X")) assertNotEquals(other, key, other.senderKey("IN"))
        // A header made of digits is neither a phone number nor a short code.
        assertEquals("AX-620040-P".senderKey("IN"), "VM-620040".senderKey("IN"))
        assertNotEquals("AX-620040-P".senderKey("IN"), "620040".senderKey("IN"))
        assertFalse("AX-620040-P".senderKey("IN").all { it == '+' || it.isDigit() })
        assertEquals("AX-Indigo-S".senderKey("IN"), "VM-Indigo-P".senderKey("IN"))
        assertNotEquals("AX-Indigo-S".senderKey("IN"), "AX-INDIGO-S".senderKey("IN"))
    }

    @Test fun businessBlocksWarnForEveryGroupedSenderId() {
        for (business in listOf("AX-HDFCBK-P", "HDFCBK", "MYJIO", "VM-UNLIST-S", "AX-620040-P")) assertTrue(business, isBusinessSender(business))
        for (other in listOf("+919000000001", "56161", "620040", "Mira")) assertFalse(other, isBusinessSender(other))
    }

    @Test fun logosRequireTheExactRegisteredIdentity() {
        assertEquals(R.drawable.sender_sbi, senderLogo("VM-CBSSBI-T"))
        assertEquals(R.drawable.sender_jio, senderLogo("JK-JIOINF-S"))
        assertEquals(R.drawable.sender_paytm, senderLogo("AD-PAYTMC-S"))
        assertNull(senderLogo("CBSSBI"))
        assertNull(senderLogo("VM-cbssbi-T"))
        assertEquals(R.drawable.sender_paytmbank, senderLogo("AD-PAYTMB-S"))
        assertEquals(R.drawable.sender_jiomart, senderLogo("JK-JIOMRT-S"))
        assertEquals("JioMart", knownBusinessSenderName("JK-JIOMRT-S"))
        assertEquals("Jio Payments Bank", knownBusinessSenderName("AD-JIOPBS-S"))
        assertEquals("Jio", businessSenderName("AD-JIOPBS-S"))
        assertEquals("IndiGo", knownBusinessSenderName("AD-IndiGo-S"))
        assertEquals(R.drawable.sender_indigo, senderLogo("AD-IndiGo-S"))
        assertEquals("Jio", knownBusinessSenderName("VM-620016-P"))
        assertNull(businessSenderName("VM-620016-P"))
        assertNull(knownBusinessSenderName("620016"))
        assertNull(senderLogo("620016"))
        assertEquals("Jio", businessSenderName("JK-JIOMRT-S"))
        assertEquals("Paytm Payments Bank", knownBusinessSenderName("AD-PAYTMB-S"))
        assertEquals("Paytm", businessSenderName("AD-PAYTMB-S"))
        for (unknown in listOf("AX-JIOXXX-S", "VM-ICICIP-T", "VM-HDFCLX-S", "VM-AIRBNK-T", "AX-Indigo-S",
            "VM-SBICRD-S", "VM-JIOAPP-X", "Jio")) assertNull(unknown, senderLogo(unknown))
        assertNull(senderLogo("+15550100223"))
    }

    @Test fun relatedServicesHaveDistinctIcons() {
        for ((first, second) in listOf(
            "AD-SBIGEN-S" to "JD-SBIUPI-T",
            "VM-HDFCLI-S" to "AD-HDFCBK-T",
            "AX-PYTMBK-S" to "JD-PAYTMC-P",
            "AD-NSDLCD-T" to "JD-NSDLDP-T",
            "AD-NSDLCD-T" to "AX-NIRSMS-S",
        )) {
            assertNotEquals(first, checkNotNull(senderLogo(first)), checkNotNull(senderLogo(second)))
        }
        assertNull(senderLogo("AX-iONEMG-S"))
        assertNull(senderLogo("VM-SFXDEL-X"))
    }

    @Test fun serviceAliasesShareTheSameLogoAcrossNetworksAndCategories() {
        for ((logo, aliases) in listOf(
            R.drawable.sender_jio to listOf("AX-JIONEW-S", "jk-JIOFON-p", "VD-JIOPAY", "VM-JIOGTE", "AM-ISOCOP",
                "AX-JIOPBL-T", "AX-JIOPBS-S", "VK-JioPay", "JD-JioNew", "AX-JIOVOC-P", "AD-JIOCPN", "VM-620016-P"),
            R.drawable.sender_sbi to listOf("JD-SBIUPI-T", "AD-SBYONO", "AX-SBIBNK-S"),
            R.drawable.sender_paytm to listOf("AD-ONECOM", "AX-PAYTMC-S"),
            R.drawable.sender_hdfc to listOf("VM-HDFCBK-T", "AX-HDFCCC-S"),
            R.drawable.sender_icici to listOf("AX-ICICIB-T", "AX-ICIOTP", "VM-ICICIT-T"),
            R.drawable.sender_pharmeasy to listOf("AX-PHRMSY-S", "JD-PHEASY-P"),
            R.drawable.sender_airtel to listOf("AX-AIRINF-S", "VM-AIRTEL-P"),
            R.drawable.sender_shadowfax to listOf("AX-SFXDEL-S", "AD-SFXEXP", "VM-SFXREV-T"),
            R.drawable.sender_hdfclife to listOf("AD-HDFCLI-S", "JD-HDFCLE-P", "AX-HDFCPN"),
            R.drawable.sender_hpcl to listOf("AX-HPCLCC-S", "JD-HPGASA", "AD-HPGASa-S"),
            R.drawable.sender_onemg to listOf("AX-iOneMG-S", "VD-IONEMG-P"),
            R.drawable.sender_excitel to listOf("AX-EXCITE", "AD-LEOBIZ-P"),
            R.drawable.sender_delhivery to listOf("AM-DLHVRY", "VM-DELVRY-S"),
        )) {
            for (address in aliases) assertEquals(address, logo, senderLogo(address))
        }
    }
}
