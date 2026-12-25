package com.example.smartcare.chat

import java.util.Locale

/**
 * Word checks done on the phone, before (and without) the model:
 * emergency and symptom words (so the bot never gives medical advice, even offline),
 * and yes / no answers to a confirm card.
 */
object ChatWords {

    enum class Safety { NONE, SYMPTOM, EMERGENCY }

    /** Lower case, letters and digits only, single spaces, padded so " word " matches whole words. */
    fun clean(text: String?): String =
        " " + (text ?: "").lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim() + " "

    private val EMERGENCY = listOf(
        // Malay
        "kecemasan", "sesak nafas", "sesak nafas teruk", "tak boleh bernafas", "tidak boleh bernafas",
        "susah bernafas", "sakit dada", "dada sakit", "pengsan", "tak sedarkan diri", "tidak sedarkan diri",
        "berdarah banyak", "darah banyak", "strok", "serangan jantung", "sawan", "kemalangan",
        "bunuh diri", "nak mati", "terlebih ubat", "tercekik", "lumpuh",
        // English
        "emergency", "can t breathe", "cannot breathe", "cant breathe", "short of breath",
        "trouble breathing", "difficulty breathing", "chest pain", "heart attack", "stroke",
        "unconscious", "fainted", "passed out", "seizure", "bleeding a lot", "heavy bleeding",
        "severe bleeding", "overdose", "suicide", "kill myself", "choking", "accident", "ambulance",
    )

    private val SYMPTOM = listOf(
        // Malay
        "demam", "sakit", "pening", "batuk", "selsema", "selesema", "gatal", "muntah", "cirit",
        "cirit birit", "loya", "ruam", "bengkak", "luka", "lebam", "sengal", "lenguh", "kebas",
        "sembelit", "kembung", "hidung tersumbat", "tekak", "darah tinggi", "kencing manis",
        "alahan", "alergi", "ubat apa", "makan ubat", "dos", "jangkitan", "migrain", "resdung",
        // English
        "fever", "headache", "migraine", "cough", "coughing", "flu", "cold", "sore", "pain", "ache",
        "aching", "itchy", "itch", "rash", "vomit", "vomiting", "nausea", "diarrhea", "diarrhoea",
        "dizzy", "swollen", "swelling", "injury", "infection", "allergy", "allergic", "symptom",
        "symptoms", "sick", "ill", "unwell", "hurt", "hurts", "what medicine", "which medicine",
        "dosage", "dose", "blood pressure", "diabetes",
    )

    /**
     * Names of the MC itself, not symptoms: "sijil cuti sakit", "sick leave". They are taken
     * out before the symptom check so "macam mana nak dapat cuti sakit" reaches the FAQ.
     * A real symptom in the same message ("saya sakit, nak cuti sakit") still counts.
     */
    private val NOT_SYMPTOM = listOf("cuti sakit", "sijil sakit", "surat sakit", "sick leave", "sick note")

    /** EMERGENCY wins over SYMPTOM. */
    fun safety(text: String?): Safety {
        val t = clean(text)
        if (EMERGENCY.any { t.contains(" $it ") }) return Safety.EMERGENCY
        var rest = t
        for (phrase in NOT_SYMPTOM) {
            while (rest.contains(" $phrase ")) rest = rest.replace(" $phrase ", " ")
        }
        return if (SYMPTOM.any { rest.contains(" $it ") }) Safety.SYMPTOM else Safety.NONE
    }

    // ---------------------------------------------------------------------------------------
    // Questions about the patient's own record, answered from get_visit_records
    // ---------------------------------------------------------------------------------------

    enum class Record { LAST_VISIT, MEDICINE, MC }

    // Whole phrases only, so "ubat apa untuk demam" (asking for advice) is NOT a record question.
    private val RECORD_MC = listOf(
        "mc saya", "mc aku", "my mc", "mc hari tu", "mc haritu", "mc last", "last mc", "mc terakhir",
        "tengok mc", "lihat mc", "view mc", "see my mc", "download mc", "muat turun mc",
        "sijil cuti sakit saya", "sijil sakit saya", "my medical certificate", "my sick leave",
        "cuti sakit saya", "mc yang doktor bagi", "mc doktor bagi",
    )
    private val RECORD_MEDICINE = listOf(
        "ubat saya", "ubat aku", "ubat yang doktor bagi", "ubat doktor bagi", "doktor bagi ubat apa",
        "ubat apa doktor bagi", "ubat apa yang doktor bagi", "ubat hari tu", "ubat haritu", "ubat last",
        "ubat terakhir", "preskripsi saya", "preskripsi aku", "my medicine", "my medicines",
        "my prescription", "my prescriptions", "medicine the doctor gave", "medicine did the doctor give",
        "medicine i got", "what medicine did i get", "medicine from my last visit",
    )
    private val RECORD_LAST_VISIT = listOf(
        "last saya datang", "last aku datang", "bila last datang", "bila saya last datang",
        "bila kali terakhir saya datang", "kali terakhir saya datang", "lawatan terakhir",
        "lawatan terakhir saya", "sejarah lawatan", "sejarah lawatan saya", "rekod saya", "rekod perubatan saya",
        "my last visit", "last visit", "when did i last visit", "when was my last visit", "visit history",
        "my visit history", "my records", "my medical records", "my medical record", "past visits",
    )

