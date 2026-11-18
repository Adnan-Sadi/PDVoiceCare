-- Server-only provisioning helpers. Run after 202611150001_dynamic_clinician.sql.
begin;

create table if not exists public.patient_provisioning_requests (
    clinician_id uuid not null references public.profiles(id),
    request_id uuid not null,
    patient_id uuid not null unique references public.profiles(id),
    email text not null,
    name text not null,
    target_dbfs double precision not null,
    created_at timestamptz not null default now(),
    primary key (clinician_id, request_id)
);
alter table public.patient_provisioning_requests enable row level security;
revoke all on public.patient_provisioning_requests from public, anon, authenticated;
grant all on public.patient_provisioning_requests to service_role;

-- An Auth account is created by the Edge Function first. Only accounts marked by
-- that server with this exact clinician/request may be finalized or recovered.
-- All profile, plan, and request inserts below commit together.
create or replace function public.complete_patient_provisioning(
    p_clinician_id uuid,
    p_request_id uuid,
    p_name text,
    p_email text,
    p_target_dbfs double precision
) returns uuid language plpgsql security definer set search_path = '' as $$
declare
    existing public.patient_provisioning_requests%rowtype;
    patient_id uuid;
begin
    if not exists (
        select 1 from public.profiles
        where id = p_clinician_id and role = 'CLINICIAN'
    ) then
        raise exception 'Clinician account required';
    end if;
    if p_request_id is null or p_name is null or length(btrim(p_name)) not between 1 and 120
       or p_email is null or length(btrim(p_email)) not between 3 and 254
       or p_target_dbfs is null or p_target_dbfs not between -120 and 0 then
        raise exception 'Invalid patient details';
    end if;

    perform pg_catalog.pg_advisory_xact_lock(
        pg_catalog.hashtextextended(p_clinician_id::text || p_request_id::text, 0)
    );
    select * into existing from public.patient_provisioning_requests r
    where r.clinician_id = p_clinician_id and r.request_id = p_request_id;
    if found then
        if existing.email <> lower(btrim(p_email))
           or existing.name <> btrim(p_name)
           or existing.target_dbfs <> p_target_dbfs then
            raise exception 'Request details changed';
        end if;
        return existing.patient_id;
    end if;

    select u.id into patient_id from auth.users u
    where lower(u.email) = lower(btrim(p_email))
      and u.raw_app_meta_data->>'provisioned_by' = p_clinician_id::text
      and u.raw_app_meta_data->>'provision_request_id' = p_request_id::text
      and u.raw_app_meta_data->>'provision_name' = btrim(p_name)
      and (u.raw_app_meta_data->>'provision_target_dbfs')::double precision = p_target_dbfs;
    if patient_id is null then
        return null;
    end if;
    if exists (select 1 from public.profiles p where p.id = patient_id) then
        raise exception 'Account already has a profile';
    end if;

    insert into public.profiles (id, name, role, assigned_clinician_id, first_login)
    values (patient_id, btrim(p_name), 'PATIENT', p_clinician_id, true);
    insert into public.practice_plans (patient_id, target_dbfs)
    values (patient_id, p_target_dbfs);
    insert into public.patient_provisioning_requests (
        clinician_id, request_id, patient_id, email, name, target_dbfs
    ) values (
        p_clinician_id, p_request_id, patient_id, lower(btrim(p_email)), btrim(p_name), p_target_dbfs
    );
    return patient_id;
end;
$$;
revoke all on function public.complete_patient_provisioning(uuid, uuid, text, text, double precision)
    from public, anon, authenticated;
grant execute on function public.complete_patient_provisioning(uuid, uuid, text, text, double precision)
    to service_role;

commit;
