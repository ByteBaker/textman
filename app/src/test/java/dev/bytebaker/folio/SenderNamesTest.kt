package dev.bytebaker.folio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            "AZ-INDIGO" to "IndiGo",
            "AZ-Indigo" to "Indigo",
        )) {
            assertEquals(address, name, businessSenderName(address))
        }
    }

    @Test fun logosRequireTheExactRegisteredIdentity() {
        assertEquals(R.drawable.sender_sbi, senderLogo("VM-CBSSBI-T"))
        assertEquals(R.drawable.sender_jio, senderLogo("JK-JIOINF-S"))
        assertEquals(R.drawable.sender_paytm, senderLogo("AD-PAYTMC-S"))
        assertNull(senderLogo("CBSSBI"))
        assertNull(senderLogo("VM-cbssbi-T"))
        assertNull(senderLogo("AD-PAYTMB-S"))
        assertNull(senderLogo("JK-JIOMRT-S"))
        assertNull(senderLogo("+15550100223"))
    }
}
