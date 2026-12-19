const partyButton = document.getElementById("partyButton");
const partyPill = document.getElementById("partyPill");
const partyPillStack = document.getElementById("partyPillStack");
const partyPillText = document.getElementById("partyPillText");
const partyModal = document.getElementById("partyModal");
const partyPanel = partyModal.querySelector(".party-panel");
const partyBackButton = document.getElementById("partyBackButton");
const partyPanelTitle = document.getElementById("partyPanelTitle");
const partyPanelSubtitle = document.getElementById("partyPanelSubtitle");
const partyHeaderInviteButton = document.getElementById("partyHeaderInviteButton");
const partyCloseButton = document.getElementById("partyCloseButton");
const partyRootTabs = document.getElementById("partyRootTabs");
const partyRootTabIndicator = document.getElementById("partyRootTabIndicator");
const partyRootTabFriends = document.getElementById("partyRootTabFriends");
const partyRootTabParty = document.getElementById("partyRootTabParty");
const partyRootFriendsBadge = document.getElementById("partyRootFriendsBadge");
const partyRootPartyLiveDot = document.getElementById("partyRootPartyLiveDot");
const partyRootPartyBadge = document.getElementById("partyRootPartyBadge");
const partyFriendsView = document.getElementById("partyFriendsView");
const partyFriendsList = document.getElementById("partyFriendsList");
const partyFriendChat = document.getElementById("partyFriendChat");
const partyFriendWatching = document.getElementById("partyFriendWatching");
const partyFriendChatScroll = document.getElementById("partyFriendChatScroll");
const partyFriendOlderWrap = document.getElementById("partyFriendOlderWrap");
const partyFriendOlderButton = document.getElementById("partyFriendOlderButton");
const partyFriendChatList = document.getElementById("partyFriendChatList");
const partyFriendChatEmpty = document.getElementById("partyFriendChatEmpty");
const partyFriendChatEmptyTitle = document.getElementById("partyFriendChatEmptyTitle");
const partyFriendChatInput = document.getElementById("partyFriendChatInput");
const partyFriendChatSend = document.getElementById("partyFriendChatSend");
const partyBody = document.getElementById("partyBody");
const partyConfirm = document.getElementById("partyConfirm");
const partyConfirmTitle = document.getElementById("partyConfirmTitle");
const partyConfirmMessage = document.getElementById("partyConfirmMessage");
const partyConfirmCancel = document.getElementById("partyConfirmCancel");
const partyConfirmAccept = document.getElementById("partyConfirmAccept");
const partyPillBadge = document.getElementById("partyPillBadge");
const partyTabs = document.getElementById("partyTabs");
const partyTabIndicator = document.getElementById("partyTabIndicator");
const partyTabParty = document.getElementById("partyTabParty");
const partyTabChat = document.getElementById("partyTabChat");
const partyTabBadge = document.getElementById("partyTabBadge");
const partyChatBox = document.getElementById("partyChat");
const partyChatViewport = document.getElementById("partyChatViewport");
const partyChatScroll = document.getElementById("partyChatScroll");
const partyChatList = document.getElementById("partyChatList");
const partyChatEmpty = document.getElementById("partyChatEmpty");
const partyChatEmptyTitle = document.getElementById("partyChatEmptyTitle");
const partyChatEmptyMessage = document.getElementById("partyChatEmptyMessage");
const partyChatNew = document.getElementById("partyChatNew");
const partyChatNewLabel = document.getElementById("partyChatNewLabel");
const partyChatInput = document.getElementById("partyChatInput");
const partyChatSend = document.getElementById("partyChatSend");
const partyFriendTabIndicator = document.getElementById("partyFriendTabIndicator");
const partyFriendTabChat = document.getElementById("partyFriendTabChat");
const partyFriendTabTogether = document.getElementById("partyFriendTabTogether");
const partyFriendTogether = document.getElementById("partyFriendTogether");
const partyFriendChatViewport = document.getElementById("partyFriendChatViewport");
const partyFriendChatComposer = document.getElementById("partyFriendChatComposer");
const friendMenu = document.getElementById("friendMenu");
const pollPicker = document.getElementById("pollPicker");
const pollPickerHint = document.getElementById("pollPickerHint");
const pollFilter = document.getElementById("pollFilter");
const pollPickerList = document.getElementById("pollPickerList");
const pollPickerCancel = document.getElementById("pollPickerCancel");
const pollPickerStart = document.getElementById("pollPickerStart");
const pollMinTitles = 2;
const pollMaxTitles = 6;
const partyCodeLength = 6;
const partyChatAvatarSize = 28;
const partyChatMaxLength = 500;
const partyChatMaxInputHeight = 102;
const partyChatCompactHeight = 150;
const partyChatBottomSlack = 24;
const partyChatScrollMs = 300;
const partyCopiedDurationMs = 1800;
const partyMessageDurationMs = 2500;
const partySwitchSettleMs = 1500;

let partyPillKey = "";
let partyPanelKey = "";
let partyKnownMemberIds = null;
let partyCopiedUntil = 0;
let partyCopiedTimer = 0;
let partyConfirmHandler = null;
let partyConfirmClosesPanel = false;
let partyTab = "party";
let partyRootTab = "friends";
let selectedFriendId = "";
let friendTab = "chat";
let friendTogetherSignature = "";
let pollPickerOpen = false;
let pollPickerSignature = "";
let pollChosen = [];
let friendsListSignature = "";
let friendChatSignature = "";
let friendChatLastId = "";
let friendChatComposerFrame = 0;
let partyChatSentVisible = false;
let partyChatReady = false;
let partyChatNewestKey = "";
let partyChatNewBelow = false;
let partyChatScrollFrame = 0;
let partyChatSignature = "";
let partyChatComposerFrame = 0;
const partyChatRows = new Map();

const currentParty = () => (state.party && typeof state.party === "object" ? state.party : {});

const currentFriends = () => {
  const f = currentParty().friends;
  return f && typeof f === "object" ? f : {};
};

const friendLabel = (key, fallback = "") => {
  const labels = currentFriends().labels;
  const value = labels && typeof labels === "object" ? labels[key] : "";
  return String(value || fallback);
};

const partyLabel = (key, fallback = "") => {
  const labels = currentParty().labels;
  const value = labels && typeof labels === "object" ? labels[key] : "";
  return String(value || fallback);
};

const partyMembers = () => normalizeItems(currentParty().members);

const currentPartyChat = () => {
  const chat = currentParty().chat;
  return chat && typeof chat === "object" ? chat : {};
};

const partyUnreadCount = () => (currentParty().active ? Math.max(0, Number(currentPartyChat().unread) || 0) : 0);

const partyElement = (tag, className = "", text = null) => {
  const element = document.createElement(tag);
  if (className) element.className = className;
  if (text !== null) element.textContent = text;
  return element;
};

const partyIcon = name => {
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  const use = document.createElementNS("http://www.w3.org/2000/svg", "use");
  use.setAttribute("href", `#${name}`);
  svg.appendChild(use);
  return svg;
};

const partyAction = (element, focusKey, onClick) => {
  element.type = "button";
  element.dataset.partyFocus = focusKey;
  element.addEventListener("click", event => {
    event.stopPropagation();
    onClick();
  });
  return element;
};

const partyButtonElement = (label, variant, focusKey, onClick) => {
  const button = partyElement("button", variant ? `party-button ${variant}` : "party-button");
  button.appendChild(partyElement("span", "", label));
  return partyAction(button, focusKey, onClick);
};

const partyIconButton = (icon, label, className, focusKey, onClick) => {
  const button = partyElement("button", className ? `party-icon-button ${className}` : "party-icon-button");
  button.setAttribute("aria-label", label);
  button.title = label;
  button.appendChild(partyIcon(icon));
  return partyAction(button, focusKey, onClick);
};

const partyAvatarColor = value => {
  const color = String(value || "").trim();
  return /^#[0-9a-fA-F]{6}$/.test(color) ? color : "";
};

const buildPartyAvatar = (member, size, presence = "") => {
  const avatar = partyElement("span", "party-avatar");
  avatar.style.setProperty("--party-avatar-size", `${size}px`);
  const face = partyElement("span", "party-avatar-face", member.initial || "");
  const color = partyAvatarColor(member.color);
  if (color) face.style.background = color;
  const imageUrl = String(member.imageUrl || "").trim();
  if (imageUrl) {
    const image = document.createElement("img");
    image.alt = "";
    image.decoding = "async";
    image.addEventListener("error", () => image.classList.add("image-error"));
    image.src = imageUrl;
    face.appendChild(image);
  }
  avatar.appendChild(face);
  if (presence) avatar.appendChild(partyElement("span", `party-presence ${presence}`));
  return avatar;
};

