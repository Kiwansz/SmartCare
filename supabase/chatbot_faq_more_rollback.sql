-- Undo chatbot_faq_more.sql: removes the 9 FAQ entries it added.
-- Rows that staff have edited since (updated_by_staff_id is set) are kept on purpose.
-- The 15 entries from chatbot_module.sql are not touched.

delete from public.faq
where updated_by_staff_id is null
  and category in ('FOLLOW_UP', 'MISSED_CALL', 'MEDICAL_CERT', 'MEDICAL_RECORDS', 'MEDICINE_LIST',
                   'REMINDERS', 'FEEDBACK', 'CHANGE_DETAILS', 'FAMILY_BOOKING');

select 'Extra FAQ entries removed.' as result;
