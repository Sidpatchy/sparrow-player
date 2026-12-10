// Real editing controls, kept in the DOM for native selection, IME and autofill.
globalThis.sparrowTextEntry = (() => {
  let serial = 0;
  let layerSerial = 0;
  const layers = [];
  const refreshLayer = root => {
    const covered = root.sparrowLayer !== (layers.at(-1) || 0);
    if (covered && root.contains(document.activeElement)) document.activeElement.blur();
    root.hidden = covered;
  };
  const refreshLayers = () => document.querySelectorAll(".sparrow-entry:not(form .sparrow-entry)").forEach(refreshLayer);
  function openLayer() {
    const layer = ++layerSerial;
    layers.push(layer);
    refreshLayers();
    return layer;
  }
  function closeLayer(layer) {
    const index = layers.indexOf(layer);
    if (index !== -1) layers.splice(index, 1);
    refreshLayers();
    return layers.at(-1) || 0;
  }
  function focusField(root) {
    if (root && !root.hidden && !root.sparrowEntry.control.disabled) root.sparrowEntry.control.focus();
  }
  function focusCanvas(root) {
    if (!root.contains(document.activeElement)) return;
    const container = root.parentElement?.parentElement?.parentElement;
    const canvas = container?.firstElementChild?.shadowRoot?.querySelector("canvas");
    canvas?.focus({preventScroll: true});
  }
  const element = (tag, className, text) => {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text != null) node.textContent = text;
    return node;
  };
  const configure = (control, kind) => {
    control.type = kind === "NewPassword" || kind === "Password" || kind === "Token" ? "password" :
      kind === "Url" ? "url" : kind === "Email" ? "email" : kind === "Search" ? "search" : "text";
    control.autocomplete = {
      Username: "username", NewPassword: "new-password", Password: "current-password",
      Email: "email", Url: "url", SetupCode: "one-time-code"
    }[kind] || "off";
    control.inputMode = kind === "Number" ? "numeric" : kind === "Url" ? "url" :
      kind === "Email" ? "email" : kind === "Search" ? "search" : "text";
    control.enterKeyHint = kind === "Search" ? "search" : control.type === "password" ? "go" : "";
    control.autocapitalize = kind === "Text" || kind === "Search" ? "sentences" : "none";
    control.spellcheck = kind === "Text" || kind === "Search";
    control.style.webkitTextSecurity = kind === "SetupCode" ? "disc" : "";
  };
  function mountField(root, field, label, kind, multiline, placeholder, onValue, onFocus, onSubmit, onTab, layer) {
    root.className = "sparrow-entry" + (kind === "Search" ? " search" : "");
    const box = element("fieldset");
    const legend = element("legend", "", label);
    legend.setAttribute("aria-hidden", "true");
    const caption = element("label", "", label);
    const control = element(multiline ? "textarea" : "input");
    control.id = `sparrow-field-${++serial}`;
    control.name = field;
    control.dataset.sparrowField = field;
    if (kind === "Search") control.setAttribute("aria-label", label);
    caption.htmlFor = control.id;
    configure(control, kind);
    // A whitespace placeholder allows :placeholder-shown to track silent autofill.
    control.placeholder = placeholder || " ";
    box.append(legend, caption, control);
    root.append(box);
    root.sparrowEntry = { control, legend, caption, box, composing: false };
    root.sparrowLayer = layer;
    if (onTab) refreshLayer(root);
    const changed = () => {
      if (field === "release-year" && !root.sparrowEntry.composing) {
        const year = control.value.replace(/[^\p{Nd}]/gu, "").slice(0, 4);
        if (year !== control.value) control.value = year;
      }
      root.dataset.filled = String(control.value !== "");
      if (!root.sparrowEntry.composing) onValue(control.value);
    };
    control.addEventListener("compositionstart", () => { root.sparrowEntry.composing = true; });
    control.addEventListener("compositionend", () => {
      root.sparrowEntry.composing = false;
      changed();
    });
    control.addEventListener("input", changed);
    control.addEventListener("change", changed);
    control.addEventListener("focus", () => {
      if (!root.closest("form")) root.parentElement?.classList.add("sparrow-entry-keep-focus");
      onFocus(true);
    });
    control.addEventListener("blur", () => {
      root.parentElement?.classList.remove("sparrow-entry-keep-focus");
      onFocus(false);
    });
    control.addEventListener("keydown", event => {
      if (event.key === "Tab" && !event.ctrlKey && !event.altKey && !event.metaKey &&
          !event.isComposing && !root.sparrowEntry.composing && onTab) {
        if (onTab(event.shiftKey)) {
          event.preventDefault();
          focusCanvas(root);
        }
        return;
      }
      if (event.key === "Enter" && !event.isComposing && !root.sparrowEntry.composing && onSubmit) {
        event.preventDefault();
        onSubmit();
      }
    });
    return control;
  }
  function updateField(root, value, label, enabled, accent, outline, placeholder) {
    const entry = root.sparrowEntry;
    if (!entry.composing && entry.control.value !== value) entry.control.value = value;
    entry.control.disabled = !enabled;
    entry.control.placeholder = placeholder || " ";
    if (entry.legend.textContent !== label) {
      entry.legend.textContent = label;
      entry.caption.textContent = label;
    }
    root.dataset.filled = String(entry.control.value !== "");
    root.style.setProperty("--accent", accent);
    root.style.setProperty("--outline", outline);
  }
  function mountLogin(root, initialServer, initialUser, initialApiKey, onServer, onLogin, onOidc, onCancel) {
    root.className = "sparrow-login";
    const form = element("form");
    form.id = "sparrow-sign-in";
    form.method = "post";
    form.autocomplete = "on";
    const logo = element("div", "logo");
    logo.setAttribute("aria-hidden", "true");
    // Material library_music symbol, matching the Compose login header.
    logo.innerHTML = '<svg viewBox="0 -960 960 960" width="42" height="42" fill="currentColor"><path d="M500-360q42 0 71-29t29-71v-220h80q17 0 28.5-11.5T720-720q0-17-11.5-28.5T680-760h-80q-17 0-28.5 11.5T560-720v180q-13-10-28-15t-32-5q-42 0-71 29t-29 71q0 42 29 71t71 29ZM320-240q-33 0-56.5-23.5T240-320v-480q0-33 23.5-56.5T320-880h480q33 0 56.5 23.5T880-800v480q0 33-23.5 56.5T800-240H320Zm0-80h480v-480H320v480ZM160-80q-33 0-56.5-23.5T80-160v-520q0-17 11.5-28.5T120-720q17 0 28.5 11.5T160-680v520h520q17 0 28.5 11.5T720-120q0 17-11.5 28.5T680-80H160Zm160-720v480-480Z"/></svg>';
    const title = element("h1", "", "Sparrow");
    const intro = element("p");
    const transport = element("p", "detail",
      "HTTP browser access requires signing in again after reload. Offline downloads require HTTPS.");
    const instructions = element("p", "detail",
      "Create the first administrator. Find the one-time setup code in the Sparrow server console.");
    const entry = (id, label, kind, changed = () => {}) => {
      const field = element("div");
      const input = mountField(field, id, label, kind, false, "", value => {
        changed(value);
        checkIncomplete();
      }, () => {}, null);
      return { field, input };
    };
    const server = entry("server-url", "Server URL", "Url", value => {
      code.input.value = "";
      code.field.dataset.filled = "false";
      onServer(value);
    });
    const code = entry("setup-code", "Setup code", "SetupCode");
    const user = entry("login-username", "Username", "Username");
    const password = entry("login-password", "Password", "Password");
    server.input.name = "server";
    code.input.name = "setupCode";
    user.input.name = "username";
    password.input.name = "password";
    server.input.value = initialServer;
    user.input.value = initialUser;
    const choice = element("label", "api-choice");
    const api = element("input");
    api.type = "checkbox";
    api.checked = initialApiKey;
    choice.append(api, document.createTextNode("Use API key"));
    const submit = element("button", "", "Sign in");
    submit.type = "submit";
    const oidc = element("button", "", "Sign in with Authentik");
    oidc.type = "button";
    const device = element("p", "detail");
    const deviceButton = element("button", "", "Open Authentik");
    deviceButton.type = "button";
    const progress = element("progress");
    const cancel = element("button", "", "Cancel");
    cancel.type = "button";
    const error = element("p", "error");
    error.setAttribute("role", "alert");
    let setup = false;
    let busy = false;
    let verificationUrl = "";
    function checkIncomplete() {
      submit.dataset.incomplete = String(!server.input.value || !password.input.value ||
        ((!api.checked || setup) && !user.input.value) ||
        (setup && (!code.input.value || password.input.value.length < 8)));
    }
    function mode() {
      const token = !setup && api.checked;
      const caption = setup ? "Administrator username" : token ? "Username (optional)" : "Username";
      user.field.sparrowEntry.caption.textContent = caption;
      user.field.sparrowEntry.legend.textContent = caption;
      user.input.required = !token;
      const secretLabel = token ? "API key" : "Password";
      password.field.sparrowEntry.caption.textContent = secretLabel;
      password.field.sparrowEntry.legend.textContent = secretLabel;
      configure(password.input, token ? "Token" : setup ? "NewPassword" : "Password");
      password.input.name = token ? "apiKey" : "password";
      password.input.dataset.sparrowField = token ? "login-api-key" : "login-password";
      password.input.minLength = setup ? 8 : 1;
      code.input.required = setup;
      code.input.disabled = !setup || busy;
      checkIncomplete();
    }
    form.addEventListener("submit", event => {
      event.preventDefault();
      if (busy) return;
      // Safari can retain the keyboard's shifted visual viewport when a focused
      // native password field is removed during the transition to the player.
      if (form.contains(document.activeElement)) document.activeElement.blur();
      onLogin(server.input.value, user.input.value, password.input.value, code.input.value, !setup && api.checked);
    });
    api.addEventListener("change", mode);
    oidc.addEventListener("click", () => { if (!busy && server.input.reportValidity()) onOidc(server.input.value); });
    cancel.addEventListener("click", onCancel);
    deviceButton.addEventListener("click", () => { if (verificationUrl) window.open(verificationUrl, "_blank", "noopener"); });
    server.input.required = true;
    password.input.required = true;
    form.append(logo, title, intro, transport, server.field, instructions, code.field, user.field,
      password.field, choice, submit, oidc, device, deviceButton, progress, cancel, error);
    root.append(form);
    const revealFocused = () => {
      const active = document.activeElement;
      if (active && form.contains(active) && active.matches("input, textarea"))
        active.scrollIntoView({block: "nearest", inline: "nearest"});
    };
    const viewportObserver = new ResizeObserver(revealFocused);
    viewportObserver.observe(root);
    root.sparrowDispose = () => {
      if (form.contains(document.activeElement)) document.activeElement.blur();
      viewportObserver.disconnect();
    };
    root.sparrowLogin = ({ required, pending, secure, accent, outline, message, deviceCode, deviceUrl }) => {
      setup = required;
      busy = pending;
      verificationUrl = deviceUrl;
      root.style.setProperty("--accent", accent);
      root.style.setProperty("--outline", outline);
      intro.textContent = setup ? "Set up your music server" : "Connect to your music server";
      form.setAttribute("aria-label", intro.textContent);
      transport.hidden = secure;
      instructions.hidden = code.field.hidden = !setup;
      choice.hidden = oidc.hidden = setup;
      submit.textContent = setup ? "Create administrator" : "Sign in";
      for (const entry of [server, code, user, password]) {
        entry.field.dataset.filled = String(entry.input.value !== "");
        entry.input.disabled = busy;
      }
      api.disabled = submit.disabled = oidc.disabled = busy;
      mode();
      progress.hidden = cancel.hidden = !busy;
      device.hidden = deviceButton.hidden = !deviceCode;
      device.textContent = deviceCode ? `Enter code ${deviceCode} in your browser` : "";
      error.hidden = !message;
      error.textContent = message || "";
    };
  }
  function resizeViewport() {
    const viewport = window.visualViewport;
    if (!viewport) return;
    const adjust = () => {
      const height = Math.round(viewport.height);
      if (viewport.scale !== 1 || height <= 0 || document.body.style.height === `${height}px`) return false;
      document.body.style.height = `${height}px`;
      requestAnimationFrame(() => {
        const active = document.activeElement;
        if (active?.matches(".sparrow-login input, .sparrow-login textarea"))
          active.scrollIntoView({block: "nearest", inline: "nearest"});
      });
      return true;
    };
    // Compose sizes its drawing buffer on window.resize. iOS keyboard events
    // can resize only the visual viewport. Rebuild once the animation settles.
    let settled;
    const visualResize = () => {
      clearTimeout(settled);
      settled = setTimeout(() => {
        if (adjust()) window.dispatchEvent(new Event("resize"));
      }, 100);
    };
    viewport.addEventListener("resize", visualResize);
    viewport.addEventListener("scroll", visualResize);
    window.addEventListener("resize", adjust);
    adjust();
  }
  return { mountField, updateField, mountLogin, resizeViewport, openLayer, closeLayer, focusField, focusCanvas };
})();