const buildPartyOpenSeat = size => {
  const seat = partyElement("span", "party-open-seat");
  seat.style.setProperty("--party-avatar-size", `${size}px`);
  seat.appendChild(partyIcon("icon-add"));
  return seat;
};

const buildPartyStack = (container, members, size) => {
  container.textContent = "";
  const shown = members.slice(0, 3);
  const extra = members.length - shown.length;
  const slots = shown.length + (extra > 0 ? 1 : 0);
  const step = size * 0.7;
  container.style.width = `${size + step * Math.max(0, slots - 1)}px`;
  container.style.height = `${size}px`;
  const appendSlot = (index, content) => {
    const slot = partyElement("span", "party-stack-slot");
    slot.style.left = `${step * index}px`;
    slot.style.zIndex = String(slots - index);
    slot.appendChild(content);
    container.appendChild(slot);
  };
  shown.forEach((member, index) => appendSlot(index, buildPartyAvatar(member, size)));
  if (extra > 0) {
    const more = partyElement("span", "party-avatar");
    more.style.setProperty("--party-avatar-size", `${size}px`);
    more.appendChild(partyElement("span", "party-avatar-face extra", `+${extra}`));
    appendSlot(shown.length, more);
  }
};

const updatePartyBadge = (badge, count) => {
  const label = badge.querySelector(".party-unread-count");
  window.clearTimeout(badge.hideTimer);
  if (count > 0) {
    label.textContent = count > 9 ? "9+" : String(count);
    if (badge.hidden || badge.classList.contains("leaving")) {
      badge.hidden = false;
      badge.classList.remove("leaving", "entering");
      void badge.offsetWidth;
      badge.classList.add("entering");
    }
    return;
  }
  if (badge.hidden || badge.classList.contains("leaving")) return;
  badge.classList.add("leaving");
  badge.hideTimer = window.setTimeout(() => {
    badge.hidden = true;
    badge.classList.remove("leaving", "entering");
  }, 160);
};

const renderPartyChrome = () => {
  const party = currentParty();
  const title = partyLabel("title", "Watch party");
  partyButton.hidden = !party.available;
  partyButton.classList.toggle("party-active", Boolean(party.active));
  partyButton.setAttribute("aria-label", title);
  partyButton.setAttribute("title", title);

  const members = partyMembers();
  const message = String(party.pillMessage || "").trim();
  const visible = Boolean(
    party.active &&
    members.length &&
    (state.controlsVisible || party.pillPinned) &&
    !activeModal &&
    !state.isInPip,
  );
  root.classList.toggle("party-pill-visible", visible);
  partyPill.classList.toggle("visible", visible);
  partyPill.setAttribute("aria-hidden", visible ? "false" : "true");
  partyPill.tabIndex = visible ? 0 : -1;
  partyPill.setAttribute("aria-label", message || title);

  updatePartyBadge(partyPillBadge, partyUnreadCount());

  const stackKey = members.map(member => [member.id, member.initial, member.imageUrl, member.color].join(":")).join("|");
  if (stackKey !== partyPillKey) {
    partyPillKey = stackKey;
    buildPartyStack(partyPillStack, members, 28);
  }
  if (partyPillText.textContent !== message) {
    partyPillText.textContent = message;
    partyPillText.classList.remove("changed");
    if (message) {
      void partyPillText.offsetWidth;
      partyPillText.classList.add("changed");
    }
  }
};

const copyPartyInvite = () => {
  send("partyCopyInvite", 0);
  partyCopiedUntil = Date.now() + partyCopiedDurationMs;
  window.clearTimeout(partyCopiedTimer);
  partyCopiedTimer = window.setTimeout(() => {
    if (activeModal === "party") renderPartyModal();
  }, partyCopiedDurationMs + 20);
  if (activeModal === "party") renderPartyModal();
};

const showPartyConfirm = ({ title, message, confirmLabel, danger, onConfirm, closesPanel = false }) => {
  partyConfirmHandler = onConfirm;
  partyConfirmClosesPanel = closesPanel;
  partyConfirmTitle.textContent = title || "";
  partyConfirmMessage.textContent = message || "";
  partyConfirmMessage.hidden = !message;
  partyConfirmCancel.textContent = partyLabel("cancel", "Cancel");
  partyConfirmAccept.textContent = confirmLabel || "";
  partyConfirmAccept.classList.toggle("danger", Boolean(danger));
  partyConfirmAccept.classList.toggle("primary", !danger);
  partyPanel.inert = true;
  partyConfirm.hidden = false;
  partyConfirmAccept.focus({ preventScroll: true });
};

const closePartyConfirm = () => {
  partyConfirmHandler = null;
  partyConfirmClosesPanel = false;
  partyConfirm.hidden = true;
  partyPanel.inert = false;
};

/** Leaves the question; one that opened by itself takes the panel behind it along. */
const dismissPartyConfirm = () => {
  const closesPanel = partyConfirmClosesPanel;
  closePartyConfirm();
  if (closesPanel) closePlayerModal();
};

const isPartyConfirmOpen = () => activeModal === "party" && !partyConfirm.hidden;

const buildPartyStart = party => {
  const content = partyElement("div", "party-start");
  const hero = partyElement("div", "party-seats-hero");
  const step = 56 * 0.72;
  [2, 1].forEach(index => {
    const seat = buildPartyOpenSeat(56);
    seat.style.left = `${step * index}px`;
    hero.appendChild(seat);
  });
  const profile = buildPartyAvatar(party.profile || {}, 56);
  profile.style.left = "0";
  hero.appendChild(profile);
  content.appendChild(hero);
  content.appendChild(partyElement("h2", "party-start-title", partyLabel("startTitle")));
  content.appendChild(partyElement("p", "party-text", partyLabel("startDescription")));
  const note = String(party.startNote || "").trim();
  if (note) {
    content.appendChild(partyElement("p", "party-note", note));
  } else {
    const start = partyButtonElement(partyLabel("startAction"), "primary party-start-action", "start", () => send("partyStart", 0));
    if (party.busy) {
      start.disabled = true;
      start.prepend(partyElement("span", "party-spinner"));
    }
    content.appendChild(start);
  }
  content.appendChild(partyElement("p", "party-experimental", partyLabel("experimental")));
  return content;
};

const buildPartyPin = party => {
  const pin = String(party.pin || "").trim();
  if (!pin) return null;
  const section = partyElement("div", "party-pin-section");
  section.appendChild(partyElement("div", "party-label", partyLabel("pinLabel", "Room code")));
  section.appendChild(partyElement("div", "party-pin-digits", pin.split("").join(" ")));
  return section;
};

const buildPartyCode = party => {
  const section = partyElement("div", "party-code");
  const header = partyElement("div", "party-row");
  if (party.connected) {
    header.appendChild(partyElement("span", "party-label", partyLabel("codeLabel")));
  } else {
    const status = partyElement("span", "party-label accent party-row");
    status.appendChild(partyElement("span", "party-pulsing-dot"));
    status.appendChild(partyElement("span", "", partyLabel("reconnecting")));
    header.appendChild(status);
  }
  const copied = partyCopiedUntil > Date.now();
  header.appendChild(partyIconButton(
    copied ? "icon-check" : "icon-copy",
    partyLabel("copyInvite"),
    copied ? "done" : "",
    "copy",
    copyPartyInvite,
  ));
  section.appendChild(header);
  const slots = partyElement("div", "party-code-slots");
  const code = String(party.code || "");
  for (let index = 0; index < partyCodeLength; index += 1) {
    const slot = partyElement("div", "party-code-slot");
    slot.appendChild(partyElement("span", "party-code-char", code.charAt(index)));
    slot.appendChild(partyElement("span", "party-code-line"));
    slots.appendChild(slot);
  }
  section.appendChild(slots);
  return section;
};

const confirmPartyRemoval = member => showPartyConfirm({
  title: member.removeTitle,
  message: partyLabel("removeMessage"),
  confirmLabel: partyLabel("remove"),
  danger: true,
  onConfirm: () => send(`partyRemoveMember:${member.id}`, 0),
});

