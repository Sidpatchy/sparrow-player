// Keep a recovery action available even if the WebAssembly renderer fails.
(() => {
  let shown = false;
  const loading = document.getElementById("sparrow-loading");
  function retryButton() {
    const retry = document.createElement("button");
    retry.textContent = "Retry";
    retry.style.cssText = "background:#E1865B;color:#191B40;border:0;border-radius:6px;padding:12px;font:600 16px SparrowInter,system-ui";
    retry.onclick = () => location.reload();
    return retry;
  }
  const slow = setTimeout(() => {
    if (!loading?.isConnected) return;
    loading.querySelector("p").textContent = "Still loading… the first visit may take longer on a slow connection.";
    loading.append(retryButton());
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
    panel.style.cssText = "position:fixed;inset:0;z-index:2147483647;background:#191B40;color:#FFF9F0;display:grid;place-content:center;padding:24px;font:16px SparrowInter,system-ui;text-align:center";
    const title = document.createElement("h2");
    title.textContent = "Sparrow couldn't display the player";
    const description = document.createElement("p");
    description.textContent = message;
    panel.append(title, description, retryButton());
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
