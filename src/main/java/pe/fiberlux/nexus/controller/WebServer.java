package pe.fiberlux.nexus.controller;

import com.sun.net.httpserver.*;
import pe.fiberlux.nexus.dao.Store;
import pe.fiberlux.nexus.service.*;
import pe.fiberlux.nexus.model.Database.User;
import pe.fiberlux.nexus.util.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Controller HTTP MVC: valida autenticación, trazabilidad MDC, métricas y delega negocio a Service. */
public final class WebServer implements HttpHandler {
 private final Store db;
 private final HttpServer server;
 private final AuthService auth;
 private final TicketService tickets;
 private final UserService users;
 private final ReportService reports;
 private final NotificationService notifications;
 private final MonitoringService monitoring;
 private final MaintenanceScheduler scheduler;
 private final Path storageDir;
 private final String bindHost;
 private final long maintenanceIntervalSec;
 private final Map<String, Deque<Long>> attempts = new ConcurrentHashMap<>();

 public WebServer(Store db, int port, Path dataDir) throws IOException {
  this(db, port, dataDir, Env.loadDefault());
 }

 public WebServer(Store db, int port, Path dataDir, Env env) throws IOException {
  this.db = db;
  this.auth = new AuthService(db);
  this.tickets = new TicketService(db, dataDir, env);
  this.users = new UserService(db);
  this.reports = new ReportService(db);
  this.notifications = new NotificationService(db);
  this.monitoring = new MonitoringService();
  this.scheduler = new MaintenanceScheduler(db, auth, monitoring);
  this.storageDir = tickets.getAttachmentPath();
  this.bindHost = env.get("SERVER_HOST", "127.0.0.1");
  this.maintenanceIntervalSec = parseLong(env.get("MAINTENANCE_INTERVAL_SEC", "300"), 300);
  this.server = HttpServer.create(new InetSocketAddress(bindHost, port), 0);
  this.server.createContext("/", this);
  this.server.setExecutor(Executors.newFixedThreadPool(16));
 }

 public WebServer(Store db, int port, Path uploadDir, Path backupDir) throws IOException {
  this.db = db;
  this.auth = new AuthService(db);
  this.tickets = new TicketService(db, uploadDir, backupDir);
  this.users = new UserService(db);
  this.reports = new ReportService(db);
  this.notifications = new NotificationService(db);
  this.monitoring = new MonitoringService();
  this.scheduler = new MaintenanceScheduler(db, auth, monitoring);
  this.storageDir = tickets.getAttachmentPath();
  this.bindHost = "127.0.0.1";
  this.maintenanceIntervalSec = 300;
  this.server = HttpServer.create(new InetSocketAddress(bindHost, port), 0);
  this.server.createContext("/", this);
  this.server.setExecutor(Executors.newFixedThreadPool(16));
 }

 private static long parseLong(String val, long fallback) {
  try {
   return Long.parseLong(val.trim());
  } catch (Exception e) {
   return fallback;
  }
 }

 public void start() {
  server.start();
  scheduler.start(maintenanceIntervalSec);
  Integrations.info("NexusDesk listo en http://" + bindHost + ":" + server.getAddress().getPort());
 }

 public void stop() {
  scheduler.stop();
  server.stop(0);
 }

 public int port() {
  return server.getAddress().getPort();
 }

 public TicketService ticketService() {
  return tickets;
 }

 public MonitoringService monitoringService() {
  return monitoring;
 }

 public MaintenanceScheduler maintenanceScheduler() {
  return scheduler;
 }

