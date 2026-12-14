// Module scripts have no document.currentScript. Webpack's automatic path
// can pick a proxy-injected script instead, so resolve Wasm beside index.html.
config.output.publicPath = "./";
