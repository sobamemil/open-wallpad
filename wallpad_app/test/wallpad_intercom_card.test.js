"use strict";

const assert = require("assert");
const fs = require("fs");
const path = require("path");
const vm = require("vm");

const realSetTimeout = setTimeout;
const TEST_TIMEOUT_MS = 2000;
const cardPath = process.argv[2]
  ? path.resolve(process.argv[2])
  : path.resolve(__dirname, "../../.tmp_ha_staging/new/wallpad-intercom-card.js");

class FakeHTMLElement {
  constructor() {
    this.isConnected = true;
  }
}

const controls = {
  pendingGetUserMedia: null,
  gumCalls: 0,
};

const sandbox = {
  console,
  HTMLElement: FakeHTMLElement,
  customElements: { get: () => null, define: () => {} },
  document: { addEventListener() {}, removeEventListener() {} },
  navigator: { mediaDevices: {} },
  performance: { now: () => Date.now() },
  Blob: function () {},
  URL: { createObjectURL: () => "", revokeObjectURL: () => {} },
  Image: function () {},
  WebSocket: { OPEN: 1 },
  isSecureContext: true,
  setTimeout: (fn, ms) => setTimeout(fn, Math.min(ms || 0, 30)),
  clearTimeout: (id) => clearTimeout(id),
  setInterval: (fn, ms) => setInterval(fn, Math.min(ms || 0, 10)),
  clearInterval: (id) => clearInterval(id),
};
sandbox.window = sandbox;
sandbox.window.AudioContext = undefined;
sandbox.window.webkitAudioContext = undefined;
sandbox.navigator.mediaDevices.getUserMedia = () => {
  controls.gumCalls += 1;
  return new Promise((resolve) => {
    controls.pendingGetUserMedia = resolve;
  });
};

const ctx = vm.createContext(sandbox);
let source = fs.readFileSync(cardPath, "utf8");
source +=
  "\n;globalThis.__test = { classifyLobbyDoorSensorState, WallpadIntercomCard, LOBBY_DOOR_SENSOR_ENTITY };\n";
vm.runInContext(source, ctx, { filename: "wallpad-intercom-card.js" });

const {
  classifyLobbyDoorSensorState,
  WallpadIntercomCard,
  LOBBY_DOOR_SENSOR_ENTITY,
} = sandbox.__test;

function sleep(ms) {
  return new Promise((resolve) => realSetTimeout(resolve, ms));
}

async function waitFor(fn, timeoutMs = 1000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (fn()) return;
    await sleep(2);
  }
  throw new Error("timeout waiting for condition");
}

function makeCard() {
  const card = new WallpadIntercomCard();
  card._renderUi = () => {};
  return card;
}

function makeWs(sent) {
  return {
    readyState: 1,
    send(data) {
      sent.push(data);
    },
    close() {},
  };
}

function makeLobbyCard(lastChanged) {
  const card = makeCard();
  card._hass = {
    states: {
      [LOBBY_DOOR_SENSOR_ENTITY]: {
        state: "open",
        last_changed: lastChanged,
        last_updated: lastChanged,
      },
    },
    callService: async () => {},
  };
  return card;
}

