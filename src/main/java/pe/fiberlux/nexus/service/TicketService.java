package pe.fiberlux.nexus.service;

import pe.fiberlux.nexus.dao.Store;
import pe.fiberlux.nexus.model.Database;
import pe.fiberlux.nexus.model.Database.*;
import pe.fiberlux.nexus.util.*;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.Normalizer;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import static pe.fiberlux.nexus.service.Errors.require;

public final class TicketService {
 public static final int MAX_ATTACHMENT_BYTES = 2 * 1024 * 1024; // 2 MB
 public static final Pattern CIRCUIT_PATTERN = Pattern.compile("^FLX-LNK-\\d{4,8}$");
 private static final Set<String> DANGEROUS_EXTENSIONS = Set.of(
   "exe", "bat", "cmd", "sh", "ps1", "vbs", "js", "mjs", "php", "jsp", "asp", "aspx", "html", "htm", "svg", "jar", "dll", "com", "scr", "msi", "py", "rb", "pl"
 );

 private final Store dao;
 private final SlaService sla = new SlaService();
 private final Path attachmentPath;
 private final Path backupAttachmentPath;

 public TicketService(Store dao, Path dataDir) {
  this(dao, dataDir, Env.loadDefault());
 }

 public TicketService(Store dao, Path dataDir, Env env) {
  this(
    dao,
    env.resolveDirectory("UPLOAD_DIR", dataDir.resolve("attachments")),
    env.resolveDirectory("BACKUP_UPLOAD_DIR", dataDir.resolve("attachments_backup"))
  );
 }

 public TicketService(Store dao, Path uploadDir, Path backupDir) {
  this.dao = dao;
  this.attachmentPath = Env.ensureDirectory(uploadDir, "UPLOAD_DIR");
  this.backupAttachmentPath = Env.ensureDirectory(backupDir, "BACKUP_UPLOAD_DIR");
 }

 public Path getAttachmentPath() {
  return attachmentPath;
 }

 public Path getBackupAttachmentPath() {
  return backupAttachmentPath;
 }

 public static String defaultPriorityForCategory(String category) {
  if (category == null) return "P3";
  return switch (category) {
   case "Fibra óptica", "BGP / Enrutamiento" -> "P1";
   case "Latencia", "CPE / Switch" -> "P2";
   case "Monitoreo" -> "P4";
   default -> "P3";
  };
 }

 public static boolean matchesSpecialty(String specialty, String category) {
  if (specialty == null || specialty.isBlank() || category == null || category.isBlank()) return false;
  String spec = normalizeText(specialty);
  String cat = normalizeText(category);
  if (spec.equals(cat) || spec.contains(cat) || cat.contains(spec)) return true;
  return switch (cat) {
   case "fibra optica" -> spec.contains("fibra") || spec.contains("ftth") || spec.contains("planta externa");
   case "bgp / enrutamiento" -> spec.contains("bgp") || spec.contains("enrutamiento") || spec.contains("redes");
   case "latencia" -> spec.contains("latencia") || spec.contains("conectividad") || spec.contains("redes");
   case "cpe / switch" -> spec.contains("cpe") || spec.contains("switch") || spec.contains("conectividad");
   case "monitoreo" -> spec.contains("monitoreo") || spec.contains("snmp") || spec.contains("telemetria");
   case "otros" -> spec.contains("otros") || spec.contains("general") || spec.contains("soporte");
   default -> false;
  };
 }

 private static String normalizeText(String s) {
  return Normalizer.normalize(s.trim(), Normalizer.Form.NFD)
    .replaceAll("\\p{M}", "")
    .toLowerCase(Locale.ROOT)
    .replaceAll("\\s+", " ");
 }

 private boolean canSee(User actor, Ticket t) {
  if (actor.rol.equals("ADMINISTRADOR")) return true;
  if (actor.rol.equals("CLIENTE")) return t.clienteId == actor.id;
  if (actor.rol.equals("TECNICO")) {
   List<Integer> assigned = t.getTecnicosIds();
   return assigned.contains(actor.id) || assigned.isEmpty();
  }
  return false;
 }