 @Override
 public void handle(HttpExchange ex) throws IOException {
  long startNs = System.nanoTime();
  String requestId = UUID.randomUUID().toString().substring(0, 8);
  String path = ex.getRequestURI().getPath();
  String method = ex.getRequestMethod();
  String ip = ex.getRemoteAddress() != null && ex.getRemoteAddress().getAddress() != null
    ? ex.getRemoteAddress().getAddress().getHostAddress() : "unknown";
  AtomicInteger statusCode = new AtomicInteger(500);

  Integrations.setMdc("requestId", requestId);
  Integrations.setMdc("ip", ip);
  Integrations.setMdc("method", method);
  Integrations.setMdc("path", path == null ? "" : path);

  try {
   if (path == null || path.contains("..") || path.indexOf('\0') >= 0) {
    throw new Errors.HttpError(400, "Ruta inválida");
   }
   if (!path.startsWith("/api/")) {
    statusCode.set(staticFile(ex, path));
    return;
   }
   String origin = ex.getRequestHeaders().getFirst("Origin");
   String host = ex.getRequestHeaders().getFirst("Host");
   if (origin != null && (host == null || (!origin.equals("http://" + host) && !origin.equals("https://" + host)))) {
    throw new Errors.HttpError(403, "Origen no autorizado");
   }
   if (method.equals("OPTIONS")) throw new Errors.HttpError(405, "Método no habilitado");

   if (method.equals("GET") && path.equals("/api/health")) {
    Map<String, Object> h = monitoring.health(db, storageDir);
    int code = "UP".equals(h.get("status")) ? 200 : 503;
    json(ex, code, h);
    statusCode.set(code);
    return;
   }
   if (method.equals("GET") && path.equals("/api/metrics")) {
    String prom = monitoring.prometheusMetrics(db, auth, storageDir);
    byte[] bytes = prom.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
    ex.getResponseHeaders().set("Cache-Control", "no-store");
    ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
    ex.sendResponseHeaders(200, bytes.length);
    try (OutputStream out = ex.getResponseBody()) {
     out.write(bytes);
    }
    statusCode.set(200);
    return;
   }

   String token = cookie(ex, "NEXUS_SESSION");
   AuthService.Session session = auth.session(token);
   Map<String, Object> body = Map.of();
   boolean mutating = method.equals("POST") || method.equals("PATCH") || method.equals("PUT") || method.equals("DELETE");
   if (mutating) {
    if (!path.equals("/api/auth/login")) {
     if (session == null) throw new Errors.HttpError(401, "Inicie sesión");
     String csrf = ex.getRequestHeaders().getFirst("X-CSRF-Token");
     if (csrf == null || !csrf.equals(session.csrf())) {
      Integrations.warn("Solicitud mutante bloqueada por CSRF inválido en " + path);
      throw new Errors.HttpError(403, "Token CSRF ausente o inválido");
     }
    }
    byte[] raw = ex.getRequestBody().readNBytes(3_500_001);
    if (raw.length > 3_500_000) throw new Errors.HttpError(413, "Solicitud demasiado grande");
    String rawText = new String(raw, StandardCharsets.UTF_8);
    if (!rawText.isBlank()) body = Json.object(rawText);
   }

   if (method.equals("POST") && path.equals("/api/auth/login")) {
    limitLogin(ex);
    try {
     AuthService.Session s = auth.login(Json.str(body, "correo"), Json.str(body, "password"));
     monitoring.recordLoginSuccess();
     Integrations.setMdc("userId", String.valueOf(s.userId()));
     ex.getResponseHeaders().add("Set-Cookie", "NEXUS_SESSION=" + s.token() + "; Path=/; HttpOnly; SameSite=Lax" + ("true".equalsIgnoreCase(System.getenv("NEXUSDESK_SECURE_COOKIE")) ? "; Secure" : ""));
     json(ex, 200, M.of("data", AuthService.publicUser(auth.user(s)), "csrf", s.csrf()));
     statusCode.set(200);
     return;
    } catch (Errors.HttpError err) {
     if (err.status == 401) monitoring.recordLoginFailure();
     throw err;
    }
   }

   User actor = auth.user(session);
   Integrations.setMdc("userId", String.valueOf(actor.id));

   if (method.equals("POST") && path.equals("/api/auth/logout")) {
    auth.logout(token);
    ex.getResponseHeaders().add("Set-Cookie", "NEXUS_SESSION=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax");
    json(ex, 200, M.of("ok", true));
    statusCode.set(200);
    return;
   }
   if (method.equals("GET") && path.equals("/api/me")) {
    json(ex, 200, M.of("data", AuthService.publicUser(actor), "csrf", session.csrf()));
    statusCode.set(200);
    return;
   }
   if (method.equals("GET") && path.equals("/api/dashboard")) {
    json(ex, 200, M.of("data", reports.dashboard(actor)));
    statusCode.set(200);
    return;
   }
   if (method.equals("GET") && path.equals("/api/monitoring/summary")) {
    AuthService.role(actor, "ADMINISTRADOR", "TECNICO");
    json(ex, 200, M.of("data", monitoring.summary(db, auth, storageDir)));
    statusCode.set(200);
    return;
   }
   if (method.equals("POST") && path.equals("/api/maintenance/run")) {
    AuthService.role(actor, "ADMINISTRADOR");
    json(ex, 200, M.of("data", scheduler.runCycle()));
    statusCode.set(200);
    return;
   }
   if (method.equals("GET") && path.equals("/api/notificaciones")) {
    json(ex, 200, M.of("data", notifications.listForUser(actor)));
    statusCode.set(200);
    return;
   }
   if (method.equals("POST") && path.equals("/api/notificaciones/leer")) {
    Integer notifId = body.get("id") instanceof Number n ? n.intValue() : null;
    json(ex, 200, M.of("data", notifications.markRead(actor, notifId)));
    statusCode.set(200);
    return;
   }
   if (method.equals("GET") && path.equals("/api/tecnicos")) {
    json(ex, 200, M.of("data", tickets.technicians()));
    statusCode.set(200);
    return;
   }
   if (method.equals("GET") && path.equals("/api/clientes")) {
    AuthService.role(actor, "ADMINISTRADOR");
    json(ex, 200, M.of("data", tickets.clients()));
    statusCode.set(200);
    return;
   }
   if (method.equals("GET") && path.equals("/api/tickets/next-circuit")) {
    AuthService.role(actor, "CLIENTE", "ADMINISTRADOR");
    json(ex, 200, M.of("data", tickets.previewNextCircuit()));
    statusCode.set(200);
    return;
   }
   if (path.equals("/api/tickets")) {
    if (method.equals("GET")) {
     Map<String, String> q = query(ex.getRequestURI().getRawQuery());
     json(ex, 200, M.of("data", tickets.list(actor, q.getOrDefault("q", ""), q.getOrDefault("estado", ""), q.getOrDefault("prioridad", ""), q.getOrDefault("categoria", ""), q.getOrDefault("tipo", ""))));
     statusCode.set(200);
     return;
    }
    if (method.equals("POST")) {
     json(ex, 201, M.of("data", tickets.create(actor, body)));
     statusCode.set(201);
     return;
    }
   }
   if (path.equals("/api/usuarios")) {
    if (method.equals("GET")) { json(ex, 200, M.of("data", users.list(actor))); statusCode.set(200); return; }
    if (method.equals("POST")) { json(ex, 201, M.of("data", users.create(actor, body))); statusCode.set(201); return; }
   }
   if (path.startsWith("/api/usuarios/") && method.equals("PATCH")) {
    int id = idPart(path, 3);
    json(ex, 200, M.of("data", users.update(actor, id, body)));
    statusCode.set(200);
    return;
   }
   if (method.equals("GET") && path.equals("/api/reportes/sla")) {
    Map<String, String> q = query(ex.getRequestURI().getRawQuery());
    json(ex, 200, M.of("data", reports.slaReport(actor, q.getOrDefault("tecnico", "todos"), q.getOrDefault("periodo", "mes"))));
    statusCode.set(200);
    return;
   }
   if (method.equals("GET") && path.equals("/api/reportes/exportar")) {
    Map<String, String> q = query(ex.getRequestURI().getRawQuery());
    String type = q.getOrDefault("formato", "pdf");
    Map<String, Object> r = reports.slaReport(actor, q.getOrDefault("tecnico", "todos"), q.getOrDefault("periodo", "mes"));
    List<List<String>> rows = new ArrayList<>();
    rows.add(List.of("Código", "Tipo", "Fecha", "Cliente", "Categoría", "Prioridad", "Técnico", "Estado", "SLA", "Calificación"));
    List<String> lines = new ArrayList<>();
    lines.add("Tickets: " + r.get("total") + " | Resueltos: " + r.get("resueltos") + " | Cumplimiento: " + r.get("porcentaje") + "% | CSAT: " + r.get("promedioSatisfaccion") + "/5");
    lines.add("Codigo       Tipo        Categoria       Prioridad  Estado        SLA        CSAT");
    for (Object obj : (List<?>) r.get("filas")) {
     Map<?, ?> t = (Map<?, ?>) obj;
     List<String> row = new ArrayList<>();
     for (String key : List.of("codigo", "tipo", "fecha", "cliente", "categoria", "prioridad", "tecnico", "estado", "sla")) {
      row.add(String.valueOf(t.get(key)));
     }
     Object cal = t.get("calificacion");
     row.add(cal == null ? "-" : cal + "/5");
     rows.add(row);
     lines.add(row.get(0) + "   " + row.get(1) + "   " + row.get(4) + "   " + row.get(5) + "   " + row.get(7) + "   " + row.get(8) + "   " + row.get(9));
    }
    switch (type) {
     case "xlsx" -> binary(ex, 200, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "reporte_sla.xlsx", Exports.xlsx(rows), false);
     case "csv" -> binary(ex, 200, "text/csv; charset=utf-8", "reporte_sla.csv", Exports.csv(rows), false);
     case "pdf" -> binary(ex, 200, "application/pdf", "reporte_sla.pdf", Exports.pdf("REPORTE DE CUMPLIMIENTO SLA", lines), false);
     default -> throw new Errors.HttpError(400, "Formato no permitido");
    }
    statusCode.set(200);
    return;
   }
   if (path.startsWith("/api/adjuntos/") && method.equals("GET")) {
    int id = idPart(path, 3);
    byte[] bytes = tickets.attachment(actor, id);
    binary(ex, 200, tickets.mimeOf(id), tickets.fileNameOf(id), bytes, true);
    statusCode.set(200);
    return;
   }
   if (path.startsWith("/api/tickets/")) {
    String[] seg = path.split("/");
    int id = idPart(path, 3);
    if (seg.length == 4 && method.equals("GET")) {
     json(ex, 200, M.of("data", tickets.detail(actor, id)));
     statusCode.set(200);
     return;
    }
    if (seg.length == 5) {
     String op = seg[4];
     if (op.equals("estado") && (method.equals("PATCH") || method.equals("POST"))) {
      json(ex, 200, M.of("data", tickets.updateState(actor, id, Json.str(body, "estado"))));
      statusCode.set(200);
      return;
     }
     if (op.equals("asignar") && method.equals("POST")) {
      json(ex, 200, M.of("data", tickets.assign(actor, id, Json.integer(body, "tecnicoId"))));
      statusCode.set(200);
      return;
     }
     if (op.equals("desasignar") && method.equals("POST")) {
      json(ex, 200, M.of("data", tickets.unassign(actor, id, Json.integer(body, "tecnicoId"))));
      statusCode.set(200);
      return;
     }
     if (op.equals("comentarios") && method.equals("POST")) {
      json(ex, 201, M.of("data", tickets.comment(actor, id, body)));
      statusCode.set(201);
      return;
     }
     if (op.equals("conformidad") && method.equals("POST")) {
      json(ex, 200, M.of("data", tickets.conformity(actor, id)));
      statusCode.set(200);
      return;
     }
     if (op.equals("encuesta") && method.equals("POST")) {
      json(ex, 200, M.of("data", tickets.survey(actor, id, body)));
      statusCode.set(200);
      return;
     }
     if (op.equals("adjuntos") && method.equals("POST")) {
      json(ex, 201, M.of("data", tickets.upload(actor, id, body)));
      statusCode.set(201);
      return;
     }
    }
    if (seg.length == 6 && seg[4].equals("asignar") && method.equals("DELETE")) {
     int techId = idPart(path, 5);
     json(ex, 200, M.of("data", tickets.unassign(actor, id, techId)));
     statusCode.set(200);
     return;
    }
   }
   throw new Errors.HttpError(404, "Ruta no encontrada");
  } catch (Errors.HttpError e) {
   statusCode.set(e.status);
   json(ex, e.status, M.of("error", e.getMessage()));
  } catch (IllegalArgumentException e) {
   statusCode.set(400);
   json(ex, 400, M.of("error", e.getMessage()));
  } catch (Exception e) {
   statusCode.set(500);
   Integrations.error("Error interno en " + path + ": " + e.getClass().getSimpleName() + ": " + e.getMessage(), e);
   json(ex, 500, M.of("error", "Error interno; consulte registro del servidor"));
  } finally {
   long latencyMs = Math.max(0, (System.nanoTime() - startNs) / 1_000_000);
   int st = statusCode.get();
   Integrations.setMdc("status", String.valueOf(st));
   Integrations.setMdc("latencyMs", String.valueOf(latencyMs));
   monitoring.recordRequest(method, path, st, latencyMs);
   if (path != null && path.startsWith("/api/") && !path.equals("/api/metrics") && !path.equals("/api/health")) {
    String summary = method + " " + path + " -> " + st + " (" + latencyMs + "ms)";
    if (st >= 500) Integrations.error(summary);
    else if (st == 403 || st == 429) Integrations.warn(summary);
    else Integrations.debug(summary);
   }
   Integrations.clearMdc();
  }
 }

