# SmartCare Assistant: senarai soalan yang boleh ditanya

Dokumen ni senaraikan semua jenis soalan yang chatbot faham, apa yang bot buat untuk setiap satu,
dan contoh ayat untuk cuba. Semua contoh dalam bahagian 4 hingga 11 sudah diuji dengan model
sebenar (`supabase/functions/chat-intent/model.json`). Contoh dalam bahagian 1 hingga 3 ikut senarai
perkataan dalam `ChatWords.kt`.

Bot faham Bahasa Melayu, English dan campuran (contoh "nak cancel appt esok"). Ejaan pendek
seperti "nk", "x", "sy", "appt", "dr" pun boleh.

## Urutan bot membaca mesej

1. **Kecemasan** (dalam telefon, sebelum model)
2. **Simptom** (dalam telefon, sebelum model)
3. **Soalan rekod sendiri**: ubat, MC, lawatan terakhir (dalam telefon, hanya bila tiada tempahan sedang berjalan)
4. **Ucapan ringkas**: terima kasih, bye, siapa awak (dalam telefon)
5. **Model sendiri** (Edge Function `chat-intent`): BOOK, CANCEL, RESCHEDULE, VIEW_APPOINTMENTS, CLINIC_INFO, FAQ, GREETING, HUMAN_HELP, FALLBACK
6. Jika keyakinan model di bawah **0.70**, bot jawab "Sorry, I didn't get that. Pick one:" dengan butang menu.

---

## 0. Sapaan automatik (tak perlu tanya)

Bila chat dibuka, bot terus beritahu:
- nama pesakit
- temujanji seterusnya (dengan butang **Reschedule** dan **Cancel appointment**)
- follow-up yang doktor minta: datang semula (butang **Book follow-up visit**), atau klinik akan telefon / SMS

---

## 1. Kecemasan

Bot tunjuk kad kecemasan dengan nombor 999. Tiada tempahan ditawarkan.

| Melayu | English |
|---|---|
| sakit dada | chest pain |
| sesak nafas | short of breath / can't breathe |
| susah bernafas | trouble breathing |
| pengsan / tak sedarkan diri | fainted / unconscious |
| berdarah banyak | heavy bleeding |
| strok / serangan jantung | stroke / heart attack |
| sawan | seizure |
| kemalangan | accident / ambulance |
| tercekik | choking |
| terlebih ubat | overdose |
| kecemasan | emergency |

---

## 2. Simptom: kad keselamatan, kemudian tawaran tempahan

Bot tidak beri nasihat perubatan. Ia tunjuk kad "I can't give medical advice", kemudian:
- **Belum ada temujanji:** tawarkan masa kosong paling awal ("Book 9:00 AM", "Other times", "Other day"), dengan sebab lawatan diisi sendiri.
- **Dah capai had temujanji:** tawarkan alihkan temujanji ke hari lebih awal. Jika tiada hari lebih awal, bot cakap terus terang dan beri butang Call clinic.

| Contoh | Sebab lawatan yang diisi |
|---|---|
| saya demam dari semalam / I have a fever | Fever |
| batuk dan selsema / sakit tekak / sore throat | Cough / flu |
| sakit kepala / pening / migraine | Headache or dizziness |
| sakit perut / cirit birit / muntah / loya | Stomach problems |
| gatal-gatal / ada ruam / rash | Skin rash or itch |
| sakit belakang / sakit sendi / sengal | Back, joint or muscle pain |
| sakit mata / sakit telinga / mata merah | Eye or ear problems |
| luka / lebam / kaki bengkak / sprain | Injury |
| saya sakit / I feel unwell | (tiada, simptom tak jelas) |

Soalan nasihat ubat juga dapat kad keselamatan:
- "ubat apa untuk selsema"
- "what medicine should I take"
- "dos ubat berapa"
- "can I take paracetamol"

---

## 3. Rekod sendiri: ubat, MC, lawatan terakhir

Bot jawab dari rekod pesakit dalam kad peribadi, dengan butang **Open My records**.
Log chat yang admin boleh baca hanya simpan tajuk kad, bukan diagnosis atau nama ubat.

| Soalan | Kad |
|---|---|
| ubat apa doktor bagi hari tu / saya ada ubat? / ubat saya / Do I have any medicine? / my prescription | Your medicine |
| mc saya / saya dapat mc tak? / nak tengok mc / did I get an MC / my medical certificate | Your latest MC |
| bila last saya datang / lawatan terakhir / tunjuk rekod lawatan saya / my last visit / my records | Your last visit |

