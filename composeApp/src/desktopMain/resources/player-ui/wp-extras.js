// WatchParty extras for the PC player controls: "Ends at" clock (17), sleep timer (10),
// night mode (16), second subtitle (12) and the preview picture above the timeline (20).
// Loaded after controls.js and reads its global `state`, `send` and `seek`.
(() => {
  const SLEEP_VALUES = [0, 1, 30, 60, 90];
  const actionPill = document.querySelector(".action-pill");
  const playbackStatus = document.querySelector(".playback-status");
  if (!actionPill || !playbackStatus) return;

  const ICONS = {
    moon: '<svg viewBox="0 0 24 24" aria-hidden="true"><path fill="currentColor" d="M12.3 22a10 10 0 0 1-1.7-19.9.8.8 0 0 1 .9 1.1 7.5 7.5 0 0 0 9.3 9.9.8.8 0 0 1 1 1A10 10 0 0 1 12.3 22z"/></svg>',
    timer: '<svg viewBox="0 0 24 24" aria-hidden="true"><path fill="currentColor" d="M9 1h6v2H9zm3 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16zm1 8.6V8h-2v6.4l4.2 2.5 1-1.7z"/></svg>',
    subs2: '<svg viewBox="0 0 24 24" aria-hidden="true"><path fill="currentColor" d="M3 4h18a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1zm2 9v2h9v-2zm11 0v2h3v-2zM5 9v2h3V9zm5 0v2h9V9z"/></svg>',
  };

  const makeButton = (id, icon) => {
    const button = document.createElement("button");
    button.className = "action optional wp-action";
    button.id = id;
    button.type = "button";
    button.innerHTML = `${ICONS[icon]}<span></span>`;
    actionPill.appendChild(button);
    return button;
  };
  const label = (button, text) => {
    const span = button.querySelector("span");
    if (span.textContent !== text) span.textContent = text;
    button.setAttribute("aria-label", text);
    button.title = text;
  };

  const sleepButton = makeButton("wpSleepTimerButton", "timer");
  const nightButton = makeButton("wpNightModeButton", "moon");
  const subs2Button = makeButton("wpSecondSubtitleButton", "subs2");

  const endsAt = document.createElement("div");
  endsAt.className = "time-label wp-ends-at";
  endsAt.id = "wpEndsAt";
  playbackStatus.appendChild(endsAt);

  // --- small popup menus ------------------------------------------------------------------
  const menu = document.createElement("div");
  menu.className = "wp-menu";
  menu.hidden = true;
  document.body.appendChild(menu);
  let menuOwner = null;
  const closeMenu = () => {
    menu.hidden = true;
    menuOwner = null;
  };
  const openMenu = (owner, items) => {
    if (menuOwner === owner && !menu.hidden) {
      closeMenu();
      return;
    }
    menu.innerHTML = "";
    items.forEach(item => {
      const row = document.createElement("button");
      row.type = "button";
      row.className = "wp-menu-item" + (item.selected ? " selected" : "");
      row.textContent = item.label;
      row.addEventListener("click", event => {
        event.stopPropagation();
        item.onClick();
        closeMenu();
      });
      menu.appendChild(row);
    });
    menu.hidden = false;
    menuOwner = owner;
    const rect = owner.getBoundingClientRect();
    const width = menu.offsetWidth;
    menu.style.left = `${Math.max(8, Math.min(window.innerWidth - width - 8, rect.left + rect.width / 2 - width / 2))}px`;
    menu.style.top = `${Math.max(8, rect.top - menu.offsetHeight - 10)}px`;
  };
  document.addEventListener("pointerdown", event => {
    if (!menu.hidden && !menu.contains(event.target) && event.target !== menuOwner && !(menuOwner && menuOwner.contains(event.target))) {
      closeMenu();
    }
  }, true);

  const stop = handler => event => {
    event.preventDefault();
    event.stopPropagation();
    handler();
  };

  sleepButton.addEventListener("click", stop(() => {
    const labels = String(state.wpSleepTimerOptionLabels || "").split("|");
    openMenu(sleepButton, SLEEP_VALUES.map((value, index) => ({
      label: labels[index] || String(value),
      selected: Number(state.wpSleepTimerValue || 0) === value,
      onClick: () => send("sleepTimer", value),
    })));
  }));

  nightButton.addEventListener("click", stop(() => send("toggleNightMode", 0)));

  let subtitleTracks = [];
  let secondarySubtitleIndex = -1;
  subs2Button.addEventListener("click", stop(() => {
    const items = [{
      label: state.wpSecondarySubtitleNoneLabel || "None",
      selected: secondarySubtitleIndex < 0,
      onClick: () => {
        secondarySubtitleIndex = -1;
        send("selectSecondarySubtitleTrack", -1);
      },
    }];
    subtitleTracks.filter(track => !track.selected).forEach(track => {
      items.push({
        label: track.label || track.language || `#${track.id}`,
        selected: Number(track.index) === secondarySubtitleIndex,
        onClick: () => {
          secondarySubtitleIndex = Number(track.index);
          send("selectSecondarySubtitleTrack", secondarySubtitleIndex);
        },
      });
    });
    openMenu(subs2Button, items);
  }));

  // --- "Ends at" clock --------------------------------------------------------------------
  const playbackSpeed = () => {
    const parsed = parseFloat(String(state.playbackSpeedLabel || "1").replace(",", "."));
    return Number.isFinite(parsed) && parsed > 0.05 ? parsed : 1;
  };
  const renderEndsAt = () => {
    const durationMs = Number(state.durationMs) || 0;
    const positionMs = Number(state.positionMs) || 0;
    if (durationMs <= 0) {
      endsAt.hidden = true;
      return;
    }
    const remainingMs = Math.max(0, durationMs - positionMs) / playbackSpeed();
    const end = new Date(Date.now() + remainingMs);
    const clock = `${String(end.getHours()).padStart(2, "0")}:${String(end.getMinutes()).padStart(2, "0")}`;
    const text = String(state.wpEndsAtFormat || "Ends at %s").replace("%s", clock);
    endsAt.hidden = false;
    if (endsAt.textContent !== text) endsAt.textContent = text;
  };

  // --- question of a friend ("may I watch along?") ------------------------------------------
  const friendCard = document.createElement("div");
  friendCard.className = "wp-friend-card";
  friendCard.hidden = true;
  friendCard.setAttribute("role", "alertdialog");
  friendCard.innerHTML = '<p></p><div><button type="button" class="wp-friend-accept"></button><button type="button"></button></div>';
  document.body.appendChild(friendCard);
  const [friendAccept, friendDecline] = friendCard.querySelectorAll("button");
  const renderFriendPrompt = () => {
    const id = String(state.wpFriendPromptId || "");
    const visible = Boolean(id) && !state.isInPip;
    friendCard.hidden = !visible;
    if (!visible) return;
    friendCard.querySelector("p").textContent = state.wpFriendPromptText || "";
    friendAccept.textContent = state.wpFriendPromptAccept || "";
    friendDecline.textContent = state.wpFriendPromptDecline || "";
  };
  const answerFriend = type => stop(() => {
    friendCard.hidden = true;
    send(type, 0);
  });
  friendAccept.addEventListener("click", answerFriend("friendAccept"));
  friendDecline.addEventListener("click", answerFriend("friendDecline"));

  const renderExtras = () => {
    const sleepValue = Number(state.wpSleepTimerValue || 0);
    const labels = String(state.wpSleepTimerOptionLabels || "").split("|");
    const sleepIndex = SLEEP_VALUES.indexOf(sleepValue);
    label(sleepButton, sleepValue === 0 ? (state.wpSleepTimerTitle || "Sleep timer") : (labels[sleepIndex] || state.wpSleepTimerTitle || ""));
    sleepButton.classList.toggle("wp-active", sleepValue !== 0);
    label(nightButton, state.wpNightModeLabel || "Night mode");
    nightButton.classList.toggle("wp-active", Boolean(state.wpNightModeEnabled));
    nightButton.setAttribute("aria-pressed", state.wpNightModeEnabled ? "true" : "false");
    label(subs2Button, state.wpSecondarySubtitleLabel || "Second subtitle");
    subs2Button.classList.toggle("wp-active", secondarySubtitleIndex >= 0);
    subs2Button.hidden = subtitleTracks.length < 2;
    renderEndsAt();
    renderFriendPrompt();
  };

  const originalPlayerControls = window.playerControls;
  window.playerControls = nextState => {
    const result = originalPlayerControls ? originalPlayerControls(nextState) : undefined;
    renderExtras();
    return result;
  };
  const originalPlayerUpdate = window.playerUpdate;
  window.playerUpdate = update => {
    const result = originalPlayerUpdate ? originalPlayerUpdate(update) : undefined;
    if (update && Array.isArray(update.subtitleTracks)) {
      subtitleTracks = update.subtitleTracks;
      if (secondarySubtitleIndex >= 0 && !subtitleTracks.some(track => Number(track.index) === secondarySubtitleIndex)) {
        secondarySubtitleIndex = -1;
      }
    }
    renderExtras();
    return result;
  };

  // --- preview picture above the timeline -------------------------------------------------
  const preview = document.createElement("div");
  preview.className = "wp-scrub-preview";
  preview.hidden = true;
  preview.innerHTML = '<img alt=""><span></span>';
  document.body.appendChild(preview);
  const previewImage = preview.querySelector("img");
  const previewTime = preview.querySelector("span");
  let lastRequestedMs = -1;
  let lastRequestAt = 0;
  let pendingTimer = null;

  const formatClock = ms => {
    const total = Math.max(0, Math.floor(ms / 1000));
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    return h > 0 ? `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}` : `${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
  };

  const requestPreview = ms => {
    clearTimeout(pendingTimer);
    const now = Date.now();
    const fire = () => {
      lastRequestAt = Date.now();
      lastRequestedMs = ms;
      send("scrubPreview", ms);
    };
    if (Math.abs(ms - lastRequestedMs) < 2000) return;
    if (now - lastRequestAt > 180) fire(); else pendingTimer = setTimeout(fire, 180);
  };

  const showPreviewAt = clientX => {
    const durationMs = Number(state.durationMs) || 0;
    if (!state.wpScrubPreviewEnabled || durationMs <= 0) {
      preview.hidden = true;
      return;
    }
    const rect = seek.getBoundingClientRect();
    const fraction = Math.max(0, Math.min(1, (clientX - rect.left) / Math.max(1, rect.width)));
    const ms = Math.round(durationMs * fraction);
    previewTime.textContent = formatClock(ms);
    preview.hidden = false;
    const width = preview.offsetWidth || 180;
    preview.style.left = `${Math.max(8, Math.min(window.innerWidth - width - 8, clientX - width / 2))}px`;
    preview.style.top = `${rect.top - preview.offsetHeight - 12}px`;
    requestPreview(ms);
  };
  const hidePreview = () => {
    preview.hidden = true;
    clearTimeout(pendingTimer);
  };

  seek.addEventListener("pointermove", event => showPreviewAt(event.clientX));
  seek.addEventListener("pointerleave", () => {
    if (!isScrubbing) hidePreview();
  });
  seek.addEventListener("change", hidePreview);

  window.nuvioScrubPreview = (dataUrl, ms) => {
    if (preview.hidden) return;
    previewImage.src = dataUrl;
    preview.classList.add("has-image");
  };

  renderExtras();
})();
