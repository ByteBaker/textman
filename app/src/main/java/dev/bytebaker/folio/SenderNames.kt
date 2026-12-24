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
    brand("Paytm Payments Bank", "PAYTMB", "PYTMBK", logo = R.drawable.sender_paytmbank, group = "Paytm")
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
    brand("Blue Dart", "BLUDRT", logo = R.drawable.sender_bluedart)
    brand("Blue Dart", "BLUEDART")
    brand("Canara Bank", "CANBNK")
    brand("Dish TV", "DISHTV")
    brand("EPFO", "EPFOHO", logo = R.drawable.sender_epfo)
    brand("Federal Bank", "FEDBNK")
    brand("Flipkart", "FLPKRT", "flpkrt", logo = R.drawable.sender_flipkart)
    brand("Flipkart", "FKART")
    brand("Flipkart SuperCoins", "SPCOIN", logo = R.drawable.sender_supercoins)
    brand("Google", "GOOGLE")
    brand(
        "HDFC Bank",
        "HDFCAL", "HDFCBA", "HDFCBK", "HDFCBN", "HDFCCC", "HDFCDC", "HDFCFD",
        "HDFCGC", "HDFCHI", "HDFCHL", "HDFCIT", "HDFCPL", "HDFCRD",
        "HDFCSD", "HDFCSE", "HDFCUN", "HDFSET", "hdfcsd", "hdfcbn", "hdfcbk", "HDFCBk",
        logo = R.drawable.sender_hdfc,
    )
    brand("HDFC ERGO", "HDFCGI")
    brand("HDFC Life", "HDFCLE", "HDFCLI", "HDFCOI", "HDFCPD", "HDFCPN", logo = R.drawable.sender_hdfclife)
    brand("HDFC Mutual Fund", "HDFCMF")
    brand("HDFC Securities", "HDFCIN", "HDFCSC", "HDFCSL")
    brand(
        "HPCL",
        "DTPLUS", "HPCL", "HPCLCC", "HPCLIS", "HPCLLI", "HPCLPG", "HPCPAY", "HPDBTL",
        "HPGAS", "HPGASA", "HPGASa", "HPGASC", "HPGASD", "HPPAYS", "HPSWYM", "REFUEL",
        logo = R.drawable.sender_hpcl,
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
    brand("Myntra", "MYNTRA", logo = R.drawable.sender_myntra)
    brand("NSDL", "NSDLDP", logo = R.drawable.sender_nsdl)
    brand("NSDL Payments Bank", "NSDLCD", logo = R.drawable.sender_nsdlbank)
    brand("Ola", "OLACAB", "OLACBS", logo = R.drawable.sender_ola)
    brand("PhonePe", "PHONPE", "PHONEP", logo = R.drawable.sender_phonepe)
    brand("Razorpay", "RZRPAY", logo = R.drawable.sender_razorpay)
    brand("SBI Card", "GOSBIC", "MYSBIC", "SBICAE", "SBICAI", "SBICAU", "SBICGV",
        "SBICHR", "SBICIT", "SBICMR", "SBICRD", "SBICSR", "SBICTR", "SBIOLA")
    brand("SBI General Insurance", "SBIGEN", logo = R.drawable.sender_sbigeneral)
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
    brand("UIDAI", "UIDAI", "AADHAR", "ADHAAR", logo = R.drawable.sender_uidai)
    brand("Upstox", "UPSTOX")
    brand("Vi", "VFCARE", "VICARE", "ViCARE", "ViSHOP", "ViROAM", "VILIMP", "ViPLAN", "ViPACK",
        "ViDEAL", "ViNSIM", "JoinVi", "RECHVi", logo = R.drawable.sender_vi)
    brand("Vi", "VILOTP", "IDEACL")
    brand("WhatsApp", "WHATSAPP", "WTSPIN")
    brand("Yes Bank", "YESBNK", logo = R.drawable.sender_yesbank)
    brand("Zomato", "ZOMATO")
    brand("Ajio", "AJIOIN", logo = R.drawable.sender_ajio)
    brand("Aster DM Healthcare", "ASTERL", logo = R.drawable.sender_aster)
    brand("Bharat Petroleum", "BPCLIN", logo = R.drawable.sender_bpcl)
    brand("BookMyShow", "AMZBMS", logo = R.drawable.sender_bookmyshow)
    brand("BSE", "BSELTD", logo = R.drawable.sender_bse)
    brand("CallHealth", "CALHLT", logo = R.drawable.sender_callhealth)
    brand("CDSL", "CDSLEV", "CDSLTX", logo = R.drawable.sender_cdsl)
    brand("Cleartrip", "CLRTRP", "clrtrp", "CTTRIP", logo = R.drawable.sender_cleartrip)
    brand("Clove Dental", "CLOVED", logo = R.drawable.sender_clove)
    brand("Crownit", "CROWNT", logo = R.drawable.sender_crownit)
    brand("Delhivery", "DLHVRY", "DELVRY", "DLDRCT", logo = R.drawable.sender_delhivery)
    brand("Delhivery", "DELHIVERY")
    brand("DTDC", "DTDC", "DTDCAP", "DTDCBL", "DTDCBR", "DTDCCM", "DTDCCR", "DTDCDZ", "DTDCFA",
        "DTDCIL", "DTDCIN", "DTDCOT", "DTDCPL", "DTDCPR", "DTDCSC", "DTDCSP", "DTDCTR", "DTDCWL")
    brand("Domino’s", "DOMINO", logo = R.drawable.sender_dominos)
    brand("Ekart", "EKARTL", "ekartl", logo = R.drawable.sender_ekart)
    brand("Eureka Forbes", "EUREKA", logo = R.drawable.sender_eureka)
    brand("FedEx", "FEDEX")
    brand("Government of Uttar Pradesh", "UPGOVT", logo = R.drawable.sender_up)
    brand("GyFTR", "GYFTRR", logo = R.drawable.sender_gyftr)
    brand("Income Tax Department", "ITDCPC", logo = R.drawable.sender_incometax)
    brand("Indian Bank", "INDBNK", "IndBnk", "indbnk", logo = R.drawable.sender_indianbank)
    brand("IndiGo", "INDIGO", "IndiGo", "INDOFF", "KACHNG", logo = R.drawable.sender_indigo)
    brand("Karnataka e-Governance", "MOBKAR", logo = R.drawable.sender_karnataka)
    brand("Liberty General Insurance", "LIBGEN", logo = R.drawable.sender_liberty)
    brand("LIC", "LICIND", logo = R.drawable.sender_lic)
    brand("NoBroker", "NBHOME", logo = R.drawable.sender_nobroker)
    brand("NSDL Database Management", "NIRSMS", logo = R.drawable.sender_nsdldb)
    brand("NSE", "NSESMS", logo = R.drawable.sender_nse)
    brand("Paisabazaar", "PBSORT", logo = R.drawable.sender_paisabazaar)
    brand("Passport Seva", "TCSPSK", logo = R.drawable.sender_passport)
    brand("PharmEasy", "PHEASY", "PHRMSY", logo = R.drawable.sender_pharmeasy)
    brand("Rapido", "RAPIDO", logo = R.drawable.sender_rapido)
    brand("Royal Sundaram", "RSHCLR", logo = R.drawable.sender_royalsundaram)
    brand("Sanchar Saathi", "ISATHI", logo = R.drawable.sender_sancharsaathi)
    brand("Shadowfax", "SFXDEL", "SFXEXP", "SFXREV", logo = R.drawable.sender_shadowfax)
    brand("Shiprocket", "SHIPROCKET", "SHIPRO", "SHIPRT", "SHIPRX", "SHPRKT")
    brand("Xpressbees", "XBALRT", "XBINFO", "XPBEES", logo = R.drawable.sender_xpressbees)
    brand("Tata 1mg", "IONEMG", "iOneMG", logo = R.drawable.sender_onemg)
    brand("Tata CLiQ", "MYCLIQ", logo = R.drawable.sender_cliq)
    brand("TVS Motor", "TVSMOT", "TVSMTR", logo = R.drawable.sender_tvs)
    brand("United India Insurance", "UIICHO", logo = R.drawable.sender_uiic)
    brand("VAHAN", "VAAHAN", logo = R.drawable.sender_vahan)
    brand("Bajaj Finance", "BFLFIN", logo = R.drawable.sender_bajaj)
    brand("BHIM", "BHIMAP", logo = R.drawable.sender_bhim)
    brand("BSNL", "BSNLIN", "BSNLCT", "BSNLNP", "BSNLSP", logo = R.drawable.sender_bsnl)
    brand("CIBIL", "CIBILA", logo = R.drawable.sender_cibil)
    brand("Central KYC Registry", "CKYCR", logo = R.drawable.sender_ckyc)
    brand("Croma", "TNCRMA", logo = R.drawable.sender_croma)
    brand("Department of Telecommunications", "DOTGOI", logo = R.drawable.sender_dot)
    brand("Foxy", "BEFOXY", logo = R.drawable.sender_foxy)
    brand("Go Colors", "GOCLRS", logo = R.drawable.sender_gocolors)
    brand("Gowelnext", "WELNEX", logo = R.drawable.sender_gowelnext)
    brand("Harita Insurance Broking", "HIBLLP", logo = R.drawable.sender_harita)
    brand("ICICI Lombard", "ILOMBD", logo = R.drawable.sender_lombard)
    brand("Juspay", "JUSPAY", logo = R.drawable.sender_juspay)
    brand("National Consumer Helpline", "NCHSMS", logo = R.drawable.sender_consumer)
    brand("National Disaster Management Authority", "NDMAEW", logo = R.drawable.sender_ndma)
    brand("PayU", "PAYUMN", logo = R.drawable.sender_payu)
    brand("Tanishq", "NEUTTN", logo = R.drawable.sender_tanishq)
    brand("Tata Neu", "TNIHCL", logo = R.drawable.sender_tataneu)
    brand("Titan", "NEUXTW", "TITNWO", logo = R.drawable.sender_titan)
    brand("TRAI", "TRAIND", logo = R.drawable.sender_trai)
    brand("WareIQ", "WAREIQ", logo = R.drawable.sender_wareiq)
    brand("AIIMS Jodhpur", "AIIMSJ", logo = R.drawable.sender_aiims)
    brand("Bengaluru Police", "BSCPHL", logo = R.drawable.sender_bengaluru)
    brand("eKavach", "EKVACH", logo = R.drawable.sender_ekavach)
    brand("Excitel", "EXCITE", "LEOBIZ", logo = R.drawable.sender_excitel)
    brand("iDelta", "IDELTA", "iDelta", logo = R.drawable.sender_idelta)
    brand("Onsurity", "ONSRTY", logo = R.drawable.sender_onsurity)
    brand("Pathkind Labs", "PKLABS", logo = R.drawable.sender_pathkind)
    brand("Redcliffe Labs", "RCLCOR", logo = R.drawable.sender_redcliffe)
    brand("Tata Play", "GRSDTH", logo = R.drawable.sender_tataplay)
}

internal fun businessSenderName(address: String): String? = businessSenderId(address)?.let { id ->
    knownSender(address)?.group ?: if (id == "INDIGO") registeredSenderId(address) ?: address.trim() else id
}

/** One block can cover several sender IDs of these businesses. */
internal fun isBusinessSender(address: String): Boolean =
    registeredSenderId(address) != null || knownSender(address) != null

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