 private User user(Database db, int id) {
  return db.usuarios.get(id);
 }

 private int activeTicketsCount(Database db, int techId) {
  int count = 0;
  for (Ticket t : db.tickets.values()) {
   if (!List.of("CERRADO", "RESUELTO").contains(t.estado) && t.getTecnicosIds().contains(techId)) {
    count++;
   }
  }
  return count;
 }

 public Map<String, Object> dto(Database db, Ticket t) {
  User c = user(db, t.clienteId);
  List<Integer> techIds = new ArrayList<>(t.getTecnicosIds());
  List<Map<String, Object>> techList = new ArrayList<>();
  List<String> techNames = new ArrayList<>();
  for (Integer tid : techIds) {
   User tu = user(db, tid);
   if (tu != null) {
    techNames.add(tu.nombre);
    techList.add(M.of("id", tu.id, "nombre", tu.nombre, "especialidad", tu.especialidad == null ? "" : tu.especialidad));
   }
  }
  String techSummary = techNames.isEmpty() ? "Sin asignar" : String.join(", ", techNames);
  int primaryTechId = techIds.isEmpty() ? 0 : techIds.get(0);

  Map<String, Object> out = M.of(
    "id", t.id,
    "codigo", t.codigo,
    "tipo", t.getTipo(),
    "titulo", t.titulo,
    "descripcion", t.descripcion,
    "categoria", t.categoria,
    "prioridad", t.prioridad,
    "estado", t.estado,
    "clienteId", t.clienteId,
    "cliente", c == null ? "" : c.empresa,
    "tecnicoId", primaryTechId,
    "tecnico", techSummary,
    "tecnicosIds", techIds,
    "tecnicos", techList,
    "creado", t.creado.toString(),
    "actualizado", t.actualizado.toString(),
    "resuelto", t.resuelto == null ? null : t.resuelto.toString(),
    "cerrado", t.cerrado == null ? null : t.cerrado.toString(),
    "conformidad", t.conformidad,
    "calificacion", t.calificacion,
    "comentarioEncuesta", t.getComentarioEncuesta(),
    "fechaEncuesta", t.fechaEncuesta == null ? null : t.fechaEncuesta.toString(),
    "encuestaRespondida", t.encuestaRespondida,
    "sede", t.sede,
    "enlace", t.enlace,
    "servicio", t.servicio,
    "sla", sla.status(t)
  );
  return out;
 }

 public List<Object> list(User actor, String search, String state, String priority, String category) {
  return list(actor, search, state, priority, category, "");
 }

 public List<Object> list(User actor, String search, String state, String priority, String category, String tipo) {
  return dao.read(db -> {
   List<Ticket> ts = db.tickets.values().stream()
     .filter(t -> canSee(actor, t))
     .sorted(Comparator.comparing((Ticket t) -> t.creado).reversed())
     .toList();
   List<Object> list = new ArrayList<>();
   for (Ticket t : ts) {
    if (!state.isBlank() && !state.equals("TODOS") && !t.estado.equals(state)) continue;
    if (!priority.isBlank() && !priority.equals("TODOS") && !t.prioridad.equals(priority)) continue;
    if (!category.isBlank() && !category.equals("TODAS") && !t.categoria.equals(category)) continue;
    if (!tipo.isBlank() && !tipo.equals("TODOS") && !t.getTipo().equals(tipo)) continue;
    String hay = (t.codigo + " " + t.titulo + " " + t.descripcion + " " + t.sede + " " + t.enlace).toLowerCase(Locale.ROOT);
    if (!hay.contains(search.toLowerCase(Locale.ROOT))) continue;
    list.add(dto(db, t));
   }
   return list;
  });
 }