const buildPartyMembers = party => {
  const section = partyElement("div", party.pictures ? "party-members tiles" : "party-members");
  const members = partyMembers();
  const total = Math.max(0, Number(party.maxMembers) || 0);
  const header = partyElement("div", "party-members-header");
  header.appendChild(partyElement("span", "party-label", party.seatsLabel || ""));
  const dots = partyElement("div", "party-seat-dots");
  for (let index = 0; index < total; index += 1) {
    dots.appendChild(partyElement("span", index < members.length ? "party-seat-dot filled" : "party-seat-dot"));
  }
  header.appendChild(dots);
  section.appendChild(header);

  const known = partyKnownMemberIds;
  members.forEach(member => {
    const entering = known !== null && !known.has(member.id);
    const row = partyElement("div", entering ? "party-member-row entering" : "party-member-row");
    row.appendChild(buildPartyAvatar(member, 44, member.presence || "offline"));
    const copy = partyElement("div", "party-member-copy");
    const nameRow = partyElement("div", "party-row");
    nameRow.appendChild(partyElement("span", "party-member-name", member.name || ""));
    if (member.isHost) nameRow.appendChild(partyElement("span", "party-host-tag", partyLabel("host")));
    copy.appendChild(nameRow);
    copy.appendChild(partyElement("span", "party-member-status", member.status || ""));
    row.appendChild(copy);
    if (member.canRemove) {
      row.appendChild(partyIconButton("icon-remove", partyLabel("remove"), "muted", `remove:${member.id}`, () => confirmPartyRemoval(member)));
    }
    section.appendChild(row);
  });
  partyKnownMemberIds = new Set(members.map(member => member.id));

  if (members.length < total) {
    const invite = partyAction(partyElement("button", "party-open-seat-row"), "invite", copyPartyInvite);
    invite.appendChild(buildPartyOpenSeat(44));
    invite.appendChild(partyElement("span", "party-open-seat-label", partyLabel("openSeat")));
    section.appendChild(invite);
  }
  return section;
};

const buildPartySwitch = (key, title, description, checked, eventType) => {
  const row = partyAction(partyElement("button", "party-switch-row"), key, () => {
    const next = row.getAttribute("aria-checked") !== "true";
    row.setAttribute("aria-checked", String(next));
    send(eventType, next ? 1 : 0);
    window.setTimeout(() => {
      partyPanelKey = "";
      if (activeModal === "party") renderPartyModal();
    }, partySwitchSettleMs);
  });
  row.setAttribute("role", "switch");
  row.setAttribute("aria-checked", String(Boolean(checked)));
  const copy = partyElement("span", "party-switch-copy");
  copy.appendChild(partyElement("span", "party-switch-title", title));
  copy.appendChild(partyElement("span", "party-switch-description", description));
  row.appendChild(copy);
  row.appendChild(partyElement("span", "party-switch"));
  return row;
};

const buildPartyHostSettings = party => {
  const section = partyElement("div", "party-host-settings");
  section.appendChild(buildPartySwitch("hostOnly", partyLabel("hostOnlyTitle"), partyLabel("hostOnlyDescription"), party.hostOnly, "partyHostOnly"));
  section.appendChild(buildPartySwitch("sharing", partyLabel("shareTitle"), partyLabel("shareDescription"), party.sharing, "partySharing"));
  const note = String(party.shareNote || "").trim();
  if (note) section.appendChild(partyElement("p", "party-note", note));
  return section;
};

const closeAndSendParty = type => {
  closePlayerModal();
  send(type, 0);
};

// A film picture with a dark strip at the bottom that carries the text.
const buildPictureCard = (tag, picture, content) => {
  const card = partyElement(tag, picture ? "picture-card" : "picture-card no-picture");
  if (picture) {
    const image = document.createElement("img");
    image.alt = "";
    image.decoding = "sync";
    image.addEventListener("error", () => {
      image.remove();
      card.classList.add("no-picture");
    });
    image.src = picture;
    card.appendChild(image);
  }
  const strip = partyElement("div", "picture-card-strip");
  strip.appendChild(content);
  card.appendChild(strip);
  return card;
};

const buildTitleTile = (item, focusKey, onClick) => {
  const tile = partyElement("button", item.selected ? "poll-tile selected" : "poll-tile");
  tile.setAttribute("aria-pressed", String(Boolean(item.selected)));
  if (item.picture) {
    const image = document.createElement("img");
    image.alt = "";
    image.loading = "lazy";
    image.addEventListener("error", () => image.remove());
    image.src = item.picture;
    tile.appendChild(image);
  }
  const strip = partyElement("span", "poll-tile-strip");
  strip.appendChild(partyElement("span", "poll-tile-title", item.title || ""));
  if (item.detail) strip.appendChild(partyElement("span", "poll-tile-detail", item.detail));
  tile.appendChild(strip);
  return partyAction(tile, focusKey, onClick);
};

const hasPoll = party => Boolean(party.poll && party.poll.id);

const buildPartyPoll = party => {
  const poll = party.poll;
  const section = partyElement("div", "party-section");
  const header = partyElement("div", "poll-header");
  header.appendChild(partyElement("span", "poll-title", partyLabel("pollTitle")));
  header.appendChild(partyElement("span", "friend-sub", poll.votedLabel || ""));
  section.appendChild(header);
  const grid = partyElement("div", "poll-grid");
  normalizeItems(poll.options).forEach(option => grid.appendChild(
    buildTitleTile(option, `vote:${option.key}`, () => send(`partyVote:${partyEncodeText(option.key)}`, 0)),
  ));
  section.appendChild(grid);
  if (party.isHost) {
    const actions = partyElement("div", "poll-actions");
    actions.appendChild(partyButtonElement(partyLabel("pollEnd"), "", "pollEnd", () => send("partyPollEnd", 0)));
    const open = partyButtonElement(poll.openLabel || "", "primary", "pollOpen", () => closeAndSendParty("partyPollOpen"));
    open.disabled = !poll.hasLeader;
    actions.appendChild(open);
    section.appendChild(actions);
  }
  return section;
};

const openPollPicker = () => {
  pollPickerOpen = true;
  pollPickerSignature = "";
  pollChosen = [];
  pollFilter.value = "";
  send("partyPollPicker", 1);
  if (activeModal === "party") renderPartyModal();
  pollFilter.focus({ preventScroll: true });
};

const closePollPicker = () => {
  if (!pollPickerOpen) return false;
  pollPickerOpen = false;
  pollPickerList.textContent = "";
  send("partyPollPicker", 0);
  if (activeModal === "party") renderPartyModal();
  return true;
};

const updatePollPickerStart = () => {
  pollPickerStart.textContent = partyLabel("pollStartCount").replace("0", String(pollChosen.length));
  pollPickerStart.disabled = pollChosen.length < pollMinTitles;
};

const renderPollPicker = party => {
  const titles = normalizeItems(party.pollTitles);
  const filter = pollFilter.value.trim().toLowerCase();
  const signature = JSON.stringify({ filter, keys: titles.map(item => item.key) });
  if (signature === pollPickerSignature) return;
  pollPickerSignature = signature;
  pollPickerHint.textContent = partyLabel("pollPick");
  pollFilter.placeholder = partyLabel("pollFilter");
  pollPickerCancel.textContent = partyLabel("cancel", "Cancel");
  updatePollPickerStart();
  pollPickerList.textContent = "";
  pollPickerList.scrollTop = 0;
  const shown = titles.filter(item => String(item.title || "").toLowerCase().includes(filter));
  if (!shown.length) {
    pollPickerList.appendChild(partyElement("p", "party-note", partyLabel("pollEmpty")));
    return;
  }
  const grid = partyElement("div", "poll-grid");
  shown.forEach(item => {
    const tile = buildTitleTile({ ...item, detail: "", selected: pollChosen.includes(item.key) }, `pick:${item.key}`, () => {
      if (pollChosen.includes(item.key)) pollChosen = pollChosen.filter(key => key !== item.key);
      else if (pollChosen.length < pollMaxTitles) pollChosen = [...pollChosen, item.key];
      const selected = pollChosen.includes(item.key);
      tile.classList.toggle("selected", selected);
      tile.setAttribute("aria-pressed", String(selected));
      updatePollPickerStart();
    });
    grid.appendChild(tile);
  });
  pollPickerList.appendChild(grid);
};

