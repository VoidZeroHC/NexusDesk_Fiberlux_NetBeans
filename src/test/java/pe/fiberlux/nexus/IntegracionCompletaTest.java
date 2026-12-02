package pe.fiberlux.nexus;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pe.fiberlux.nexus.controller.WebServer;
import pe.fiberlux.nexus.dao.FileStore;
import pe.fiberlux.nexus.service.DemoData;
import pe.fiberlux.nexus.util.Json;
import pe.fiberlux.nexus.util.M;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class IntegracionCompletaTest {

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

 private static HttpResponse<byte[]> reqBytes(HttpClient c, String base, String path) throws Exception {
  HttpRequest b = HttpRequest.newBuilder().uri(URI.create(base + path)).timeout(Duration.ofSeconds(8)).GET().build();
  return c.send(b, HttpResponse.BodyHandlers.ofByteArray());
 }

 @Test
 @SuppressWarnings("unchecked")
 void flujoCompletoEndToEnd(@TempDir Path tmp) throws Exception {
  Path dbFile = tmp.resolve("nexusdesk.db");
  Path uploadDir = tmp.resolve("uploads");
  Path backupDir = tmp.resolve("uploads_backup");
  FileStore store = new FileStore(dbFile);
  DemoData.load(store);
  WebServer server = new WebServer(store, 0, uploadDir, backupDir);
  server.start();
  String base = "http://127.0.0.1:" + server.port();

  try {
   HttpClient adminHttp = newClient();
   HttpResponse<String> adminLogin = req(adminHttp, base, "/api/auth/login", "POST",
     "{\"correo\":\"admin@fiberlux.test\",\"password\":\"Admin2026!\"}", null);
   assertEquals(200, adminLogin.statusCode());
   String adminCsrf = String.valueOf(Json.object(adminLogin.body()).get("csrf"));

   HttpClient clientHttp = newClient();
   HttpResponse<String> clientLogin = req(clientHttp, base, "/api/auth/login", "POST",
     "{\"correo\":\"cliente@empresa.test\",\"password\":\"Cliente2026!\"}", null);
   assertEquals(200, clientLogin.statusCode());
   String clientCsrf = String.valueOf(Json.object(clientLogin.body()).get("csrf"));

   // 1. Previsualización de circuito automático
   HttpResponse<String> preview = req(clientHttp, base, "/api/tickets/next-circuit", "GET", null, null);
   assertEquals(200, preview.statusCode());
   String previewCode = String.valueOf(((Map<String, Object>) Json.object(preview.body()).get("data")).get("enlace"));
   assertTrue(previewCode.matches("^FLX-LNK-\\d{4,}$"));

   // 2. Creación de Solicitud (debe diferenciarse de Incidencia, generar circuito único y auto-asignar a Marcos por Conectividad)
   String createPayload = Json.stringify(M.of(
     "tipo", "SOLICITUD",
     "categoria", "Latencia",
     "prioridad", "P2",
     "titulo", "Solicitud revisión de latencia sede central",
     "descripcion", "Se solicita diagnóstico de latencia en horario pico corporativo.",
     "servicio", "Internet Dedicado",
     "sede", "San Isidro"
   ));
   HttpResponse<String> createdRes = req(clientHttp, base, "/api/tickets", "POST", createPayload, clientCsrf);
   assertEquals(201, createdRes.statusCode());
   Map<String, Object> created = (Map<String, Object>) Json.object(createdRes.body()).get("data");
   int ticketId = ((Number) created.get("id")).intValue();
   assertEquals("SOLICITUD", created.get("tipo"));
   assertEquals(previewCode, created.get("enlace"));
   assertEquals("ASIGNADO", created.get("estado"));
   assertEquals(4, ((Number) created.get("tecnicoId")).intValue()); // Ing. Marcos Vega

   // 3. Subida de evidencia PNG y verificación en carpeta principal + respaldo
   byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
   String uploadPayload = Json.stringify(M.of(
     "nombre", "captura_noc.png",
     "mime", "image/png",
     "base64", Base64.getEncoder().encodeToString(png)
   ));
   HttpResponse<String> upRes = req(clientHttp, base, "/api/tickets/" + ticketId + "/adjuntos", "POST", uploadPayload, clientCsrf);
   assertEquals(201, upRes.statusCode());
   int attachId = ((Number) ((Map<String, Object>) Json.object(upRes.body()).get("data")).get("id")).intValue();

   String storedName = store.read(db -> db.adjuntos.get(attachId).storedName);
   assertTrue(Files.exists(uploadDir.resolve(storedName)));
   assertTrue(Files.exists(backupDir.resolve(storedName)));

   HttpResponse<byte[]> dlRes = reqBytes(clientHttp, base, "/api/adjuntos/" + attachId);
   assertEquals(200, dlRes.statusCode());
   assertArrayEquals(png, dlRes.body());

   // 4. Asignación múltiple de técnicos por Admin (agregar a Diana sin quitar a Marcos, luego quitar a Marcos)
   HttpResponse<String> assign2 = req(adminHttp, base, "/api/tickets/" + ticketId + "/asignar", "POST", "{\"tecnicoId\":3}", adminCsrf);
   assertEquals(200, assign2.statusCode());
   List<?> assignedList = (List<?>) ((Map<String, Object>) Json.object(assign2.body()).get("data")).get("tecnicosIds");
   assertEquals(2, assignedList.size());

   HttpResponse<String> assignDup = req(adminHttp, base, "/api/tickets/" + ticketId + "/asignar", "POST", "{\"tecnicoId\":3}", adminCsrf);
   assertEquals(409, assignDup.statusCode());

   HttpResponse<String> unassign1 = req(adminHttp, base, "/api/tickets/" + ticketId + "/asignar/4", "DELETE", "{}", adminCsrf);
   assertEquals(200, unassign1.statusCode());
   List<?> afterRemove = (List<?>) ((Map<String, Object>) Json.object(unassign1.body()).get("data")).get("tecnicosIds");
   assertEquals(1, afterRemove.size());
   assertEquals(3L, ((Number) afterRemove.get(0)).longValue());

   // 5. Comentario real en línea de tiempo (como técnico Diana)
   HttpClient dianaHttp = newClient();
   assertEquals(200, req(dianaHttp, base, "/api/auth/login", "POST", "{\"correo\":\"diana@fiberlux.test\",\"password\":\"Tecnico2026!\"}", null).statusCode());
   HttpResponse<String> dianaMe = req(dianaHttp, base, "/api/me", "GET", null, null);
   String dianaCsrf = String.valueOf(Json.object(dianaMe.body()).get("csrf"));

   assertEquals(201, req(dianaHttp, base, "/api/tickets/" + ticketId + "/comentarios", "POST",
     "{\"texto\":\"Se optimizó ruta BGP y latencia normalizada\",\"interno\":false}", dianaCsrf).statusCode());

   HttpResponse<String> detailClientRes = req(clientHttp, base, "/api/tickets/" + ticketId, "GET", null, null);
   assertEquals(200, detailClientRes.statusCode());
   Map<String, Object> detailData = (Map<String, Object>) Json.object(detailClientRes.body()).get("data");
   List<?> audits = (List<?>) detailData.get("auditoria");
   assertTrue(audits.stream().anyMatch(a -> "COMENTARIO".equals(((Map<?, ?>) a).get("accion"))
     && "Se optimizó ruta BGP y latencia normalizada".equals(((Map<?, ?>) a).get("detalle"))));

   // 6. Resolución -> Conformidad/Cierre -> Encuesta única de satisfacción
   assertEquals(200, req(dianaHttp, base, "/api/tickets/" + ticketId + "/estado", "POST", "{\"estado\":\"RESUELTO\"}", dianaCsrf).statusCode());
   assertEquals(200, req(clientHttp, base, "/api/tickets/" + ticketId + "/conformidad", "POST", "{}", clientCsrf).statusCode());
   HttpResponse<String> surveyRes = req(clientHttp, base, "/api/tickets/" + ticketId + "/encuesta", "POST",
     "{\"calificacion\":5,\"comentario\":\"Muy buena atención técnica\"}", clientCsrf);
   assertEquals(200, surveyRes.statusCode());
   // Segunda encuesta rechazada
   assertEquals(409, req(clientHttp, base, "/api/tickets/" + ticketId + "/encuesta", "POST",
     "{\"calificacion\":4}", clientCsrf).statusCode());

   // 7. Reporte SLA y exportación reflejan CSAT y tipo
   HttpResponse<String> repRes = req(adminHttp, base, "/api/reportes/sla", "GET", null, null);
   assertEquals(200, repRes.statusCode());
   Map<String, Object> repData = (Map<String, Object>) Json.object(repRes.body()).get("data");
   assertEquals(5.0, ((Number) repData.get("promedioSatisfaccion")).doubleValue());
   assertEquals(200, req(adminHttp, base, "/api/reportes/exportar?formato=csv", "GET", null, null).statusCode());
   assertEquals(200, req(adminHttp, base, "/api/reportes/exportar?formato=xlsx", "GET", null, null).statusCode());
   assertEquals(200, req(adminHttp, base, "/api/reportes/exportar?formato=pdf", "GET", null, null).statusCode());

   // 8. Persistencia verificada tras recarga de FileStore
   FileStore reloaded = new FileStore(dbFile);
   assertTrue(reloaded.<Boolean>read(db -> db.tickets.get(ticketId).encuestaRespondida));
   assertEquals(5, reloaded.<Integer>read(db -> db.tickets.get(ticketId).calificacion));
  } finally {
   server.stop();
  }
 }
}
