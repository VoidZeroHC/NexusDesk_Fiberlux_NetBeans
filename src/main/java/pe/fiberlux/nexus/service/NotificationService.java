package pe.fiberlux.nexus.service;

import pe.fiberlux.nexus.dao.Store;
import pe.fiberlux.nexus.model.Database;
import pe.fiberlux.nexus.model.Database.Notification;
import pe.fiberlux.nexus.model.Database.User;
import pe.fiberlux.nexus.util.M;

import java.time.LocalDateTime;
import java.util.*;

import static pe.fiberlux.nexus.service.Errors.require;

/** Servicio de notificaciones internas por usuario (RF08). */
public final class NotificationService {
 private final Store dao;

 public NotificationService(Store dao) {
  this.dao = dao;
 }

 public static void push(Database db, int userId, int ticketId, String titulo, String mensaje, String tipo) {
  if (userId <= 0) return;
  Notification n = new Notification();
  n.id = db.nextNotification++;
  n.usuarioId = userId;
  n.ticketId = ticketId;
  n.titulo = titulo;
  n.mensaje = mensaje;
  n.tipo = tipo == null ? "INFO" : tipo;
  n.leida = false;
  n.creado = LocalDateTime.now();
  db.getNotificaciones().put(n.id, n);
 }

 public Map<String, Object> listForUser(User actor) {
  return dao.read(db -> {
   List<Notification> mine = db.getNotificaciones().values().stream()
     .filter(n -> n.usuarioId == actor.id)
     .sorted(Comparator.comparing((Notification n) -> n.creado, Comparator.nullsLast(Comparator.naturalOrder())).reversed())
     .toList();
   long unread = mine.stream().filter(n -> !n.leida).count();
   List<Object> items = new ArrayList<>();
   for (Notification n : mine.stream().limit(30).toList()) {
    items.add(M.of(
      "id", n.id,
      "ticketId", n.ticketId,
      "titulo", n.titulo,
      "mensaje", n.mensaje,
      "tipo", n.tipo,
      "leida", n.leida,
      "fecha", n.creado == null ? "" : n.creado.toString()
    ));
   }
   return M.of("noLeidas", unread, "items", items);
  });
 }

 public Map<String, Object> markRead(User actor, Integer notifId) {
  return dao.write(db -> {
   int updated = 0;
   if (notifId != null && notifId > 0) {
    Notification n = db.getNotificaciones().get(notifId);
    require(n != null, 404, "Notificación no encontrada");
    require(n.usuarioId == actor.id, 403, "Acceso denegado a esta notificación");
    if (!n.leida) {
     n.leida = true;
     updated = 1;
    }
   } else {
    for (Notification n : db.getNotificaciones().values()) {
     if (n.usuarioId == actor.id && !n.leida) {
      n.leida = true;
      updated++;
     }
    }
   }
   long remaining = db.getNotificaciones().values().stream()
     .filter(n -> n.usuarioId == actor.id && !n.leida)
     .count();
   return M.of("actualizadas", updated, "noLeidas", remaining);
  });
 }
}
