package pe.fiberlux.nexus.service;

import pe.fiberlux.nexus.dao.Store;
import pe.fiberlux.nexus.model.Database.Ticket;
import pe.fiberlux.nexus.util.M;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/** Servicio de observabilidad, métricas Prometheus y chequeos de salud del sistema. */
public final class MonitoringService {
 private final Instant startedAt = Instant.now();
 private final LongAdder totalRequests = new LongAdder();
 private final LongAdder total2xx = new LongAdder();
 private final LongAdder total4xx = new LongAdder();
 private final LongAdder total5xx = new LongAdder();
 private final LongAdder totalLatencyMs = new LongAdder();
 private final AtomicLong maxLatencyMs = new AtomicLong(0);
 private final LongAdder loginSuccess = new LongAdder();
 private final LongAdder loginFailure = new LongAdder();
 private final LongAdder autoEscalations = new LongAdder();
 private final LongAdder purgedSessions = new LongAdder();
 private final Map<String, LongAdder> requestsByRoute = new ConcurrentHashMap<>();
 private final SlaService sla = new SlaService();

 public void recordRequest(String method, String path, int status, long latencyMs) {
  totalRequests.increment();
  totalLatencyMs.add(Math.max(0, latencyMs));
  maxLatencyMs.accumulateAndGet(Math.max(0, latencyMs), Math::max);
  if (status >= 500) total5xx.increment();
  else if (status >= 400) total4xx.increment();
  else total2xx.increment();
  String key = method + " " + normalizePath(path);
  requestsByRoute.computeIfAbsent(key, k -> new LongAdder()).increment();
 }

 public void recordLoginSuccess() {
  loginSuccess.increment();
 }

 public void recordLoginFailure() {
  loginFailure.increment();
 }

 public void recordEscalations(int count) {
  if (count > 0) autoEscalations.add(count);
 }

 public void recordPurgedSessions(int count) {
  if (count > 0) purgedSessions.add(count);
 }

 private static String normalizePath(String path) {
  if (path == null) return "/";
  return path.replaceAll("/\\d+", "/{id}");
 }

 public long uptimeSeconds() {
  return Math.max(0, Instant.now().getEpochSecond() - startedAt.getEpochSecond());
 }

 public Map<String, Object> health(Store dao, Path storageDir) {
  boolean dbOk = false;
  int ticketCount = 0;
  String dbError = "";
  try {
   ticketCount = dao.read(db -> db.tickets.size());
   dbOk = true;
  } catch (Exception e) {
   dbError = e.getMessage();
  }

  boolean storageOk = storageDir != null && Files.isDirectory(storageDir) && Files.isWritable(storageDir);
  long freeDiskBytes = 0;
  long totalDiskBytes = 0;
  if (storageDir != null) {
   try {
    freeDiskBytes = storageDir.toFile().getUsableSpace();
    totalDiskBytes = storageDir.toFile().getTotalSpace();
   } catch (Exception ignored) {
   }
  }

  Runtime rt = Runtime.getRuntime();
  long maxMem = rt.maxMemory();
  long usedMem = rt.totalMemory() - rt.freeMemory();
  double memPct = maxMem <= 0 ? 0.0 : Math.round(1000.0 * usedMem / maxMem) / 10.0;
  boolean healthy = dbOk && storageOk;

  Map<String, Object> storage = M.of(
    "status", dbOk && storageOk ? "UP" : "DOWN",
    "ticketsRegistrados", ticketCount,
    "directorioEscribible", storageOk,
    "discoLibreMB", Math.round(freeDiskBytes / (1024.0 * 1024.0)),
    "discoTotalMB", Math.round(totalDiskBytes / (1024.0 * 1024.0))
  );
  if (!dbError.isEmpty()) storage.put("error", dbError);

  Map<String, Object> jvm = M.of(
    "heapUsadoMB", Math.round(usedMem / (1024.0 * 1024.0)),
    "heapMaximoMB", Math.round(maxMem / (1024.0 * 1024.0)),
    "heapUsoPct", memPct,
    "hilosActivos", ManagementFactory.getThreadMXBean().getThreadCount()
  );

  return M.of(
    "status", healthy ? "UP" : "DOWN",
    "servicio", "NexusDesk_Fiberlux_NetBeans",
    "timestamp", Instant.now().toString(),
    "uptimeSegundos", uptimeSeconds(),
    "storage", storage,
    "jvm", jvm
  );
 }

 public Map<String, Object> summary(Store dao, AuthService auth, Path storageDir) {
  long reqs = totalRequests.sum();
  double avgMs = reqs == 0 ? 0.0 : Math.round(100.0 * totalLatencyMs.sum() / reqs) / 100.0;
  Map<String, Object> out = health(dao, storageDir);
  out.put("http", M.of(
    "total", reqs,
    "status2xx", total2xx.sum(),
    "status4xx", total4xx.sum(),
    "status5xx", total5xx.sum(),
    "latenciaPromedioMs", avgMs,
    "latenciaMaximaMs", maxLatencyMs.get()
  ));
  out.put("seguridad", M.of(
    "loginsExitosos", loginSuccess.sum(),
    "loginsFallidos", loginFailure.sum(),
    "sesionesActivas", auth.activeSessionCount(),
    "sesionesDepuradas", purgedSessions.sum()
  ));
  out.put("sla", M.of("escalamientosAutomaticos", autoEscalations.sum()));
  return out;
 }