 private int idPart(String path, int pos) {
  try {
   int id = Integer.parseInt(path.split("/")[pos]);
   if (id <= 0) throw new IllegalArgumentException();
   return id;
  } catch (Exception e) {
   throw new Errors.HttpError(400, "Identificador inválido");
  }
 }

 private Map<String, String> query(String s) {
  Map<String, String> m = new HashMap<>();
  if (s != null) {
   for (String kv : s.split("&")) {
    int p = kv.indexOf('=');
    if (p > 0) m.put(decode(kv.substring(0, p)), decode(kv.substring(p + 1)));
   }
  }
  return m;
 }

 private String decode(String s) {
  return URLDecoder.decode(s, StandardCharsets.UTF_8);
 }

 private void limitLogin(HttpExchange ex) {
  String ip = ex.getRemoteAddress().getAddress().getHostAddress();
  Deque<Long> q = attempts.computeIfAbsent(ip, k -> new ArrayDeque<>());
  synchronized (q) {
   long now = System.currentTimeMillis();
   while (!q.isEmpty() && q.peekFirst() < now - 60_000) q.removeFirst();
   if (q.size() >= 20) {
    Integrations.warn("Rate limit alcanzado en /api/auth/login para IP=" + ip);
    throw new Errors.HttpError(429, "Demasiados intentos. Reintente en un minuto");
   }
   q.addLast(now);
  }
 }

