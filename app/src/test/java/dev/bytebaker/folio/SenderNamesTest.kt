package dev.bytebaker.folio

import org.junit.Assert.assertEquals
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
        )) {
            assertEquals(address, name, businessSenderName(address))
        }
    }
}