    /** Spellings people (and phone keyboards) use, to the one in the phrase lists. */
    private val RECORD_SPELLING = mapOf(
        "doctor" to "doktor", "dr" to "doktor", "doc" to "doktor", "dokter" to "doktor",
        "bg" to "bagi", "bgi" to "bagi", "haritu" to "hari tu", "hr" to "hari", "ubt" to "ubat",
        "sy" to "saya", "sye" to "saya", "aq" to "aku", "lst" to "last",
    )

    // Looser match, for questions the phrase lists miss ("saya ada ubat?", "did I get an MC?"):
    // a topic word plus a word that makes it about the patient's own record.
    private val TOPIC_MC = listOf("mc", "sijil cuti sakit", "sijil sakit", "cuti sakit", "medical certificate", "sick leave", "sick note")
    private val TOPIC_MEDICINE = listOf("ubat", "ubatan", "preskripsi", "medicine", "medicines", "medication", "medications", "prescription", "prescriptions")
    private val TOPIC_VISIT = listOf("lawatan", "rekod", "datang klinik", "visit", "visits", "record", "records")
    private val ABOUT_ME = listOf(
        "saya", "aku", "i", "my", "me", "dapat", "dapet", "diberi", "dibagi", "bagi", "kasi", "gave", "given",
        "got", "get", "prescribed", "senarai", "tengok", "lihat", "semak", "check", "list", "show",
    )
    /** Asking what to take or how much is medical advice, not a record question. */
    private val ADVICE = listOf(
        "untuk", "for", "patut", "should", "boleh makan", "can i take", "boleh ambil", "berapa biji",
        "how much", "how many", "dos", "dose", "dosage", "beli", "buy", "ubat apa yang sesuai",
        "best medicine", "ubat paling", "selamat ke", "is it safe", "safe to",
    )

    /** "How do I get an MC?" is a how-to question: the FAQ answers it (and shows the record too). */
    private val HOW_TO = listOf("macam mana", "camne", "cmne", "bagaimana", "cara", "how", "how do", "how to", "how can")

    private fun hasAny(t: String, words: List<String>) = words.any { t.contains(" $it ") }

    /** A question about the patient's own record, or null. MC wins over medicine, medicine over visit. */
    fun record(text: String?): Record? {
        val t = " " + clean(text).trim().split(' ').joinToString(" ") { RECORD_SPELLING[it] ?: it } + " "
        when {
            hasAny(t, RECORD_MC) -> return Record.MC
            hasAny(t, RECORD_MEDICINE) -> return Record.MEDICINE
            hasAny(t, RECORD_LAST_VISIT) -> return Record.LAST_VISIT
        }
        // Loose match: never when the message also asks for advice or describes a symptom.
        if (!hasAny(t, ABOUT_ME) || hasAny(t, ADVICE) || hasAny(t, HOW_TO) || REASONS.any { (_, w) -> hasAny(t, w) }) return null
        return when {
            hasAny(t, TOPIC_MC) -> Record.MC
            hasAny(t, TOPIC_MEDICINE) -> Record.MEDICINE
            hasAny(t, TOPIC_VISIT) -> Record.LAST_VISIT
            else -> null
        }
    }

    // ---------------------------------------------------------------------------------------
    // Visit reason for a booking that starts from a symptom ("saya demam" -> "Fever")
    // ---------------------------------------------------------------------------------------

