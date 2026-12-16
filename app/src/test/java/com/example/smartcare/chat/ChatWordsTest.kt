package com.example.smartcare.chat

import com.example.smartcare.chat.ChatWords.Answer
import com.example.smartcare.chat.ChatWords.Safety
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatWordsTest {

    @Test fun symptoms_malayAndEnglish() {
        for (text in listOf(
            "saya demam dan sakit kepala", "gatal gatal kulit", "batuk dah 3 hari", "Pening sangat!!",
            "I have a fever", "my stomach hurts", "what medicine should I take", "ubat apa untuk selsema",
        )) assertEquals(text, Safety.SYMPTOM, ChatWords.safety(text))
    }

    @Test fun emergencies_winOverSymptoms() {
        for (text in listOf(
            "sakit dada teruk", "ayah saya pengsan", "sesak nafas", "chest pain", "I can't breathe",
            "someone had an accident", "KECEMASAN",
        )) assertEquals(text, Safety.EMERGENCY, ChatWords.safety(text))
    }

    @Test fun normalMessages_noSafetyReply() {
        for (text in listOf(
            "nak book esok pukul 3", "I'll come tomorrow", "batalkan temujanji saya", "clinic buka pukul berapa",
            "hi", "", "   ", "dr tan ada tak lusa",
        )) assertEquals(text, Safety.NONE, ChatWords.safety(text))
        assertEquals(Safety.NONE, ChatWords.safety(null))
    }

    @Test fun askingAboutAnMc_isNotASymptom() {
        for (text in listOf(
            "Macam mana nak dapat MC / sijil cuti sakit?", "nak sijil cuti sakit", "cuti sakit cuti sakit",
            "how do I get sick leave", "can I download my sick note",
        )) assertEquals(text, Safety.NONE, ChatWords.safety(text))
        // A real symptom next to it still gets the safety reply, and emergencies still win.
        assertEquals(Safety.SYMPTOM, ChatWords.safety("saya demam, nak cuti sakit"))
        assertEquals(Safety.SYMPTOM, ChatWords.safety("saya sakit, nak cuti sakit"))
        assertEquals(Safety.SYMPTOM, ChatWords.safety("I am sick and need sick leave"))
        assertEquals(Safety.EMERGENCY, ChatWords.safety("sakit dada, nak cuti sakit"))
    }

    @Test fun wholeWordsOnly() {
        // "pain" inside "spain", "sakit" inside a longer word, "ill" in "I'll" / "bill".
        assertEquals(Safety.NONE, ChatWords.safety("holiday in spain"))
        assertEquals(Safety.NONE, ChatWords.safety("pay the bill"))
    }

    @Test fun answers() {
        for (t in listOf("ya", "Yes", "ok", "OK!", "boleh", "confirm", "ya betul")) assertEquals(t, Answer.YES, ChatWords.answer(t, false))
        for (t in listOf("tak", "no", "jangan", "tak nak", "tak jadi")) assertEquals(t, Answer.NO, ChatWords.answer(t, false))
        for (t in listOf("hmm", "esok", "", "ya tapi tukar masa")) assertEquals(t, Answer.UNCLEAR, ChatWords.answer(t, false))
    }

    @Test fun cancelWord_noOnBookingCard_unclearOnCancelCard() {
        assertEquals(Answer.NO, ChatWords.answer("cancel", cancelCard = false))
        assertEquals(Answer.NO, ChatWords.answer("batal", cancelCard = false))
        assertEquals(Answer.UNCLEAR, ChatWords.answer("cancel", cancelCard = true))
        assertEquals(Answer.UNCLEAR, ChatWords.answer("batalkan", cancelCard = true))
    }
}
