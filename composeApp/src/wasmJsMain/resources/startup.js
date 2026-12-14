// Keep a recovery action available even if the WebAssembly renderer fails.
(() => {
  let shown = false;
  const loading = document.getElementById("sparrow-loading");
  const slow = setTimeout(() => {
    if (!loading?.isConnected) return;
    loading.querySelector("p").textContent = "Still loading… the first visit may take longer on a slow connection.";
    const retry = document.createElement("button");
    retry.textContent = "Retry";
    retry.style.cssText = "background:#e5a00d;color:#111;border:0;border-radius:6px;padding:12px;font:600 16px system-ui";
    retry.onclick = () => location.reload();
    loading.append(retry);
  }, 15000);
  globalThis.sparrowStartupReady = () => {
    clearTimeout(slow);
    loading?.remove();
  };
  function recover(message) {
    if (shown) return;
    shown = true;
    globalThis.sparrowStartupReady();
    const panel = document.createElement("section");
    panel.setAttribute("role", "alert");
    panel.style.cssText = "position:fixed;inset:0;z-index:2147483647;background:#111;color:white;display:grid;place-content:center;padding:24px;font:16px system-ui;text-align:center";
    const title = document.createElement("h2");
    title.textContent = "Sparrow couldn't display the player";
    const description = document.createElement("p");
    description.textContent = message;
    const retry = document.createElement("button");
    retry.textContent = "Retry";
    retry.style.cssText = "background:#e5a00d;color:#111;border:0;border-radius:6px;padding:12px;font:600 16px system-ui";
    retry.onclick = () => location.reload();
    panel.append(title, description, retry);
    document.body.append(panel);
  }
  const playerRoot = new URL(".", document.baseURI).href;
  window.addEventListener("error", event => {
    // A blocked analytics script added by a reverse proxy isn't a player failure.
    if (event.error || (event.target?.tagName === "SCRIPT" && event.target.src.startsWith(playerRoot)))
      recover("The player stopped unexpectedly. Reload to reconnect.");
  }, true);
  window.addEventListener("webglcontextlost", () =>
    recover("The browser lost its graphics context. Reload to reconnect."), true);
  window.addEventListener("unhandledrejection", event => {
    if (event.reason instanceof WebAssembly.RuntimeError)
      recover("The player stopped unexpectedly. Reload to reconnect.");
  });
})();
