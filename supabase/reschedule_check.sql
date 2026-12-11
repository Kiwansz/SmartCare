-- Read-only check after a reschedule (checklist: old slot freed, new slot taken, two log events).
-- Change the number below to the NEW booking id shown in My Appointments ("Booking #...").
-- Returns one text cell. Changes nothing.
with p as (select 218 as new_id),
n as (select a.* from appointment a, p where a.appointment_id = p.new_id),
o as (select a.* from appointment a join n on a.appointment_id = n.rescheduled_from_id),
ns as (select s.*, (select count(*) from appointment x where x.slot_id = s.slot_id
                    and x.booking_status::text in ('BOOKED','CONFIRMED')) as active
       from appointment_slot s join n on s.slot_id = n.slot_id),
os as (select s.*, (select count(*) from appointment x where x.slot_id = s.slot_id
                    and x.booking_status::text in ('BOOKED','CONFIRMED')) as active
       from appointment_slot s join o on s.slot_id = o.slot_id),
ev as (select string_agg(format('  #%s %s: %s -> %s', e.appointment_id, e.event_type,
                                coalesce(e.old_value,'-'), coalesce(e.new_value,'-')), E'\n' order by e.event_id) as lines,
              count(*) as n
       from appointment_event_log e
       where e.appointment_id in ((select appointment_id from n), (select appointment_id from o))
         and e.event_at > now() - interval '1 day')
select concat_ws(E'\n',
  format('New booking #%s: status %s, channel %s, from #%s, code %s, reason %s',
         n.appointment_id, n.booking_status, n.booking_channel, n.rescheduled_from_id, n.checkin_code, n.visit_reason),
  format('Old booking #%s: status %s', o.appointment_id, o.booking_status),
  format('New slot %s (%s): status %s, active bookings %s of %s', ns.slot_id, ns.slot_start, ns.slot_status, ns.active, ns.capacity),
  format('Old slot %s (%s): status %s, active bookings %s of %s', os.slot_id, os.slot_start, os.slot_status, os.active, os.capacity),
  format('Log events in the last day: %s', ev.n),
  ev.lines,
  '',
  'PASS checks:',
  format('  old booking RESCHEDULED ........ %s', case when o.booking_status::text = 'RESCHEDULED' then 'ok' else 'FAIL' end),
  format('  new booking BOOKED, linked ..... %s', case when n.booking_status::text = 'BOOKED' and n.rescheduled_from_id = o.appointment_id then 'ok' else 'FAIL' end),
  format('  old slot freed ................. %s', case when os.active < os.capacity and os.slot_status::text = 'OPEN' then 'ok' else 'FAIL' end),
  format('  new slot taken ................. %s', case when ns.active >= 1 and (ns.active < ns.capacity or ns.slot_status::text = 'FULL') then 'ok' else 'FAIL' end),
  format('  two log events ................. %s', case when ev.n >= 2 then 'ok' else 'FAIL' end)
) as report
from n, o, ns, os, ev;
