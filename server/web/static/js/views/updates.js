import { api } from "../api.js";
import { h, size, when, toast, errorBox } from "../dom.js";

// Updates: a new server version, and the versions this server offers the TV
// and phone apps. Admin only; the server enforces it. It only tells: the web
// app cannot update the server or touch the computer it runs on.

const docs = "https://github.com/vcrx-media/vcrx-media-server/blob/main/docs/";
const link = (href, text) => h("a", { href, target: "_blank", rel: "noreferrer" }, text);

// How to update to the finished release r, by how the server was installed.
// either: the steps are two ways, not one after the other.
const installs = {
  docker: { name: "Docker Compose", guide: "INSTALL.md", steps: () => [
    ["If the image line in your compose file names a version, change it to the new one."],
    ["In the folder that holds the compose file, run:", "docker compose pull && docker compose up -d"]] },
  clone: { name: "A clone with deploy.sh", guide: "INSTALL.md", either: "Use the one for how this server runs now. The other one changes that, and going back may need a backup of the database.", steps: (r) => [
    ["It runs a released image (deploy/.env has a VCRX_IMAGE line). In the clone, run this to get the new release's image:", `deploy/deploy.sh --release v${r.version}`],
    ["It is built from source (no VCRX_IMAGE line). In the clone, run this to build the newest code, which can be newer than this release:", "deploy/deploy.sh"]] },
  synology: { name: "Synology", guide: "SYNOLOGY.md#update", steps: (r) => [
    ["In Container Manager, stop the vcrx project."],
    ["In File Station, copy docker/vcrx/config somewhere safe."],
    [`Under YAML Configuration, change the version on the image line to ${r.version}, save, and build.`]] },
  linux: { name: "Linux download", guide: "INSTALL-LINUX.md#update", steps: () => [
    ["Download the new version and SHA256SUMS.txt from the release page, then check and unpack it as the guide shows."],
    ["In the unpacked folder, run:", "sudo ./install.sh"]] },
  homebrew: { name: "Homebrew on a Mac", guide: "INSTALL-MAC.md#update", steps: () => [
    ["In Terminal, run:", "brew update\nbrew upgrade vcrx-media/vcrx/vcrx\nbrew services restart vcrx-media/vcrx/vcrx"]] },
};

const intervals = [[24, "every day"], [72, "every 3 days"], [168, "every week"], [720, "every 30 days"]];
const apps = [["tv", "TV app"], ["phone", "Phone app"]];

