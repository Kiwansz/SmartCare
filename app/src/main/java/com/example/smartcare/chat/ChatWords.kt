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

    /** EMERGENCY wins over SYMPTOM. */
    fun safety(text: String?): Safety {
        val t = clean(text)
        return when {
            EMERGENCY.any { t.contains(" $it ") } -> Safety.EMERGENCY
            SYMPTOM.any { t.contains(" $it ") } -> Safety.SYMPTOM
            else -> Safety.NONE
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