 public Map<String, Object> detail(User actor, int id) {
  return dao.read(db -> {
   Ticket t = lookup(db, id);
   require(canSee(actor, t), 403, "Acceso denegado a este ticket");
   Map<String, Object> m = dto(db, t);
   List<Object> comments = new ArrayList<>(), audits = new ArrayList<>(), files = new ArrayList<>();
   for (Comment c : db.comentarios.values()) {
    if (c.ticketId == id && (!c.interno || !actor.rol.equals("CLIENTE"))) {
     User u = user(db, c.usuarioId);
     comments.add(M.of("id", c.id, "autor", u == null ? "Sistema" : u.nombre, "texto", c.texto, "interno", c.interno, "fecha", c.creado.toString()));
    }
   }
   for (Audit a : db.auditorias.values()) {
    if (a.ticketId == id) {
     boolean isInternal = a.interno || ("COMENTARIO".equals(a.accion) && "Nota interna".equals(a.detalle));
     if (isInternal && actor.rol.equals("CLIENTE")) continue;
     User u = user(db, a.usuarioId);
     audits.add(M.of("accion", a.accion, "detalle", a.detalle, "interno", isInternal, "autor", u == null ? "Sistema" : u.nombre, "fecha", a.creado.toString()));
    }
   }
   for (Attachment a : db.adjuntos.values()) {
    if (a.ticketId == id) {
     files.add(M.of("id", a.id, "nombre", a.nombre, "tamano", a.tamano, "mime", a.mime, "fecha", a.creado == null ? null : a.creado.toString()));
    }
   }
   m.put("comentarios", comments);
   m.put("auditoria", audits);
   m.put("adjuntos", files);
   return m;
  });
 }

 private Ticket lookup(Database db, int id) {
  Ticket t = db.tickets.get(id);
  if (t == null) throw new Errors.HttpError(404, "Ticket no encontrado");
  return t;
 }

 private void audit(Database db, int ticket, int actor, String action, String detail) {
  audit(db, ticket, actor, action, detail, false);
 }

 private void audit(Database db, int ticket, int actor, String action, String detail, boolean interno) {
  Audit a = new Audit();
  a.id = db.nextAudit++;
  a.ticketId = ticket;
  a.usuarioId = actor;
  a.accion = action;
  a.detalle = detail;
  a.interno = interno;
  a.creado = LocalDateTime.now();
  db.auditorias.put(a.id, a);
 }

 private int selectTechnician(Database db, String category) {
  return db.usuarios.values().stream()
    .filter(u -> u.activo && u.rol.equals("TECNICO"))
    .filter(u -> activeTicketsCount(db, u.id) == 0)
    .filter(u -> matchesSpecialty(u.especialidad, category))
    .sorted(Comparator.comparingInt(u -> u.id))
    .mapToInt(u -> u.id)
    .findFirst()
    .orElse(0);
 }

 private String nextUniqueCircuit(Database db, boolean advanceCounter) {
  int seq = Math.max(db.nextCircuit, 8931);
  Set<String> used = new HashSet<>();
  for (Ticket existing : db.tickets.values()) {
   if (existing.enlace != null && !existing.enlace.isBlank()) {
    used.add(existing.enlace.toUpperCase(Locale.ROOT));
   }
  }
  String candidate;
  do {
   candidate = String.format("FLX-LNK-%04d", seq++);
  } while (used.contains(candidate));
  if (advanceCounter) {
   db.nextCircuit = seq;
  }
  if (!CIRCUIT_PATTERN.matcher(candidate).matches()) {
   throw new IllegalStateException("Formato de circuito inválido");
  }
  return candidate;
 }

 public Map<String, Object> previewNextCircuit() {
  return dao.read(db -> M.of("enlace", nextUniqueCircuit(db, false)));
 }

