-- SmartCare Assistant: 9 more FAQ entries (follow-ups, MC, records, medicine, reminders,
-- feedback, changing details, booking for family).
--
-- Run in the Supabase SQL Editor AFTER chatbot_module.sql. Safe to run again: an entry is
-- added only when no row with the same category exists. It only inserts into public.faq;
-- no table, function or policy changes. Undo with chatbot_faq_more_rollback.sql.
--
-- Answers say only what the app really does today. {clinic_phone} is filled in by
-- get_chat_faq() from clinic_setting. Fees, payment, panel/insurance, parking, vaccines and
-- waiting time are NOT here on purpose: add them only with the clinic's real details.
--
-- The question text is what the app matches the patient's words against
-- (ChatEngine.bestFaq), so keep the key words in it if staff edit these later.

insert into public.faq (category, question, answer)
select v.category, v.question, v.answer
from (values
  ('FOLLOW_UP',
   'What is a follow-up, and why would the clinic call or SMS me? / Apa itu follow-up, bila dan kenapa klinik telefon saya?',
   'After a visit, the clinic may follow up with you by a phone call, an SMS, or by asking you to come back for a return visit. You can see yours under Follow-ups on the home screen. For a return visit, tap Book there to choose a time.' || chr(10) ||
   'Selepas lawatan, klinik mungkin membuat susulan dengan menelefon anda, menghantar SMS, atau meminta anda datang semula. Anda boleh lihat semuanya di Follow-ups pada skrin utama. Untuk lawatan semula, tekan Book di situ untuk pilih masa.'),
  ('MISSED_CALL',
   'I missed a call from the clinic. What now? / Saya terlepas panggilan klinik, macam mana?',
   'Please call the clinic back at {clinic_phone} during opening hours. You can also open Follow-ups on the home screen to see why the clinic is contacting you.' || chr(10) ||
   'Sila hubungi semula klinik di {clinic_phone} dalam waktu operasi. Anda juga boleh buka Follow-ups di skrin utama untuk lihat kenapa klinik menghubungi anda.'),
  ('MEDICAL_CERT',
   'How do I get or view my MC (medical certificate)? / Macam mana nak dapat dan tengok MC (sijil cuti sakit)?',
   'The doctor gives an MC during your visit if you need one. To see it later, open My records on the home screen, tap Consultation History and tap View MC on that visit. If you were told you have an MC but cannot see it, please call {clinic_phone}.' || chr(10) ||
   'Doktor akan beri MC semasa lawatan jika anda memerlukannya. Untuk melihatnya kemudian, buka My records di skrin utama, tekan Consultation History dan tekan View MC pada lawatan itu. Jika anda diberitahu ada MC tetapi tidak nampak, sila hubungi {clinic_phone}.'),
  ('MEDICAL_RECORDS',
   'Where can I see my medical records and past visits (when was my last visit)? / Mana nak tengok rekod perubatan dan sejarah lawatan saya (bila last datang klinik)?',
   'Open My records on the home screen and tap Consultation History. It lists your past visits, newest first, with the doctor''s notes, the prescription and any MC.' || chr(10) ||
   'Buka My records di skrin utama dan tekan Consultation History. Ia menyenaraikan lawatan anda, yang terbaru dahulu, bersama catatan doktor, preskripsi dan MC jika ada.'),
  ('MEDICINE_LIST',
   'Where can I see the medicine (prescription) my doctor gave me? / Mana nak tengok ubat (preskripsi) yang doktor bagi?',
   'Open My records on the home screen and tap Consultation History. Each visit shows the prescription the doctor gave. For how to take your medicine, follow the label or ask the doctor or pharmacist.' || chr(10) ||
   'Buka My records di skrin utama dan tekan Consultation History. Setiap lawatan menunjukkan preskripsi yang doktor beri. Untuk cara makan ubat, ikut label atau tanya doktor atau ahli farmasi.'),
  ('REMINDERS',
   'Why did I not get an appointment reminder? / Kenapa saya tak dapat peringatan (reminder) temujanji?',
   'SmartCare reminds you on this phone one day before and one hour before each appointment. Please allow notifications for SmartCare in your phone settings, and open the app after you book or change an appointment so the reminders are updated. A reminder can arrive a few minutes late.' || chr(10) ||
   'SmartCare memberi peringatan di telefon ini sehari sebelum dan sejam sebelum setiap temujanji. Sila benarkan notifikasi untuk SmartCare dalam tetapan telefon, dan buka aplikasi selepas membuat atau menukar temujanji supaya peringatan dikemas kini. Peringatan mungkin sampai lewat beberapa minit.'),
  ('FEEDBACK',
   'How do I give feedback or make a complaint? / Macam mana nak bagi maklum balas dan buat aduan?',
   'Open My Appointments (Visits on the bottom bar), tap History, then tap Rate your visit on a completed visit. You can give 1 to 5 stars and a comment. For a complaint that needs a reply, please call the clinic at {clinic_phone}.' || chr(10) ||
   'Buka My Appointments (Visits di bar bawah), tekan History, kemudian tekan Rate your visit pada lawatan yang sudah selesai. Anda boleh beri 1 hingga 5 bintang dan komen. Untuk aduan yang perlukan jawapan, sila hubungi klinik di {clinic_phone}.'),
  ('CHANGE_DETAILS',
   'Can I change my email, address or other details? / Boleh tukar emel, alamat dan maklumat lain?',
   'In the app you can change your phone number: open Profile and tap Edit. Other details, such as your name, IC number, email or address, cannot be changed in the app. If something is wrong, please call the clinic at {clinic_phone}.' || chr(10) ||
   'Dalam aplikasi anda boleh tukar nombor telefon: buka Profile dan tekan Edit. Maklumat lain seperti nama, nombor IC, emel atau alamat tidak boleh ditukar dalam aplikasi. Jika ada yang salah, sila hubungi klinik di {clinic_phone}.'),
  ('FAMILY_BOOKING',
   'Can I book for my child or a family member? / Boleh buat tempahan untuk anak dan ahli keluarga?',
   'Each booking in the app is for the person who is logged in. A family member can sign up for their own SmartCare account with their own IC number and book from it. For a young child, please call the clinic at {clinic_phone}.' || chr(10) ||
   'Setiap tempahan dalam aplikasi adalah untuk orang yang log masuk. Ahli keluarga boleh daftar akaun SmartCare sendiri dengan nombor IC mereka dan membuat tempahan dari situ. Untuk anak kecil, sila hubungi klinik di {clinic_phone}.')
) as v(category, question, answer)
where not exists (select 1 from public.faq f where f.category = v.category);

-- Check after running: should list 24 active rows (15 from chatbot_module.sql + these 9).
select faq_id, category, left(question, 60) as question, is_active
from public.faq
order by faq_id;