Ini **bukan** soalan rekod:
- "saya batuk, ada ubat?" dikira simptom (bahagian 2)
- "ubat apa untuk demam" ialah soalan nasihat (bahagian 2)
- "klinik ada ubat tak" ialah soalan tentang klinik, bukan rekod pesakit
- "macam mana nak dapat sijil cuti sakit" pergi ke FAQ MC, yang tunjuk rekod dan butang **How it works**

---

## 4. Tempah temujanji (BOOK)

Bot tanya hari, doktor dan masa yang belum diberi, kemudian tunjuk kad sahkan. **Tiada apa-apa ditempah tanpa butang Confirm.**

- nak buat appointment
- saya nak jumpa doktor esok
- nak jumpa doktor lusa pagi
- book appointment esok pukul 3
- nak book dengan dr hanani hari jumaat
- tempah temujanji minggu depan
- nak book slot petang khamis
- ada slot kosong x nak book
- nak buat check up
- book for 25/12 at 10am
- can i book a slot for monday morning
- i want to see a doctor tomorrow

**Tarikh yang bot faham:**
- hari ini / hari ni / today
- esok / besok / tomorrow
- lusa / day after tomorrow
- isnin … ahad / monday … sunday
- isnin depan / next monday / isnin minggu depan
- minggu ni / this week, minggu depan / next week
- 25/12, 25-12-2026, 25 dis, 25 disember, dec 25
- "semalam" / "yesterday": bot beritahu tarikh itu dah lepas

**Masa yang bot faham:**
- pukul 3, jam 10.30, at 2
- 10 pagi, 3 petang, 1 tengahari, 8 malam
- 3pm, 9:30 am
- pagi / petang / malam (sebahagian hari)
- Jam tanpa pagi/petang dibaca begini: 1–7 = petang, 8–11 = pagi

**Doktor:** sebut nama penuh atau sebahagian nama (sekurang-kurangnya 4 huruf), contohnya "dr hanani".

---

## 5. Batal temujanji (CANCEL)

Bot tunjuk temujanji yang boleh dibatal, kemudian kad sahkan. Had masa pembatalan ikut tetapan klinik.

- nak cancel appointment
- batalkan temujanji saya
- tak jadi datang
- saya tak dapat datang esok, cancel
- batal booking dengan dr hanani
- cancel my appointment on friday
- i can't come, please cancel

---

## 6. Tukar temujanji (RESCHEDULE)

- nak tukar appointment
- tukar ke hari isnin
- boleh tukar ke pukul 3
- tukar ke petang
- nak awalkan temujanji
- tangguh temujanji ke minggu depan
- reschedule my appointment to monday
- move my appointment to friday
- how do i change my appointment time (model baca sebagai tukar temujanji terus)

---

## 7. Lihat temujanji (VIEW_APPOINTMENTS)

- bila appointment saya
- appointment saya pukul berapa
- ada appointment tak minggu ni
- saya ada temujanji dengan siapa
- apa kod check in saya
- show my appointments
- when is my next visit

---

## 8. Maklumat klinik (CLINIC_INFO)

- klinik buka pukul berapa
- klinik tutup pukul berapa
- klinik buka hari ahad tak
- alamat klinik
- nombor telefon klinik
- where is the clinic
- opening hours

---

## 9. FAQ

Bot pilih jawapan FAQ yang paling sepadan. Jika tiada yang jelas, bot tunjuk senarai soalan untuk ditekan.

| Topik | Contoh yang berfungsi sekarang |
|---|---|
| Apa perlu dibawa | apa perlu bawa masa datang |
| Lupa kata laluan | lupa password / forgot password |
| Tukar nombor telefon | macam mana nak tukar nombor telefon |
| Berapa awal perlu datang | berapa awal perlu datang |
| Cara check in | macam mana nak check in |
| Walk in | boleh walk in tak |
| Polisi pembatalan | sampai bila boleh cancel / polisi pembatalan |
| Cara buat temujanji | macam mana nak buat appointment |
| Kalau lambat | kalau saya lambat macam mana / grace period berapa minit |
| Kod check-in | apa itu kod check in |
| Tidak datang (no show) | kalau tak datang apa jadi |
| Had temujanji | berapa banyak appointment boleh book / how many appointments can i book |
| Tukar emel / maklumat | macam mana nak tukar email |
| MC | macam mana nak dapat mc (bot tunjuk MC sendiri + How it works) |
| Feedback / aduan | macam mana nak bagi feedback |
| Tempah untuk keluarga | boleh book untuk orang lain |
| Follow-up | apa itu follow up |