const tests = [
  {
    name: "door state classification rejects failure wording before success keywords",
    fn: async () => {
      const cases = [
        ["열림 실패", "failure"],
        ["공동현관 열기 실패", "failure"],
        ["문 열림 쿨다운", "failure"],
        ["열기 스킵", "failure"],
        ["요청 거부", "failure"],
        ["timeout", "failure"],
        ["off", "failure"],
        ["closed", "failure"],
        ["닫힘", "failure"],
        ["on", "success"],
        ["open", "success"],
        ["opened", "success"],
        ["unlocked", "success"],
        ["열림", "success"],
        ["열렸음", "success"],
        ["성공", "success"],
        ["unknown", "unknown"],
        ["unavailable", "unknown"],
        ["", "unknown"],
      ];
      for (const [state, expected] of cases) {
        assert.strictEqual(
          classifyLobbyDoorSensorState(state),
          expected,
          `classify(${JSON.stringify(state)})`
        );
      }
    },
  },
  {
    name: "door state classification never treats opening or request wording as success",
    fn: async () => {
      for (const state of ["opening", "공동현관 열기 요청 중", "열기 진행중"]) {
        const result = classifyLobbyDoorSensorState(state);
        assert.notStrictEqual(result, "success", `must not be success: ${state}`);
        assert.strictEqual(result, "updated", `pending state must stay neutral: ${state}`);
      }
    },
  },
  {
    name: "lobby door ignores last_updated-only bump on stale open and times out",
    fn: async () => {
      const card = makeLobbyCard("2026-12-22T08:00:00+00:00");
      const p = card._unlockDoor("lobby");
      await waitFor(() => card._statusMsg === "공동현관 열기 요청 중...");
      card._hass.states[LOBBY_DOOR_SENSOR_ENTITY] = {
        state: "open",
        last_changed: "2026-12-22T08:00:00+00:00",
        last_updated: "2026-12-22T08:05:00+00:00",
      };
      await sleep(12);
      assert.strictEqual(card._unlockBusy, true, "must remain pending after attribute-only bump");
      await p;
      assert.ok(
        card._errorMsg.includes("확인하지 못했습니다"),
        "must time out without claiming success: " + card._errorMsg
      );
      assert.ok(!card._statusMsg.includes("열렸"), "must not claim door opened: " + card._statusMsg);
      assert.strictEqual(card._unlockBusy, false, "unlock busy cleared");
      clearTimeout(card._statusTimer);
    },
  },
  {
    name: "lobby door ignores invalid last_changed timestamp and times out",
    fn: async () => {
      const card = makeLobbyCard("2026-12-22T08:00:00+00:00");
      const p = card._unlockDoor("lobby");
      await waitFor(() => card._statusMsg === "공동현관 열기 요청 중...");
      card._hass.states[LOBBY_DOOR_SENSOR_ENTITY] = {
        state: "open",
        last_changed: "not-a-date",
        last_updated: "2026-12-22T08:05:00+00:00",
      };
      await sleep(12);
      assert.strictEqual(card._unlockBusy, true, "invalid last_changed must be ignored");
      await p;
      assert.ok(
        card._errorMsg.includes("확인하지 못했습니다"),
        "must time out without claiming success: " + card._errorMsg
      );
      assert.ok(!card._statusMsg.includes("열렸"), "must not claim door opened: " + card._statusMsg);
      clearTimeout(card._statusTimer);
    },
  },
  {
    name: "lobby door ignores past last_changed timestamp and times out",
    fn: async () => {
      const card = makeLobbyCard("2026-12-22T08:00:00+00:00");
      const p = card._unlockDoor("lobby");
      await waitFor(() => card._statusMsg === "공동현관 열기 요청 중...");
      card._hass.states[LOBBY_DOOR_SENSOR_ENTITY] = {
        state: "open",
        last_changed: "2026-12-22T07:59:00+00:00",
        last_updated: "2026-12-22T08:05:00+00:00",
      };
      await sleep(12);
      assert.strictEqual(card._unlockBusy, true, "past last_changed must be ignored");
      await p;
      assert.ok(
        card._errorMsg.includes("확인하지 못했습니다"),
        "must time out without claiming success: " + card._errorMsg
      );
      assert.ok(!card._statusMsg.includes("열렸"), "must not claim door opened: " + card._statusMsg);
      clearTimeout(card._statusTimer);
    },
  },
  {
    name: "lobby door accepts unchanged state only when last_changed advances",
    fn: async () => {
      const card = makeLobbyCard("2026-12-22T08:00:00+00:00");
      const p = card._unlockDoor("lobby");
      await waitFor(() => card._statusMsg === "공동현관 열기 요청 중...");
      card._hass.states[LOBBY_DOOR_SENSOR_ENTITY] = {
        state: "open",
        last_changed: "2026-12-22T08:06:00+00:00",
        last_updated: "2026-12-22T08:06:00+00:00",
      };
      await p;
      assert.strictEqual(card._statusMsg, "공동현관 문이 열렸습니다.");
      assert.strictEqual(card._errorMsg, "");
      clearTimeout(card._statusTimer);
    },
  },
  {
    name: "hangup during pending _unlockAudio never starts mic or sends frames",
    fn: async () => {
      const card = makeCard();
      const sent = [];
      card._callState = "ringing";
      card._ws = makeWs(sent);
      card._wsOpen = true;
      card._bridgeOnline = true;
      let resolveUnlock;
      card._unlockAudio = () =>
        new Promise((resolve) => {
          resolveUnlock = resolve;
        });
      controls.gumCalls = 0;
      const p = card._answerCall();
      assert.ok(resolveUnlock, "unlock audio pending");
      assert.ok(
        sent.some((raw) => JSON.parse(raw).cmd === "answer"),
        "answer sent"
      );
      card._sendCmd("hangup");
      resolveUnlock({ state: "running" });
      await p;
      assert.strictEqual(controls.gumCalls, 0, "getUserMedia must not be called after hangup");
      assert.strictEqual(card._micEnabled, false, "mic must stay off");
      const binaryFrames = sent.filter((raw) => {
        if (typeof raw === "string") return false;
        return raw.length > 0 && raw[0] === 0x03;
      });
      assert.strictEqual(binaryFrames.length, 0, "0 mic frames sent");
    },
  },
  {
    name: "hangup during pending getUserMedia stops tracks without mic TX",
    fn: async () => {
      const card = makeCard();
      const sent = [];
      card._callState = "active";
      card._ws = makeWs(sent);
      card._wsOpen = true;
      card._bridgeOnline = true;
      card._unlockAudio = async () => ({ state: "running", sampleRate: 48000, destination: {} });
      const track = {
        stopped: false,
        stop() {
          this.stopped = true;
        },
      };
      const stream = {
        getTracks() {
          return [track];
        },
      };
      controls.pendingGetUserMedia = null;
      controls.gumCalls = 0;
      const p = card._startMic();
      await waitFor(() => controls.pendingGetUserMedia !== null);
      card._syncRemoteState("idle", "lobby", "hangup");
      controls.pendingGetUserMedia(stream);
      await p;
      assert.strictEqual(track.stopped, true, "acquired stream tracks must be stopped");
      assert.strictEqual(card._micEnabled, false, "mic must stay off");
      assert.strictEqual(card._micStream, null, "stream must not be retained");
      const binaryFrames = sent.filter((raw) => {
        if (typeof raw === "string") return false;
        return raw.length > 0 && raw[0] === 0x03;
      });
      assert.strictEqual(binaryFrames.length, 0, "0 mic frames sent");
    },
  },
  {
    name: "ringing live video hides overlay immediately and preserves frame on answer",
    fn: async () => {
      const card = new WallpadIntercomCard();
      const overlayClasses = new Set();
      const hudClasses = new Set();
      const pillClasses = new Set();
      card._initialized = true;
      card._config = { mode: "lobby", title: "", autoStart: false };
      card._wsOpen = true;
      card._bridgeOnline = true;
      card._titleEl = { textContent: "" };
      card._pillEl = { className: "", classList: { add: (c) => pillClasses.add(c) } };
      card._statusText = { textContent: "" };
      card._overlay = {
        classList: {
          add: (c) => overlayClasses.add(c),
          remove: (c) => overlayClasses.delete(c),
        },
      };
      card._ovTitle = { textContent: "" };
      card._ovDesc = { textContent: "" };
      card._hudEl = {
        textContent: "",
        classList: {
          add: (c) => hudClasses.add(c),
          remove: (c) => hudClasses.delete(c),
          toggle: (c, f) => (f ? hudClasses.add(c) : hudClasses.delete(c)),
        },
      };
      card._bannerEl = { textContent: "", className: "" };
      card._actionsEl = { innerHTML: "", appendChild() {} };
      sandbox.document.createElement = () => ({
        textContent: "",
        className: "",
        disabled: false,
        addEventListener() {},
      });

      card._syncRemoteState("ringing", "lobby", "");
      assert.strictEqual(overlayClasses.has("hidden"), false, "overlay shown before first frame");
      card._markFrameRendered();
      assert.strictEqual(card._hasVideoFrame, true, "video frame marked rendered");
      assert.strictEqual(overlayClasses.has("hidden"), true, "overlay hidden immediately during ringing");
      assert.strictEqual(hudClasses.has("show"), true, "HUD shown during ringing video");
      assert.strictEqual(hudClasses.has("ring"), true, "HUD styled as ringing");
      assert.ok(card._hudEl.textContent.includes("호출 중 · LIVE"), "HUD shows ringing live text");

      card._syncRemoteState("active", "lobby", "");
      assert.strictEqual(card._hasVideoFrame, true, "ringing->active keeps video frame without flicker");
      assert.strictEqual(overlayClasses.has("hidden"), true, "overlay stays hidden on active");
      card._stopElapsedTimer();
    },
  },
  {
    name: "front card auto-starts live video on idle, skips when ringing, and does not loop after hangup",
    fn: async () => {
      const sent = [];
      const card = makeCard();
      card._config = { mode: "front", title: "", autoStart: true };
      card._ws = makeWs(sent);
      card._wsOpen = true;
      card._bridgeOnline = true;

      // Must NOT auto-start monitor_front when a call is already ringing
      card._syncRemoteState("ringing", "front", "");
      card._maybeAutoStartFront();
      assert.strictEqual(sent.length, 0, "must not send monitor_front while ringing");

      // Idle front card auto-starts once
      card._syncRemoteState("idle", "front", "");
      card._maybeAutoStartFront();
      assert.strictEqual(sent.length, 1, "auto-starts monitor_front on idle");
      assert.strictEqual(JSON.parse(sent[0]).cmd, "monitor_front");

      // Duplicate check does not re-send
      card._maybeAutoStartFront();
      assert.strictEqual(sent.length, 1, "does not double-send monitor_front");

      // Transition active -> idle (timeout/hangup) suppresses auto-restart loop
      card._syncRemoteState("active", "front", "");
      card._syncRemoteState("idle", "front", "timeout");
      card._maybeAutoStartFront();
      assert.strictEqual(sent.length, 1, "must not auto-restart after timeout");

      // Lobby mode never auto-starts monitor_front
      const lobbySent = [];
      const lobbyCard = makeCard();
      lobbyCard._config = { mode: "lobby", title: "", autoStart: false };
      lobbyCard._ws = makeWs(lobbySent);
      lobbyCard._wsOpen = true;
      lobbyCard._bridgeOnline = true;
      lobbyCard._syncRemoteState("idle", "lobby", "");
      lobbyCard._maybeAutoStartFront();
      assert.strictEqual(lobbySent.length, 0, "lobby card must never send monitor_front");
    },
  },
];