 public String prometheusMetrics(Store dao, AuthService auth, Path storageDir) {
  StringBuilder sb = new StringBuilder();
  Runtime rt = Runtime.getRuntime();
  long usedMem = rt.totalMemory() - rt.freeMemory();
  long maxMem = rt.maxMemory();
  long threads = ManagementFactory.getThreadMXBean().getThreadCount();
  long reqs = totalRequests.sum();
  double avgMs = reqs == 0 ? 0.0 : ((double) totalLatencyMs.sum() / reqs);

  boolean dbUp = true;
  Map<String, Integer> byState = new LinkedHashMap<>();
  int riskCount = 0;
  try {
   Map<String, Integer> snap = dao.read(db -> {
    Map<String, Integer> m = new LinkedHashMap<>();
    int r = 0;
    for (Ticket t : db.tickets.values()) {
     m.merge(t.estado, 1, Integer::sum);
     if (!"RESUELTO".equals(t.estado) && !"CERRADO".equals(t.estado)) {
      String st = String.valueOf(sla.status(t).get("estado"));
      if ("EN_RIESGO".equals(st) || "VENCIDO".equals(st)) r++;
     }
    }
    m.put("_RISK_", r);
    return m;
   });
   riskCount = snap.remove("_RISK_");
   byState.putAll(snap);
  } catch (Exception e) {
   dbUp = false;
  }

  long diskFree = storageDir != null ? storageDir.toFile().getUsableSpace() : 0L;

  line(sb, "nexusdesk_up", "gauge", "Estado de disponibilidad del servicio NexusDesk (1=UP, 0=DOWN)", dbUp ? 1 : 0);
  line(sb, "nexusdesk_uptime_seconds", "counter", "Tiempo de actividad del proceso en segundos", uptimeSeconds());
  line(sb, "nexusdesk_jvm_heap_used_bytes", "gauge", "Memoria heap JVM utilizada en bytes", usedMem);
  line(sb, "nexusdesk_jvm_heap_max_bytes", "gauge", "Memoria heap JVM máxima en bytes", maxMem);
  line(sb, "nexusdesk_jvm_threads_live", "gauge", "Hilos JVM activos", threads);
  line(sb, "nexusdesk_disk_free_bytes", "gauge", "Espacio libre en disco para datos y respaldos", diskFree);
  line(sb, "nexusdesk_http_requests_total", "counter", "Total de peticiones HTTP procesadas", reqs);
  line(sb, "nexusdesk_http_request_duration_ms_avg", "gauge", "Latencia promedio de peticiones HTTP en ms", avgMs);
  line(sb, "nexusdesk_http_request_duration_ms_max", "gauge", "Latencia máxima de peticiones HTTP en ms", maxLatencyMs.get());

  sb.append("# HELP nexusdesk_http_responses_total Respuestas HTTP agrupadas por clase de estado\n");
  sb.append("# TYPE nexusdesk_http_responses_total counter\n");
  sb.append("nexusdesk_http_responses_total{class=\"2xx\"} ").append(total2xx.sum()).append('\n');
  sb.append("nexusdesk_http_responses_total{class=\"4xx\"} ").append(total4xx.sum()).append('\n');
  sb.append("nexusdesk_http_responses_total{class=\"5xx\"} ").append(total5xx.sum()).append('\n');

  sb.append("# HELP nexusdesk_auth_logins_total Intentos de autenticación por resultado\n");
  sb.append("# TYPE nexusdesk_auth_logins_total counter\n");
  sb.append("nexusdesk_auth_logins_total{result=\"success\"} ").append(loginSuccess.sum()).append('\n');
  sb.append("nexusdesk_auth_logins_total{result=\"failure\"} ").append(loginFailure.sum()).append('\n');

  line(sb, "nexusdesk_auth_active_sessions", "gauge", "Sesiones activas en memoria", auth.activeSessionCount());
  line(sb, "nexusdesk_auth_purged_sessions_total", "counter", "Sesiones expiradas depuradas", purgedSessions.sum());
  line(sb, "nexusdesk_tickets_sla_risk_total", "gauge", "Tickets activos en riesgo o vencidos de SLA", riskCount);
  line(sb, "nexusdesk_sla_auto_escalations_total", "counter", "Escalamientos automáticos por SLA ejecutados", autoEscalations.sum());

  sb.append("# HELP nexusdesk_tickets_by_state Cantidad de tickets agrupados por estado\n");
  sb.append("# TYPE nexusdesk_tickets_by_state gauge\n");
  for (String st : List.of("ABIERTO", "ASIGNADO", "EN_PROCESO", "ESCALADO", "RESUELTO", "CERRADO")) {
   sb.append("nexusdesk_tickets_by_state{estado=\"").append(st).append("\"} ")
     .append(byState.getOrDefault(st, 0)).append('\n');
  }
  return sb.toString();
 }

 private static void line(StringBuilder sb, String name, String type, String help, Number value) {
  sb.append("# HELP ").append(name).append(' ').append(help).append('\n');
  sb.append("# TYPE ").append(name).append(' ').append(type).append('\n');
  sb.append(name).append(' ').append(value).append('\n');
 }
}
