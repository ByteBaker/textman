package dev.bytebaker.folio

import uniffi.organizer.businessSenderId

// Rust strips carrier prefixes and category suffixes. See docs/parity.md for the alias sources.
private val senderNames = buildMap {
    fun brand(name: String, vararg ids: String) = ids.forEach { put(it, name) }
    brand("Paytm", "PAYTM", "PAYTMB", "PAYTMC", "PAYTMH", "PAYTMI", "PAYTMM", "MPAYTM", "IPAYTM")
    brand("Famizi", "FAMIZI")
    brand("FamApp", "FAMAPP", "FAMPAY")
    brand("Airtel", "AIRTEL", "AIRINF", "AIRTLA")
    brand("Airtel Payments Bank", "AIRBNK", "AIRBSE", "AIRBSI")
    brand("Akasa Air", "AKASA", "AKASAA")
    brand("Amazon", "AMAZON", "AMZNIN", "AMAZNS")
    brand("AU Small Finance Bank", "AUBANK", "AUBMSG", "AUBSMS", "AUDOST", "AUITSM")
    brand("Axis Bank", "AXISB", "AXISBK", "AXISIN", "AXISMB", "AXISMR", "AXISPR", "AXISSR")
    brand("Bank of Baroda", "BOBSMS", "BOBTXN")
    brand("Blue Dart", "BLUDRT", "BLUEDART")
    brand("Canara Bank", "CANBNK")
    brand("Dish TV", "DISHTV")
    brand("EPFO", "EPFOHO")
    brand("Federal Bank", "FEDBNK")
    brand("Flipkart", "FLPKRT", "FKART")
    brand("Google", "GOOGLE")
    brand(
        "HDFC Bank",
        "HDFCAL", "HDFCBA", "HDFCBK", "HDFCBN", "HDFCCC", "HDFCDC", "HDFCFD",
        "HDFCGC", "HDFCHI", "HDFCHL", "HDFCIT", "HDFCPL", "HDFCRD",
        "HDFCSD", "HDFCSE", "HDFCUN", "HDFSET",
    )
    brand("HDFC ERGO", "HDFCGI")
    brand("HDFC Life", "HDFCLE", "HDFCLI", "HDFCOI", "HDFCPD", "HDFCPN")
    brand("HDFC Mutual Fund", "HDFCMF")
    brand("HDFC Securities", "HDFCIN", "HDFCSC", "HDFCSL")
    brand(
        "HPCL",
        "DTPLUS", "HPCL", "HPCLCC", "HPCLIS", "HPCLLI", "HPCLPG", "HPCPAY", "HPDBTL",
        "HPGAS", "HPGASA", "HPGASC", "HPGASD", "HPPAYS", "HPSWYM", "REFUEL",
    )
    brand(
        "ICICI Bank",
        "ICBANK", "ICIBNK", "ICICBK", "ICICIB", "ICICIH", "ICICIK", "ICICIL",
        "ICICIO", "ICICIS", "ICICIT", "ICICTC", "ICIEMP", "ICIOTP",
    )
    brand("IDBI Bank", "IDBIBK")
    brand("India Post Payments Bank", "IPBMSG")
    brand("IndusInd Bank", "INDUSB")
    brand("IDFC FIRST Bank", "IDFCFB", "IDFCBK")
    brand("Indian Railways", "IRCTC", "IRCTCS", "IRCTCI", "IRCTCR", "IRSMSA", "IRCRIS")
    brand("India Post", "INDPOST", "INPOST", "IPOST")
    brand(
        "Jio",
        "JIO", "JIOAPP", "JIOARW", "JIOBAL", "JIOCPN", "JIODLT", "JIOECT", "JIOENG", "JIOENT",
        "JIOFBR", "JIOFCE", "JIOFON", "JIOGMS", "JIOGSA", "JIOGST", "JIOGTE", "JIOHRC",
        "JIOIMP", "JIOINF", "JIOKBC", "JIOLBS", "JIOMCC", "JIOMET", "JIOMRT", "JIONET",
        "JIONEW", "JIONPR", "JIOPAGE", "JIOPAGES", "JIOPAY", "JIOPBL", "JIOPBS", "JIORET",
        "JIORLY", "JIOSHP", "JIOSLP", "JIOSVC", "JIOSVY", "JIOTLK", "JIOTMT", "JIOVOC", "JIOWLT",
        "JPRIME", "MYJIO", "RELIJC",
    )
    brand("Karur Vysya Bank", "KVBANK")
    brand("Kotak Mahindra Bank", "KOTAKB")
    brand("Kotak Mutual Fund", "KOTAKM")
    brand("MobiKwik", "MOBIKW")
    brand("Myntra", "MYNTRA")
    brand("NSDL", "NSDLDP")
    brand("NSDL Payments Bank", "NSDLCD")
    brand("Ola", "OLACAB", "OLACBS")
    brand("PhonePe", "PHONPE", "PHONEP")
    brand("Razorpay", "RZRPAY")
    brand("SBI Card", "GOSBIC", "MYSBIC", "SBICAE", "SBICAI", "SBICAU", "SBICGV",
        "SBICHR", "SBICIT", "SBICMR", "SBICRD", "SBICSR", "SBICTR", "SBIOLA")
    brand("SBI General Insurance", "SBIGEN")
    brand(
        "State Bank of India",
        "ATMSBI", "CBSSBI", "SBBJNB", "SBEPAY", "SBHINB", "SBIAPP", "SBIATM", "SBIBNK",
        "SBIINB", "SBIINF", "SBIKYC", "SBIONB", "SBIOTP", "SBIPAY", "SBIPBS", "SBIPOS",
        "SBIPSG", "SBIREG", "SBISEC", "SBISME", "SBISOC", "SBIUPI", "SBIWAL", "SBIWEB",
        "SBMINB", "SBPINB", "SBSSBI", "SBTINB", "SBYONO",
    )
    brand("Swiggy", "SWIGGY")
    brand("Uber", "UBER", "UBERIN")
    brand("UIDAI", "UIDAI", "AADHAR", "ADHAAR")
    brand("Upstox", "UPSTOX")
    brand("Vi", "VILOTP", "IDEACL", "VFCARE")
    brand("WhatsApp", "WHATSAPP", "WTSPIN")
    brand("Yes Bank", "YESBNK")
    brand("Zomato", "ZOMATO")
    brand("Ajio", "AJIOIN")
    brand("Aster DM Healthcare", "ASTERL")
    brand("Bharat Petroleum", "BPCLIN")
    brand("BookMyShow", "AMZBMS")
    brand("BSE", "BSELTD")
    brand("CallHealth", "CALHLT")
    brand("CDSL", "CDSLEV", "CDSLTX")
    brand("Cleartrip", "CLRTRP")
    brand("Clove Dental", "CLOVED")
    brand("Crownit", "CROWNT")
    brand("Delhivery", "DLHVRY", "DELHIVERY")
    brand("DTDC", "DTDC")
    brand("Domino’s", "DOMINO")
    brand("Ekart", "EKARTL")
    brand("Eureka Forbes", "EUREKA")
    brand("FedEx", "FEDEX")
    brand("Government of Uttar Pradesh", "UPGOVT")
    brand("GyFTR", "GYFTRR")
    brand("Income Tax Department", "ITDCPC")
    brand("Indian Bank", "INDBNK")
    brand("IndiGo", "INDIGO")
    brand("Karnataka e-Governance", "MOBKAR")
    brand("Liberty General Insurance", "LIBGEN")
    brand("LIC", "LICIND")
    brand("NoBroker", "NBHOME")
    brand("NSDL Database Management", "NIRSMS")
    brand("NSE", "NSESMS")
    brand("Paisabazaar", "PBSORT")
    brand("Passport Seva", "TCSPSK")
    brand("PharmEasy", "PHEASY", "PHRMSY")
    brand("Rapido", "RAPIDO")
    brand("Shadowfax", "SFXDEL", "SFXEXP", "SFXREV")
    brand("Shiprocket", "SHIPROCKET")
    brand("Tata 1mg", "IONEMG")
    brand("Tata CLiQ", "MYCLIQ")
    brand("TVS Motor", "TVSMOT", "TVSMTR")
    brand("United India Insurance", "UIICHO")
    brand("VAHAN", "VAAHAN")
    brand("Xpressbees", "XPBEES")
}

internal fun businessSenderName(address: String): String? =
    businessSenderId(address)?.let { senderNames[it] ?: it }

internal fun knownBusinessSenderName(address: String): String? =
    businessSenderId(address)?.let(senderNames::get)
