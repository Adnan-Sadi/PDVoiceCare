-- Run this entire migration in the Supabase SQL Editor before using variable-length plans.
-- Existing five-phrase plans, recorded snapshots, and queued uploads remain supported.
begin;

create or replace function public.valid_practice_phrases(items text[], goal integer)
returns boolean language sql immutable set search_path = '' as $$
    select coalesce(
        goal between 1 and 20
        and cardinality(items) = goal
        and array_ndims(items) = 1
        and not exists (
            select 1 from unnest(items) phrase
            where phrase is null or length(btrim(phrase)) = 0 or length(phrase) > 500
        )
        and (select count(distinct lower(btrim(phrase))) from unnest(items) phrase) = goal,
        false
    );
$$;

alter table public.practice_plans
    drop constraint practice_plans_daily_phrase_goal_check,
    drop constraint practice_plans_phrases_check,
    add constraint practice_plans_daily_phrase_goal_check check (daily_phrase_goal between 1 and 20),
    add constraint practice_plans_phrases_check check (
        public.valid_practice_phrases(phrases, daily_phrase_goal)
    );
alter table public.practice_daily_goals
    drop constraint practice_daily_goals_target_phrase_count_check,
    add constraint practice_daily_goals_target_phrase_count_check
        check (target_phrase_count between 1 and 20);
alter table public.practice_attempts
    drop constraint practice_attempts_phrase_index_check,
    add constraint practice_attempts_phrase_index_check check (phrase_index between 1 and 20);
alter table public.practice_sessions
    drop constraint practice_sessions_practiced_phrases_check,
    drop constraint practice_sessions_targets_met_check,
    add constraint practice_sessions_practiced_phrases_check check (
        practiced_phrases between 0 and coalesce(cardinality(plan_phrases), 20)
    ),
    add constraint practice_sessions_targets_met_check check (
        targets_met between 0 and practiced_phrases
    );

-- The editor compares updated_at to detect conflicting saves.
create or replace function public.touch_practice_plan()
returns trigger language plpgsql set search_path = '' as $$
begin
    new.updated_at := clock_timestamp();
    return new;
end;
$$;
drop trigger if exists practice_plan_updated_at on public.practice_plans;
create trigger practice_plan_updated_at before update on public.practice_plans
    for each row execute function public.touch_practice_plan();

-- Patients may read their plan, but only the assigned clinician may edit it.
revoke update on public.practice_plans from authenticated;
grant update (target_dbfs, daily_phrase_goal, phrases, updated_at)
    on public.practice_plans to authenticated;
drop policy if exists practice_plans_clinician_update on public.practice_plans;
create policy practice_plans_clinician_update on public.practice_plans
for update to authenticated
using (exists (
    select 1 from public.profiles patient
    join public.profiles clinician on clinician.id = (select auth.uid())
    where patient.id = patient_id and patient.role = 'PATIENT'
      and patient.assigned_clinician_id = clinician.id and clinician.role = 'CLINICIAN'
))
with check (exists (
    select 1 from public.profiles patient
    join public.profiles clinician on clinician.id = (select auth.uid())
    where patient.id = patient_id and patient.role = 'PATIENT'
      and patient.assigned_clinician_id = clinician.id and clinician.role = 'CLINICIAN'
));

create or replace function public.save_vocal_practice(p_session jsonb)
returns uuid language plpgsql security invoker set search_path = '' as $$
declare
    sid uuid := (p_session->>'id')::uuid;
    uid uuid := auth.uid();
    a jsonb;
    existing_hash text;
    fingerprint text := pg_catalog.md5(p_session::text);
    phrases text[];
    phrase_count integer;
    daily_goal integer;