 public Map<String, Object> create(User actor, Map<String, Object> form) {
  AuthService.role(actor, "CLIENTE", "ADMINISTRADOR");
  String tipo = form.containsKey("tipo") ? M.choice(Json.str(form, "tipo"), "INCIDENCIA", "SOLICITUD") : "INCIDENCIA";
  String title = M.required(form, "titulo", 150);
  require(title.length() >= 8, 400, "El título debe tener al menos 8 caracteres");
  String description = M.required(form, "descripcion", 4000);
  require(description.length() >= 12, 400, "La descripción técnica debe tener al menos 12 caracteres");
  String category = M.choice(Json.str(form, "categoria"), "Fibra óptica", "Latencia", "CPE / Switch", "Monitoreo", "BGP / Enrutamiento", "Otros");
  String priority = form.containsKey("prioridad")
    ? M.choice(Json.str(form, "prioridad"), "P1", "P2", "P3", "P4")
    : defaultPriorityForCategory(category);
  String servicio = Integrations.clean(Json.str(form, "servicio"));
  String sede = Integrations.clean(Json.str(form, "sede"));
  require(servicio.length() <= 90, 400, "El campo servicio no debe superar 90 caracteres");
  require(sede.length() <= 100, 400, "El campo sede no debe superar 100 caracteres");

  return dao.write(db -> {
   int client = actor.rol.equals("CLIENTE") ? actor.id : Json.integer(form, "clienteId");
   User c = db.usuarios.get(client);
   require(c != null && c.activo && c.rol.equals("CLIENTE"), 400, "Seleccione un cliente válido");
   Ticket t = new Ticket();
   t.id = db.nextTicket++;
   t.codigo = "FLX-" + t.id;
   t.tipo = tipo;
   t.clienteId = client;
   t.prioridad = priority;
   t.categoria = category;
   t.titulo = title;
   t.descripcion = description;
   t.creado = LocalDateTime.now();
   t.actualizado = t.creado;
   t.sede = sede;
   t.servicio = servicio;
   t.enlace = nextUniqueCircuit(db, true);

   int assignedTech = selectTechnician(db, category);
   t.tecnicoId = assignedTech;
   if (assignedTech != 0 && !t.getTecnicosIds().contains(assignedTech)) {
    t.getTecnicosIds().add(assignedTech);
   }
   t.estado = assignedTech != 0 ? "ASIGNADO" : "ABIERTO";

   db.tickets.put(t.id, t);
   String tipoLabel = tipo.equals("SOLICITUD") ? "Solicitud" : "Incidencia";
   audit(db, t.id, actor.id, "CREACION", tipoLabel + " registrada (prioridad " + priority + ", circuito " + t.enlace + ")");

   String notice = "";
   if (assignedTech != 0) {
    User techUser = db.usuarios.get(assignedTech);
    String techDesc = techUser == null ? ("#" + assignedTech) : (techUser.nombre + " [" + techUser.especialidad + "]");
    audit(db, t.id, actor.id, "ASIGNACION", "Asignación automática por especialidad (" + category + "): " + techDesc);
    NotificationService.push(db, assignedTech, t.id, "Nuevo ticket asignado: " + t.codigo, t.titulo + " (" + priority + ")", "ASIGNACION");
   } else {
    notice = "Sin técnico libre especializado en " + category + "; el ticket quedó pendiente de asignación";
    audit(db, t.id, actor.id, "ASIGNACION_PENDIENTE", notice);
    for (User u : db.usuarios.values()) {
     if (u.activo && "ADMINISTRADOR".equals(u.rol)) {
      NotificationService.push(db, u.id, t.id, "Ticket sin asignar: " + t.codigo, t.titulo + " (" + category + ")", "PENDIENTE");
     }
    }
   }

   Map<String, Object> result = dto(db, t);
   if (!notice.isEmpty()) result.put("avisoAsignacion", notice);
   return result;
  });
 }

