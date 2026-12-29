#!/usr/bin/env node
// A pretend VCRX TV, for trying the phone remote without one. It signs in as a
// TV, shows a pairing code, and "plays" what it is sent: a real playback
// session on the server and a clock instead of a picture. It follows
// docs/REMOTE-CONTROL.md, so it is also a small example of the TV's side.
//
//   node scripts/fake-tv.mjs [base-url] [name]     (default http://127.0.0.1:3751)
//
// It signs in as the dev server's admin; VCRX_TV_USER and VCRX_TV_PASSWORD
// name another account. scripts/web-smoke.mjs uses it too.

import { randomUUID } from "node:crypto";
import { pathToFileURL } from "node:url";

const CAPS = { containers: ["mp4", "mkv", "avi"],
  video_codecs: [{ codec: "h264" }, { codec: "hevc" }, { codec: "mpeg4" }], audio_codecs: [{ codec: "aac", max_channels: 8 }, { codec: "ac3", max_channels: 8 }, { codec: "mp3", max_channels: 2 }] };

export class FakeTV {
  constructor(base, name = "Fake TV", { user = "dev", password = "devpassword" } = {}) {
    Object.assign(this, { base, name, user, password, got: [], volume: { level: 40, muted: false }, playback: null, refuse: false, cannot: [], phones: [] });
  }

  async call(path, method = "GET", body) {
    const r = await fetch(this.base + "/api/v1" + path, { method, headers: { Authorization: `Bearer ${this.token}`, "Content-Type": "application/json" },
      body: body && JSON.stringify(body) });
    const data = r.status === 204 ? null : await r.json();
    if (!r.ok) throw Object.assign(new Error(`${method} ${path}: ${r.status} ${data.error}`), { code: data.error });
    return data;
  }

  async start() {
    const device = { id: `fake-${randomUUID()}`, name: this.name, platform: "android_tv", client: "Fake TV" };
    this.token = (await this.call("/auth/login", "POST", { username: this.user, password: this.password, device })).token;
    await this.connect();
    this.timer = setInterval(() => this.report().catch(() => {}), 10000);
  }

  // connect opens the event stream and reads it until it ends, then opens it
  // again, waiting longer each time.
  async connect(wait = 1000) {
    this.leaving = new AbortController();
    const r = await fetch(`${this.base}/api/v1/remote/tv/events`, { headers: { Authorization: `Bearer ${this.token}` }, signal: this.leaving.signal });
    if (!r.ok) throw new Error(`tv/events: ${r.status}`);
    let hello;
    const ready = new Promise((done) => { hello = done; });
    this.read(r.body, hello).catch(() => {}).then(async () => {
      while (!this.stopped && !this.off) {
        await new Promise((done) => setTimeout(done, wait));
        wait = Math.min(wait * 2, 30000);
        if (await this.connect(wait).then(() => true, () => false)) return;
      }
    });
    await ready;
    await this.report();
  }

  async read(body, hello) {
    let buf = "";
    const decode = new TextDecoder();
    for await (const chunk of body) {
      buf += decode.decode(chunk, { stream: true });
      for (let i; (i = buf.indexOf("\n\n")) >= 0; buf = buf.slice(i + 2)) {
        const [, event, data] = /^event: (\w+)\ndata: (.*)$/.exec(buf.slice(0, i)) || [];
        if (!event) continue;
        const v = JSON.parse(data);
        // By the server's clock, which within one stream only moves forward.
        if (v.now) this.offset = Math.max(event === "hello" ? -Infinity : this.offset, v.now - Date.now());
        if (event === "hello") {
          Object.assign(this, { connection: v.connection, seq: 0, phones: v.phones });
          hello();
        } else if (event === "phones") this.phones = v.phones;
        else if (event === "command") await this.obey(v).catch((e) => console.error(`${this.name}: ${e.message}`));
      }
    }
  }

  position() {
    const p = this.playback;
    return Math.min(p.at + (p.state === "playing" ? Date.now() - p.since : 0), p.duration);
  }

