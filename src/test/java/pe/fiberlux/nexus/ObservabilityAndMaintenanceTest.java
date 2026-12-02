package pe.fiberlux.nexus;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pe.fiberlux.nexus.controller.WebServer;
import pe.fiberlux.nexus.dao.FileStore;
import pe.fiberlux.nexus.model.Database.Ticket;
import pe.fiberlux.nexus.model.Database.User;
import pe.fiberlux.nexus.service.*;
import pe.fiberlux.nexus.util.Json;
import pe.fiberlux.nexus.util.M;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class ObservabilityAndMaintenanceTest {

 private static HttpClient newClient() {
  return HttpClient.newBuilder()
    .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
    .build();
 }

 private static HttpResponse<String> req(HttpClient c, String base, String path, String method, String json, String csrf) throws Exception {
  HttpRequest.Builder b = HttpRequest.newBuilder().uri(URI.create(base + path)).timeout(Duration.ofSeconds(8));
  if (csrf != null) b.header("X-CSRF-Token", csrf);
  if (json != null) b.header("Content-Type", "application/json");
  b.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
  return c.send(b.build(), HttpResponse.BodyHandlers.ofString());
 }

 @Test
 @SuppressWarnings("unchecked")
 void notificacionesYEsqalamientoAutomaticoSla(@TempDir Path tmp) {
  FileStore store = new FileStore(tmp.resolve("obs.db"));
  DemoData.load(store);
  AuthService auth = new AuthService(store);
  MonitoringService monitoring = new MonitoringService();
  MaintenanceScheduler scheduler = new MaintenanceScheduler(store, auth, monitoring);
  NotificationService notifications = new NotificationService(store);
  TicketService tickets = new TicketService(store, tmp.resolve("up"), tmp.resolve("bak"));

  User client = store.read(db -> db.usuarios.get(5));
  User client2 = store.read(db -> db.usuarios.get(6));
  User techMarcos = store.read(db -> db.usuarios.get(4));

  // Crear ticket asignado a Marcos -> genera notificación para Marcos
  Map<String, Object> created = tickets.create(client, M.of(
    "categoria", "Latencia",
    "prioridad", "P1",
    "titulo", "Prueba notificaciones y escalamiento automático",
    "descripcion", "Ticket P1 creado para validar notificación al técnico y escalamiento SLA"
  ));
  int tid = ((Number) created.get("id")).intValue();

  Map<String, Object> marcosNotifs = notifications.listForUser(techMarcos);
  assertTrue(((Number) marcosNotifs.get("noLeidas")).intValue() >= 1);

  // Cliente2 no puede marcar como leída una notificación ajena
  int notifId = ((Number) ((Map<String, Object>) ((List<?>) marcosNotifs.get("items")).get(0)).get("id")).intValue();
  assertEquals(403, assertThrows(Errors.HttpError.class, () -> notifications.markRead(client2, notifId)).status);

  // Simular ticket vencido de SLA -> scheduler debe escalar automáticamente una sola vez
  store.write(db -> {
   Ticket t = db.tickets.get(tid);
   t.creado = LocalDateTime.now().minusMinutes(180); // P1 límite 120m -> VENCIDO
   return null;
  });

  Map<String, Integer> cycle1 = scheduler.runCycle();
  assertTrue(cycle1.get("ticketsEscalados") >= 1);
  assertEquals("ESCALADO", store.read(db -> db.tickets.get(tid).estado));

  // Segundo ciclo no debe volver a escalar el mismo ticket ya ESCALADO
  Map<String, Integer> cycle2 = scheduler.runCycle();
  assertEquals(0, cycle2.get("ticketsEscalados"));
 }

 @Test
 @SuppressWarnings("unchecked")
 void endpointsSaludMetricasPrometheusYNotificacionesHttp(@TempDir Path tmp) throws Exception {
  FileStore store = new FileStore(tmp.resolve("webobs.db"));
  DemoData.load(store);
  WebServer server = new WebServer(store, 0, tmp.resolve("up"), tmp.resolve("bak"));
  server.start();
  String base = "http://127.0.0.1:" + server.port();

  try {
   HttpClient anon = newClient();
   HttpResponse<String> health = req(anon, base, "/api/health", "GET", null, null);
   assertEquals(200, health.statusCode());
   Map<String, Object> hJson = Json.object(health.body());
   assertEquals("UP", hJson.get("status"));

   HttpResponse<String> metrics = req(anon, base, "/api/metrics", "GET", null, null);
   assertEquals(200, metrics.statusCode());
   assertTrue(metrics.body().contains("nexusdesk_up 1"));
   assertTrue(metrics.body().contains("nexusdesk_jvm_heap_used_bytes"));
   assertTrue(metrics.body().contains("nexusdesk_tickets_by_state"));

   // Monitoring summary protegido por RBAC
   assertEquals(401, req(anon, base, "/api/monitoring/summary", "GET", null, null).statusCode());

   HttpClient clientHttp = newClient();
   HttpResponse<String> cl = req(clientHttp, base, "/api/auth/login", "POST", "{\"correo\":\"cliente@empresa.test\",\"password\":\"Cliente2026!\"}", null);
   String clientCsrf = String.valueOf(Json.object(cl.body()).get("csrf"));
   assertEquals(403, req(clientHttp, base, "/api/monitoring/summary", "GET", null, null).statusCode());
   assertEquals(403, req(clientHttp, base, "/api/maintenance/run", "POST", "{}", clientCsrf).statusCode());

   // Admin accede a monitoring summary, maintenance run y notificaciones
   HttpClient adminHttp = newClient();
   HttpResponse<String> al = req(adminHttp, base, "/api/auth/login", "POST", "{\"correo\":\"admin@fiberlux.test\",\"password\":\"Admin2026!\"}", null);
   String adminCsrf = String.valueOf(Json.object(al.body()).get("csrf"));

   HttpResponse<String> sumRes = req(adminHttp, base, "/api/monitoring/summary", "GET", null, null);
   assertEquals(200, sumRes.statusCode());
   Map<String, Object> sumData = (Map<String, Object>) Json.object(sumRes.body()).get("data");
   assertEquals("UP", sumData.get("status"));

   HttpResponse<String> maintRes = req(adminHttp, base, "/api/maintenance/run", "POST", "{}", adminCsrf);
   assertEquals(200, maintRes.statusCode());

   HttpResponse<String> notifsRes = req(adminHttp, base, "/api/notificaciones", "GET", null, null);
   assertEquals(200, notifsRes.statusCode());

   HttpResponse<String> readRes = req(adminHttp, base, "/api/notificaciones/leer", "POST", "{}", adminCsrf);
   assertEquals(200, readRes.statusCode());
  } finally {
   server.stop();
  }
 }
}
