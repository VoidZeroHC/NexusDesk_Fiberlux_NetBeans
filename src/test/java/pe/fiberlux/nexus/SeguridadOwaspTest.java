package pe.fiberlux.nexus;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pe.fiberlux.nexus.controller.WebServer;
import pe.fiberlux.nexus.dao.FileStore;
import pe.fiberlux.nexus.service.DemoData;
import pe.fiberlux.nexus.util.Env;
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
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class SeguridadOwaspTest {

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
 void controlesSeguridadOwasp(@TempDir Path tmp) throws Exception {
  FileStore store = new FileStore(tmp.resolve("sec.db"));
  DemoData.load(store);
  WebServer server = new WebServer(store, 0, tmp.resolve("up"), tmp.resolve("bak"));
  server.start();
  String base = "http://127.0.0.1:" + server.port();

  try {
   // 1. Protección de rutas sensibles y archivo .env
   HttpClient anon = newClient();
   for (String sensitive : new String[]{"/.env", "/../.env", "/web/.env", "/data/nexusdesk.db", "/api/../.env", "/pom.xml"}) {
    int st = req(anon, base, sensitive, "GET", null, null).statusCode();
    assertTrue(st == 400 || st == 404 || st == 403, "Ruta sensible expuesta (" + sensitive + "): " + st);
   }
   assertEquals(401, req(anon, base, "/api/tickets", "GET", null, null).statusCode());

   // 2. Cabeceras de seguridad en staticFile (CSP, X-Frame-Options, nosniff)
   HttpResponse<String> home = req(anon, base, "/", "GET", null, null);
   assertEquals(200, home.statusCode());
   assertEquals("DENY", home.headers().firstValue("X-Frame-Options").orElse(""));
   assertEquals("nosniff", home.headers().firstValue("X-Content-Type-Options").orElse(""));
   assertTrue(home.headers().firstValue("Content-Security-Policy").orElse("").contains("default-src 'self'"));

   // Verificar que el frontend escapa salidas con esc(...) para evitar XSS DOM
   String appJs = req(anon, base, "/app.js", "GET", null, null).body();
   assertTrue(appJs.contains("const esc="));

   // Login Cliente 1 (id 5), Cliente 2 (id 6), Técnico (id 2), Admin (id 1)
   HttpClient c1 = newClient();
   HttpResponse<String> l1 = req(c1, base, "/api/auth/login", "POST", "{\"correo\":\"cliente@empresa.test\",\"password\":\"Cliente2026!\"}", null);
   assertEquals(200, l1.statusCode());
   assertTrue(l1.headers().firstValue("Set-Cookie").orElse("").contains("HttpOnly"));
   String csrf1 = String.valueOf(Json.object(l1.body()).get("csrf"));

   HttpClient c2 = newClient();
   HttpResponse<String> l2 = req(c2, base, "/api/auth/login", "POST", "{\"correo\":\"retail@empresa.test\",\"password\":\"Cliente2026!\"}", null);
   String csrf2 = String.valueOf(Json.object(l2.body()).get("csrf"));

   HttpClient tech = newClient();
   HttpResponse<String> lt = req(tech, base, "/api/auth/login", "POST", "{\"correo\":\"roberto@fiberlux.test\",\"password\":\"Tecnico2026!\"}", null);
   String csrfTech = String.valueOf(Json.object(lt.body()).get("csrf"));

   HttpClient admin = newClient();
   HttpResponse<String> la = req(admin, base, "/api/auth/login", "POST", "{\"correo\":\"admin@fiberlux.test\",\"password\":\"Admin2026!\"}", null);
   String csrfAdmin = String.valueOf(Json.object(la.body()).get("csrf"));

   // 3. Protección CSRF en mutaciones (POST / DELETE)
   assertEquals(403, req(c1, base, "/api/tickets", "POST",
     "{\"titulo\":\"Ticket sin CSRF debe fallar\",\"descripcion\":\"Prueba de protección CSRF\",\"categoria\":\"Otros\"}", null).statusCode());
   assertEquals(403, req(admin, base, "/api/tickets/8921/asignar/2", "DELETE", "{}", "token-invalido").statusCode());

   // 4. SQL Injection payloads en login, búsqueda y creación
   assertEquals(401, req(anon, base, "/api/auth/login", "POST",
     "{\"correo\":\"' OR '1'='1\",\"password\":\"' OR '1'='1\"}", null).statusCode());
   assertEquals(200, req(admin, base, "/api/tickets?q=%27%20OR%201%3D1%20--", "GET", null, null).statusCode());

   // 5. XSS payload almacenado sin corrupción ni exposición y creación por Cliente 1
   String xssCreate = Json.stringify(M.of(
     "categoria", "Fibra óptica",
     "titulo", "<script>alert('xss')</script> Corte",
     "descripcion", "<img src=x onerror=alert(1)> Descripción con payload XSS de prueba"
   ));
   HttpResponse<String> tRes = req(c1, base, "/api/tickets", "POST", xssCreate, csrf1);
   assertEquals(201, tRes.statusCode());
   int ticketC1 = ((Number) ((Map<String, Object>) Json.object(tRes.body()).get("data")).get("id")).intValue();

   // 6. Control de acceso y aislamiento (IDOR / RBAC)
   // Cliente 2 no puede ver, comentar, adjuntar, confirmar ni responder encuesta en ticket de Cliente 1
   assertEquals(403, req(c2, base, "/api/tickets/" + ticketC1, "GET", null, null).statusCode());
   assertEquals(403, req(c2, base, "/api/tickets/" + ticketC1 + "/comentarios", "POST", "{\"texto\":\"Intrusión\"}", csrf2).statusCode());
   assertEquals(403, req(c2, base, "/api/tickets/" + ticketC1 + "/conformidad", "POST", "{}", csrf2).statusCode());
   assertEquals(403, req(c2, base, "/api/tickets/" + ticketC1 + "/encuesta", "POST", "{\"calificacion\":1}", csrf2).statusCode());

   // Cliente 1 no puede crear nota interna, no puede cambiar estado ni responder encuesta de ticket abierto
   assertEquals(403, req(c1, base, "/api/tickets/" + ticketC1 + "/comentarios", "POST", "{\"texto\":\"Nota\",\"interno\":true}", csrf1).statusCode());
   assertEquals(403, req(c1, base, "/api/tickets/" + ticketC1 + "/estado", "POST", "{\"estado\":\"CERRADO\"}", csrf1).statusCode());
   assertEquals(409, req(c1, base, "/api/tickets/" + ticketC1 + "/encuesta", "POST", "{\"calificacion\":5}", csrf1).statusCode());

   // Ticket 8927 en DemoData está CERRADO y pertenece a Cliente 1 (id 5): Técnico, Admin y Cliente 2 NO pueden responder encuesta
   assertEquals(403, req(c2, base, "/api/tickets/8927/encuesta", "POST", "{\"calificacion\":1}", csrf2).statusCode());
   assertEquals(403, req(tech, base, "/api/tickets/8927/encuesta", "POST", "{\"calificacion\":5}", csrfTech).statusCode());
   assertEquals(403, req(admin, base, "/api/tickets/8927/encuesta", "POST", "{\"calificacion\":5}", csrfAdmin).statusCode());

   // Técnico no puede crear tickets ni asignar personal ni gestionar usuarios
   assertEquals(403, req(tech, base, "/api/tickets", "POST",
     "{\"titulo\":\"Ticket técnico prohibido\",\"descripcion\":\"Un técnico no debe crear tickets como cliente\",\"categoria\":\"Otros\"}", csrfTech).statusCode());
   assertEquals(403, req(tech, base, "/api/tickets/" + ticketC1 + "/asignar", "POST", "{\"tecnicoId\":2}", csrfTech).statusCode());
   assertEquals(403, req(tech, base, "/api/usuarios", "GET", null, null).statusCode());

   // 7. Seguridad en subida de archivos (Path Traversal, extensiones peligrosas, magic-bytes falsos, >2 MB)
   String validTxtB64 = Base64.getEncoder().encodeToString("texto seguro".getBytes(StandardCharsets.UTF_8));
   String htmlAsPngB64 = Base64.getEncoder().encodeToString("<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8));
   String nulTxtB64 = Base64.getEncoder().encodeToString(new byte[]{'M', 'Z', 0x00, 0x01});

   // Path traversal
   assertEquals(400, req(c1, base, "/api/tickets/" + ticketC1 + "/adjuntos", "POST",
     Json.stringify(M.of("nombre", "../../evil.txt", "mime", "text/plain", "base64", validTxtB64)), csrf1).statusCode());
   assertEquals(400, req(c1, base, "/api/tickets/" + ticketC1 + "/adjuntos", "POST",
     Json.stringify(M.of("nombre", "..\\evil.txt", "mime", "text/plain", "base64", validTxtB64)), csrf1).statusCode());
   // Doble extensión peligrosa
   assertEquals(400, req(c1, base, "/api/tickets/" + ticketC1 + "/adjuntos", "POST",
     Json.stringify(M.of("nombre", "malware.exe.txt", "mime", "text/plain", "base64", validTxtB64)), csrf1).statusCode());
   assertEquals(400, req(c1, base, "/api/tickets/" + ticketC1 + "/adjuntos", "POST",
     Json.stringify(M.of("nombre", "shell.php", "mime", "text/plain", "base64", validTxtB64)), csrf1).statusCode());
   // Magic-bytes spoofing (HTML con extensión/MIME PNG, o binario MZ con NUL como TXT)
   assertEquals(400, req(c1, base, "/api/tickets/" + ticketC1 + "/adjuntos", "POST",
     Json.stringify(M.of("nombre", "fake.png", "mime", "image/png", "base64", htmlAsPngB64)), csrf1).statusCode());
   assertEquals(400, req(c1, base, "/api/tickets/" + ticketC1 + "/adjuntos", "POST",
     Json.stringify(M.of("nombre", "bin.txt", "mime", "text/plain", "base64", nulTxtB64)), csrf1).statusCode());
   // Exceso de peso (> 2 MB)
   byte[] tooBig = new byte[(2 * 1024 * 1024) + 10];
   Arrays.fill(tooBig, (byte) 'A');
   assertEquals(400, req(c1, base, "/api/tickets/" + ticketC1 + "/adjuntos", "POST",
     Json.stringify(M.of("nombre", "grande.txt", "mime", "text/plain", "base64", Base64.getEncoder().encodeToString(tooBig))), csrf1).statusCode());

   // Env rechaza rutas con byte nulo o archivos en lugar de directorios
   Path envFile = tmp.resolve("bad.env");
   Path fileNotDir = tmp.resolve("soy_un_archivo");
   Files.writeString(fileNotDir, "no soy carpeta");
   Files.writeString(envFile, "UPLOAD_DIR=" + fileNotDir + "\n");
   Env badEnv = Env.load(envFile);
   assertThrows(IllegalStateException.class, () -> badEnv.resolveDirectory("UPLOAD_DIR", tmp.resolve("fallback")));
  } finally {
   server.stop();
  }
 }

 @Test
 void rateLimitingLoginBloqueaFuerzaBruta(@TempDir Path tmp) throws Exception {
  FileStore store = new FileStore(tmp.resolve("rate.db"));
  DemoData.load(store);
  WebServer server = new WebServer(store, 0, tmp.resolve("up"), tmp.resolve("bak"));
  server.start();
  String base = "http://127.0.0.1:" + server.port();

  try {
   HttpClient attacker = newClient();
   for (int i = 0; i < 20; i++) {
    int st = req(attacker, base, "/api/auth/login", "POST",
      "{\"correo\":\"admin@fiberlux.test\",\"password\":\"Incorrecta" + i + "!\"}", null).statusCode();
    assertEquals(401, st);
   }
   int blocked = req(attacker, base, "/api/auth/login", "POST",
     "{\"correo\":\"admin@fiberlux.test\",\"password\":\"Admin2026!\"}", null).statusCode();
   assertEquals(429, blocked, "Debe bloquear por exceso de intentos con HTTP 429");
  } finally {
   server.stop();
  }
 }
}
