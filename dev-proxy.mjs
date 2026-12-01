import http from "node:http";
import net from "node:net";

const PROXY_PORT = 8888;
const BACKEND_PORT = 8080;
const FRONTEND_PORT = 3000;

function isBackendPath(url = "/") {
  return (
    url.startsWith("/api/v1") ||
    url.startsWith("/actuator") ||
    url.startsWith("/swagger-ui") ||
    url.startsWith("/v3/api-docs")
  );
}

const server = http.createServer((req, res) => {
  const toBackend = isBackendPath(req.url);
  const targetPort = toBackend ? BACKEND_PORT : FRONTEND_PORT;

  const headers = { ...req.headers };

  if (toBackend) {
    if (!headers["x-forwarded-host"] && headers.host) {
      headers["x-forwarded-host"] = headers.host;
    }
    if (!headers["x-forwarded-proto"]) {
      headers["x-forwarded-proto"] = "https";
    }
  } else {
    const originalHost = headers.host;
    headers.host = `localhost:${FRONTEND_PORT}`;

    if (req.url?.startsWith("/_next")) {
      // Avoid Next.js 16 dev cross-origin block on /_next/static/* and /_next/hmr
      delete headers.origin;
      delete headers["x-forwarded-host"];
      delete headers["x-forwarded-proto"];
      delete headers["if-none-match"];
      delete headers["if-modified-since"];
      if (headers.referer && originalHost) {
        headers.referer = headers.referer.replace(
          `https://${originalHost}`,
          `http://localhost:${FRONTEND_PORT}`
        );
      }
    } else {
      if (!headers["x-forwarded-host"] && originalHost) {
        headers["x-forwarded-host"] = originalHost;
      }
      if (!headers["x-forwarded-proto"]) {
        headers["x-forwarded-proto"] = "https";
      }
    }
  }

  const proxyReq = http.request(
    {
      hostname: "127.0.0.1",
      port: targetPort,
      path: req.url,
      method: req.method,
      headers,
    },
    (proxyRes) => {
      res.writeHead(proxyRes.statusCode || 502, proxyRes.headers);
      proxyRes.pipe(res, { end: true });
    }
  );

  proxyReq.on("error", (err) => {
    if (!res.headersSent) {
      res.writeHead(502, { "Content-Type": "application/json" });
    }
    res.end(
      JSON.stringify({
        error: "Bad Gateway",
        targetPort,
        message: err.message,
      })
    );
  });

  req.pipe(proxyReq, { end: true });
});

// Support WebSocket upgrade (e.g., Next.js Turbopack HMR /_next/hmr)
server.on("upgrade", (req, socket, head) => {
  const targetPort = isBackendPath(req.url) ? BACKEND_PORT : FRONTEND_PORT;
  const upstreamSocket = net.connect(targetPort, "127.0.0.1", () => {
    const reqHeaders = { ...req.headers };
    if (!isBackendPath(req.url)) {
      reqHeaders.host = `localhost:${FRONTEND_PORT}`;
      delete reqHeaders.origin;
    }
    let raw = `${req.method} ${req.url} HTTP/${req.httpVersion}\r\n`;
    for (const [k, v] of Object.entries(reqHeaders)) {
      if (v !== undefined) {
        if (Array.isArray(v)) {
          for (const item of v) raw += `${k}: ${item}\r\n`;
        } else {
          raw += `${k}: ${v}\r\n`;
        }
      }
    }
    raw += "\r\n";
    upstreamSocket.write(raw);
    if (head && head.length) upstreamSocket.write(head);
    upstreamSocket.pipe(socket);
    socket.pipe(upstreamSocket);
  });

  upstreamSocket.on("error", () => socket.destroy());
  socket.on("error", () => upstreamSocket.destroy());
});

server.listen(PROXY_PORT, "127.0.0.1", () => {
  console.log(
    `Dev reverse proxy listening on http://127.0.0.1:${PROXY_PORT} -> backend:${BACKEND_PORT} (/api/v1,/actuator,/swagger-ui,/v3/api-docs) | frontend:${FRONTEND_PORT} (/*)`
  );
});