const buildPartyContent = party => {
  const content = partyElement("div", "party-content");
  if (hasPoll(party)) content.appendChild(buildPartyPoll(party));
  if (party.pictures && party.pictureTitle) {
    content.appendChild(buildPictureCard("div", party.picture, partyElement("div", "picture-card-title", party.pictureTitle)));
  }
  const behind = String(party.behindTitle || "").trim();
  if (behind) {
    const section = partyElement("div", "party-section");
    section.appendChild(partyElement("p", "party-text primary", behind));
    section.appendChild(partyButtonElement(partyLabel("catchUp"), "primary", "catchUp", () => closeAndSendParty("partyCatchUp")));
    content.appendChild(section);
  }

  const overview = partyElement("div", "party-overview");
  const pinSection = buildPartyPin(party);
  if (pinSection) overview.appendChild(pinSection);
  overview.appendChild(buildPartyCode(party));
  overview.appendChild(buildPartyMembers(party));
  content.appendChild(overview);

  if (party.isHost && !hasPoll(party)) {
    content.appendChild(partyButtonElement(partyLabel("pollStart"), "", "pollStart", openPollPicker));
  }
  if (party.isHost) content.appendChild(buildPartyHostSettings(party));
  if (!party.isHost && party.hostOnly) {
    const note = partyElement("div", "party-host-only-note");
    note.appendChild(partyIcon("icon-lock"));
    note.appendChild(partyElement("span", "", partyLabel("hostOnlyNote")));
    content.appendChild(note);
  }

  const nowWatching = String(party.nowWatching || "").trim();
  if (nowWatching) {
    const section = partyElement("div", "party-section");
    section.appendChild(partyElement("p", "party-text primary", nowWatching));
    section.appendChild(partyButtonElement(partyLabel("watchWithParty"), "primary", "watch", () => closeAndSendParty("partyWatch")));
    const switchLabel = String(party.switchLabel || "").trim();
    if (switchLabel) {
      section.appendChild(partyButtonElement(switchLabel, "", "switch", () => showPartyConfirm({
        title: partyLabel("switchTitle"),
        message: party.switchMessage,
        confirmLabel: partyLabel("switchConfirm"),
        danger: false,
        onConfirm: () => send("partySwitch", 0),
      })));
    }
    content.appendChild(section);
  }

  const actions = partyElement("div", "party-actions");
  actions.appendChild(partyButtonElement(partyLabel("leave"), "", "leave", () => closeAndSendParty("partyLeave")));
  if (party.canEnd) {
    actions.appendChild(partyButtonElement(partyLabel("end"), "danger", "end", () => showPartyConfirm({
      title: partyLabel("endTitle"),
      message: partyLabel("endMessage"),
      confirmLabel: partyLabel("end"),
      danger: true,
      onConfirm: () => closeAndSendParty("partyEnd"),
    })));
  }
  content.appendChild(actions);
  return content;
};

const partyEncodeText = text => {
  let binary = "";
  new TextEncoder().encode(text).forEach(byte => {
    binary += String.fromCharCode(byte);
  });
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
};

const syncPartyChatVisible = () => {
  const wanted = activeModal === "party" &&
    partyRootTab === "party" &&
    Boolean(currentParty().active) &&
    partyTab === "chat" &&
    !state.isInPip;
  if (wanted === partyChatSentVisible) return;
  partyChatSentVisible = wanted;
  send("partyChatVisible", wanted ? 1 : 0);
};

const partyChatDistanceFromBottom = () =>
  partyChatScroll.scrollHeight - partyChatScroll.scrollTop - partyChatScroll.clientHeight;

const isPartyChatAtBottom = () => partyChatDistanceFromBottom() <= partyChatBottomSlack;

const updatePartyChatNewButton = () => {
  const visible = partyChatNewBelow && !isPartyChatAtBottom();
  if (visible === !partyChatNew.hidden) return;
  if (visible) {
    partyChatNew.hidden = false;
    partyChatNew.classList.remove("leaving");
    void partyChatNew.offsetWidth;
    partyChatNew.classList.add("entering");
    return;
  }
  partyChatNew.classList.remove("entering");
  partyChatNew.classList.add("leaving");
  window.setTimeout(() => {
    if (!partyChatNewBelow || isPartyChatAtBottom()) {
      partyChatNew.hidden = true;
      partyChatNew.classList.remove("leaving");
    }
  }, 160);
};

const scrollPartyChatToBottom = smooth => {
  window.cancelAnimationFrame(partyChatScrollFrame);
  const target = () => partyChatScroll.scrollHeight - partyChatScroll.clientHeight;
  if (!smooth || window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
    partyChatScroll.scrollTop = target();
    return;
  }
  const from = partyChatScroll.scrollTop;
  const start = performance.now();
  const step = now => {
    const progress = Math.min(1, (now - start) / partyChatScrollMs);
    const eased = 1 - Math.pow(1 - progress, 3);
    partyChatScroll.scrollTop = from + (target() - from) * eased;
    if (progress < 1) partyChatScrollFrame = window.requestAnimationFrame(step);
  };
  partyChatScrollFrame = window.requestAnimationFrame(step);
};

const resetPartyChatList = () => {
  partyChatRows.clear();
  partyChatList.textContent = "";
  partyChatReady = false;
  partyChatSignature = "";
  partyChatNewestKey = "";
  partyChatNewBelow = false;
  partyChatNew.hidden = true;
  partyChatNew.classList.remove("entering", "leaving");
  partyChatEmpty.hidden = true;
};

const buildPartyChatRow = () => {
  const el = partyElement("div", "party-chat-row");
  const time = partyElement("div", "party-chat-time");
  const name = partyElement("div", "party-chat-name");
  const line = partyElement("div", "party-chat-line");
  const avatar = partyElement("span", "party-chat-avatar");
  const bubble = partyElement("div", "party-chat-bubble");
  line.appendChild(avatar);
  line.appendChild(bubble);
  const row = { el, time, name, avatar, bubble, key: "", avatarKey: "" };
  const failed = partyAction(partyElement("button", "party-chat-failed"), "chatRetry", () => send(`partyChatRetry:${row.key}`, 0));
  row.failed = failed;
  el.appendChild(time);
  el.appendChild(name);
  el.appendChild(line);
  el.appendChild(failed);
  return row;
};

const updatePartyChatRow = (row, message) => {
  const mine = Boolean(message.mine);
  row.key = String(message.key || "");
  row.el.classList.toggle("mine", mine);
  row.el.classList.toggle("starts-group", Boolean(message.startsGroup));
  row.el.classList.toggle("ends-group", Boolean(message.endsGroup));
  row.time.hidden = !message.showTime;
  row.time.textContent = message.time || "";
  const showName = Boolean(message.startsGroup) && !mine;
  row.name.hidden = !showName;
  row.name.textContent = showName ? message.name || "" : "";
  row.avatar.hidden = mine;
  const avatarKey = [message.endsGroup ? 1 : 0, message.initial, message.imageUrl, message.color].join("|");
  if (avatarKey !== row.avatarKey) {
    row.avatarKey = avatarKey;
    row.avatar.textContent = "";
    if (message.endsGroup) row.avatar.appendChild(buildPartyAvatar(message, partyChatAvatarSize));
  }
  row.bubble.textContent = message.body || "";
  row.bubble.classList.toggle("pending", !message.sent);
  row.failed.hidden = !message.failed;
  row.failed.textContent = message.failed ? partyLabel("chatNotSent") : "";
};

const syncPartyChatRows = messages => {
  const firstRender = !partyChatReady;
  const wasAtBottom = firstRender || isPartyChatAtBottom();
  const tops = new Map();
  partyChatRows.forEach((row, key) => tops.set(key, row.el.getBoundingClientRect().top));
  const seen = new Set();
  messages.forEach((message, index) => {
    const key = String(message.key || "");
    let row = partyChatRows.get(key);
    const created = !row;
    if (created) {
      row = buildPartyChatRow();
      partyChatRows.set(key, row);
    }
    updatePartyChatRow(row, message);
    seen.add(key);
    const expected = partyChatList.children[index] || null;
    if (expected !== row.el) partyChatList.insertBefore(row.el, expected);
    if (created && !firstRender) {
      row.el.classList.add("entering");
      row.el.addEventListener("animationend", () => row.el.classList.remove("entering"), { once: true });
    }
  });
  Array.from(partyChatRows.keys()).forEach(key => {
    if (seen.has(key)) return;
    partyChatRows.get(key).el.remove();
    partyChatRows.delete(key);
  });

  if (!firstRender && !window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
    partyChatRows.forEach((row, key) => {
      const top = tops.get(key);
      if (top === undefined) return;
      const delta = top - row.el.getBoundingClientRect().top;
      if (Math.abs(delta) < 1) return;
      row.el.animate(
        [{ transform: `translateY(${delta}px)` }, { transform: "translateY(0)" }],
        { duration: 300, easing: "cubic-bezier(.2, .8, .2, 1)" },
      );
    });
  }

  const newest = messages[messages.length - 1];
  const newestKey = newest ? String(newest.key || "") : "";
  if (firstRender) {
    scrollPartyChatToBottom(false);
  } else if (newest && newestKey !== partyChatNewestKey) {
    if (newest.mine || wasAtBottom) scrollPartyChatToBottom(true);
    else partyChatNewBelow = true;
  }
  partyChatNewestKey = newestKey;
  partyChatReady = true;
  updatePartyChatNewButton();
};