 public Map<String, Object> assign(User actor, int id, int tech) {
  AuthService.role(actor, "ADMINISTRADOR");
  require(tech > 0, 400, "Seleccione un técnico válido");
  return dao.write(db -> {
   Ticket t = lookup(db, id);
   require(!List.of("CERRADO", "RESUELTO").contains(t.estado), 409, "No se asignan tickets finalizados");
   User u = db.usuarios.get(tech);
   require(u != null && u.activo && u.rol.equals("TECNICO"), 400, "Técnico no disponible");
   List<Integer> list = t.getTecnicosIds();
   require(!list.contains(tech), 409, "El técnico ya se encuentra asignado a este ticket");
   list.add(tech);
   t.tecnicoId = list.get(0);
   if (t.estado.equals("ABIERTO")) t.estado = "ASIGNADO";
   t.actualizado = LocalDateTime.now();
   String esp = (u.especialidad == null || u.especialidad.isBlank()) ? "" : " (" + u.especialidad + ")";
   audit(db, id, actor.id, "ASIGNACION", "Técnico asignado: " + u.nombre + esp);
   NotificationService.push(db, tech, t.id, "Asignación manual: " + t.codigo, t.titulo + " (" + t.prioridad + ")", "ASIGNACION");
   return dto(db, t);
  });
 }

 public Map<String, Object> unassign(User actor, int id, int tech) {
  AuthService.role(actor, "ADMINISTRADOR");
  require(tech > 0, 400, "Identificador de técnico inválido");
  return dao.write(db -> {
   Ticket t = lookup(db, id);
   require(!List.of("CERRADO", "RESUELTO").contains(t.estado), 409, "No se modifica personal en tickets finalizados");
   List<Integer> list = t.getTecnicosIds();
   require(list.contains(tech), 404, "El técnico no está asignado a este ticket");
   list.remove(Integer.valueOf(tech));
   t.tecnicoId = list.isEmpty() ? 0 : list.get(0);
   if (list.isEmpty() && t.estado.equals("ASIGNADO")) {
    t.estado = "ABIERTO";
   }
   t.actualizado = LocalDateTime.now();
   User u = db.usuarios.get(tech);
   audit(db, id, actor.id, "DESASIGNACION", "Técnico retirado: " + (u == null ? "#" + tech : u.nombre));
   return dto(db, t);
  });
 }

 public Map<String, Object> updateState(User actor, int id, String newState) {
  AuthService.role(actor, "TECNICO", "ADMINISTRADOR");
  M.choice(newState, "ASIGNADO", "EN_PROCESO", "ESCALADO", "RESUELTO", "CERRADO");
  return dao.write(db -> {
   Ticket t = lookup(db, id);
   require(actor.rol.equals("ADMINISTRADOR") || t.getTecnicosIds().contains(actor.id), 403, "Solo un técnico asignado puede actualizar el ticket");
   require(!t.estado.equals("CERRADO"), 409, "El ticket está cerrado");
   require(!newState.equals("CERRADO") || t.estado.equals("RESUELTO"), 409, "Debe resolver antes de cerrar");
   if (newState.equals("RESUELTO")) t.resuelto = LocalDateTime.now();
   if (newState.equals("CERRADO")) t.cerrado = LocalDateTime.now();
   String old = t.estado;
   t.estado = newState;
   t.actualizado = LocalDateTime.now();
   audit(db, id, actor.id, "CAMBIO_ESTADO", old + " → " + newState);
   if (t.clienteId != actor.id) {
    NotificationService.push(db, t.clienteId, t.id, "Actualización: " + t.codigo, "Estado cambiado de " + old + " a " + newState, "ESTADO");
   }
   for (int techId : t.getTecnicosIds()) {
    if (techId != actor.id) {
     NotificationService.push(db, techId, t.id, "Actualización: " + t.codigo, "Estado cambiado de " + old + " a " + newState, "ESTADO");
    }
   }
   return dto(db, t);
  });
 }

