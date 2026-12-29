"use strict";
const el = id => document.getElementById(id);
let producer, recipient, socket, refreshTimer, reconnectTimer, expiryTimer, selected, generation = 0;

function message(text = "") {
  el("notice").textContent = text;
  el("notice").hidden = !text;
}

function badge(id, state) {
  const good = ["Live", "ACCEPTED", "PUBLISHED", "AVAILABLE", "SMTP_ACCEPTED"];
  const bad = ["FAILED", "UNKNOWN"];
  el(id).className = "pill " + (good.includes(state) ? "ok" : bad.includes(state) ? "bad" :
    ["Waiting", "Disconnected", "SKIPPED"].includes(state) ? "" : "pending");
  el(id).textContent = state === "SMTP_ACCEPTED" ? "SMTP accepted" :
    state[0] + state.slice(1).replaceAll("_", " ").toLowerCase();
}

async function api(path, token, method = "GET", data) {
  const headers = {"Content-Type": "application/json"};
  if (token) headers.Authorization = "Bearer " + token;
  const res = await fetch(path, {method, headers, body: JSON.stringify(data)});
  if (res.status === 401) {
    disconnect();
    throw new Error("Access expired. Connect again.");
  }
  if (!res.ok) {
    const reason = await res.json().catch(() => ({}));
    throw new Error(reason.detail || reason.error || "Request failed (" + res.status + ")");
  }
  return res.status === 204 ? null : res.json();
}

async function issue(field, role) {
  const res = await fetch("/v1/auth/token", {method: "POST",
    headers: {"X-Client-Key": el(field).value.trim()}});
  if (!res.ok) throw new Error("Check the " + field + " key.");
  const credentials = await res.json();
  if (credentials.role !== role || (role === "RECIPIENT" && credentials.subject !== "user-42")) {
    throw new Error("Wrong account. Use " + field.toUpperCase() + "_TOKEN.");
  }
  return credentials.accessToken;
}

function disconnect() {
  generation++;
  clearTimeout(refreshTimer);
  clearTimeout(expiryTimer);
  clearTimeout(reconnectTimer);
  if (socket) socket.close();
  producer = recipient = selected = null;
  el("composer").disabled = el("refresh").disabled = el("replay").disabled = el("pref").disabled = true;
  el("pref").checked = false;
  el("items").textContent = "Connect to view recent alerts.";
  el("auth").textContent = "Connect";
  el("eventId").textContent = "No event selected";
  el("info").textContent = "Send an event to track both delivery channels.";
  for (const name of ["saved", "publication", "inbox", "email"]) badge(name, "Waiting");
  badge("connection", "Disconnected");
}

async function inbox() {
  const current = generation;
  const {items} = await api("/v1/me/inbox", recipient);
  if (current !== generation) return;
  el("items").replaceChildren();
  if (!items.length) el("items").textContent = "No alerts yet. Send your first event above.";
  for (const item of items) {
    const row = document.createElement("div");
    row.className = item.readAt ? "item seen" : "item";
    const text = document.createElement("div");
    text.textContent = item.body;
    const when = document.createElement("time");
    when.textContent = new Date(item.createdAt).toLocaleString();
    row.append(text, when);
    if (!item.readAt) {
      const button = document.createElement("button");
      button.textContent = "Mark read";
      button.onclick = async () => {
        try {
          await api("/v1/me/inbox/" + item.id + "/read", recipient, "PUT");
          await inbox();
        } catch (e) { message(e.message); }
      };
      row.append(button);
    }
    el("items").append(row);
  }
}

async function live(current) {
  if (current !== generation) return;
  badge("connection", "Connecting");
  const retry = () => {
    if (current === generation) {
      badge("connection", "Reconnecting");
      reconnectTimer = setTimeout(() => live(current), 3000);
    }
  };
  try {
    const {ticket} = await api("/v1/me/live-ticket", recipient, "POST");
    if (current !== generation) return;
    socket = new WebSocket((location.protocol === "https:" ? "wss://" : "ws://") +
      location.host + "/ws/inbox?ticket=" + encodeURIComponent(ticket));
    socket.onopen = () => {
      if (current !== generation) return;
      badge("connection", "Live");
      inbox().catch(e => message(e.message));
    };
    socket.onmessage = () => inbox().catch(e => message(e.message));
    socket.onclose = retry;
  } catch (e) { retry(); }
}

el("auth").onclick = () => {
  if (recipient) { disconnect(); message(); return; }
  el("error").textContent = "";
  el("login").showModal();
};
el("cancel").onclick = () => el("login").close();
el("login").onclose = () => el("credentials").reset();
el("credentials").onsubmit = async event => {
  event.preventDefault();
  const submit = event.submitter;
  submit.disabled = true;
  try {
    const keys = await Promise.all([issue("producer", "PRODUCER"), issue("recipient", "RECIPIENT")]);
    if (!el("login").open) return;
    const pref = await api("/v1/me/preferences", keys[1]);
    [producer, recipient] = keys;
    el("pref").checked = pref.emailEnabled;
    el("login").close();
    el("auth").textContent = "Disconnect";
    el("composer").disabled = el("refresh").disabled = el("pref").disabled = false;
    message();
    expiryTimer = setTimeout(() => { disconnect(); message("Session ended. Connect again."); }, 900000);
    live(++generation);
  } catch (e) { el("error").textContent = e.message; }
  finally { submit.disabled = false; }
};
el("refresh").onclick = () => inbox().catch(e => message(e.message));
el("pref").onchange = async () => {
  try {
    await api("/v1/me/preferences", recipient, "PUT", {emailEnabled: el("pref").checked});
  } catch (e) {
    el("pref").checked = !el("pref").checked;
    message(e.message);
  }
};

async function track(id) {
  try {
    const s = await api("/v1/events/" + id, producer);
    if (selected?.eventId !== id) return;
    for (const name of ["publication", "inbox", "email"]) badge(name, s[name]);
    const due = s.publication === "SCHEDULED" ? "Due " + new Date(s.deliverAt).toLocaleTimeString() + " · " : "";
    const detail = s.nextTryAt && s.email === "RETRY_WAIT" ? " · Retry at " + new Date(s.nextTryAt).toLocaleTimeString() : "";
    el("info").textContent = due + "Publish attempts " + s.publishAttempts + " · Email attempts " + s.attempts.length + detail;
    if (s.publication !== "PUBLISHED" || s.inbox !== "AVAILABLE" ||
        !["SMTP_ACCEPTED", "SKIPPED", "FAILED", "UNKNOWN"].includes(s.email)) {
      refreshTimer = setTimeout(() => track(id), 800);
    }
  } catch (e) { message(e.message); }
}

async function send(data) {
  const current = generation;
  el("composer").disabled = el("replay").disabled = true;
  try {
    await api("/v1/events", producer, "POST", data);
    if (current !== generation) return;
    clearTimeout(refreshTimer);
    selected = data;
    el("eventId").textContent = data.eventId;
    badge("saved", "ACCEPTED");
    message();
    await track(data.eventId);
  } catch (e) { message(e.message); }
  finally {
    el("composer").disabled = !producer;
    el("replay").disabled = !selected;
  }
}
el("send").onsubmit = event => {
  event.preventDefault();
  const data = {eventId: crypto.randomUUID(), type: el("type").value, recipientId: "user-42",
    taskId: el("task").value, taskTitle: el("title").value.trim(), occurredAt: new Date().toISOString()};
  if (+el("delay").value) data.deliverAt = new Date(Date.now() + 1000 * el("delay").value).toISOString();
  send(data);
};
el("replay").onclick = () => send(selected);