const updatePartyChatComposer = () => {
  partyChatInput.style.height = "auto";
  partyChatInput.style.height = `${Math.min(partyChatInput.scrollHeight, partyChatMaxInputHeight)}px`;
  partyChatSend.disabled = !partyChatInput.value.trim();
};

const sendPartyChatMessage = () => {
  const text = partyChatInput.value.trim().slice(0, partyChatMaxLength);
  if (!text) return;
  send(`partyChatSend:${partyEncodeText(text)}`, 0);
  partyChatInput.value = "";
  updatePartyChatComposer();
  partyChatInput.focus({ preventScroll: true });
};

const renderPartyChat = visible => {
  partyChatInput.placeholder = partyLabel("chatPlaceholder", "Message");
  partyChatSend.setAttribute("aria-label", partyLabel("chatSend", "Send"));
  partyChatSend.title = partyLabel("chatSend", "Send");
  partyChatNewLabel.textContent = partyLabel("chatNewMessages", "New messages");
  partyChatEmptyTitle.textContent = partyLabel("chatEmptyTitle");
  partyChatEmptyMessage.textContent = partyLabel("chatEmptyMessage");
  const chat = currentPartyChat();
  if (!visible || !chat.ready) {
    if (partyChatReady) resetPartyChatList();
    return;
  }
  const messages = normalizeItems(chat.messages);
  const signature = messages
    .map(message => [message.key, message.sent, message.failed, message.startsGroup, message.endsGroup, message.time, message.name, message.initial, message.imageUrl, message.color, message.body].join("\u0001"))
    .join("\u0002");
  if (signature === partyChatSignature && partyChatReady) return;
  partyChatSignature = signature;
  const firstRender = !partyChatReady;
  syncPartyChatRows(messages);
  partyChatEmpty.hidden = messages.length > 0;
  partyChatEmpty.classList.toggle("compact", partyChatViewport.clientHeight < partyChatCompactHeight);
  if (firstRender) updatePartyChatComposer();
};

const renderPartyTabs = () => {
  const active = Boolean(currentParty().active);
  partyTabs.hidden = !active;
  if (!active) {
    partyTab = "party";
    updatePartyBadge(partyTabBadge, 0);
    return;
  }
  const chat = partyTab === "chat";
  partyTabParty.firstElementChild.textContent = partyLabel("tabParty", "Party");
  partyTabChat.firstElementChild.textContent = partyLabel("tabChat", "Chat");
  partyTabParty.classList.toggle("selected", !chat);
  partyTabChat.classList.toggle("selected", chat);
  partyTabParty.setAttribute("aria-selected", String(!chat));
  partyTabChat.setAttribute("aria-selected", String(chat));
  partyTabIndicator.classList.toggle("chat", chat);
  updatePartyBadge(partyTabBadge, partyUnreadCount());
};

const setPartyTab = tab => {
  if (partyTab === tab) return;
  partyTab = tab;
  if (activeModal === "party") renderPartyModal();
  if (tab === "chat") partyChatInput.focus({ preventScroll: true });
};

const onPartyModalOpened = () => {
  send("partyModalOpen", 1);
  if (!currentFriends().available) {
    partyRootTab = "party";
    selectedFriendId = "";
  }
  if (partyRootTab === "party" && partyUnreadCount() > 0) partyTab = "chat";
  const party = currentParty();
  // A poll that still waits for the own vote comes first.
  if (hasPoll(party) && !party.poll.voted) partyTab = "party";
};

// Unread messages, "watch along" or "invite"; false when there is nothing to show.
const appendFriendAction = (main, friend) => {
  if (Number(friend.unread) > 0) {
    const badge = partyElement("span", "party-unread");
    badge.appendChild(partyElement("span", "party-unread-count", Number(friend.unread) > 9 ? "9+" : String(friend.unread)));
    main.appendChild(badge);
  } else if (friend.canAsk) {
    main.appendChild(partyButtonElement(friendLabel("watchAlong", "Watch along"), "mini primary", `ask:${friend.userId}`, () => {
      send(`friendWatchAlong:${friend.userId}`, 0);
    }));
  } else if (friend.canInvite) {
    main.appendChild(partyButtonElement(friendLabel("invite", "Invite"), "mini", `invite:${friend.userId}`, () => {
      send(`friendInvite:${friend.userId}`, 0);
    }));
  } else {
    return false;
  }
  return true;
};

const friendProgressBar = fraction => {
  const value = Math.max(0, Math.min(1, Number(fraction)));
  const track = partyElement("div", "friend-progress");
  const fill = partyElement("span", "friend-progress-fill");
  fill.style.width = `${Math.round(value * 100)}%`;
  track.appendChild(fill);
  return track;
};

const buildFriendAvatarNode = (item, size, presenceClass = "") =>
  buildPartyAvatar(
    { initial: item.initial, imageUrl: item.imageUrl, color: item.color },
    size,
    presenceClass,
  );

const closeFriendMenu = () => {
  if (friendMenu.hidden) return false;
  friendMenu.hidden = true;
  friendMenu.textContent = "";
  return true;
};

const openFriendMenu = (friend, x, y) => {
  friendMenu.textContent = "";
  const add = (label, onClick, disabled = false) => {
    if (!label) return;
    const item = partyElement("button", "friend-menu-item", label);
    item.setAttribute("role", "menuitem");
    item.disabled = disabled;
    friendMenu.appendChild(partyAction(item, "", () => {
      closeFriendMenu();
      onClick();
    }));
  };
  const id = friend.userId;
  add(friend.inviteLabel, () => send(`friendPartyInvite:${id}`, 0), !friend.canInviteToParty);
  if (friend.canAsk) add(friendLabel("watchAlong"), () => send(`friendWatchAlong:${id}`, 0));
  add(friendLabel("menuMessage"), () => openFriendChat(id));
  add(friendLabel("menuTogether"), () => openFriendTogether(id));
  add(friend.openLabel, () => closeAndSendParty(`friendOpenTitle:${id}`));
  add(friendLabel(friend.muted ? "unmute" : "mute"), () => send(`friendMute:${id}`, 0));
  add(friendLabel("remove"), () => showPartyConfirm({
    title: friendLabel("remove"),
    message: friend.removeMessage,
    confirmLabel: partyLabel("remove"),
    danger: true,
    onConfirm: () => send(`friendRemove:${id}`, 0),
  }));
  friendMenu.hidden = false;
  const area = partyModal.getBoundingClientRect();
  const left = Math.min(x - area.left, area.width - friendMenu.offsetWidth - 8);
  const top = Math.min(y - area.top, area.height - friendMenu.offsetHeight - 8);
  friendMenu.style.left = `${Math.max(8, left)}px`;
  friendMenu.style.top = `${Math.max(8, top)}px`;
  const first = friendMenu.querySelector("button:not([disabled])");
  if (first) first.focus({ preventScroll: true });
};

const addFriendMenu = (element, friend) => {
  element.addEventListener("contextmenu", event => {
    event.preventDefault();
    event.stopPropagation();
    // The menu key of the keyboard may have no mouse position.
    const box = element.getBoundingClientRect();
    const byMouse = event.clientX > 0 || event.clientY > 0;
    openFriendMenu(friend, byMouse ? event.clientX : box.left + 24, byMouse ? event.clientY : box.top + 24);
  });
  return element;
};

const openFriendTogether = userId => {
  selectedFriendId = userId;
  friendTab = "together";
  friendTogetherSignature = "";
  send(`friendTogether:${userId}`, 0);
  if (activeModal === "party") renderPartyModal();
};