 public Map<String, Object> conformity(User actor, int id) {
  AuthService.role(actor, "CLIENTE", "ADMINISTRADOR");
  return dao.write(db -> {
   Ticket t = lookup(db, id);
   require(actor.rol.equals("ADMINISTRADOR") || actor.id == t.clienteId, 403, "Este ticket pertenece a otro cliente");
   require(t.estado.equals("RESUELTO"), 409, "Solo se puede confirmar un ticket resuelto");
   t.estado = "CERRADO";
   t.conformidad = true;
   t.cerrado = LocalDateTime.now();
   t.actualizado = t.cerrado;
   audit(db, id, actor.id, "CONFORMIDAD", "Cliente confirmó resolución y cierre");
   for (int techId : t.getTecnicosIds()) {
    NotificationService.push(db, techId, t.id, "Conformidad recibida: " + t.codigo, "El cliente confirmó el cierre del ticket.", "CIERRE");
   }
   return dto(db, t);
  });
 }

 public Map<String, Object> survey(User actor, int id, Map<String, Object> data) {
  AuthService.role(actor, "CLIENTE");
  Object rawRating = data.get("calificacion");
  require(rawRating instanceof Number, 400, "Debe seleccionar una calificación válida entre 1 y 5 estrellas");
  double numeric = ((Number) rawRating).doubleValue();
  require(numeric == Math.floor(numeric) && numeric >= 1 && numeric <= 5, 400, "La calificación debe ser un entero entre 1 y 5");
  int rating = (int) numeric;
  String comment = Integrations.clean(Json.str(data, "comentario"));
  require(comment.length() <= 1000, 400, "El comentario de la encuesta no debe superar 1000 caracteres");

  return dao.write(db -> {
   Ticket t = lookup(db, id);
   require(actor.id == t.clienteId, 403, "No puede responder encuestas de tickets de otro cliente");
   require(t.estado.equals("CERRADO"), 409, "La encuesta solo está disponible cuando el ticket está cerrado");
   require(!t.encuestaRespondida && t.calificacion == 0, 409, "La encuesta de satisfacción ya fue respondida para este ticket");
   t.calificacion = rating;
   t.comentarioEncuesta = comment;
   t.fechaEncuesta = LocalDateTime.now();
   t.encuestaRespondida = true;
   t.actualizado = t.fechaEncuesta;
   audit(db, id, actor.id, "ENCUESTA_SATISFACCION", "Calificación: " + rating + "/5 estrellas" + (comment.isEmpty() ? "" : " · " + comment));
   return dto(db, t);
  });
 }

 public Map<String, Object> comment(User actor, int id, Map<String, Object> data) {
  String txt = M.required(data, "texto", 2500);
  boolean internal = Json.bool(data, "interno");
  if (internal) require(!actor.rol.equals("CLIENTE"), 403, "El cliente no puede crear notas internas");
  return dao.write(db -> {
   Ticket t = lookup(db, id);
   require(canSee(actor, t), 403, "Acceso denegado");
   require(!t.estado.equals("CERRADO"), 409, "No se admiten comentarios en tickets cerrados");
   Comment c = new Comment();
   c.id = db.nextComment++;
   c.ticketId = id;
   c.usuarioId = actor.id;
   c.texto = txt;
   c.interno = internal;
   c.creado = LocalDateTime.now();
   db.comentarios.put(c.id, c);
   audit(db, id, actor.id, "COMENTARIO", txt, internal);
   if (!internal) {
    if ("CLIENTE".equals(actor.rol)) {
     for (int techId : t.getTecnicosIds()) {
      NotificationService.push(db, techId, t.id, "Nuevo comentario: " + t.codigo, actor.nombre + " comentó el ticket.", "COMENTARIO");
     }
    } else if (t.clienteId != actor.id) {
     NotificationService.push(db, t.clienteId, t.id, "Respuesta NOC: " + t.codigo, actor.nombre + " publicó un comentario.", "COMENTARIO");
    }
   }
   return M.of("id", c.id, "autor", actor.nombre, "texto", txt, "interno", internal, "fecha", c.creado.toString());
  });
 }