let completedCount = 0;

async function runTest(testCase, timeoutMs = TEST_TIMEOUT_MS) {
  let timeoutId = null;
  const timeoutPromise = new Promise((_, reject) => {
    timeoutId = realSetTimeout(() => {
      reject(new Error(`test timed out after ${timeoutMs}ms`));
    }, timeoutMs);
  });
  try {
    await Promise.race([Promise.resolve().then(() => testCase.fn()), timeoutPromise]);
    console.log("PASS: " + testCase.name);
  } catch (err) {
    console.error("FAIL: " + testCase.name + " -> " + (err && err.stack ? err.stack : err));
    process.exitCode = 1;
  } finally {
    clearTimeout(timeoutId);
    completedCount += 1;
  }
}

process.on("beforeExit", () => {
  if (completedCount !== tests.length) {
    console.error(
      `Card JS tests incomplete: completed ${completedCount}/${tests.length}`
    );
    process.exit(1);
  }
});

async function main() {
  for (const testCase of tests) {
    await runTest(testCase);
  }
}

main()
  .then(() => {
    assert.strictEqual(completedCount, tests.length);
    if (process.exitCode) {
      console.error(
        `Card JS regression tests FAILED (${completedCount}/${tests.length})`
      );
      process.exit(process.exitCode);
    }
    console.log(`Card JS regression tests OK (${completedCount}/${tests.length})`);
  })
  .catch((err) => {
    console.error(err);
    process.exit(1);
  });