const openFriendChat = userId => {
  selectedFriendId = userId;
  friendTab = "chat";
  friendChatSignature = "";
  friendChatLastId = "";
  partyFriendChatInput.value = "";
  partyFriendChatInput.style.height = "auto";
  partyFriendChatSend.disabled = true;
  send(`friendOpenChat:${userId}`, 0);
  if (activeModal === "party") renderPartyModal();
  window.setTimeout(() => partyFriendChatInput.focus({ preventScroll: true }), 40);
};

const closeFriendChat = () => {
  if (!selectedFriendId) return;
  selectedFriendId = "";
  friendChatSignature = "";
  friendChatLastId = "";
  send("friendCloseChat", 0);
  if (activeModal === "party") renderPartyModal();
};

const buildFriendInviteCard = invite => {
  const card = partyElement("div", "friend-card");
  const top = partyElement("div", "friend-card-top");
  top.appendChild(buildFriendAvatarNode(invite, 34));
  top.appendChild(partyElement("div", "friend-card-text", invite.text || ""));
  card.appendChild(top);
  const actions = partyElement("div", "friend-card-actions");
  actions.appendChild(partyButtonElement(invite.acceptLabel || friendLabel("accept"), "mini primary", `inviteAccept:${invite.id}`, () => {
    send(`friendInviteAccept:${invite.id}`, 0);
  }));
  actions.appendChild(partyButtonElement(invite.declineLabel || friendLabel("decline"), "mini", `inviteDecline:${invite.id}`, () => {
    send(`friendInviteDecline:${invite.id}`, 0);
  }));
  card.appendChild(actions);
  return card;
};

const buildFriendRequestCard = person => {
  const card = partyElement("div", "friend-card");
  const top = partyElement("div", "friend-card-top");
  top.appendChild(buildFriendAvatarNode(person, 34));
  top.appendChild(partyElement("div", "friend-card-text", person.acceptText || person.name || ""));
  card.appendChild(top);
  const actions = partyElement("div", "friend-card-actions");
  actions.appendChild(partyButtonElement(friendLabel("accept", "Accept"), "mini primary", `reqAccept:${person.userId}`, () => {
    send(`friendRequestAccept:${person.userId}`, 0);
  }));
  actions.appendChild(partyButtonElement(friendLabel("decline", "Decline"), "mini", `reqDecline:${person.userId}`, () => {
    send(`friendRequestDecline:${person.userId}`, 0);
  }));
  card.appendChild(actions);
  return card;
};

const buildFriendMovieCard = friend => {
  const content = partyElement("div", "friend-list-main");
  content.appendChild(buildFriendAvatarNode(friend, 32));
  const copy = partyElement("div", "friend-copy");
  copy.appendChild(partyElement("div", "picture-card-title", friend.watchingTitle));
  copy.appendChild(partyElement("div", "picture-card-detail", friend.cardText || friend.name || ""));
  content.appendChild(copy);
  appendFriendAction(content, friend);
  const card = buildPictureCard("button", friend.picture, content);
  card.type = "button";
  card.addEventListener("click", event => {
    event.stopPropagation();
    openFriendChat(friend.userId);
  });
  if (Number(friend.progress) >= 0) card.appendChild(friendProgressBar(friend.progress));
  return addFriendMenu(card, friend);
};

const buildFriendListRow = friend => {
  const row = partyElement("button", "friend-list-row");
  row.type = "button";
  row.addEventListener("click", event => {
    event.stopPropagation();
    openFriendChat(friend.userId);
  });
  const main = partyElement("div", "friend-list-main");
  const presence = friend.status === "watching" ? "watching" : friend.status === "online" ? "online" : "offline";
  main.appendChild(buildFriendAvatarNode(friend, 38, presence));
  const copy = partyElement("div", "friend-copy");
  copy.appendChild(partyElement("div", friend.status === "offline" ? "friend-name offline" : "friend-name", friend.name || ""));
  copy.appendChild(partyElement("div", friend.status === "watching" ? "friend-sub watching" : "friend-sub", friend.statusText || ""));
  if (friend.lastWatchedText) {
    copy.appendChild(partyElement("div", "friend-last", friend.lastWatchedText));
  }
  main.appendChild(copy);
  if (!appendFriendAction(main, friend) && currentFriends().pictures && friend.picture) {
    const image = partyElement("img", "friend-last-picture");
    image.alt = "";
    image.decoding = "sync";
    image.addEventListener("error", () => image.remove());
    image.src = friend.picture;
    main.appendChild(image);
  }
  row.appendChild(main);
  if (Number(friend.progress) >= 0) {
    row.appendChild(friendProgressBar(friend.progress));
  }
  return addFriendMenu(row, friend);
};

const renderFriendsList = friends => {
  const invites = normalizeItems(friends.invites);
  const requests = normalizeItems(friends.requests);
  const items = normalizeItems(friends.friends);
  const sig = JSON.stringify({ invites, requests, items, pictures: friends.pictures, labels: friends.labels || {} });
  if (sig === friendsListSignature) return;
  friendsListSignature = sig;
  const scrollTop = partyFriendsList.scrollTop;
  partyFriendsList.textContent = "";
  invites.forEach(inv => partyFriendsList.appendChild(buildFriendInviteCard(inv)));
  requests.forEach(req => partyFriendsList.appendChild(buildFriendRequestCard(req)));
  if (!items.length && !invites.length && !requests.length) {
    partyFriendsList.appendChild(partyElement("p", "party-note friend-empty-note", friendLabel("empty")));
    return;
  }
  const groups = [
    ["watching", friendLabel("groupWatching", "Watching")],
    ["online", friendLabel("groupOnline", "Online")],
    ["offline", friendLabel("groupOffline", "Offline")],
  ];
  groups.forEach(([key, title]) => {
    const group = items.filter(f => f.status === key);
    if (!group.length) return;
    partyFriendsList.appendChild(partyElement("div", "friend-group-label", `${title} · ${group.length}`));
    group.forEach(friend => partyFriendsList.appendChild(
      friends.pictures && friend.watchingTitle ? buildFriendMovieCard(friend) : buildFriendListRow(friend),
    ));
  });
  const hint = friendLabel("chatHint");
  if (hint) partyFriendsList.appendChild(partyElement("div", "friend-footer-hint", hint));
  partyFriendsList.scrollTop = scrollTop;
};

const renderFriendWatchingCard = friend => {
  if (!friend || !friend.watchingTitle) {
    partyFriendWatching.hidden = true;
    partyFriendWatching.textContent = "";
    return;
  }
  partyFriendWatching.hidden = false;
  partyFriendWatching.textContent = "";
  const copy = partyElement("div", "friend-watching-copy");
  copy.appendChild(partyElement("div", "friend-watching-kicker", friendLabel("watchingNow", "Watching now")));
  copy.appendChild(partyElement("div", "friend-watching-title", friend.watchingTitle));
  if (friend.partyLabel) {
    copy.appendChild(partyElement("div", "friend-sub", friend.partyLabel));
  }
  partyFriendWatching.appendChild(copy);
  if (friend.canAsk) {
    partyFriendWatching.appendChild(partyButtonElement(friendLabel("watchAlong", "Watch along"), "mini primary", `askChat:${friend.userId}`, () => {
      send(`friendWatchAlong:${friend.userId}`, 0);
    }));
  }
};

const buildTogetherList = (title, items, note) => {
  const section = partyElement("div", "friend-together-section");
  section.appendChild(partyElement("div", "friend-group-label", title));
  if (!items.length) section.appendChild(partyElement("p", "party-note", note));
  items.forEach(item => {
    const row = partyAction(partyElement("button", "friend-list-row"), `common:${item.key}`, () => {
      closeAndSendParty(`friendOpenCommon:${partyEncodeText(item.key)}`);
    });
    const main = partyElement("div", "friend-list-main");
    if (item.picture) {
      const image = partyElement("img", "friend-together-picture");
      image.alt = "";
      image.addEventListener("error", () => image.remove());
      image.src = item.picture;
      main.appendChild(image);
    }
    const copy = partyElement("div", "friend-copy");
    copy.appendChild(partyElement("div", "friend-name", item.title || ""));
    if (item.detail) copy.appendChild(partyElement("div", "friend-sub", item.detail));
    main.appendChild(copy);
    row.appendChild(main);
    section.appendChild(row);
  });
  return section;
};

