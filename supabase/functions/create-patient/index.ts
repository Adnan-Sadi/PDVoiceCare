import { createClient } from "npm:@supabase/supabase-js@2";

// Android calls this function through the SAME configured Supabase project client.
// No administrative credentials or provisioning tokens are shipped in the APK.
Deno.serve(async (request: Request) => {
  const reply = (status: number, body: Record<string, unknown>) =>
    new Response(JSON.stringify(body), {
      status,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
    });
  if (request.method !== "POST") return reply(405, { error: "POST required" });

  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) {
    return reply(401, { error: "Sign in required" });
  }
  const url = Deno.env.get("SUPABASE_URL");
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!url || !serviceKey) return reply(503, { error: "Provisioning unavailable" });
  const admin = createClient(url, serviceKey, {
    auth: { persistSession: false, autoRefreshToken: false },
  });

  // Verify the token with Auth; never accept a clinician ID or role from the body.
  const { data: { user }, error: authError } = await admin.auth.getUser(
    authorization.slice(7),
  );
  if (authError || !user) return reply(401, { error: "Sign in required" });
  const { data: clinician, error: profileError } = await admin.from("profiles")
    .select("id,role").eq("id", user.id).single();
  if (profileError || clinician?.role !== "CLINICIAN") {
    return reply(403, { error: "Clinician account required" });
  }

  let body: Record<string, unknown>;
  try {
    body = await request.json();
    if (!body || typeof body !== "object" || Array.isArray(body)) throw new Error();
  } catch {
    return reply(400, { error: "Invalid patient details" });
  }
  const name = typeof body.name === "string" ? body.name.trim() : "";
  const email = typeof body.email === "string" ? body.email.trim().toLowerCase() : "";
  const password = typeof body.temporary_password === "string" ? body.temporary_password : "";
  const target = body.target_dbfs;
  const requestId = body.request_id;
  if (!name || name.length > 120 || email.length > 254 ||
      !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) ||
      password.length < 12 || password.length > 128 ||
      typeof target !== "number" || !Number.isFinite(target) || target < -120 || target > 0 ||
      typeof requestId !== "string" ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(requestId)) {
    return reply(400, { error: "Check the name, email, password, and speaking target" });
  }

  const parameters = {
    p_clinician_id: user.id, p_request_id: requestId,
    p_name: name, p_email: email, p_target_dbfs: target,
  };
  // Retry a completed request, or recover Auth creation after a lost response.
  const previous = await admin.rpc("complete_patient_provisioning", parameters);
  if (previous.error) return reply(409, { error: "Could not complete patient setup. Retry the same details." });
  if (previous.data) return reply(200, { patient_id: previous.data });

  const { count, error: countError } = await admin.from("patient_provisioning_requests")
    .select("request_id", { count: "exact", head: true }).eq("clinician_id", user.id)
    .gte("created_at", new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString());
  if (countError || (count ?? 0) >= 25) {
    return reply(429, { error: "Patient creation limit reached. Try again later." });
  }

  const created = await admin.auth.admin.createUser({
    email, password,
    // Clinician-provisioned credentials follow the existing first-login password-change flow.
    // This enables login; it does not represent an independent email-ownership check.
    email_confirm: true,
    app_metadata: {
      provisioned_by: user.id, provision_request_id: requestId,
      provision_name: name, provision_target_dbfs: target,
    },
  });
  if (created.error) {
    // A concurrent retry may have created the same request; never adopt another account.
    const recovered = await admin.rpc("complete_patient_provisioning", parameters);
    if (!recovered.error && recovered.data) return reply(200, { patient_id: recovered.data });
    return reply(409, { error: "An account could not be created with these details." });
  }
  const finished = await admin.rpc("complete_patient_provisioning", parameters);
  if (finished.error || !finished.data) {
    // Do not delete Auth on an uncertain network response: the transaction may have committed.
    // Retrying the same request safely recovers through the server-only metadata above.
    return reply(503, { error: "Patient setup is incomplete. Retry the same details." });
  }
  return reply(201, { patient_id: finished.data });
});
