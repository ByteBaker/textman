package dev.bytebaker.folio

import androidx.annotation.DrawableRes
import java.util.Locale
import uniffi.organizer.businessSenderId

private val registeredAddress = Regex("^[A-Za-z]{2}-([A-Za-z0-9]{2,6})(?:-[PpSsTtGg])?$")

internal fun registeredSenderId(address: String): String? =
    registeredAddress.matchEntire(address.trim())?.groupValues?.get(1)

// Cleanup groups related services. A logo belongs to the specific registered sender.
private class Business(
    val name: String,
    @field:DrawableRes val logo: Int?,
    val group: String,
    val conversationId: String,
)

private val senders = buildMap {
    // The first listed header identifies each business, including aliases with different logos.
    val firstHeader = mutableMapOf<String, String>()
    fun brand(name: String, vararg ids: String, @DrawableRes logo: Int? = null, group: String = name) {
        val business = Business(name, logo, group, firstHeader.getOrPut(name) { ids.first() })
        for (id in ids) put(id, business)
    }
    brand("Paytm", "PAYTMC", "PAYTMH", "IPAYTM", "iPaytm", "BPAYTM", "FPAYTM", "ONECOM", "VPAYTM",
        logo = R.drawable.sender_paytm)
    brand("Paytm", "PAYTM")
    brand("Paytm Payments Bank", "PAYTMB", "PYTMBK", group = "Paytm")
    brand("Paytm Insurance", "PAYTMI", group = "Paytm")
    brand("Paytm Money", "PAYTMM", "MPAYTM", group = "Paytm")
    brand("Famizi", "FAMIZI")
    brand("FamApp", "FAMAPP", "FAMPAY")
    brand(
        "Airtel", "AIRTEL", "AIRINF", "AIRAPP", "AIRBIL", "AIRDUE", "AIRMIS", "AIRNTW", "AIROPT",
        "AIRPMT", "AIRSVC", "AIRTMO", "AIRUPD", "AIRUPG", "AIRWEB", logo = R.drawable.sender_airtel,
    )
    brand("Airtel", "AIRTLA")
    brand("Airtel Payments Bank", "AIRBNK", "AIRBSE", "AIRBSI")
    brand("Akasa Air", "AKASA")
    brand("Akasa Air", "AKASAA", logo = R.drawable.sender_akasa)
    brand("Amazon", "AMAZON", "AMZNIN", "AMAZNS")
    brand("AU Small Finance Bank", "AUBANK", "AUBMSG", "AUBSMS", "AUDOST", "AUITSM")
    brand("Axis Bank", "AXISB", "AXISBK", "AXISIN", "AXISMR", "AXISPR", "AXISSR", "AxisBK", "AxisMR",
        "AxisSR", "AxisBk", "axisbk", "axismr", "axissr", logo = R.drawable.sender_axis)
    brand("Axis Bank", "AXISMB")
    brand("Bank of Baroda", "BOBSMS", "BOBTXN")
    brand("Blue Dart", "BLUDRT", "BLUEDART")
    brand("Canara Bank", "CANBNK")
    brand("Dish TV", "DISHTV")
    brand("EPFO", "EPFOHO")
    brand("Federal Bank", "FEDBNK")
    brand("Flipkart", "FLPKRT", "flpkrt", logo = R.drawable.sender_flipkart)
    brand("Flipkart", "FKART")
    brand("Google", "GOOGLE")
    brand(
        "HDFC Bank",
        "HDFCAL", "HDFCBA", "HDFCBK", "HDFCBN", "HDFCCC", "HDFCDC", "HDFCFD",
        "HDFCGC", "HDFCHI", "HDFCHL", "HDFCIT", "HDFCPL", "HDFCRD",
        "HDFCSD", "HDFCSE", "HDFCUN", "HDFSET", "hdfcsd", "hdfcbn", "hdfcbk", "HDFCBk",
        logo = R.drawable.sender_hdfc,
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
        "ICICI Bank", "ICBANK", "ICIBNK", "ICICBK", "ICICIB", "ICICIH", "ICICIK", "ICICIL",
        "ICICTC", "ICIEMP", "ICIOTP", "Icbank", "ICICIO", "ICICIS", "ICICIT", logo = R.drawable.sender_icici,
    )
    brand("IDBI Bank", "IDBIBK")
    brand("India Post Payments Bank", "IPBMSG")
    brand("IndusInd Bank", "INDUSB")
    brand("IDFC FIRST Bank", "IDFCFB", "IDFCBK")
    brand("Indian Railways", "IRCTCI", "IRCTCi", "IRCTCR", "IRSMSA", "IRSMSa", "IRCRIS",
        logo = R.drawable.sender_rail)
    brand("Indian Railways", "IRCTC", "IRCTCS")
    brand("India Post", "INPOST", logo = R.drawable.sender_post)
    brand("India Post", "INDPOST", "IPOST")
    brand(
        "Jio", "JIOAPP", "JIOARW", "JIOBAL", "JIODLT", "JIOECT", "JIOENG", "JIOENT",
        "JIOFBR", "JIOFCE", "JIOFON", "JIOGMS", "JIOGSA", "JIOGST", "JIOGTE", "JIOHRC",
        "JIOIMP", "JIOINF", "JIOKBC", "JIOLBS", "JIOMCC", "JIOMET", "JIONET", "JIONEW",
        "JIONPR", "JIOPAY", "JIORET", "JIORLY", "JIOSHP", "JIOSLP", "JIOSVC", "JIOSVY",
        "JIOTLK", "JIOTMT", "JIOWLT", "JPRIME", "ISOCOP", "LYFHLP", "LYFSVC", "MGETIT",
        "NAMSTE", "REGINF", "RILINF", "JioPay", "JioNew", "JIOCPN", "JIOVOC", "620016", "620046",
        logo = R.drawable.sender_jio,
    )
    brand("JioMart", "JIOMRT", logo = R.drawable.sender_jiomart, group = "Jio")
    brand("Jio Payments Bank", "JIOPBL", "JIOPBS", logo = R.drawable.sender_jio, group = "Jio")
    brand("Jio", "JIO", "JIOPAGE", "JIOPAGES", "MYJIO", "RELIJC")
    brand("Karur Vysya Bank", "KVBANK")
    brand("Kotak Mahindra Bank", "KOTAKB")
    brand("Kotak Mutual Fund", "KOTAKM")
    brand("MobiKwik", "MOBIKW")
    brand("Myntra", "MYNTRA")
    brand("NSDL", "NSDLDP")
    brand("NSDL Payments Bank", "NSDLCD")
    brand("Ola", "OLACAB", "OLACBS")
    brand("PhonePe", "PHONPE", "PHONEP", logo = R.drawable.sender_phonepe)
    brand("Razorpay", "RZRPAY", logo = R.drawable.sender_razorpay)
    brand("SBI Card", "GOSBIC", "MYSBIC", "SBICAE", "SBICAI", "SBICAU", "SBICGV",
        "SBICHR", "SBICIT", "SBICMR", "SBICRD", "SBICSR", "SBICTR", "SBIOLA")
    brand("SBI General Insurance", "SBIGEN")
    brand(
        "State Bank of India",
        "ATMSBI", "CBSSBI", "SBBJNB", "SBEPAY", "SBHINB", "SBIAPP", "SBIATM", "SBIBNK",
        "SBIINB", "SBIINF", "SBIKYC", "SBIONB", "SBIOTP", "SBIPAY", "SBIPBS", "SBIPOS",
        "SBIPSG", "SBIREG", "SBISEC", "SBISME", "SBISOC", "SBIUPI", "SBIWAL", "SBIWEB",
        "SBMINB", "SBPINB", "SBSSBI", "SBTINB", "SBYONO", "ATMSMS", "CCRSBI", "CSDSBI", "CTDSBI", "DBPSBI", "FIDSBI",
        "SBePay", logo = R.drawable.sender_sbi,
    )
    brand("Swiggy", "SWIGGY", logo = R.drawable.sender_swiggy)
    brand("Uber", "UBER", "UBERIN")
    brand("UIDAI", "UIDAI", "AADHAR", "ADHAAR")
    brand("Upstox", "UPSTOX")
    brand("Vi", "VFCARE", "VICARE", "ViCARE", "ViSHOP", "ViROAM", "VILIMP", "ViPLAN", "ViPACK",
        "ViDEAL", "ViNSIM", "JoinVi", "RECHVi", logo = R.drawable.sender_vi)
    brand("Vi", "VILOTP", "IDEACL")
    brand("WhatsApp", "WHATSAPP", "WTSPIN")
    brand("Yes Bank", "YESBNK")
    brand("Zomato", "ZOMATO")
    brand("Ajio", "AJIOIN")
    brand("Aster DM Healthcare", "ASTERL")
    brand("Bharat Petroleum", "BPCLIN")
    brand("BookMyShow", "AMZBMS", logo = R.drawable.sender_bookmyshow)
    brand("BSE", "BSELTD")
    brand("CallHealth", "CALHLT")
    brand("CDSL", "CDSLEV", "CDSLTX")
    brand("Cleartrip", "CLRTRP", "clrtrp", "CTTRIP", logo = R.drawable.sender_cleartrip)
    brand("Clove Dental", "CLOVED")
    brand("Crownit", "CROWNT")
    brand("Delhivery", "DLHVRY", "DELVRY", "DLDRCT", logo = R.drawable.sender_delhivery)
    brand("Delhivery", "DELHIVERY")
    brand("DTDC", "DTDC", "DTDCAP", "DTDCBL", "DTDCBR", "DTDCCM", "DTDCCR", "DTDCDZ", "DTDCFA",
        "DTDCIL", "DTDCIN", "DTDCOT", "DTDCPL", "DTDCPR", "DTDCSC", "DTDCSP", "DTDCTR", "DTDCWL")
    brand("Domino’s", "DOMINO")
    brand("Ekart", "EKARTL", "ekartl")
    brand("Eureka Forbes", "EUREKA")
    brand("FedEx", "FEDEX")
    brand("Government of Uttar Pradesh", "UPGOVT")
    brand("GyFTR", "GYFTRR")
    brand("Income Tax Department", "ITDCPC")
    brand("Indian Bank", "INDBNK", "IndBnk", "indbnk", logo = R.drawable.sender_indianbank)
    brand("IndiGo", "INDIGO", "IndiGo", "INDOFF", "KACHNG", logo = R.drawable.sender_indigo)
    brand("Karnataka e-Governance", "MOBKAR")
    brand("Liberty General Insurance", "LIBGEN")
    brand("LIC", "LICIND")
    brand("NoBroker", "NBHOME")
    brand("NSDL Database Management", "NIRSMS")
    brand("NSE", "NSESMS")
    brand("Paisabazaar", "PBSORT")
    brand("Passport Seva", "TCSPSK")
    brand("PharmEasy", "PHEASY", "PHRMSY", logo = R.drawable.sender_pharmeasy)
    brand("Rapido", "RAPIDO")
    brand("Shadowfax", "SFXDEL", "SFXEXP", "SFXREV")
    brand("Shiprocket", "SHIPROCKET", "SHIPRO", "SHIPRT", "SHIPRX", "SHPRKT")
    brand("Xpressbees", "XBALRT", "XBINFO", "XPBEES")
    brand("Tata 1mg", "IONEMG")
    brand("Tata CLiQ", "MYCLIQ")
    brand("TVS Motor", "TVSMOT", "TVSMTR")
    brand("United India Insurance", "UIICHO")
    brand("VAHAN", "VAAHAN")
    brand("Bajaj Finance", "BFLFIN")
    brand("BHIM", "BHIMAP")
    brand("BSNL", "BSNLIN", "BSNLCT", "BSNLNP", "BSNLSP", logo = R.drawable.sender_bsnl)
    brand("CIBIL", "CIBILA")
    brand("Central KYC Registry", "CKYCR")
    brand("Croma", "TNCRMA")
    brand("Department of Telecommunications", "DOTGOI")
    brand("Foxy", "BEFOXY")
    brand("Go Colors", "GOCLRS")
    brand("Gowelnext", "WELNEX")
    brand("Harita Insurance Broking", "HIBLLP")
    brand("ICICI Lombard", "ILOMBD")
    brand("Juspay", "JUSPAY")
    brand("National Consumer Helpline", "NCHSMS")
    brand("National Disaster Management Authority", "NDMAEW")
    brand("PayU", "PAYUMN")
    brand("Tanishq", "NEUTTN", logo = R.drawable.sender_tanishq)
    brand("Tata Neu", "TNIHCL")
    brand("Titan", "NEUXTW", "TITNWO")
    brand("TRAI", "TRAIND")
    brand("WareIQ", "WAREIQ")
    brand("AIIMS Jodhpur", "AIIMSJ")
    brand("Bengaluru Police", "BSCPHL")
    brand("eKavach", "EKVACH")
    brand("Excitel", "EXCITE", "LEOBIZ")
    brand("iDelta", "IDELTA")
    brand("Onsurity", "ONSRTY")
    brand("Pathkind Labs", "PKLABS")
    brand("Redcliffe Labs", "RCLCOR")
    brand("Tata Play", "GRSDTH")
}

internal fun businessSenderName(address: String): String? = businessSenderId(address)?.let { id ->
    knownSender(address)?.group ?: if (id == "INDIGO") registeredSenderId(address) ?: address.trim() else id
}

internal fun knownBusinessSenderName(address: String): String? = knownSender(address)?.name

internal fun businessConversationId(address: String): String? = knownSender(address)?.conversationId

private fun knownSender(address: String): Business? {
    val id = registeredSenderId(address)
    val raw = id ?: address.trim()
    if (id == null && raw.all(Char::isDigit)) return null
    senders[raw]?.let { return it }
    // Only the listed spellings identify the airline. Other case variants can have different owners.
    val header = raw.uppercase(Locale.ROOT)
    return if (header == "INDIGO") null else senders[header]
}

// Case variants can have different owners. Never infer a logo from a name, phone number or SMS body.
@DrawableRes
internal fun senderLogo(address: String): Int? = registeredSenderId(address)?.let { senders[it]?.logo }