begin
    if uid is null or sid is null or (p_session->>'patient_id')::uuid is distinct from uid
       or not exists (select 1 from public.profiles where id = uid and role = 'PATIENT') then
        raise exception 'A patient may only save their own practice';
    end if;

    perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended(sid::text, 0));

    select payload_fingerprint into existing_hash
    from public.practice_sessions where id = sid and patient_id = uid;
    if found then
        if existing_hash is distinct from fingerprint then
            raise exception 'Session ID already exists with different data';
        end if;
        return sid;
    end if;

    if jsonb_typeof(p_session) is distinct from 'object'
       or jsonb_typeof(p_session->'attempts') is distinct from 'array'
       or jsonb_typeof(p_session->'phrases') is distinct from 'array' then
        raise exception 'Invalid practice payload';
    end if;
    phrase_count := jsonb_array_length(p_session->'phrases');
    daily_goal := (p_session->>'daily_goal')::integer;
    if phrase_count not between 1 and 20
       or daily_goal is distinct from phrase_count
       or jsonb_array_length(p_session->'attempts') > phrase_count * 3
       or exists (
           select 1 from jsonb_array_elements(p_session->'phrases') item
           where jsonb_typeof(item) is distinct from 'string'
       ) then
        raise exception 'Invalid practice payload';
    end if;
    phrases := array(select jsonb_array_elements_text(p_session->'phrases'));
    if not public.valid_practice_phrases(phrases, daily_goal) then
        raise exception 'Invalid practice phrases';
    end if;

    insert into public.practice_daily_goals (
        patient_id, practice_date, zone_id, target_phrase_count
    ) values (
        uid, (p_session->>'practice_date')::date, p_session->>'zone_id', daily_goal
    ) on conflict (patient_id, practice_date) do nothing;

    insert into public.practice_sessions (
        id, patient_id, started_at, ended_at, duration_seconds,
        practiced_phrases, mean_voice_level_dbfs, speaking_time_meeting_target_percent,
        practice_date, zone_id, target_dbfs, targets_met, session_status,
        background_dbfs, cutoff_dbfs, input_info, plan_phrases, payload_fingerprint
    ) values (
        sid, uid, (p_session->>'started_at')::timestamptz,
        (p_session->>'ended_at')::timestamptz,
        (p_session->>'duration_seconds')::integer,
        (p_session->>'practiced_phrases')::integer,
        (p_session->>'mean_voice_level_dbfs')::double precision,
        (p_session->>'speaking_time_meeting_target_percent')::integer,
        (p_session->>'practice_date')::date, p_session->>'zone_id',
        (p_session->>'target_dbfs')::double precision,
        (p_session->>'targets_met')::integer, p_session->>'session_status',
        (p_session->>'background_dbfs')::double precision,
        (p_session->>'cutoff_dbfs')::double precision,
        p_session->'input_info', phrases, fingerprint
    );

    for a in select value from jsonb_array_elements(p_session->'attempts') loop
        if jsonb_typeof(a) is distinct from 'object'
           or (a->>'phrase_index')::integer is null
           or (a->>'phrase_index')::integer not between 1 and phrase_count
           or a->>'phrase' is distinct from phrases[(a->>'phrase_index')::integer]
           or (a->>'target_dbfs')::double precision is distinct from (p_session->>'target_dbfs')::double precision
           or jsonb_array_length(a->'frame_levels') <> (a->>'total_frames')::integer
           or (a->>'retained_ms')::integer <> (a->>'retained_frames')::integer * (a->>'frame_ms')::integer then
            raise exception 'Invalid attempt snapshot';
        end if;
        insert into public.practice_attempts (
            id, session_id, patient_id, phrase_index, phrase, attempt_number,
            recorded_at, level_dbfs, target_dbfs, retained_ms, frame_ms, minimum_retained_ms, total_frames,
            retained_frames, frames_meeting_target, retained_level_sum, frame_levels,
            transcript, words_match, recognition_status, outcome
        ) values (
            (a->>'id')::uuid, sid, uid, (a->>'phrase_index')::integer,
            a->>'phrase', (a->>'attempt_number')::integer,
            (a->>'recorded_at')::timestamptz, (a->>'level_dbfs')::double precision,
            (a->>'target_dbfs')::double precision, (a->>'retained_ms')::integer,
            (a->>'frame_ms')::integer, (a->>'minimum_retained_ms')::integer,
            (a->>'total_frames')::integer, (a->>'retained_frames')::integer,
            (a->>'frames_meeting_target')::integer,
            (a->>'retained_level_sum')::double precision, a->'frame_levels',
            a->>'transcript', (a->>'words_match')::boolean,
            a->>'recognition_status', a->>'outcome'
        );
    end loop;

    -- Validate summary counts without moving signal processing off the phone.
    if (select count(distinct phrase_index) from public.practice_attempts
        where session_id = sid and level_dbfs is not null) <>
            (p_session->>'practiced_phrases')::integer
       or (select count(distinct phrase_index) from public.practice_attempts
        where session_id = sid and level_dbfs >= target_dbfs) <>
            (p_session->>'targets_met')::integer then
        raise exception 'Summary does not match attempts';
    end if;
    return sid;
end;
$$;

revoke all on function public.save_vocal_practice(jsonb) from public, anon;
grant execute on function public.save_vocal_practice(jsonb) to authenticated;

-- A day's quota is frozen by its first saved session. Later sessions contribute
-- distinct practiced phrases; retries do not count again.
create or replace view public.practice_daily_progress with (security_invoker = true) as
select g.patient_id, g.practice_date, g.target_phrase_count,
       least(g.target_phrase_count, count(distinct lower(btrim(a.phrase)))
           filter (where a.level_dbfs is not null)::integer) as practiced_phrases,
       least(g.target_phrase_count, count(distinct lower(btrim(a.phrase)))
           filter (where a.level_dbfs >= a.target_dbfs)::integer) as targets_met
from public.practice_daily_goals g
left join public.practice_sessions s
    on s.patient_id = g.patient_id and s.practice_date = g.practice_date
left join public.practice_attempts a on a.session_id = s.id
group by g.patient_id, g.practice_date, g.target_phrase_count;
grant select on public.practice_daily_progress to authenticated;

commit;
