(() => {
  const session = {
    code: null,
    token: null,
    playerId: null,
    isHost: false,
    state: null,
    ws: null,
    selection: [],
    selectedCards: new Set(),
    // RGD: defaults to Blitz; resets to Blitz at the start of each of your turns.
    attackDiceMode: "blitz",
    attackDiceTurnPlayer: null,
    pendingAttack: null,
  };

  const els = {
    lobbyView: document.getElementById("lobby-view"),
    playView: document.getElementById("play-view"),
    createForm: document.getElementById("create-form"),
    joinForm: document.getElementById("join-form"),
    waiting: document.getElementById("waiting"),
    lobbyError: document.getElementById("lobby-error"),
    playerList: document.getElementById("player-list"),
    roomCode: document.getElementById("room-code"),
    startBtn: document.getElementById("start-btn"),
    stagePill: document.getElementById("stage-pill"),
    turnHint: document.getElementById("turn-hint"),
    turnControls: document.getElementById("turn-controls"),
    playersCard: document.getElementById("players-card"),
    youLabel: document.getElementById("you-label"),
    toast: document.getElementById("toast"),
    winOverlay: document.getElementById("win-overlay"),
    winText: document.getElementById("win-text"),
  };

  const map = new RiskMapView(document.getElementById("map-canvas"), onCountrySelect);

  function showToast(msg) {
    els.toast.textContent = msg;
    els.toast.classList.add("show");
    clearTimeout(showToast._t);
    showToast._t = setTimeout(() => els.toast.classList.remove("show"), 2600);
  }

  async function api(path, body) {
    const res = await fetch(path, {
      method: body ? "POST" : "GET",
      headers: body ? { "Content-Type": "application/json" } : undefined,
      body: body ? JSON.stringify(body) : undefined,
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.detail || "Request failed");
    return data;
  }

  function connectWs() {
    if (session.ws) session.ws.close();
    const proto = location.protocol === "https:" ? "wss" : "ws";
    const ws = new WebSocket(
      `${proto}://${location.host}/ws/${session.code}?token=${encodeURIComponent(session.token)}`
    );
    session.ws = ws;
    ws.onmessage = async (ev) => {
      const msg = JSON.parse(ev.data);
      if (msg.type === "lobby" || msg.type === "started" || msg.type === "state" || msg.type === "snapshot") {
        if (msg.lobby) renderLobby(msg.lobby);
        if (msg.type === "started" || msg.type === "state" || (msg.type === "snapshot" && msg.started)) {
          await refreshState();
        }
        if (msg.type === "snapshot" && msg.state) {
          applyState(msg.state);
        }
      }
    };
  }

  async function refreshState() {
    const data = await api(`/api/rooms/${session.code}?token=${encodeURIComponent(session.token)}`);
    if (data.lobby) renderLobby(data.lobby);
    if (data.started && data.state) {
      session.playerId = data.player_id;
      enterPlay();
      applyState(data.state);
    }
  }

  function renderLobby(lobby) {
    els.waiting.classList.remove("hidden");
    els.roomCode.textContent = lobby.code;
    document.getElementById("lobby-rule").textContent =
      lobby.blitz_rule === "balanced" ? "Balanced Blitz" : "True Random Blitz";
    els.playerList.innerHTML = "";
    for (const p of lobby.players) {
      const chip = document.createElement("div");
      chip.className = `chip${p.connected ? "" : " offline"}`;
      chip.innerHTML = `<span class="dot"></span>${escapeHtml(p.name)}`;
      els.playerList.appendChild(chip);
    }
    els.startBtn.classList.toggle("hidden", !session.isHost || lobby.started);
    const bot = document.getElementById("spectra");
    const available = session.isHost && !lobby.started && lobby.players.length < lobby.max_players;
    document.getElementById("bot-option").classList.toggle("hidden", !available);
    if (!available) bot.checked = false;
    bot.onchange = () => { els.startBtn.disabled = lobby.players.length < 2 && !bot.checked; };
    bot.onchange();
  }

  function ensureAttackDicePreference(state) {
    // Official RGD behavior: preference defaults back to Blitz after each turn.
    if (session.attackDiceTurnPlayer !== state.current_player) {
      session.attackDiceTurnPlayer = state.current_player;
      session.attackDiceMode = "blitz";
    }
  }

  function enterPlay() {
    els.lobbyView.classList.add("hidden");
    els.playView.classList.remove("hidden");
    map.resize();
  }

  function applyState(state) {
    session.state = state;
    ensureAttackDicePreference(state);
    map.syncState(state);
    const me = (state.players || []).find((p) => p.id === session.playerId);
    els.youLabel.textContent = me ? `Playing as ${me.name}` : "";
    els.stagePill.textContent = prettyStage(state.turn_stage);
    renderPlayers(state);
    renderTurn(state);
    if (state.winner != null) {
      const winner = state.players.find((p) => p.id === state.winner);
      els.winText.textContent = winner
        ? `${winner.name} has conquered the world.`
        : "A player has conquered the world.";
      els.winOverlay.classList.remove("hidden");
    }
  }

  function renderPlayers(state) {
    els.playersCard.innerHTML = "";
    for (const p of state.players) {
      const row = document.createElement("div");
      row.className = "player-row";
      const current = p.id === state.current_player ? " • turn" : "";
      row.innerHTML = `<span><span class="swatch" style="background:${p.color}"></span>${escapeHtml(p.name)}${current}</span><span>${p.occupied_countries.length} / ${p.troop_total}</span>`;
      els.playersCard.appendChild(row);
    }
  }

  function prettyStage(stage) {
    return String(stage || "")
      .replace("STAGE_", "")
      .replaceAll("_", " ");
  }

  function isMyTurn(state) {
    return state.current_player === session.playerId;
  }

  function renderTurn(state) {
    const mine = isMyTurn(state);
    const controls = els.turnControls;
    controls.innerHTML = "";

    if (!mine) {
      session.selection = [];
      session.pendingAttack = null;
      map.setSelected([]);
      const current = state.players.find((p) => p.id === state.current_player);
      els.turnHint.textContent = `Waiting for ${current?.name || "another player"}…`;
      return;
    }

    if (state.pre_game_play) {
      session.pendingAttack = null;
      els.turnHint.textContent = state.all_countries_claimed
        ? `Reinforce — ${meArmies(state)} armies left. Click your territories.`
        : `Claim a territory — ${meArmies(state)} armies left.`;
      return;
    }

    if (state.attack_capture_needed) {
      session.pendingAttack = null;
      session.selection = [];
      els.turnHint.textContent = `Move armies into the captured territory (min ${state.attack_capture_min_armies_to_move_in}).`;
      const max =
        (state.map.countries[String(state.attack_capture_origin)]?.troops || 1) - 1;
      const min = state.attack_capture_min_armies_to_move_in || 1;
      controls.appendChild(numberSelect("capture-armies", min, max, Math.max(min, Math.min(max, min))));
      controls.appendChild(button("Move armies", async () => {
        const armies = Number(document.getElementById("capture-armies").value);
        await sendAction({ action: "attack_capture", armies });
      }));
      return;
    }

    switch (state.turn_stage) {
      case "STAGE_TRADING":
        session.pendingAttack = null;
        session.selection = [];
        els.turnHint.textContent = "Trade cards or skip.";
        renderCardPicker(state, controls);
        controls.appendChild(button("Trade selected", async () => {
          const ids = [...session.selectedCards];
          if (ids.length !== 3) return showToast("Select exactly 3 cards");
          await sendAction({ action: "trade", card_ids: ids });
        }));
        controls.appendChild(button("Skip trade", () => sendAction({ action: "trade", card_ids: null }), true));
        break;
      case "STAGE_DEPLOYING":
        session.pendingAttack = null;
        session.selection = [];
        els.turnHint.textContent = `Deploy ${meArmies(state)} armies. Click owned territories to add them, then confirm.`;
        if (!session.deployPlan) session.deployPlan = {};
        controls.appendChild(button("Confirm deploy", async () => {
          const placements = session.deployPlan || {};
          if (!Object.keys(placements).length) return showToast("Select territories first");
          await sendAction({ action: "deploy", placements });
        }));
        break;
      case "STAGE_BATTLES":
        if (session.pendingAttack) {
          els.turnHint.textContent =
            "Choose Blitz or Manual for this attack, then roll. You can switch modes between rolls.";
          controls.appendChild(buildAttackConfirm(state, session.pendingAttack));
        } else {
          els.turnHint.textContent =
            "Attack: select your territory, then an adjacent enemy. Dice mode is chosen per attack (defaults to Blitz).";
        }
        controls.appendChild(button("End attacks", () => sendAction({ action: "end_attacks" }), true));
        if (state.last_battle) {
          controls.appendChild(buildBattleBanner(state.last_battle));
        }
        break;
      case "STAGE_FORTIFY":
        els.turnHint.textContent = "Fortify: select origin, then adjacent owned destination — or skip.";
        controls.appendChild(button("Skip fortify", () => sendAction({ action: "fortify" }), true));
        break;
      default:
        els.turnHint.textContent = prettyStage(state.turn_stage);
    }
  }

  function renderCardPicker(state, controls) {
    const me = state.players.find((p) => p.id === session.playerId);
    const wrap = document.createElement("div");
    wrap.className = "card-list";
    session.selectedCards = new Set();
    for (const card of me?.cards || []) {
      const chip = document.createElement("button");
      chip.type = "button";
      chip.className = "card-chip";
      chip.textContent = `${card.type} #${card.id}`;
      chip.onclick = () => {
        if (session.selectedCards.has(card.id)) session.selectedCards.delete(card.id);
        else if (session.selectedCards.size < 3) session.selectedCards.add(card.id);
        chip.classList.toggle("selected", session.selectedCards.has(card.id));
      };
      wrap.appendChild(chip);
    }
    if (!(me?.cards || []).length) {
      wrap.textContent = "No cards yet.";
    }
    controls.appendChild(wrap);
  }

  function meArmies(state) {
    return state.players.find((p) => p.id === session.playerId)?.unassigned_armies || 0;
  }

  async function onCountrySelect(country) {
    const state = session.state;
    if (!state || !isMyTurn(state)) return;

    if (state.pre_game_play) {
      await sendAction({ action: "setup", country_id: country.id });
      return;
    }

    if (state.turn_stage === "STAGE_DEPLOYING") {
      session.deployPlan = session.deployPlan || {};
      const remaining = meArmies(state) - Object.values(session.deployPlan).reduce((a, b) => a + b, 0);
      if (remaining <= 0) return showToast("All armies assigned — confirm deploy");
      if (country.owner !== session.playerId) return showToast("Deploy to your territories");
      session.deployPlan[country.id] = (session.deployPlan[country.id] || 0) + 1;
      map.setSelected(Object.keys(session.deployPlan).map(Number));
      els.turnHint.textContent = `Deploy plan: ${JSON.stringify(session.deployPlan)} (${remaining - 1} left)`;
      return;
    }

    if (state.turn_stage === "STAGE_BATTLES") {
      if (!session.selection.length) {
        if (country.owner !== session.playerId || country.troops < 2) {
          return showToast("Pick one of your territories with 2+ armies");
        }
        session.selection = [country.id];
        session.pendingAttack = null;
        map.setSelected(session.selection);
        els.turnHint.textContent = "Now choose an adjacent enemy territory.";
        renderTurn(state);
        return;
      }
      const attackerId = session.selection[0];
      const attacker = state.map.countries[String(attackerId)];
      if (country.owner === session.playerId) {
        session.selection = [country.id];
        session.pendingAttack = null;
        map.setSelected(session.selection);
        renderTurn(state);
        return;
      }
      if (!attacker.neighbours.includes(country.id)) {
        return showToast("Not adjacent");
      }
      session.pendingAttack = {
        attacker_id: attackerId,
        defender_id: country.id,
      };
      map.setSelected([attackerId, country.id]);
      renderTurn(state);
      return;
    }

    if (state.turn_stage === "STAGE_FORTIFY") {
      if (!session.selection.length) {
        if (country.owner !== session.playerId || country.troops < 2) {
          return showToast("Pick a territory with 2+ armies");
        }
        session.selection = [country.id];
        map.setSelected(session.selection);
        els.turnHint.textContent = "Choose an adjacent owned destination.";
        return;
      }
      const fromId = session.selection[0];
      const from = state.map.countries[String(fromId)];
      if (country.owner !== session.playerId || !from.neighbours.includes(country.id)) {
        return showToast("Must fortify to an adjacent owned territory");
      }
      const max = from.troops - 1;
      const armies = Number(prompt(`Armies to move (1-${max})`, String(max)));
      if (!armies || armies < 1 || armies > max) return;
      session.selection = [];
      map.setSelected([]);
      await sendAction({ action: "fortify", from_id: fromId, to_id: country.id, armies });
    }
  }

  function buildDiceModeToggle() {
    const wrap = document.createElement("div");
    wrap.className = "mode-toggle";
    const modes = [
      { id: "blitz", label: "Blitz" },
      { id: "classic", label: "Manual" },
    ];
    for (const mode of modes) {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = mode.label;
      if (session.attackDiceMode === mode.id) btn.classList.add("active");
      btn.onclick = () => {
        session.attackDiceMode = mode.id;
        if (session.state) renderTurn(session.state);
      };
      wrap.appendChild(btn);
    }
    return wrap;
  }

  function buildAttackConfirm(state, pending) {
    const attacker = state.map.countries[String(pending.attacker_id)];
    const defender = state.map.countries[String(pending.defender_id)];
    if (!attacker || !defender || attacker.troops < 2 || defender.owner === session.playerId) {
      session.pendingAttack = null;
      session.selection = [];
      map.setSelected([]);
      const note = document.createElement("div");
      note.className = "hint";
      note.textContent = "That attack is no longer valid — pick a new border.";
      return note;
    }

    const panel = document.createElement("div");
    panel.className = "attack-panel";

    const summary = document.createElement("div");
    summary.className = "hint";
    summary.textContent = `${attacker.name} (${attacker.troops}) → ${defender.name} (${defender.troops})`;
    panel.appendChild(summary);
    panel.appendChild(buildDiceModeToggle());

    const balanced = state.blitz_rule === "balanced";
    const modeHint = document.createElement("div");
    modeHint.className = "hint";
    modeHint.textContent =
      session.attackDiceMode === "blitz"
        ? (balanced ? "Balanced Blitz resolves the whole battle with fewer extreme outcomes."
                    : "True Random Blitz rolls until conquest or committed troops are gone.")
        : "Manual: one dice round (max 2 troops lost). Roll again or switch to Blitz.";
    panel.appendChild(modeHint);

    if (session.attackDiceMode === "classic") {
      const maxDice = Math.min(3, attacker.troops - 1);
      const field = document.createElement("div");
      field.className = "field";
      field.innerHTML = `<label for="attack-dice">Attack dice</label>`;
      field.appendChild(numberSelect("attack-dice", 1, maxDice, maxDice));
      panel.appendChild(field);
    } else {
      const maxCommit = attacker.troops - 1;
      const field = document.createElement("div");
      field.className = "field";
      field.innerHTML = `<label for="attack-commit">Troops to commit</label>`;
      field.appendChild(numberSelect("attack-commit", 1, maxCommit, maxCommit));
      panel.appendChild(field);
    }

    const odds = document.createElement("div");
    odds.className = "hint";
    panel.appendChild(odds);
    const commitment = panel.querySelector("#attack-commit");
    let revision = 0;
    async function updateOdds() {
      const current = ++revision;
      const troops = commitment ? Number(commitment.value) : attacker.troops - 1;
      odds.textContent = "";
      try {
        const result = await api(`/api/blitz-odds?commit=${troops}&defenders=${defender.troops}&rule=${state.blitz_rule}`);
        if (current !== revision || result.chance === null) return;
        const percent = result.chance * 100;
        const label = percent === 100 || percent === 0 ? String(percent) : percent > 99.9 ? ">99.9" : percent < 0.1 ? "<0.1" : percent.toFixed(1);
        const advice = result.mode === "blitz" ? "Blitz favored" : "Manual lets you reassess";
        const rule = balanced ? "Balanced" : "True Random";
        odds.textContent = `${rule} Blitz with ${troops} committed | ${label}% to conquer | ${advice}`;
      } catch {
        // Odds are optional. Keep the attack controls available.
      }
    }
    if (commitment) commitment.addEventListener("change", updateOdds);
    updateOdds();

    const row = document.createElement("div");
    row.className = "actions";
    row.appendChild(
      button(session.attackDiceMode === "blitz" ? "Blitz" : "Roll", async () => {
        const payload = {
          action: "attack",
          attacker_id: pending.attacker_id,
          defender_id: pending.defender_id,
          mode: session.attackDiceMode === "blitz" ? "blitz" : "manual",
        };
        if (session.attackDiceMode === "classic") {
          payload.dice = Number(document.getElementById("attack-dice").value);
        } else {
          payload.commit = Number(document.getElementById("attack-commit").value);
        }
        await sendAttack(payload, pending);
      })
    );
    row.appendChild(
      button(
        "Cancel",
        () => {
          session.pendingAttack = null;
          session.selection = [];
          map.setSelected([]);
          renderTurn(state);
        },
        true
      )
    );
    panel.appendChild(row);
    return panel;
  }

  function buildBattleBanner(b) {
    const banner = document.createElement("div");
    banner.className = "battle-banner";
    if (b.blitz_rule === "balanced") {
      banner.textContent = `Balanced Blitz | Lost ${b.attacker_lost}/${b.defender_lost}` +
        (b.conquered ? " | Conquered!" : "");
      return banner;
    }
    const mode = b.mode === "blitz" ? "Blitz" : "Manual";
    const rounds = b.rounds_fought || b.rounds?.length || 1;
    banner.textContent = `${mode}: ${b.attacker_dice?.join(",") || "-"} vs ${
      b.defender_dice?.join(",") || "-"
    } — lost ${b.attacker_lost}/${b.defender_lost}${
      b.mode === "blitz" ? ` over ${rounds} round${rounds === 1 ? "" : "s"}` : ""
    }${b.conquered ? " — conquered!" : ""}`;
    return banner;
  }

  async function sendAttack(payload, pending) {
    try {
      const data = await api("/api/action", {
        code: session.code,
        token: session.token,
        action: payload,
      });
      const result = data.result;
      if (result?.type === "attack" && !result.conquered && !data.state?.attack_capture_needed) {
        // Keep the same border selected so you can Manual-roll again or switch to Blitz.
        const attacker = data.state?.map?.countries?.[String(pending.attacker_id)];
        if (attacker && attacker.troops >= 2 && attacker.owner === session.playerId) {
          session.pendingAttack = { ...pending };
          session.selection = [pending.attacker_id];
          map.setSelected([pending.attacker_id, pending.defender_id]);
        } else {
          session.pendingAttack = null;
          session.selection = [];
          map.setSelected([]);
        }
      } else {
        session.pendingAttack = null;
        session.selection = [];
        map.setSelected([]);
      }
      if (data.state) applyState(data.state);
      if (result?.type === "attack") {
        showToast(
          result.conquered
            ? `${result.mode === "blitz" ? "Blitz" : "Manual"} — territory conquered!`
            : `${result.mode === "blitz" ? "Blitz" : "Manual"} — lost ${result.attacker_lost}/${result.defender_lost}`
        );
      }
    } catch (err) {
      showToast(err.message);
    }
  }

  async function sendAction(action) {
    try {
      const data = await api("/api/action", {
        code: session.code,
        token: session.token,
        action,
      });
      if (data.state) applyState(data.state);
    } catch (err) {
      showToast(err.message);
    }
  }

  function button(label, onClick, secondary = false) {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.textContent = label;
    if (secondary) btn.classList.add("secondary");
    btn.onclick = onClick;
    return btn;
  }

  function numberSelect(id, min, max, value) {
    const sel = document.createElement("select");
    sel.id = id;
    for (let i = min; i <= max; i++) {
      const opt = document.createElement("option");
      opt.value = String(i);
      opt.textContent = String(i);
      if (i === value) opt.selected = true;
      sel.appendChild(opt);
    }
    return sel;
  }

  function escapeHtml(str) {
    return String(str)
      .replaceAll("&", "&amp;")
      .replaceAll("<", "&lt;")
      .replaceAll(">", "&gt;");
  }

  els.createForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    els.lobbyError.textContent = "";
    const fd = new FormData(els.createForm);
    try {
      const data = await api("/api/rooms", {
        name: fd.get("name"),
        max_players: Number(fd.get("max_players")),
        blitz_rule: fd.get("blitz_rule"),
      });
      session.code = data.code;
      session.token = data.token;
      session.playerId = data.player_id;
      session.isHost = true;
      session.attackDiceMode = "blitz";
      renderLobby(data.lobby);
      connectWs();
    } catch (err) {
      els.lobbyError.textContent = err.message;
    }
  });

  els.joinForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    els.lobbyError.textContent = "";
    const fd = new FormData(els.joinForm);
    try {
      const data = await api("/api/rooms/join", {
        code: String(fd.get("code") || "").trim().toUpperCase(),
        name: fd.get("name"),
      });
      session.code = data.code;
      session.token = data.token;
      session.playerId = data.player_id;
      session.isHost = false;
      renderLobby(data.lobby);
      connectWs();
    } catch (err) {
      els.lobbyError.textContent = err.message;
    }
  });

  els.startBtn.addEventListener("click", async () => {
    try {
      await api("/api/rooms/start", { spectra: document.getElementById("spectra").checked, code: session.code, token: session.token });
      await refreshState();
    } catch (err) {
      showToast(err.message);
    }
  });
})();