export async function updatesTab(body) {
  let st, timer, gone = false;
  try {
    st = await api("/admin/updates");
  } catch (e) {
    body.replaceChildren(errorBox("Could not load the update settings", e.message));
    return null;
  }
  // Which steps are shown; what the server's packaging says, until picked.
  let install = st.install;

  // While a check runs, ask how it went until it ends or the page is left.
  // Only the status is drawn again, so nothing being typed, opened or picked
  // elsewhere on the page is lost.
  const follow = () => {
    clearTimeout(timer);
    if (!st.checking || gone || writing) return;
    timer = setTimeout(async () => {
      const asked = writes;
      let got = st;
      try {
        got = await api("/admin/updates");
      } catch {
        // The next try may work; what is shown stays.
      }
      // A change made since then is newer than this answer, and draws its own.
      if (gone || asked !== writes) return;
      st = got;
      drawState();
    }, 1000);
  };

  // Changes go one at a time, so the last answer is the last change. Nothing is
  // asked while one is out: the answer could be from before it. Whoever writes
  // draws the state afterwards, which follows the check again.
  let writes = 0, writing = 0, line = Promise.resolve();
  const write = (path, opts) => {
    clearTimeout(timer);
    writes++;
    writing++;
    const done = line.then(() => api(path, opts)).then((got) => { st = got; }).finally(() => { writing--; });
    line = done.catch(() => {});
    return done;
  };

  // One button for as long as the page is open: a new one would lose the focus,
  // and so would a disabled one, so it only says that a check is running.
  const check = h("button", { class: "btn updates-check", type: "button" });
  check.addEventListener("click", async () => {
    if (st.checking || writing) return;
    try {
      await write("/admin/updates/check", { method: "POST" });
    } catch (e) {
      toast(e.message);
    }
    drawState();
  });
  const drawCheck = () => {
    check.disabled = !st.enabled;
    check.setAttribute("aria-disabled", String(!st.enabled || st.checking));
    const text = st.checking ? "Checking" : "Check now";
    if (check.textContent !== text) check.textContent = text;
  };

  // What the server can be updated to; if there is only a test release, that.
  const news = () => st.update || (st.server === "available" ? st.latest : null);

  const errorBoxes = h("div", {}), statusBox = h("div", {}), updateBox = h("div", {}), problemsBox = h("div", {});
  // Draws box again only when what it is about has changed.
  const drawn = new Map();
  const redraw = (box, about, draw) => {
    const key = JSON.stringify(about);
    if (drawn.get(box) !== key) box.replaceChildren(...(about ? [draw()] : []));
    drawn.set(box, key);
  };
  const drawState = () => {
    redraw(errorBoxes, st.error || null, () =>
      h("p", { class: "notice updates-error", role: "alert" }, "The last check did not finish. ", st.error));
    redraw(statusBox, [st.enabled, st.latest, st.server, st.installed, st.last_checked, st.apps, st.apps_pending], status);
    drawCheck();
    redraw(updateBox, news(), serverUpdate);
    redraw(problemsBox, st.problems.length ? st.problems : null, () =>
      h("ul", { class: "notice updates-problems", role: "alert" }, st.problems.map((p) => h("li", {}, p))));
    follow();
  };

  const status = () => {
    const newest = !st.enabled ? "Not checked: checks are off"
      : !st.latest ? (st.last_checked ? "No release found" : "Not checked yet")
        : [link(st.latest.url, st.latest.version), st.latest.prerelease ? " (test release)" : "",
          st.server === "current" ? ", and this server is up to date" : "",
          st.server === "unknown" ? ". This server runs a build of its own, so the two cannot be compared" : ""];
    return h("div", {},
      h("dl", {},
        h("dt", {}, "This server"), h("dd", {}, st.installed),
        h("dt", {}, "Newest release"), h("dd", { class: "updates-latest" }, newest),
        h("dt", {}, "Last checked"), h("dd", {}, st.last_checked ? when(st.last_checked) : "Never"),
        apps.map(([platform, name]) => {
          const a = st.apps.find((x) => x.platform === platform);
          return [h("dt", {}, name), h("dd", { class: `updates-app-${platform}` }, a
            ? `${a.version} ready for the app (${size(a.size)}, ${a.source === "folder" ? "from the folder below" : "downloaded"})`
            : "None on this server")];
        })),
      st.apps_pending ? h("p", { class: "muted" }, `The apps for ${st.latest.version} are not on its release page yet. They are often added a little later.`) : null);
  };

  const serverUpdate = () => {
    const r = news();
    const steps = h("div", {});
    const pick = h("select", { name: "install", "aria-label": "How this server was installed" },
      h("option", { value: "" }, "Choose"),
      Object.entries(installs).map(([k, v]) => h("option", { value: k, selected: k === install }, v.name)));
    const drawSteps = () => {
      const how = installs[install];
      steps.replaceChildren(how
        ? h("div", {},
          how.either ? h("p", {}, how.either) : null,
          h(how.either ? "ul" : "ol", { class: "updates-steps" }, how.steps(r).map(([text, command]) => h("li", {}, text, command ? h("pre", {}, command) : null))),
          h("p", { class: "muted" }, "Anything playing stops while the server restarts. It copies its database before it changes the format. ",
            link(docs + how.guide, "The whole guide"), "."))
        : h("p", { class: "muted" }, "Choose how you installed VCRX to see the steps."));
    };
    pick.addEventListener("change", () => { install = pick.value; drawSteps(); });
    drawSteps();
    return h("section", { class: "section updates-available" },
      h("h2", {}, `VCRX ${r.version} is out`),
      h("p", { class: "muted" }, "Released ", when(r.published_at), ". ", link(r.url, "Release page"), "."),
      // The notes are someone's text from the internet: shown as it is, never as markup.
      r.notes ? h("details", { class: "updates-notes", open: !!updateBox.querySelector(".updates-notes")?.open }, h("summary", {}, "What is new"), h("pre", {}, r.notes)) : null,
      h("h3", {}, "Update this server"),
      // Only finished releases have an image, a download or a formula.
      r.prerelease ? h("p", { class: "updates-wait" }, "This is a test release, for the apps only. There is no server version of it to install: wait for the finished release.")
        : [h("label", { class: "updates-how" }, "Installed with ", pick), steps]);
  };

  const enabled = h("input", { type: "checkbox", name: "enabled", checked: st.enabled });
  const prerelease = h("input", { type: "checkbox", name: "prerelease", checked: st.prerelease });
  // An interval from vcrx.yaml that is not in the list stays a choice.
  const choices = intervals.some(([n]) => n === st.interval_hours) ? intervals : [[st.interval_hours, `every ${st.interval_hours} hours`], ...intervals];
  const interval = h("select", { name: "interval" }, choices.map(([n, label]) => h("option", { value: n, selected: n === st.interval_hours }, label)));
  const form = h("form", { class: "updates-form" },
    h("label", { class: "check" }, enabled, "Look for new versions on GitHub"),
    h("label", {}, "Look ", interval),
    h("label", { class: "check" }, prerelease, "Include test releases, which may not work well"),
    h("div", {}, h("button", { class: "btn btn-primary", type: "submit" }, "Save")));
  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    try {
      await write("/admin/updates", { method: "PUT",
        body: { enabled: enabled.checked, prerelease: prerelease.checked, interval_hours: Number(interval.value) } });
      toast(st.enabled ? "Update checks on" : "Update checks off");
    } catch (err) {
      toast(err.message);
    }
    drawState();
  });

  drawState();
  body.replaceChildren(h("div", { class: "updates" },
    h("section", { class: "section" },
      h("h2", {}, "Updates"),
      h("p", { class: "notice" }, "Off, this server never looks for updates. On, it reads the VCRX release page on GitHub and downloads the newest TV and phone apps, ",
        "so your apps can get them from this server. GitHub sees this server's internet address and that it runs VCRX, and nothing about your library or who uses it."),
      form, h("div", { class: "updates-status" }, errorBoxes, statusBox, h("div", {}, check)), updateBox),
    h("section", { class: "section updates-folder" },
      h("h2", {}, "Without the internet"),
      h("p", { class: "muted" }, "Put the app files from a release page and its SHA256SUMS.txt in this folder on the server. They are offered to your apps with checks on or off."),
      h("p", {}, h("code", {}, st.folder)),
      problemsBox)));
  return () => { gone = true; clearTimeout(timer); };
}