    /** Reason labels; the first two match the quick reasons on the booking screen. */
    private val REASONS = listOf(
        "Fever" to listOf("demam", "fever", "panas badan"),
        "Cough / flu" to listOf("batuk", "selsema", "selesema", "cough", "coughing", "flu", "hidung tersumbat", "sakit tekak", "tekak", "sore throat", "runny nose"),
        "Headache or dizziness" to listOf("sakit kepala", "pening", "migrain", "headache", "migraine", "dizzy"),
        "Stomach problems" to listOf("sakit perut", "cirit", "cirit birit", "muntah", "loya", "sembelit", "kembung", "stomach", "vomit", "vomiting", "nausea", "diarrhea", "diarrhoea"),
        "Skin rash or itch" to listOf("gatal", "ruam", "rash", "itchy", "itch"),
        "Back, joint or muscle pain" to listOf("sakit belakang", "sakit sendi", "sengal", "lenguh", "back pain", "joint pain", "muscle pain"),
        "Eye or ear problems" to listOf("sakit mata", "sakit telinga", "mata merah", "eye", "ear", "earache"),
        "Injury" to listOf("luka", "lebam", "bengkak", "injury", "cut", "sprain", "swollen", "swelling"),
    )

    /** The visit reason the patient described, or null when it is not clear ("saya sakit"). */
    fun reason(text: String?): String? {
        val t = clean(text)
        return REASONS.firstOrNull { (_, words) -> words.any { t.contains(" $it ") } }?.first
    }

    // ---------------------------------------------------------------------------------------
    // Small talk: thanks, goodbye, "who are you". Only when that is the whole message, so
    // "terima kasih, nak book esok" still goes to the model and books.
    // ---------------------------------------------------------------------------------------

    enum class SmallTalk { THANKS, BYE, WHO }

    private val THANKS = listOf(
        "terima kasih", "terima kasih banyak", "terima kasih banyak banyak", "trima kasih", "tq", "tqvm",
        "thanks", "thank you", "thank you so much", "thank you very much", "thanks a lot", "thx", "tenkiu",
        "ribuan terima kasih", "many thanks", "thank u",
    )
    private val BYE = listOf(
        "bye", "bye bye", "babai", "goodbye", "good bye", "selamat tinggal", "jumpa lagi", "see you",
        "see ya", "tata", "good night", "chow", "ok bye",
    )
    private val WHO = listOf(
        "siapa awak", "siapa kamu", "awak siapa", "kamu siapa", "who are you", "what are you",
        "what can you do", "apa awak boleh buat", "apa kamu boleh buat", "awak boleh buat apa",
        "boleh buat apa", "apa fungsi awak", "what do you do", "how can you help", "are you a robot",
        "are you human", "awak robot ke", "bot ke ni", "ni bot ke", "what is your name", "nama awak apa",
    )
    /** Words that may sit around small talk without changing it ("ok terima kasih ya"). */
    private val FILLER = setOf(
        "ok", "okay", "okey", "baik", "ya", "ye", "yer", "yup", "sis", "bro", "doktor", "doctor",
        "smartcare", "bot", "assistant", "awak", "you", "la", "lah", "je", "noted", "alright", "again",
    )

    fun smallTalk(text: String?): SmallTalk? {
        val t = clean(text)
        fun only(phrases: List<String>): Boolean {
            var rest = t
            var found = false
            for (p in phrases.sortedByDescending { it.length }) {
                while (rest.contains(" $p ")) { rest = rest.replaceFirst(" $p ", " "); found = true }
            }
            return found && rest.trim().split(' ').all { it.isEmpty() || it in FILLER }
        }
        return when {
            only(WHO) -> SmallTalk.WHO
            only(THANKS + BYE) -> if (only(THANKS)) SmallTalk.THANKS else SmallTalk.BYE
            else -> null
        }
    }

    enum class Answer { YES, NO, UNCLEAR }

    private val YES = setOf(
        "ya", "yes", "yea", "yeah", "yup", "ok", "okay", "okey", "boleh", "setuju", "betul",
        "confirm", "sure", "teruskan", "proceed", "go ahead", "ya betul", "ok boleh", "yes please",
    )
    private val NO = setOf(
        "tak", "tidak", "no", "nope", "jangan", "tak nak", "tidak mahu", "tak mahu", "x nak",
        "taknak", "no thanks", "stop", "berhenti", "tak jadi", "tak payah",
    )
    private val STOP_FLOW = setOf("cancel", "batal", "batalkan")

    /**
     * A typed answer to a confirm card. "cancel" / "batal" mean NO for a booking, but are
     * unclear on a cancel card (they could mean "yes, cancel it"), so the patient must tap.
     */
    fun answer(text: String?, cancelCard: Boolean): Answer {
        val t = clean(text).trim()
        return when {
            t in YES -> Answer.YES
            t in NO -> Answer.NO
            t in STOP_FLOW -> if (cancelCard) Answer.UNCLEAR else Answer.NO
            else -> Answer.UNCLEAR
        }
    }
}
