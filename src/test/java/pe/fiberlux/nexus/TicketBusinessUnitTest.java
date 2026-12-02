package pe.fiberlux.nexus;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pe.fiberlux.nexus.dao.FileStore;
import pe.fiberlux.nexus.model.Database.User;
import pe.fiberlux.nexus.service.*;
import pe.fiberlux.nexus.util.Env;
import pe.fiberlux.nexus.util.M;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class TicketBusinessUnitTest {

 private User findByEmail(FileStore store, String email) {
  return store.read(db -> db.usuarios.values().stream()
    .filter(u -> u.correo.equalsIgnoreCase(email)).findFirst().orElseThrow());
 }

 @Test
 void generaCodigoCircuitoUnicoYFormatoValido(@TempDir Path tmp) {
  FileStore store = new FileStore(tmp.resolve("db.bin"));
  DemoData.load(store);
  TicketService svc = new TicketService(store, tmp.resolve("up"), tmp.resolve("bak"));
  User client = findByEmail(store, "cliente@empresa.test");

  Set<String> codes = new HashSet<>();
  for (int i = 0; i < 5; i++) {
   Map<String, Object> t = svc.create(client, M.of(
     "tipo", i % 2 == 0 ? "INCIDENCIA" : "SOLICITUD",
     "categoria", "Monitoreo",
     "titulo", "Prueba circuito unico #" + i,
     "descripcion", "Descripción técnica válida para probar unicidad de circuito #" + i
   ));
   String enlace = (String) t.get("enlace");
   assertNotNull(enlace);
   assertTrue(enlace.matches("^FLX-LNK-\\d{4,}$"), "Formato inválido: " + enlace);
   assertTrue(codes.add(enlace), "Código duplicado: " + enlace);
  }
 }

 @Test
 void asignaPrioridadAutomaticaPorCategoriaYPermiteCambioManual(@TempDir Path tmp) {
  assertEquals("P1", TicketService.defaultPriorityForCategory("Fibra óptica"));
  assertEquals("P1", TicketService.defaultPriorityForCategory("BGP / Enrutamiento"));
  assertEquals("P2", TicketService.defaultPriorityForCategory("Latencia"));
  assertEquals("P2", TicketService.defaultPriorityForCategory("CPE / Switch"));
  assertEquals("P4", TicketService.defaultPriorityForCategory("Monitoreo"));
  assertEquals("P3", TicketService.defaultPriorityForCategory("Otros"));

  FileStore store = new FileStore(tmp.resolve("db.bin"));
  DemoData.load(store);
  TicketService svc = new TicketService(store, tmp.resolve("up"), tmp.resolve("bak"));
  User client = findByEmail(store, "cliente@empresa.test");

  // Sin enviar prioridad explícita -> aplica regla de categoría
  Map<String, Object> auto = svc.create(client, M.of(
    "categoria", "Monitoreo",
    "titulo", "Solicitud de monitoreo automático",
    "descripcion", "Validación automática de prioridad P4 por categoría Monitoreo"
  ));
  assertEquals("P4", auto.get("prioridad"));

  // Con prioridad manual válida -> respeta selección manual
  Map<String, Object> manual = svc.create(client, M.of(
    "categoria", "Monitoreo",
    "prioridad", "P1",
    "titulo", "Monitoreo crítico manual P1",
    "descripcion", "Validación de prioridad manual P1 sobre categoría Monitoreo"
  ));
  assertEquals("P1", manual.get("prioridad"));

  // Prioridad inválida -> rechaza
  assertThrows(IllegalArgumentException.class, () -> svc.create(client, M.of(
    "categoria", "Monitoreo",
    "prioridad", "P9",
    "titulo", "Prioridad inválida P9",
    "descripcion", "Debe fallar la validación por prioridad inexistente"
  )));
 }

 @Test
 void asignacionAutomaticaPorEspecialidadYTecnicoLibre(@TempDir Path tmp) {
  FileStore store = new FileStore(tmp.resolve("db.bin"));
  DemoData.load(store);
  TicketService svc = new TicketService(store, tmp.resolve("up"), tmp.resolve("bak"));
  User admin = findByEmail(store, "admin@fiberlux.test");
  User client = findByEmail(store, "cliente@empresa.test");

  // En DemoData, Roberto (Fibra óptica) tiene tickets activos; Marcos (Conectividad) está libre.
  Map<String, Object> sinLibre = svc.create(client, M.of(
    "categoria", "Fibra óptica",
    "titulo", "Corte fibra sin técnico libre",
    "descripcion", "Roberto está ocupado en otros tickets activos de fibra óptica"
  ));
  assertEquals("ABIERTO", sinLibre.get("estado"));
  assertEquals(0, ((Number) sinLibre.get("tecnicoId")).intValue());
  assertNotNull(sinLibre.get("avisoAsignacion"));

  // Crear un técnico nuevo libre especializado en Fibra óptica
  UserService userSvc = new UserService(store);
  Map<String, Object> nuevoTec = userSvc.create(admin, M.of(
    "nombre", "Ing. Lucía Fibra",
    "correo", "lucia.fibra@fiberlux.test",
    "password", "Tecnico2026!",
    "rol", "TECNICO",
    "empresa", "Fiberlux SAC",
    "especialidad", "Fibra óptica"
  ));
  int luciaId = ((Number) nuevoTec.get("id")).intValue();

  // Ahora al crear ticket de Fibra óptica debe asignarse automáticamente a Lucía (libre + Fibra óptica)
  Map<String, Object> asignado = svc.create(client, M.of(
    "categoria", "Fibra óptica",
    "titulo", "Corte de fibra asignado a especialista libre",
    "descripcion", "Debe seleccionar automáticamente al técnico libre especializado en Fibra óptica"
  ));
  assertEquals("ASIGNADO", asignado.get("estado"));
  assertEquals(luciaId, ((Number) asignado.get("tecnicoId")).intValue());
  assertNull(asignado.get("avisoAsignacion"));

  // Si creamos otro inmediatamente, Lucía ya está ocupada -> vuelve a quedar pendiente (ABIERTO)
  Map<String, Object> segundo = svc.create(client, M.of(
    "categoria", "Fibra óptica",
    "titulo", "Segundo corte cuando especialista ya ocupado",
    "descripcion", "No debe asignar a técnico de otra especialidad ni a uno ya ocupado"
  ));
  assertEquals("ABIERTO", segundo.get("estado"));
  assertEquals(0, ((Number) segundo.get("tecnicoId")).intValue());
 }

 @Test
 void asignacionMultipleSinSobrescribirYRetiroIndividual(@TempDir Path tmp) {
  FileStore store = new FileStore(tmp.resolve("db.bin"));
  DemoData.load(store);
  TicketService svc = new TicketService(store, tmp.resolve("up"), tmp.resolve("bak"));
  User admin = findByEmail(store, "admin@fiberlux.test");
  User client = findByEmail(store, "cliente@empresa.test");
  User roberto = findByEmail(store, "roberto@fiberlux.test");
  User diana = findByEmail(store, "diana@fiberlux.test");

  Map<String, Object> t = svc.create(client, M.of(
    "categoria", "Fibra óptica",
    "titulo", "Ticket para asignación múltiple NOC",
    "descripcion", "Prueba unitaria de asignación de múltiples técnicos sin sobrescritura"
  ));
  int tid = ((Number) t.get("id")).intValue();

  // Asignar primer técnico (Roberto)
  Map<String, Object> after1 = svc.assign(admin, tid, roberto.id);
  assertEquals(List.of(roberto.id), after1.get("tecnicosIds"));

  // Duplicado debe fallar con 409
  Errors.HttpError dupErr = assertThrows(Errors.HttpError.class, () -> svc.assign(admin, tid, roberto.id));
  assertEquals(409, dupErr.status);

  // Asignar segundo técnico (Diana) -> mantiene a Roberto y suma a Diana
  Map<String, Object> after2 = svc.assign(admin, tid, diana.id);
  assertEquals(List.of(roberto.id, diana.id), after2.get("tecnicosIds"));
  assertTrue(((String) after2.get("tecnico")).contains("Roberto"));
  assertTrue(((String) after2.get("tecnico")).contains("Diana"));

  // Quitar a Roberto -> Diana permanece asignada
  Map<String, Object> afterRemove = svc.unassign(admin, tid, roberto.id);
  assertEquals(List.of(diana.id), afterRemove.get("tecnicosIds"));
  assertEquals("ASIGNADO", afterRemove.get("estado"));

  // Verificar registro en línea de tiempo (ASIGNACION y DESASIGNACION)
  Map<String, Object> detail = svc.detail(admin, tid);
  List<?> audits = (List<?>) detail.get("auditoria");
  assertTrue(audits.stream().anyMatch(a -> "ASIGNACION".equals(((Map<?, ?>) a).get("accion"))));
  assertTrue(audits.stream().anyMatch(a -> "DESASIGNACION".equals(((Map<?, ?>) a).get("accion"))));
 }

 @Test
 void comentarioRealEnLineaDeTiempoYNuevoEnvConRespaldo(@TempDir Path tmp) throws Exception {
  Path envFile = tmp.resolve(".env");
  Path primaryDir = tmp.resolve("carpeta_principal");
  Path backupDir = tmp.resolve("carpeta_respaldo");
  Files.writeString(envFile, "UPLOAD_DIR=" + primaryDir + "\nBACKUP_UPLOAD_DIR=" + backupDir + "\n", StandardCharsets.UTF_8);

  Env env = Env.load(envFile);
  FileStore store = new FileStore(tmp.resolve("db.bin"));
  DemoData.load(store);
  TicketService svc = new TicketService(store, tmp, env);

  assertTrue(Files.isDirectory(primaryDir), "Debe crear UPLOAD_DIR automáticamente");
  assertTrue(Files.isDirectory(backupDir), "Debe crear BACKUP_UPLOAD_DIR automáticamente");

  User tech = findByEmail(store, "marcos@fiberlux.test");
  User client = findByEmail(store, "cliente@empresa.test");

  // Comentario real en línea de tiempo y separación nota interna vs pública
  Map<String, Object> created = svc.create(client, M.of(
    "categoria", "Latencia",
    "titulo", "Prueba comentario real en timeline",
    "descripcion", "Verificando que el evento COMENTARIO contenga el texto real y no genérico"
  ));
  int tid = ((Number) created.get("id")).intValue();

  svc.comment(tech, tid, M.of("texto", "Se reparó el servicio de internet", "interno", false));
  svc.comment(tech, tid, M.of("texto", "Revisión interna de puerto óptico 0/2", "interno", true));

  Map<String, Object> detailClient = svc.detail(client, tid);
  List<?> clientAudits = (List<?>) detailClient.get("auditoria");
  assertTrue(clientAudits.stream().anyMatch(a -> "COMENTARIO".equals(((Map<?, ?>) a).get("accion"))
    && "Se reparó el servicio de internet".equals(((Map<?, ?>) a).get("detalle"))));
  assertFalse(clientAudits.stream().anyMatch(a -> String.valueOf(((Map<?, ?>) a).get("detalle")).contains("puerto óptico 0/2")));
  assertFalse(clientAudits.stream().anyMatch(a -> "Comentario público".equals(((Map<?, ?>) a).get("detalle"))));

  // Subida de archivo con respaldo en carpeta secundaria
  byte[] txtBytes = "Log de prueba traceroute OK\n".getBytes(StandardCharsets.UTF_8);
  Map<String, Object> up = svc.upload(client, tid, M.of(
    "nombre", "traceroute.txt",
    "mime", "text/plain",
    "base64", Base64.getEncoder().encodeToString(txtBytes)
  ));
  int attachId = ((Number) up.get("id")).intValue();
  String stored = store.read(db -> db.adjuntos.get(attachId).storedName);
  assertTrue(Files.isRegularFile(primaryDir.resolve(stored)));
  assertTrue(Files.isRegularFile(backupDir.resolve(stored)));
  assertArrayEquals(txtBytes, Files.readAllBytes(backupDir.resolve(stored)));

  // Resiliencia: si se borra de la carpeta principal, descarga desde el respaldo
  Files.delete(primaryDir.resolve(stored));
  assertArrayEquals(txtBytes, svc.attachment(client, attachId));
 }

 @Test
 void encuestaSatisfaccionUnicaYReflejoEnReporte(@TempDir Path tmp) {
  FileStore store = new FileStore(tmp.resolve("db.bin"));
  DemoData.load(store);
  TicketService svc = new TicketService(store, tmp.resolve("up"), tmp.resolve("bak"));
  ReportService reports = new ReportService(store);
  User admin = findByEmail(store, "admin@fiberlux.test");
  User tech = findByEmail(store, "marcos@fiberlux.test");
  User client = findByEmail(store, "cliente@empresa.test");

  Map<String, Object> created = svc.create(client, M.of(
    "tipo", "SOLICITUD",
    "categoria", "Latencia",
    "titulo", "Solicitud para prueba de encuesta CSAT",
    "descripcion", "Flujo completo de resolución, cierre y encuesta de satisfacción única"
  ));
  int tid = ((Number) created.get("id")).intValue();

  // No se puede responder si no está CERRADO
  assertThrows(Errors.HttpError.class, () -> svc.survey(client, tid, M.of("calificacion", 5)));

  svc.updateState(tech, tid, "RESUELTO");
  // Sigue en RESUELTO, aún no CERRADO
  assertThrows(Errors.HttpError.class, () -> svc.survey(client, tid, M.of("calificacion", 5)));

  // Cliente confirma resolución -> pasa a CERRADO
  Map<String, Object> closed = svc.conformity(client, tid);
  assertEquals("CERRADO", closed.get("estado"));

  // Calificación fuera de rango 1..5 rechazada
  assertThrows(Errors.HttpError.class, () -> svc.survey(client, tid, M.of("calificacion", 6)));
  assertThrows(Errors.HttpError.class, () -> svc.survey(client, tid, M.of("calificacion", 0)));

  // Envío válido
  Map<String, Object> surveyed = svc.survey(client, tid, M.of("calificacion", 5, "comentario", "Atención rápida y clara"));
  assertEquals(true, surveyed.get("encuestaRespondida"));
  assertEquals(5, ((Number) surveyed.get("calificacion")).intValue());

  // Segundo intento rechazado con 409
  Errors.HttpError dup = assertThrows(Errors.HttpError.class, () -> svc.survey(client, tid, M.of("calificacion", 4)));
  assertEquals(409, dup.status);

  // Reflejo en reporte SLA / calidad
  Map<String, Object> slaRep = reports.slaReport(admin, "todos", "mes");
  assertTrue(((Number) slaRep.get("encuestasRespondidas")).intValue() >= 1);
  assertEquals(5.0, ((Number) slaRep.get("promedioSatisfaccion")).doubleValue());
 }
}