const renderFriendTogether = (friends, friend) => {
  // Until the app has switched, this is still the page of the friend opened before.
  const together = friends.together && friends.together.userId === friend.userId ? friends.together : {};
  const signature = JSON.stringify([friend.userId, together]);
  if (signature === friendTogetherSignature) return;
  friendTogetherSignature = signature;
  const scrollTop = partyFriendTogether.scrollTop;
  partyFriendTogether.textContent = "";
  const time = partyElement("div", "friend-together-section");
  time.appendChild(partyElement("div", "friend-group-label", friendLabel("togetherTime")));
  time.appendChild(partyElement("div", "friend-together-time", together.time || "…"));
  (Array.isArray(together.titles) ? together.titles : []).forEach(title => time.appendChild(partyElement("div", "friend-sub", title)));
  partyFriendTogether.appendChild(time);
  partyFriendTogether.appendChild(buildTogetherList(friendLabel("sharedList"), normalizeItems(together.shared), friendLabel("sharedEmpty")));
  partyFriendTogether.appendChild(buildTogetherList(friendLabel("forBoth"), normalizeItems(together.forBoth), together.forBothNote || "…"));
  partyFriendTogether.scrollTop = scrollTop;
};

const renderFriendChatView = (friends, friend) => {
  const isTogether = friendTab === "together";
  partyFriendTabChat.textContent = friendLabel("tabChat", "Chat");
  partyFriendTabTogether.textContent = friendLabel("tabTogether", "Together");
  partyFriendTabChat.classList.toggle("selected", !isTogether);
  partyFriendTabTogether.classList.toggle("selected", isTogether);
  partyFriendTabIndicator.classList.toggle("chat", isTogether);
  partyFriendTogether.hidden = !isTogether;
  partyFriendChatViewport.hidden = isTogether;
  partyFriendChatComposer.hidden = isTogether;
  if (isTogether) {
    partyFriendWatching.hidden = true;
    renderFriendTogether(friends, friend);
    return;
  }
  renderFriendWatchingCard(friend);
  partyFriendOlderButton.textContent = friendLabel("chatOlder", "Older messages");
  partyFriendOlderWrap.hidden = !friends.chatHasOlder || friends.activeChatFriendId !== friend.userId;
  partyFriendChatEmptyTitle.textContent = friendLabel("chatEmpty");
  partyFriendChatInput.placeholder = friendLabel("chatPlaceholder", "Message");
  partyFriendChatSend.setAttribute("aria-label", friendLabel("chatSend", "Send"));
  // Until the app has switched chats, these are still the messages of the friend opened before.
  const chatReady = friends.activeChatFriendId === friend.userId;
  const messages = chatReady ? normalizeItems(friends.chatMessages) : [];
  const sig = JSON.stringify({ id: friend.userId, ready: chatReady, hasOlder: friends.chatHasOlder, messages, watching: friend.watchingTitle, canAsk: friend.canAsk });
  if (sig === friendChatSignature) return;
  friendChatSignature = sig;
  const wasAtBottom = friendChatLastId !== friend.userId ||
    (partyFriendChatScroll.scrollHeight - partyFriendChatScroll.scrollTop - partyFriendChatScroll.clientHeight) <= 32;
  partyFriendChatList.textContent = "";
  partyFriendChatEmpty.hidden = !chatReady || messages.length > 0;
  messages.forEach(msg => {
    const row = partyElement("div", msg.mine ? "party-chat-row mine starts-group ends-group" : "party-chat-row starts-group ends-group");
    if (msg.showTime && msg.time) {
      row.appendChild(partyElement("div", "party-chat-time", msg.time));
    }
    if (msg.mediaTitle) {
      const card = partyElement("div", "friend-rec-bubble");
      if (msg.mediaKicker) card.appendChild(partyElement("div", "friend-rec-kicker", msg.mediaKicker));
      const meta = partyElement("div", "friend-rec-meta");
      meta.appendChild(partyElement("div", "friend-rec-title", msg.mediaTitle));
      if (msg.mediaSubtitle) meta.appendChild(partyElement("div", "friend-sub", msg.mediaSubtitle));
      card.appendChild(meta);
      if (msg.body) card.appendChild(partyElement("div", "friend-rec-note", msg.body));
      row.appendChild(card);
    } else {
      const bubble = partyElement("div", msg.pending || msg.failed ? "party-chat-bubble pending" : "party-chat-bubble", msg.body || "");
      row.appendChild(bubble);
    }
    if (msg.failed) {
      const retry = partyAction(partyElement("button", "party-chat-failed", friendLabel("chatNotSent")), `fretry:${msg.key}`, () => {
        send(`friendChatRetry:${friend.userId}:${msg.key}`, 0);
      });
      row.appendChild(retry);
    } else if (msg.read) {
      row.appendChild(partyElement("div", "friend-chat-read", friendLabel("chatRead", "Read")));
    }
    partyFriendChatList.appendChild(row);
  });
  friendChatLastId = friend.userId;
  if (wasAtBottom) {
    partyFriendChatScroll.scrollTop = partyFriendChatScroll.scrollHeight;
  }
};

const renderRootTabs = friends => {
  const showRootTabs = Boolean(friends.available) && !selectedFriendId;
  partyRootTabs.hidden = !showRootTabs;
  if (!showRootTabs) return;
  const party = currentParty();
  const isParty = partyRootTab === "party";
  partyRootTabFriends.firstElementChild.textContent = friendLabel("tabFriends", "Friends");
  partyRootTabParty.firstElementChild.textContent = friendLabel("tabParty", "Watch party");
  partyRootTabFriends.classList.toggle("selected", !isParty);
  partyRootTabParty.classList.toggle("selected", isParty);
  partyRootTabIndicator.classList.toggle("chat", isParty);
  updatePartyBadge(partyRootFriendsBadge, Number(friends.badge) || 0);
  const unread = partyUnreadCount();
  updatePartyBadge(partyRootPartyBadge, unread);
  partyRootPartyLiveDot.hidden = !(Boolean(party.active) && unread === 0);
};

const partyPanelSignature = party => JSON.stringify({
  ...party,
  chat: null,
  friends: null,
  pollTitles: null,
  pillMessage: "",
  pillPinned: false,
  message: "",
  messageToken: 0,
  panelToken: 0,
  copied: partyCopiedUntil > Date.now(),
});

const renderPartyModal = () => {
  const party = currentParty();
  const friends = currentFriends();
  if (!friends.available) {
    partyRootTab = "party";
    selectedFriendId = "";
  }
  const activeFriend = selectedFriendId
    ? normalizeItems(friends.friends).find(f => f.userId === selectedFriendId) || null
    : null;
  if (selectedFriendId && !activeFriend) {
    selectedFriendId = "";
    send("friendCloseChat", 0);
  }
  const inFriendChat = Boolean(activeFriend) && partyRootTab === "friends";
  partyBackButton.hidden = !inFriendChat;
  partyHeaderInviteButton.hidden = !(inFriendChat && party.active);
  partyCloseButton.textContent = partyLabel("close", "Close");
  if (inFriendChat) {
    partyPanelTitle.textContent = activeFriend.name || "";
    const sub = activeFriend.statusText || "";
    partyPanelSubtitle.textContent = sub;
    partyPanelSubtitle.hidden = !sub;
    partyHeaderInviteButton.textContent = friendLabel("invite", "Invite");
  } else if (partyRootTab === "friends" && friends.available) {
    partyPanelTitle.textContent = friendLabel("panelTitle", "Friends & Watch Party");
    const onlineText = friendLabel("onlineCount");
    partyPanelSubtitle.textContent = onlineText;
    partyPanelSubtitle.hidden = !onlineText;
  } else {
    partyPanelTitle.textContent = partyLabel("title", "Watch party");
    partyPanelSubtitle.hidden = true;
    partyPanelSubtitle.textContent = "";
  }

  renderRootTabs(friends);

  const showFriends = Boolean(friends.available) && partyRootTab === "friends";
  partyFriendsView.hidden = !showFriends;
  partyFriendsList.hidden = !showFriends || inFriendChat;
  partyFriendChat.hidden = !showFriends || !inFriendChat;
  if (showFriends) {
    if (inFriendChat) renderFriendChatView(friends, activeFriend);
    else renderFriendsList(friends);
  }

  if (showFriends) {
    partyTabs.hidden = true;
    partyBody.hidden = true;
    pollPicker.hidden = true;
    partyChatBox.hidden = true;
    renderPartyChat(false);
    syncPartyChatVisible();
    return;
  }

  // Picking ends when the party is gone, has another host or got a poll meanwhile.
  if (pollPickerOpen && !(party.active && party.isHost && !hasPoll(party))) {
    closePollPicker();
    return;
  }
  renderPartyTabs();
  const chatTab = Boolean(party.active) && partyTab === "chat" && !pollPickerOpen;
  pollPicker.hidden = !pollPickerOpen;
  if (pollPickerOpen) {
    partyTabs.hidden = true;
    renderPollPicker(party);
  }
  partyBody.hidden = chatTab || pollPickerOpen;
  partyChatBox.hidden = !chatTab;
  renderPartyChat(chatTab);
  syncPartyChatVisible();
  const key = partyPanelSignature(party);
  if (key === partyPanelKey) return;
  partyPanelKey = key;
  const focusKey = document.activeElement && partyBody.contains(document.activeElement)
    ? document.activeElement.dataset.partyFocus
    : "";
  const scrollTop = partyBody.scrollTop;
  partyBody.textContent = "";
  partyBody.appendChild(party.active ? buildPartyContent(party) : buildPartyStart(party));
  partyBody.scrollTop = scrollTop;
  if (focusKey) {
    const target = Array.from(partyBody.querySelectorAll("[data-party-focus]"))
      .find(element => element.dataset.partyFocus === focusKey);
    if (target) target.focus({ preventScroll: true });
  }
};

