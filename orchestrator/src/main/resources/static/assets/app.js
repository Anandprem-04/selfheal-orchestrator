// Dashboard for the Self-Healing Orchestrator.
//
// Reads the status API every 2 seconds and the records every 5 seconds, and shows
// alerts as popups the moment they happen (Server-Sent Events on /api/v1/events).
// Every piece of data is put on the page with textContent, never as HTML, so text
// from services, alerts or logs can never run as script (security risk SEC-07).
(function () {
  "use strict";

  const state = { me: null, services: [], health: null };

  // ------------------------------------------------------------------ helpers

  function cookie(name) {
    const match = document.cookie.split("; ").find(function (c) { return c.startsWith(name + "="); });
    return match ? decodeURIComponent(match.split("=")[1]) : "";
  }

  async function getJson(path) {
    const response = await fetch(path, { headers: { Accept: "application/json" } });
    if (response.status === 401) { window.location = "/login.html"; throw new Error("signed out"); }
    if (!response.ok) { throw new Error(path + " answered " + response.status); }
    return response.json();
  }

  async function post(path) {
    const response = await fetch(path, { method: "POST", headers: { "X-XSRF-TOKEN": cookie("XSRF-TOKEN") } });
    let body = {};
    try { body = await response.json(); } catch (e) { /* no body */ }
    if (!response.ok) { throw new Error(body.error || (path + " answered " + response.status)); }
    return body;
  }

  function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) { node.className = className; }
    if (text !== undefined && text !== null) { node.textContent = String(text); }
    return node;
  }

  function badge(text) {
    return el("span", "badge state-" + String(text).replace(/[^a-z-]/g, ""), text);
  }

  function time(iso) {
    if (!iso) { return "–"; }
    const d = new Date(iso);
    return d.toLocaleTimeString();
  }

  function number(value, digits, unit) {
    if (value === null || value === undefined) { return "–"; }
    return Number(value).toFixed(digits) + (unit || "");
  }

  function toast(level, title, message) {
    const box = el("div", "toast toast-" + String(level).toLowerCase());
    box.appendChild(el("strong", null, title));
    if (message) { box.appendChild(el("p", null, message)); }
    const close = el("button", "toast-close", "×");
    close.addEventListener("click", function () { box.remove(); });
    box.appendChild(close);
    document.getElementById("toasts").appendChild(box);
    setTimeout(function () { box.remove(); }, level === "CRITICAL" ? 20000 : 8000);
  }

  // ------------------------------------------------------------------ system bar

  function renderHealth(h) {
    const system = document.getElementById("system");
    system.replaceChildren();
    const items = [
      ["Status", h.status],
      ["Services", h.services],
      ["Replicas healthy", h.replicas_healthy + " of " + h.replicas],
      ["Docker", h.docker_reachable ? "reachable" : "NOT reachable"],
      ["Gateway list", h.gateway_in_sync ? "in sync" : "not in sync"],
      ["Records database", h.records_available ? "available" : "NOT available"]
    ];
    items.forEach(function (item) {
      const cell = el("div", "stat");
      cell.appendChild(el("span", "muted small", item[0]));
      const value = el("span", "stat-value", item[1]);
      if (/NOT|not in sync|attention/.test(String(item[1]))) { value.classList.add("warn"); }
      cell.appendChild(value);
      system.appendChild(cell);
    });
    document.getElementById("subtitle").textContent = h.warming_up
      ? "Warming up: collecting readings before acting…"
      : "Last update " + time(h.checked_at);
    const brake = h.shared_failure_brake;
    document.getElementById("brake").hidden = !brake.engaged;
    document.getElementById("brake-reason").textContent = brake.reason || "";
    document.getElementById("resume").hidden = !(state.me && state.me.admin);
  }

  // ------------------------------------------------------------------ services

  function chaosButtons(replica) {
    const box = el("div", "actions");
    if (!state.me || !state.me.admin) { return box; }
    if (replica.state === "needs-attention" || replica.state === "failed") {
      const retry = el("button", "small-button", "Retry");
      retry.title = "Clear needs-attention and let the orchestrator try again";
      retry.addEventListener("click", function () { act("/api/v1/services/" + encodeURIComponent(replica.service) + "/replicas/" + encodeURIComponent(replica.id) + "/retry"); });
      box.appendChild(retry);
    }
    if (!state.me.chaos_enabled) { return box; }
    [["crash", "Kill it, as if the process crashed"],
     ["freeze", "Pause it: it stops answering"],
     ["unfreeze", "Unpause it"],
     ["stop", "Stop it like a person would: it must NOT be repaired"],
     ["error", "Demo services only: answer 500 to requests"],
     ["slow", "Demo services only: answer slowly"],
     ["reset", "Demo services only: back to normal"]].forEach(function (pair) {
      const b = el("button", "small-button chaos", pair[0]);
      b.title = pair[1];
      b.addEventListener("click", function () { act("/api/v1/chaos/" + pair[0] + "/" + encodeURIComponent(replica.id)); });
      box.appendChild(b);
    });
    return box;
  }

  async function act(path) {
    try {
      const result = await post(path);
      toast("INFO", "Done", result.done || result.retrying || "OK");
      refreshStatus();
    } catch (e) {
      toast("WARNING", "Not done", e.message);
    }
  }

  function renderServices(services) {
    const root = document.getElementById("services");
    root.replaceChildren();
    if (services.length === 0) {
      root.appendChild(el("p", "muted", "No services found yet. Services need the label selfheal.enabled: \"true\"."));
      return;
    }
    services.forEach(function (s) {
      const card = el("article", "card");
      const head = el("div", "card-head");
      head.appendChild(el("h3", null, s.service));
      head.appendChild(badge(s.state));
      card.appendChild(head);
      const meta = [
        s.route ? "route " + s.route : "no public route",
        "weight " + s.weight,
        "check " + s.check,
        s.stateful ? "stateful" : null,
        s.version ? "version " + s.version : null,
        s.replicas_healthy + " of " + s.replicas_declared + " healthy"
      ].filter(Boolean).join(" · ");
      card.appendChild(el("p", "muted small", meta));
      (s.problems || []).forEach(function (p) { card.appendChild(el("p", "problem small", p)); });

      const table = el("table", "replicas");
      const header = el("tr");
      ["Replica", "State", "Why", "Response", "CPU", "Memory", "Errors (10 s)", ""].forEach(function (t) { header.appendChild(el("th", null, t)); });
      table.appendChild(header);
      s.replicas.forEach(function (r) {
        r.service = s.service;
        const row = el("tr");
        row.appendChild(el("td", "mono", r.id));
        const stateCell = el("td");
        stateCell.appendChild(badge(r.state));
        row.appendChild(stateCell);
        const why = el("td", "small", r.reason);
        why.title = "Since " + time(r.state_since) + (r.incident ? " · incident " + r.incident : "");
        row.appendChild(why);
        row.appendChild(el("td", null, r.response_ms === null ? "–" : r.response_ms + " ms"));
        row.appendChild(el("td", null, number(r.cpu_pct, 1, "%")));
        row.appendChild(el("td", null, number(r.memory_mb, 0, " MB")));
        row.appendChild(el("td", null, r.requests10s > 0 ? r.error_rate_pct + "% of " + r.requests10s : "–"));
        const actions = el("td");
        actions.appendChild(chaosButtons(r));
        row.appendChild(actions);
        table.appendChild(row);
      });
      card.appendChild(table);
      root.appendChild(card);
    });
  }

  // ------------------------------------------------------------------ records

  function renderAlerts(alerts) {
    const list = document.getElementById("alerts");
    list.replaceChildren();
    if (alerts.length === 0) { list.appendChild(el("li", "muted", "No alerts yet.")); }
    alerts.slice(0, 15).forEach(function (a) {
      const item = el("li", "alert-" + a.level.toLowerCase());
      item.appendChild(el("span", "muted small", time(a.created_at) + " · " + a.level));
      item.appendChild(el("div", null, a.title));
      if (a.message) { item.title = a.message; }
      list.appendChild(item);
    });
  }

  function renderPreflight(rows) {
    const list = document.getElementById("preflight");
    list.replaceChildren();
    if (rows.length === 0) { list.appendChild(el("li", "muted", "No problems found.")); }
    rows.forEach(function (f) {
      const item = el("li", f.level === "ERROR" ? "alert-critical" : "alert-warning");
      item.appendChild(el("span", "muted small", f.service + " · " + f.level + " · " + f.rule_id));
      item.appendChild(el("div", "small", f.message));
      list.appendChild(item);
    });
  }

  function renderDecisions(decisions) {
    const body = document.getElementById("decisions");
    body.replaceChildren();
    if (decisions.length === 0) {
      const row = el("tr");
      const cell = el("td", "muted", "No repairs yet.");
      cell.colSpan = 8;
      row.appendChild(cell);
      body.appendChild(row);
      return;
    }
    decisions.forEach(function (d) {
      const row = el("tr", "clickable");
      row.appendChild(el("td", null, time(d.decided_at)));
      row.appendChild(el("td", "mono", d.slot));
      row.appendChild(el("td", null, d.failure_type));
      row.appendChild(el("td", null, d.attempt));
      row.appendChild(el("td", null, d.chosen_action || "none"));
      row.appendChild(el("td", null, d.chosen_cost === null ? "–" : Number(d.chosen_cost).toFixed(1)));
      const outcome = el("td");
      outcome.appendChild(badge(String(d.outcome).toLowerCase()));
      row.appendChild(outcome);
      row.appendChild(el("td", null, d.recovery_ms === null ? "–" : (d.recovery_ms / 1000).toFixed(1) + " s"));
      body.appendChild(row);

      const detail = el("tr", "detail");
      detail.hidden = true;
      const cell = el("td");
      cell.colSpan = 8;
      cell.appendChild(el("p", "small", "Reason: " + d.reason));
      if (d.outcome_note) { cell.appendChild(el("p", "small", "Result: " + d.outcome_note)); }
      const options = el("table", "options");
      const h = el("tr");
      ["Action", "Possible", "R", "T (s)", "p", "F", "w×d×T", "(1−p)×F", "Total", "Why"].forEach(function (t) { h.appendChild(el("th", null, t)); });
      options.appendChild(h);
      (d.options || []).forEach(function (o) {
        const r = el("tr");
        [o.action, o.possible ? "yes" : "no", o.resource, o.expected_seconds, o.success_chance, o.failure_penalty,
          o.downtime_cost, o.risk_cost, o.total, o.why].forEach(function (v) { r.appendChild(el("td", null, v)); });
        if (o.action === d.chosen_action) { r.classList.add("chosen"); }
        options.appendChild(r);
      });
      cell.appendChild(options);
      detail.appendChild(cell);
      body.appendChild(detail);
      row.addEventListener("click", function () { detail.hidden = !detail.hidden; });
    });
  }

  // ------------------------------------------------------------------ refresh loops

  async function refreshStatus() {
    try {
      const health = await getJson("/api/v1/health");
      state.health = health;
      renderHealth(health);
      const services = await getJson("/api/v1/services");
      state.services = services;
      renderServices(services);
    } catch (e) {
      document.getElementById("subtitle").textContent = "Orchestrator not reachable: " + e.message;
    }
  }

  async function refreshRecords() {
    try {
      renderAlerts(await getJson("/api/v1/alerts?limit=30"));
      renderPreflight(await getJson("/api/v1/preflight"));
      renderDecisions(await getJson("/api/v1/decisions?limit=25"));
    } catch (e) { /* shown by refreshStatus */ }
  }

  function listen() {
    const source = new EventSource("/api/v1/events");
    source.addEventListener("alert", function (event) {
      const a = JSON.parse(event.data);
      toast(a.level, a.title, a.message);
      refreshStatus();
      refreshRecords();
    });
    source.onerror = function () { /* the browser reconnects by itself */ };
  }

  async function start() {
    try {
      state.me = await getJson("/api/v1/me");
      document.getElementById("user").textContent = state.me.user + (state.me.admin ? " (admin)" : " (viewer)")
        + (state.me.chaos_enabled ? " · chaos tests ON" : "");
    } catch (e) { return; }
    document.getElementById("logout").addEventListener("click", async function () {
      await fetch("/logout", { method: "POST", headers: { "X-XSRF-TOKEN": cookie("XSRF-TOKEN") } });
      window.location = "/login.html?logout";
    });
    document.getElementById("resume").addEventListener("click", function () { act("/api/v1/brake/resume"); });
    refreshStatus();
    refreshRecords();
    setInterval(refreshStatus, 2000);
    setInterval(refreshRecords, 5000);
    listen();
  }

  start();
})();