 private String cookie(HttpExchange ex, String name) {
  String s = ex.getRequestHeaders().getFirst("Cookie");
  if (s == null) return null;
  for (String p : s.split(";")) {
   String[] kv = p.trim().split("=", 2);
   if (kv.length == 2 && kv[0].equals(name)) return kv[1];
  }
  return null;
 }

 private int staticFile(HttpExchange ex, String p) throws IOException {
  if (!ex.getRequestMethod().equals("GET")) {
   json(ex, 405, M.of("error", "Método inválido"));
   return 405;
  }
  String f = p.equals("/") ? "/web/index.html" : p;
  if (!List.of("/web/index.html", "/app.js", "/styles.css", "/favicon.svg").contains(f)) {
   json(ex, 404, M.of("error", "No encontrado"));
   return 404;
  }
  String resource = f.startsWith("/web/") ? f : "/web" + f;
  try (InputStream in = getClass().getResourceAsStream(resource)) {
   if (in == null) {
    json(ex, 404, M.of("error", "Recurso no encontrado"));
    return 404;
   }
   byte[] b = in.readAllBytes();
   String mime = f.endsWith(".css") ? "text/css; charset=utf-8"
     : f.endsWith(".js") ? "application/javascript; charset=utf-8"
     : f.endsWith(".svg") ? "image/svg+xml"
     : "text/html; charset=utf-8";
   ex.getResponseHeaders().set("Content-Type", mime);
   ex.getResponseHeaders().set("Cache-Control", "no-store");
   ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
   ex.getResponseHeaders().set("X-Frame-Options", "DENY");
   ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; object-src 'none'; frame-ancestors 'none'");
   ex.sendResponseHeaders(200, b.length);
   try (OutputStream out = ex.getResponseBody()) {
    out.write(b);
   }
   return 200;
  }
 }

 private void json(HttpExchange ex, int status, Object obj) throws IOException {
  byte[] b = Json.stringify(obj).getBytes(StandardCharsets.UTF_8);
  ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
  ex.getResponseHeaders().set("Cache-Control", "no-store");
  ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
  ex.sendResponseHeaders(status, b.length);
  try (OutputStream out = ex.getResponseBody()) {
   out.write(b);
  }
 }

 private void binary(HttpExchange ex, int status, String mime, String name, byte[] bytes, boolean sandbox) throws IOException {
  ex.getResponseHeaders().set("Content-Type", mime);
  ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + name + "\"");
  ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
  if (sandbox) ex.getResponseHeaders().set("Content-Security-Policy", "sandbox");
  ex.sendResponseHeaders(status, bytes.length);
  try (OutputStream out = ex.getResponseBody()) {
   out.write(bytes);
  }
 }
}