  seek(ms) {
    Object.assign(this.playback, { at: Math.max(0, Math.min(ms, this.playback.duration)), since: Date.now() });
  }

  now() { return Date.now() + this.offset; }

  // play gives up when it has not started at until: nobody waits for it then.
  async play(itemId, at, until = Infinity, justThis = false) {
    const s = await this.call("/playback/sessions", "POST", { item_id: itemId, capabilities: CAPS });
    const item = await this.call(`/items/${itemId}`);
    if (this.now() >= until) throw new Error("too late to start");
    this.playback = { id: randomUUID(), session: s.session_id, state: "playing", at: at ?? s.resume_position_ms ?? 0, since: Date.now(),
      duration: s.version.duration_ms, next: justThis ? null : item.next_episode, justThis, audio: 0, subtitle: "" };
    await this.event("start");
  }

  event(type) {
    return this.call(`/playback/sessions/${this.playback.session}/events`, "POST", { type, position_ms: Math.round(this.position()), duration_ms: this.playback.duration });
  }

  async stop() {
    if (!this.playback) return;
    await this.event("stop");
    this.playback = null;
  }

  async obey(c) {
    if (this.now() >= c.expires_at) return; // it waited too long behind another
    this.got.push(c);
    const p = this.playback;
    if (c.playback_id && (!p || p.id !== c.playback_id)) return;
    switch (c.type) {
      case "open": {
        let ok = !this.refuse;
        if (ok) {
          await this.stop();
          ok = await this.play(c.item_id, c.position_ms, c.expires_at, c.just_this).then(() => true, () => false);
        }
        await this.report();
        await this.call("/remote/tv/results", "POST", { id: c.id, ok });
        return;
      }
      case "play": this.seek(this.position()); p.state = "playing"; break;
      case "pause": this.seek(this.position()); p.state = "paused"; break;
      case "stop": await this.stop(); break;
      case "seek": this.seek(c.position_ms); break;
      case "seek_by": this.seek(this.position() + c.offset_ms); break;
      case "next": { const n = p.next; await this.stop(); await this.play(n.id, 0); break; }
      case "audio": p.audio = Number(c.track_id); break;
      case "subtitle": p.subtitle = c.track_id; break;
      case "volume": Object.assign(this.volume, c.level === undefined ? {} : { level: c.level }, c.muted === undefined ? {} : { muted: c.muted }); break;
    }
    await this.report();
  }

  report() {
    const p = this.playback;
    const can = ["open", "key", "text", "volume", ...(p ? ["play", "pause", "stop", "seek", "seek_by", "audio", "subtitle", ...(p.next ? ["next"] : [])] : [])].filter((c) => !this.cannot.includes(c));
    return this.call("/remote/tv/state", "PUT", { connection: this.connection, seq: ++this.seq, can, volume: this.volume,
      playback: p && { id: p.id, session_id: p.session, state: p.state, position_ms: Math.round(this.position()), duration_ms: p.duration,
        audio: ["English 5.1", "Commentary"].map((label, i) => ({ id: String(i), label, selected: i === p.audio })),
        subtitles: [{ id: "en", label: "English", selected: p.subtitle === "en" }], skip: "", just_this: p.justThis } });
  }

  code() { return this.call("/remote/tv/code", "POST"); }

  // close leaves as a TV that lost its network does; the pairing stays.
  close() {
    this.stopped = true;
    clearInterval(this.timer);
    if (this.leaving) this.leaving.abort();
  }
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  const tv = new FakeTV((process.argv[2] || "http://127.0.0.1:3751").replace(/\/$/, ""), process.argv[3],
    { user: process.env.VCRX_TV_USER, password: process.env.VCRX_TV_PASSWORD });
  await tv.start();
  const { code, url } = await tv.code();
  console.log(`${tv.name} is on. Pair with ${code}, or open ${url}`);
  const obey = tv.obey.bind(tv);
  tv.obey = (c) => { console.log(JSON.stringify(c)); return obey(c); };
  process.on("SIGINT", () => { tv.close(); process.exit(0); });
}
