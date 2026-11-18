-- Run this entire migration in the Supabase SQL Editor before saving motion results.
-- Requires the existing practice schema and 202611150001_dynamic_clinician.sql.
-- Only per-window analysis is stored. Raw accelerometer data never leaves the phone.
begin;

-- Validate both the table constraint and RPC input, including immutable pipeline metadata.
create or replace function public.valid_tremor_analysis(a jsonb)
returns boolean language plpgsql immutable set search_path = '' as $$
declare
    w jsonb;
    elapsed bigint;
    starts bigint;
    ends bigint;
    previous_end bigint := 0;
    score numeric;
    classification integer;
begin
    if jsonb_typeof(a) is distinct from 'object'
       or not (a ?& array['pipeline_version', 'model', 'threshold', 'status', 'elapsed_ms', 'reason', 'windows'])
       or (a - array['pipeline_version', 'model', 'threshold', 'status', 'elapsed_ms', 'reason', 'windows']) <> '{}'::jsonb
       or a->'pipeline_version' is distinct from '1'::jsonb
       or a->>'model' is distinct from 'tremor_gru.tflite'
       or a->'threshold' is distinct from '0.5'::jsonb
       or a->>'status' not in ('complete', 'insufficient_data', 'unavailable', 'failed')
       or jsonb_typeof(a->'status') is distinct from 'string'
       or jsonb_typeof(a->'elapsed_ms') is distinct from 'number'
       or jsonb_typeof(a->'windows') is distinct from 'array'
       or jsonb_typeof(a->'reason') not in ('null', 'string') then
        return false;
    end if;
    elapsed := (a->>'elapsed_ms')::bigint;
    if elapsed < 0 or elapsed::numeric <> (a->>'elapsed_ms')::numeric
       or length(a->>'reason') > 1000
       or ((a->>'status' = 'complete') <> (jsonb_array_length(a->'windows') > 0)) then
        return false;
    end if;
    for w in select value from jsonb_array_elements(a->'windows') loop
        if jsonb_typeof(w) is distinct from 'object'
           or not (w ?& array['start_ms', 'end_ms', 'score', 'classification'])
           or (w - array['start_ms', 'end_ms', 'score', 'classification']) <> '{}'::jsonb
           or jsonb_typeof(w->'start_ms') is distinct from 'number'
           or jsonb_typeof(w->'end_ms') is distinct from 'number'
           or jsonb_typeof(w->'score') is distinct from 'number'
           or w->'classification' not in ('0'::jsonb, '1'::jsonb) then
            return false;
        end if;
        starts := (w->>'start_ms')::bigint;
        ends := (w->>'end_ms')::bigint;
        score := (w->>'score')::numeric;
        classification := (w->>'classification')::integer;
        if starts::numeric <> (w->>'start_ms')::numeric
           or ends::numeric <> (w->>'end_ms')::numeric
           or starts < previous_end or ends - starts <> 5000 or ends > elapsed
           or score < 0 or score > 1
           or classification <> (case when score >= 0.5 then 1 else 0 end) then
            return false;
        end if;
        previous_end := ends;
    end loop;
    return true;
exception when invalid_text_representation or numeric_value_out_of_range then
    return false;
end;
$$;

create table public.practice_tremor_results (
    session_id uuid primary key references public.practice_sessions(id) on delete cascade,
    patient_id uuid not null references public.profiles(id) on delete cascade,
    analysis jsonb not null check (public.valid_tremor_analysis(analysis))
);
create index practice_tremor_results_patient on public.practice_tremor_results(patient_id);
alter table public.practice_tremor_results enable row level security;

-- Reuse session visibility: the patient and their authorized clinician can read the same results.
create policy practice_tremor_results_read on public.practice_tremor_results
for select to authenticated using (exists (
    select 1 from public.practice_sessions s
    where s.id = session_id and s.patient_id = practice_tremor_results.patient_id
));
create policy practice_tremor_results_insert on public.practice_tremor_results
for insert to authenticated with check (
    patient_id = (select auth.uid())
    and exists (select 1 from public.profiles p where p.id = patient_id and p.role = 'PATIENT')
    and exists (
        select 1 from public.practice_sessions s
        where s.id = session_id and s.patient_id = practice_tremor_results.patient_id
    )
);
revoke all on public.practice_tremor_results from public, anon, authenticated;
grant select, insert on public.practice_tremor_results to authenticated;
-- No client update/delete policy: a completed result is an immutable session snapshot.

-- Keep the original speech validation and fingerprint/idempotency logic unchanged.
-- One transaction means failed motion insertion also rolls back a newly inserted speech session.
create or replace function public.save_vocal_practice_with_tremor(p_session jsonb)
returns uuid language plpgsql security invoker set search_path = '' as $$
declare
    sid uuid;
    uid uuid := auth.uid();
    result jsonb := p_session->'tremor_analysis';
begin
    if uid is null or (p_session->>'patient_id')::uuid is distinct from uid
       or not public.valid_tremor_analysis(result) then
        raise exception 'Invalid motion analysis or session owner';
    end if;
    sid := public.save_vocal_practice(p_session);
    insert into public.practice_tremor_results(session_id, patient_id, analysis)
    values (sid, uid, result)
    on conflict (session_id) do nothing;
    if not exists (
        select 1 from public.practice_tremor_results
        where session_id = sid and patient_id = uid and analysis = result
    ) then
        raise exception 'Session already has different motion results';
    end if;
    return sid;
end;
$$;

revoke all on function public.valid_tremor_analysis(jsonb) from public, anon;
grant execute on function public.valid_tremor_analysis(jsonb) to authenticated;
revoke all on function public.save_vocal_practice_with_tremor(jsonb) from public, anon;
grant execute on function public.save_vocal_practice_with_tremor(jsonb) to authenticated;
commit;