const onPartyModalClosed = () => {
  send("partyModalOpen", 0);
  closeFriendMenu();
  pollPickerOpen = false;
  pollPickerList.textContent = "";
  friendTogetherSignature = "";
  if (selectedFriendId) {
    selectedFriendId = "";
    send("friendCloseChat", 0);
  }
  friendsListSignature = "";
  friendChatSignature = "";
  friendChatLastId = "";
  if (partyChatSentVisible) {
    partyChatSentVisible = false;
    send("partyChatVisible", 0);
  }
  resetPartyChatList();
  closePartyConfirm();
  partyPanelKey = "";
  partyKnownMemberIds = null;
};

const applyPartyControls = previous => {
  const party = currentParty();
  const before = previous && typeof previous === "object" ? previous : {};
  const message = String(party.message || "").trim();
  if ((Number(party.messageToken) || 0) !== (Number(before.messageToken) || 0) && message) {
    showPlayerToast(message, { icon: "icon-party", durationMs: partyMessageDurationMs });
  }
  if ((Number(party.panelToken) || 0) !== (Number(before.panelToken) || 0) && activeModal !== "party" && !state.isInPip) {
    openPlayerModal("party");
  }
  if (!party.active && before.active) closePartyConfirm();
};

partyModal.addEventListener("pointerdown", event => {
  if (!friendMenu.contains(event.target)) closeFriendMenu();
}, true);

partyFriendsList.addEventListener("scroll", closeFriendMenu, { passive: true });

window.addEventListener("resize", closeFriendMenu);

friendMenu.addEventListener("click", event => event.stopPropagation());

partyFriendTabChat.addEventListener("click", event => {
  event.stopPropagation();
  if (friendTab !== "chat") openFriendChat(selectedFriendId);
});

partyFriendTabTogether.addEventListener("click", event => {
  event.stopPropagation();
  if (friendTab !== "together") openFriendTogether(selectedFriendId);
});

pollFilter.addEventListener("input", () => renderPollPicker(currentParty()));

pollPickerCancel.addEventListener("click", event => {
  event.stopPropagation();
  closePollPicker();
});

pollPickerStart.addEventListener("click", event => {
  event.stopPropagation();
  if (pollChosen.length < pollMinTitles) return;
  send(`partyPollStart:${partyEncodeText(pollChosen.join("\n"))}`, 0);
  closePollPicker();
});

partyTabParty.addEventListener("click", event => {
  event.stopPropagation();
  setPartyTab("party");
});

partyTabChat.addEventListener("click", event => {
  event.stopPropagation();
  setPartyTab("chat");
});

partyRootTabFriends.addEventListener("click", event => {
  event.stopPropagation();
  partyRootTab = "friends";
  selectedFriendId = "";
  if (activeModal === "party") renderPartyModal();
});

partyRootTabParty.addEventListener("click", event => {
  event.stopPropagation();
  partyRootTab = "party";
  if (selectedFriendId) {
    selectedFriendId = "";
    send("friendCloseChat", 0);
  }
  if (partyUnreadCount() > 0) partyTab = "chat";
  if (activeModal === "party") renderPartyModal();
});

partyBackButton.addEventListener("click", event => {
  event.stopPropagation();
  closeFriendChat();
});

partyHeaderInviteButton.addEventListener("click", event => {
  event.stopPropagation();
  if (selectedFriendId) send(`friendInvite:${selectedFriendId}`, 0);
});

partyFriendOlderButton.addEventListener("click", event => {
  event.stopPropagation();
  if (selectedFriendId) send(`friendChatOlder:${selectedFriendId}`, 0);
});

const updateFriendChatComposer = () => {
  partyFriendChatInput.style.height = "auto";
  partyFriendChatInput.style.height = `${Math.min(partyFriendChatInput.scrollHeight, partyChatMaxInputHeight)}px`;
  partyFriendChatSend.disabled = !partyFriendChatInput.value.trim();
};

const sendFriendChatMessage = () => {
  const text = partyFriendChatInput.value.trim().slice(0, 1000);
  if (!text || !selectedFriendId) return;
  send(`friendChatSend:${selectedFriendId}:${partyEncodeText(text)}`, 0);
  partyFriendChatInput.value = "";
  updateFriendChatComposer();
  partyFriendChatInput.focus({ preventScroll: true });
};

partyFriendChatInput.addEventListener("input", () => {
  partyFriendChatSend.disabled = !partyFriendChatInput.value.trim();
  if (friendChatComposerFrame) return;
  friendChatComposerFrame = window.requestAnimationFrame(() => {
    friendChatComposerFrame = 0;
    updateFriendChatComposer();
  });
});

partyFriendChatInput.addEventListener("keydown", event => {
  if (event.key !== "Enter" || event.shiftKey || event.isComposing) return;
  event.preventDefault();
  sendFriendChatMessage();
});

partyFriendChatSend.addEventListener("click", event => {
  event.stopPropagation();
  sendFriendChatMessage();
});

partyChatInput.addEventListener("input", () => {
  partyChatSend.disabled = !partyChatInput.value.trim();
  if (partyChatComposerFrame) return;
  partyChatComposerFrame = window.requestAnimationFrame(() => {
    partyChatComposerFrame = 0;
    updatePartyChatComposer();
  });
});

partyChatInput.addEventListener("keydown", event => {
  if (event.key !== "Enter" || event.shiftKey || event.isComposing) return;
  event.preventDefault();
  sendPartyChatMessage();
});

partyChatSend.addEventListener("click", event => {
  event.stopPropagation();
  sendPartyChatMessage();
});

partyChatNew.addEventListener("click", event => {
  event.stopPropagation();
  partyChatNewBelow = false;
  updatePartyChatNewButton();
  scrollPartyChatToBottom(true);
});

partyChatScroll.addEventListener("scroll", () => {
  if (isPartyChatAtBottom()) partyChatNewBelow = false;
  updatePartyChatNewButton();
}, { passive: true });

partyChatViewport.addEventListener("click", event => {
  if (event.target.closest("button")) return;
  partyChatInput.blur();
});

if (window.ResizeObserver) {
  new ResizeObserver(() => {
    partyChatEmpty.classList.toggle("compact", partyChatViewport.clientHeight < partyChatCompactHeight);
  }).observe(partyChatViewport);
}

partyButton.addEventListener("click", event => {
  event.stopPropagation();
  noteChromeActivity(true);
  partyRootTab = currentFriends().available ? "friends" : "party";
  selectedFriendId = "";
  openPlayerModal("party");
});

partyPill.addEventListener("click", event => {
  event.stopPropagation();
  partyRootTab = "party";
  selectedFriendId = "";
  if (partyUnreadCount() > 0) partyTab = "chat";
  openPlayerModal("party");
});

partyCloseButton.addEventListener("click", event => {
  event.stopPropagation();
  closePlayerModal();
});

partyConfirm.addEventListener("click", event => {
  event.stopPropagation();
  if (event.target === partyConfirm) dismissPartyConfirm();
});

partyConfirmCancel.addEventListener("click", event => {
  event.stopPropagation();
  dismissPartyConfirm();
});

partyConfirmAccept.addEventListener("click", event => {
  event.stopPropagation();
  const handler = partyConfirmHandler;
  dismissPartyConfirm();
  if (handler) handler();
});
