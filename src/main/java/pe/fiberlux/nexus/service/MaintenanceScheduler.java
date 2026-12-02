package pe.fiberlux.nexus.service;

import pe.fiberlux.nexus.dao.Store;
import pe.fiberlux.nexus.model.Database.*;
import pe.fiberlux.nexus.util.Integrations;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

/**
 * Planificador interno de mantenimiento y automatización SLA (RF09 + Fase 4).
 * Depura sesiones expiradas y escala automáticamente tickets vencidos o críticos en riesgo.
 */
public final class MaintenanceScheduler {
 private final Store dao;
 private final AuthService auth;
 private final MonitoringService monitoring;
 private final SlaService sla = new SlaService();
 private ScheduledExecutorService executor;

 public MaintenanceScheduler(Store dao, AuthService auth, MonitoringService monitoring) {
  this.dao = dao;
  this.auth = auth;
  this.monitoring = monitoring;
 }

 public synchronized void start(long intervalSeconds) {
  if (executor != null && !executor.isShutdown()) return;
  long safeInterval = Math.max(30, intervalSeconds);
  executor = Executors.newSingleThreadScheduledExecutor(r -> {
   Thread t = new Thread(r, "nexusdesk-maintenance");
   t.setDaemon(true);
   return t;
  });
  executor.scheduleAtFixedRate(() -> {
   try {
    runCycle();
   } catch (Exception e) {
    Integrations.error("Error en ciclo de mantenimiento automático", e);
   }
  }, safeInterval, safeInterval, TimeUnit.SECONDS);
  Integrations.info("MaintenanceScheduler iniciado (intervalo=" + safeInterval + "s)");
 }

 public synchronized void stop() {
  if (executor != null) {
   executor.shutdownNow();
   executor = null;
  }
 }

 public Map<String, Integer> runCycle() {
  int purged = auth.purgeExpiredSessions();
  monitoring.recordPurgedSessions(purged);
  if (purged > 0) {
   Integrations.info("Mantenimiento: depuradas " + purged + " sesiones expiradas");
  }

  int escalated = dao.write(db -> {
   int count = 0;
   LocalDateTime now = LocalDateTime.now();
   List<Integer> adminIds = db.usuarios.values().stream()
     .filter(u -> u.activo && "ADMINISTRADOR".equals(u.rol))
     .map(u -> u.id)
     .toList();

   for (Ticket t : db.tickets.values()) {
    if ("RESUELTO".equals(t.estado) || "CERRADO".equals(t.estado) || "ESCALADO".equals(t.estado)) continue;
    Map<String, Object> st = sla.status(t);
    String slaState = String.valueOf(st.get("estado"));
    long remaining = ((Number) st.get("restanteMin")).longValue();
    boolean criticalRisk = "EN_RIESGO".equals(slaState) && remaining <= 15 && ("P1".equals(t.prioridad) || "P2".equals(t.prioridad));
    if ("VENCIDO".equals(slaState) || criticalRisk) {
     String prev = t.estado;
     t.estado = "ESCALADO";
     t.actualizado = now;

     Audit a = new Audit();
     a.id = db.nextAudit++;
     a.ticketId = t.id;
     a.usuarioId = adminIds.isEmpty() ? 1 : adminIds.get(0);
     a.accion = "ESCALAMIENTO_AUTOMATICO";
     a.detalle = prev + " → ESCALADO (SLA " + slaState + ", restante " + remaining + " min)";
     a.interno = false;
     a.creado = now;
     db.auditorias.put(a.id, a);

     String title = "Escalamiento SLA: " + t.codigo;
     String msg = "El ticket " + t.codigo + " (" + t.prioridad + ") fue escalado automáticamente por estado " + slaState + ".";
     for (int adminId : adminIds) {
      NotificationService.push(db, adminId, t.id, title, msg, "ALERTA_SLA");
     }
     for (int techId : t.getTecnicosIds()) {
      NotificationService.push(db, techId, t.id, title, msg, "ALERTA_SLA");
     }
     count++;
    }
   }
   return count;
  });

  if (escalated > 0) {
   monitoring.recordEscalations(escalated);
   Integrations.warn("Escalamiento automático SLA aplicado a " + escalated + " ticket(s)");
  }
  return Map.of("sesionesDepuradas", purged, "ticketsEscalados", escalated);
 }
}
