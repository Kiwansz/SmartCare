-- ============================================================================
-- SmartCare chatbot: TESTS. Run the whole file in the SQL Editor
--   1) after chatbot_module.sql        (checks the functions)
--   2) again after chatbot_module_rls.sql (also checks Row Level Security)
--
-- How to read the result: the run always ENDS WITH AN ERROR on purpose, so every test
-- row is thrown away and nothing is saved.
--   "ALL CHECKS PASSED (...)"  -> everything matched.
--   any other message          -> the first check that failed, with what it got.
--
-- It acts as real accounts by setting a login for each step: the first two patient
-- accounts and the first STAFF or ADMIN account. Their emails are never printed.
-- ============================================================================
do $$
declare
  v_pat1 text;
  v_pat2 text;
  v_staff text;
  v_staff_role text;
  v_s1 integer;
  v_s2 integer;
  v_m integer;
  v_row record;
  v_case jsonb;
  v_text text;
  v_faq jsonb;
  v_cutoff integer;
  v_grace integer;
  v_count integer;
  v_rls boolean := (select relrowsecurity from pg_class where oid = 'public.faq'::regclass);
begin
  -- -------------------------------------------------------------------------
  -- 1. Hiding personal numbers and emails (no login needed)
  -- -------------------------------------------------------------------------
  assert public.chat_mask_text('IC 990101-05-5591 ok') = 'IC [number hidden] ok', 'IC with dashes is hidden';
  assert public.chat_mask_text('call 012-345 6789') = 'call [number hidden]', 'phone with dash and space is hidden';
  assert public.chat_mask_text('0123456789') = '[number hidden]', '10 digits are hidden';
  assert public.chat_mask_text('12345678') = '[number hidden]', '8 digits are hidden';
  assert public.chat_mask_text('1234567') = '1234567', '7 digits are kept';
  assert public.chat_mask_text('esok 3pm, 25/12/2026, pukul 10.30') = 'esok 3pm, 25/12/2026, pukul 10.30',
    'dates and times are kept';
  assert public.chat_mask_text('email me at ali.test+1@example.com pls') = 'email me at [email hidden] pls',
    'email is hidden';

  -- Test accounts
  select ua.email into v_pat1 from user_account ua join patient p on p.user_id = ua.user_id
  where ua.role = 'PATIENT' order by ua.user_id limit 1;
  select ua.email into v_pat2 from user_account ua join patient p on p.user_id = ua.user_id
  where ua.role = 'PATIENT' and lower(ua.email) <> lower(v_pat1) order by ua.user_id limit 1;
  select email, role into v_staff, v_staff_role from user_account
  where role in ('STAFF', 'ADMIN') order by (role = 'STAFF') desc, user_id limit 1;
  assert v_pat1 is not null and v_pat2 is not null, 'need two patient accounts for the tests';

  -- -------------------------------------------------------------------------
  -- 2. No login: refused
  -- -------------------------------------------------------------------------
  perform set_config('request.jwt.claims', '', true);
  begin
    perform public.start_chat_session();
    raise exception 'TEST FAILED';
  exception when others then
    assert sqlerrm like '%Please log in again%', 'start without login, got: ' || sqlerrm;
  end;

  -- -------------------------------------------------------------------------
  -- 3. Patient 1: start, restart (closes the first chat), log messages
  -- -------------------------------------------------------------------------
  perform set_config('request.jwt.claims', json_build_object('email', v_pat1, 'role', 'authenticated')::text, true);
  v_s1 := public.start_chat_session();
  assert v_s1 > 0, 'start_chat_session returns an id';
  v_s2 := public.start_chat_session();
  assert v_s2 <> v_s1, 'second chat has a new id';
  assert (select ended_at from chat_session where session_id = v_s1) is not null, 'starting again closes the earlier chat';
  assert (select ended_at from chat_session where session_id = v_s2) is null, 'new chat is open';
  assert (select user_id from chat_session where session_id = v_s2) = public.current_user_id(), 'chat belongs to the caller';

  v_m := public.log_chat_message(v_s2, 'user', '  nak book esok, IC saya 990101-05-5591  ',
                                 'book', 0.91234, 'asked_detail', 'own_model');
  select * into v_row from chat_message where message_id = v_m;
  assert v_row.message_text = 'nak book esok, IC saya [number hidden]', 'text trimmed and IC hidden, got: ' || v_row.message_text;
  assert v_row.sender_type = 'USER', 'sender upper case';
  assert v_row.predicted_intent = 'BOOK', 'intent upper case';
  assert v_row.intent_confidence = 0.912, 'confidence rounded to 3 places';
  assert v_row.action_outcome = 'ASKED_DETAIL', 'outcome upper case';
  assert v_row.intent_source = 'OWN_MODEL', 'source saved';

  assert public.log_chat_message(v_s2, 'BOT', 'Which doctor would you like?', null, null, 'ASKED_DETAIL') > v_m,
    'bot message with no intent is saved';
  assert public.log_chat_message(v_s2, 'BOT', repeat('b', 2000)) > 0, 'bot message of 2000 characters is allowed';
  assert public.log_chat_message(v_s2, 'USER', repeat('u', 300)) > 0, 'patient message of 300 characters is allowed';

  -- Refused inputs: each must fail with its own message.
  for v_case in select value from jsonb_array_elements('[
      {"name":"unknown sender", "sender":"ADMIN", "text":"hi", "expect":"Unknown message sender"},
      {"name":"empty text", "sender":"USER", "text":"   ", "expect":"empty"},
      {"name":"patient text over 300", "sender":"USER", "len":301, "expect":"too long"},
      {"name":"bot text over 2000", "sender":"BOT", "len":2001, "expect":"too long"},
      {"name":"unknown intent", "sender":"USER", "text":"hi", "intent":"HACK", "expect":"Unknown intent"},
      {"name":"confidence above 1", "sender":"USER", "text":"hi", "conf":"1.5", "expect":"between 0 and 1"},
      {"name":"confidence below 0", "sender":"USER", "text":"hi", "conf":"-0.1", "expect":"between 0 and 1"},
      {"name":"free text outcome", "sender":"BOT", "text":"ok", "outcome":"my ic is 990101", "expect":"Unknown outcome"},
      {"name":"unknown source", "sender":"USER", "text":"hi", "source":"GPT", "expect":"Unknown intent source"}
    ]'::jsonb) loop
    v_text := coalesce(v_case ->> 'text', repeat('x', coalesce((v_case ->> 'len')::integer, 0)));
    begin
      perform public.log_chat_message(v_s2, v_case ->> 'sender', v_text, v_case ->> 'intent',
                                      (v_case ->> 'conf')::numeric, v_case ->> 'outcome', v_case ->> 'source');
      raise exception 'TEST FAILED: it was accepted';
    exception when others then
      assert sqlerrm like '%' || (v_case ->> 'expect') || '%',
        format('%s: expected "%s", got "%s"', v_case ->> 'name', v_case ->> 'expect', sqlerrm);
    end;
  end loop;

  begin
    perform public.log_chat_message(null, 'USER', 'hi');
    raise exception 'TEST FAILED';
  exception when others then
    assert sqlerrm like '%Chat not found%', 'no session id, got: ' || sqlerrm;
  end;

  -- -------------------------------------------------------------------------
  -- 4. Patient 2 cannot write into patient 1's chat
  -- -------------------------------------------------------------------------
  perform set_config('request.jwt.claims', json_build_object('email', v_pat2, 'role', 'authenticated')::text, true);
  begin
    perform public.log_chat_message(v_s2, 'USER', 'hello');
    raise exception 'TEST FAILED';
  exception when others then
    assert sqlerrm like '%Chat not found%', 'another patient''s chat, got: ' || sqlerrm;
  end;

  -- -------------------------------------------------------------------------
  -- 5. Staff cannot start a chat
  -- -------------------------------------------------------------------------
  if v_staff is not null then
    perform set_config('request.jwt.claims', json_build_object('email', v_staff, 'role', 'authenticated')::text, true);
    begin
      perform public.start_chat_session();
      raise exception 'TEST FAILED';
    exception when others then
      assert sqlerrm like '%patients only%', 'staff start, got: ' || sqlerrm;
    end;
  end if;

  -- -------------------------------------------------------------------------
  -- 6. FAQ: entries there, clinic numbers filled in
  -- -------------------------------------------------------------------------
  perform set_config('request.jwt.claims', json_build_object('email', v_pat1, 'role', 'authenticated')::text, true);
  v_faq := public.get_chat_faq();
  assert jsonb_array_length(v_faq) >= 15, 'at least 15 active FAQ entries';
  assert v_faq::text !~ '\{[a-z_]+\}', 'no {placeholder} left in the answers';
  select cancel_cutoff_hours, grace_period_minutes into v_cutoff, v_grace
  from clinic_setting where is_active order by setting_id limit 1;
  assert exists (select 1 from jsonb_array_elements(v_faq) e
                 where e ->> 'category' = 'CANCEL_POLICY' and e ->> 'answer' like '%' || v_cutoff || ' hours%'),
    'cancel answer shows the cut-off hours from clinic_setting';
  assert exists (select 1 from jsonb_array_elements(v_faq) e
                 where e ->> 'category' = 'LATE_GRACE' and e ->> 'answer' like '%' || v_grace || ' minutes%'),
    'late answer shows the grace period from clinic_setting';

  -- -------------------------------------------------------------------------
  -- 7. Row Level Security (only once chatbot_module_rls.sql has been run)
  -- -------------------------------------------------------------------------
  if v_rls then
    execute 'set local role authenticated';

    -- Patient 1 sees own chats only and cannot write directly.
    perform set_config('request.jwt.claims', json_build_object('email', v_pat1, 'role', 'authenticated')::text, true);
    assert (select count(*) from chat_session where user_id <> public.current_user_id()) = 0,
      'patient sees only own chats';
    assert (select count(*) from chat_message where message_id = v_m) = 1, 'patient reads own message';
    begin
      insert into chat_message (session_id, sender_type, message_text) values (v_s2, 'USER', 'direct');
      raise exception 'TEST FAILED: patient inserted into chat_message directly';
    exception when insufficient_privilege then null;
    end;
    begin
      update chat_message set message_text = 'changed' where message_id = v_m;
      raise exception 'TEST FAILED: patient updated chat_message directly';
    exception when insufficient_privilege then null;
    end;
    assert (select count(*) from faq) >= 15, 'patient reads active FAQ entries';
    begin
      insert into faq (category, question, answer) values ('TEST', 'test', 'test');
      raise exception 'TEST FAILED: patient inserted into faq';
    exception when insufficient_privilege then null;
    end;
    update faq set answer = answer where category = 'BOOKING';
    get diagnostics v_count = row_count;
    assert v_count = 0, 'patient cannot update FAQ';

    -- Patient 2 cannot read patient 1's message.
    perform set_config('request.jwt.claims', json_build_object('email', v_pat2, 'role', 'authenticated')::text, true);
    assert (select count(*) from chat_message where message_id = v_m) = 0, 'other patient cannot read it';

    -- Staff: no chat reading (owner's decision); ADMIN reads all. Both may edit FAQ.
    if v_staff is not null then
      perform set_config('request.jwt.claims', json_build_object('email', v_staff, 'role', 'authenticated')::text, true);
      assert (select count(*) from chat_message where message_id = v_m) = (case when v_staff_role = 'ADMIN' then 1 else 0 end),
        v_staff_role || ' chat reading rule';
      update faq set answer = answer where category = 'BOOKING';
      get diagnostics v_count = row_count;
      assert v_count = 1, v_staff_role || ' can update FAQ';
    end if;

    -- No login (anon key only): nothing at all.
    execute 'set local role anon';
    perform set_config('request.jwt.claims', '', true);
    begin
      perform count(*) from faq;
      raise exception 'TEST FAILED: anon read faq';
    exception when insufficient_privilege then null;
    end;
    begin
      perform count(*) from chat_message;
      raise exception 'TEST FAILED: anon read chat_message';
    exception when insufficient_privilege then null;
    end;
    begin
      perform count(*) from chat_session;
      raise exception 'TEST FAILED: anon read chat_session';
    exception when insufficient_privilege then null;
    end;
    begin
      perform public.start_chat_session();
      raise exception 'TEST FAILED: anon started a chat';
    exception when insufficient_privilege then null;
    end;

    execute 'reset role';
  end if;

  raise exception 'ALL CHECKS PASSED (%). This error is on purpose: it throws the test rows away.',
    case when v_rls then 'functions and RLS' else 'functions only; run chatbot_module_rls.sql next' end;
end $$;