### Topik FAQ tambahan (model dilatih semula 16 Dec)

Model dilatih semula dengan 174 ayat tambahan. Topik-topik ini sekarang difahami,
**selepas Edge Function `chat-intent` di-deploy semula**:

| Topik | Contoh |
|---|---|
| Reminder | kenapa saya tak terima reminder / reminder appointment tak sampai / i never got a reminder |
| Panggilan / SMS klinik | ada missed call dari klinik / kenapa klinik telefon saya |
| Follow-up | bila follow up saya / do i have a follow up / follow up tu apa |
| Tukar maklumat diri | nak tukar alamat dalam profile / nama saya salah eja / how to change my email address |
| Tempah untuk keluarga | boleh saya buat temujanji untuk anak |
| Nasihat perubatan | boleh chatbot ni bagi nasihat ubat / can this bot give medical advice |
| Rekod dan preskripsi | mana nak tengok rekod lawatan / how do i see my prescriptions |
| Cara guna app | macam mana guna app ni / macam mana nak tukar appointment dalam app |

---

## 10. Sapaan (GREETING)

Bot jawab "Hi! What would you like to do?" dengan menu.

- hi / hello / hai
- assalamualaikum / salam
- selamat pagi / good morning
- apa khabar / how are you

---

## 11. Minta bantuan staf (HUMAN_HELP)

Staf tidak membalas dalam chat. Bot beri nombor telefon klinik dan waktu buka.

- nak cakap dengan staff
- minta staff call saya
- nak buat aduan
- bot ni tak faham
- talk to a human

---

## 12. Semasa tempahan / pembatalan sedang berjalan

**Jawab kad sahkan dengan menaip:**
- Ya: ya, ok, okey, boleh, setuju, betul, confirm, sure, teruskan, yes please
- Tidak: tak, tidak, no, jangan, tak nak, tak jadi, tak payah, stop
- Pada kad **batal**, "cancel" / "batal" dianggap tak jelas, jadi pesakit perlu tekan butang (supaya tak tersalah batal).

**Tukar fikiran:** taip permintaan lain yang jelas, contohnya "nak cancel appointment" semasa sedang menempah.
Bot jawab "Okay, I've stopped the booking." dan terus ke permintaan baru.

**Butang dalam aliran:** Change day, Change doctor, Change time (pada kad sahkan), dan Other times, Other day, Other doctors.

---

## 13. Ucapan ringkas (dalam telefon, tanpa model)

Hanya bila itu sahaja isi mesej. "terima kasih, nak book esok" tetap pergi ke tempahan.

| Taip | Bot jawab |
|---|---|
| terima kasih / thank you / ok thanks | "You're welcome! Anything else I can help with?" + menu |
| bye / jumpa lagi / selamat tinggal | "Take care! If you feel unwell, you can book a visit here any time." |
| siapa awak / what can you do / awak robot ke | Penerangan ringkas tentang bot + menu |

## 14. Yang bot tidak jawab (FALLBACK)

Bot jawab "Sorry, I didn't get that. Pick one:" dengan butang menu.

- Luar topik: "cuaca hari ini", "tell me a joke", "berapa harga emas"
- Ayat tak bermakna: "asdfgh", "???"

---

## Senarai semak ujian ringkas

| # | Taip | Jangkaan |
|---|---|---|
| 1 | (buka chat) | Hi + nama + temujanji seterusnya |
| 2 | sakit dada | Kad kecemasan 999 |
| 3 | saya demam | Kad keselamatan + tawaran masa / alih temujanji |
| 4 | saya ada ubat? | Kad Your medicine |
| 5 | mc saya | Kad Your latest MC |
| 6 | bila last saya datang | Kad Your last visit |
| 7 | nak jumpa doktor esok pukul 3 | Mula tempahan untuk esok, 3 PM |
| 8 | nak cancel appointment | Senarai temujanji untuk dibatal |
| 9 | tukar ke hari isnin | Mula tukar temujanji, hari Isnin |
| 10 | bila appointment saya | Senarai temujanji |
| 11 | klinik buka pukul berapa | Waktu buka + Call clinic |
| 12 | lupa password | Jawapan FAQ lupa kata laluan |
| 13 | nak cakap dengan staff | "Our staff can't reply in this chat, but you can call the clinic at …" |
| 14 | hi | Menu |
| 15 | cuaca hari ini | Sorry, I didn't get that + menu |
| 16 | terima kasih | You're welcome! + menu |
| 17 | kenapa saya tak terima reminder | Jawapan FAQ reminder (selepas deploy) |