 private static void validateUploadPayload(String name, String mime, byte[] bytes) {
  require(!name.contains("/") && !name.contains("\\") && !name.contains("..") && name.indexOf('\0') < 0, 400, "Nombre de archivo inválido");
  require(!name.startsWith("."), 400, "Nombre de archivo inválido");
  for (int i = 0; i < name.length(); i++) {
   require(name.charAt(i) >= 32, 400, "Nombre de archivo con caracteres no permitidos");
  }
  int dot = name.lastIndexOf('.');
  require(dot > 0 && dot < name.length() - 1, 400, "El archivo debe tener una extensión válida (.png, .jpg, .pdf, .txt)");
  String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
  String[] parts = name.toLowerCase(Locale.ROOT).split("\\.");
  for (int i = 1; i < parts.length; i++) {
   require(!DANGEROUS_EXTENSIONS.contains(parts[i]), 400, "Extensión de archivo potencialmente peligrosa rechazada");
  }
  boolean extMatchesMime = switch (mime) {
   case "image/png" -> ext.equals("png");
   case "image/jpeg" -> ext.equals("jpg") || ext.equals("jpeg");
   case "application/pdf" -> ext.equals("pdf");
   case "text/plain" -> ext.equals("txt");
   default -> false;
  };
  require(extMatchesMime, 400, "La extensión del archivo no coincide con el tipo MIME permitido");
  require(bytes.length > 0 && bytes.length <= MAX_ATTACHMENT_BYTES, 400, "El archivo debe pesar entre 1 byte y 2 MB");

  boolean magicOk = switch (mime) {
   case "image/png" -> bytes.length >= 8 && (bytes[0] & 0xff) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
     && bytes[4] == 0x0D && bytes[5] == 0x0A && bytes[6] == 0x1A && bytes[7] == 0x0A;
   case "image/jpeg" -> bytes.length >= 3 && (bytes[0] & 0xff) == 0xFF && (bytes[1] & 0xff) == 0xD8 && (bytes[2] & 0xff) == 0xFF;
   case "application/pdf" -> bytes.length >= 5 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-';
   case "text/plain" -> isValidPlainText(bytes);
   default -> false;
  };
  require(magicOk, 400, "El contenido del archivo no coincide con el formato declarado");
 }

 private static boolean isValidPlainText(byte[] bytes) {
  for (byte b : bytes) {
   if (b == 0) return false;
  }
  try {
   StandardCharsets.UTF_8.newDecoder()
     .onMalformedInput(CodingErrorAction.REPORT)
     .onUnmappableCharacter(CodingErrorAction.REPORT)
     .decode(ByteBuffer.wrap(bytes));
   return true;
  } catch (CharacterCodingException e) {
   return false;
  }
 }

 public Map<String, Object> upload(User actor, int id, Map<String, Object> data) {
  String name = M.required(data, "nombre", 100);
  String mime = M.choice(Json.str(data, "mime"), "image/png", "image/jpeg", "application/pdf", "text/plain");
  String text = M.required(data, "base64", 3_200_000);
  byte[] bytes;
  try {
   bytes = Base64.getDecoder().decode(text);
  } catch (IllegalArgumentException e) {
   throw new Errors.HttpError(400, "Archivo codificado inválido");
  }
  validateUploadPayload(name, mime, bytes);

  Env.ensureDirectory(attachmentPath, "UPLOAD_DIR");
  Env.ensureDirectory(backupAttachmentPath, "BACKUP_UPLOAD_DIR");

  return dao.write(db -> {
   Ticket t = lookup(db, id);
   require(canSee(actor, t), 403, "Acceso denegado");
   Attachment a = new Attachment();
   a.id = db.nextAttachment++;
   a.ticketId = id;
   a.usuarioId = actor.id;
   a.nombre = name;
   a.mime = mime;
   a.tamano = bytes.length;
   a.creado = LocalDateTime.now();
   a.storedName = UUID.randomUUID() + ".bin";

   Path primaryFile = attachmentPath.resolve(a.storedName).normalize();
   Path backupFile = backupAttachmentPath.resolve(a.storedName).normalize();
   require(primaryFile.startsWith(attachmentPath) && backupFile.startsWith(backupAttachmentPath), 400, "Ruta de archivo inválida");

   try {
    Files.write(primaryFile, bytes, StandardOpenOption.CREATE_NEW);
    try {
     Files.copy(primaryFile, backupFile, StandardCopyOption.REPLACE_EXISTING);
    } catch (Exception backupEx) {
     Files.deleteIfExists(primaryFile);
     throw backupEx;
    }
   } catch (Exception ex) {
    throw new IllegalStateException("No se pudo guardar y respaldar el archivo adjunto", ex);
   }

   db.adjuntos.put(a.id, a);
   audit(db, id, actor.id, "ADJUNTO", "Evidencia adjunta: " + name + " (" + Math.max(1, bytes.length / 1024) + " KB)");
   return M.of("id", a.id, "nombre", a.nombre, "tamano", a.tamano, "mime", a.mime);
  });
 }

 public byte[] attachment(User actor, int id) {
  return dao.read(db -> {
   Attachment a = db.adjuntos.get(id);
   require(a != null, 404, "Adjunto inexistente");
   Ticket t = lookup(db, a.ticketId);
   require(canSee(actor, t), 403, "Acceso denegado");
   require(a.storedName != null && !a.storedName.contains("..") && !a.storedName.contains("/") && !a.storedName.contains("\\"), 400, "Nombre almacenado inválido");
   Path primaryFile = attachmentPath.resolve(a.storedName).normalize();
   Path backupFile = backupAttachmentPath.resolve(a.storedName).normalize();
   require(primaryFile.startsWith(attachmentPath) && backupFile.startsWith(backupAttachmentPath), 400, "Ruta de adjunto inválida");
   try {
    if (Files.isRegularFile(primaryFile)) return Files.readAllBytes(primaryFile);
    if (Files.isRegularFile(backupFile)) return Files.readAllBytes(backupFile);
    throw new Errors.HttpError(404, "Archivo de evidencia no encontrado");
   } catch (Errors.HttpError he) {
    throw he;
   } catch (Exception ex) {
    throw new IllegalStateException("Adjunto no disponible", ex);
   }
  });
 }

 public String mimeOf(int id) {
  return dao.read(db -> {
   Attachment a = db.adjuntos.get(id);
   return a == null ? "application/octet-stream" : a.mime;
  });
 }

 public String fileNameOf(int id) {
  return dao.read(db -> {
   Attachment a = db.adjuntos.get(id);
   if (a == null || a.nombre == null || a.nombre.isBlank()) return "evidencia_" + id;
   return a.nombre.replaceAll("[^a-zA-Z0-9._-]", "_");
  });
 }

 public List<Object> technicians() {
  return dao.read(db -> {
   List<Object> l = new ArrayList<>();
   for (User u : db.usuarios.values()) {
    if (u.rol.equals("TECNICO") && u.activo) {
     Map<String, Object> m = AuthService.publicUser(u);
     int active = activeTicketsCount(db, u.id);
     m.put("ticketsActivos", active);
     m.put("libre", active == 0);
     l.add(m);
    }
   }
   return l;
  });
 }

 public List<Object> clients() {
  return dao.read(db -> {
   List<Object> l = new ArrayList<>();
   for (User u : db.usuarios.values()) {
    if (u.rol.equals("CLIENTE") && u.activo) l.add(AuthService.publicUser(u));
   }
   return l;
  });
 }

 public List<Object> kanban(User actor) {
  return list(actor, "", "", "", "", "");
 }
}
