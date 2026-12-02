package pe.fiberlux.nexus.service;

import pe.fiberlux.nexus.dao.Store;
import pe.fiberlux.nexus.model.Database.*;
import pe.fiberlux.nexus.util.M;
import java.time.*;
import java.util.*;

public final class ReportService {
 private final Store dao;
 private final SlaService sla = new SlaService();

 public ReportService(Store dao) {
  this.dao = dao;
 }

 public Map<String, Object> dashboard(User actor) {
  return dao.read(db -> {
   List<Ticket> list = db.tickets.values().stream()
     .filter(t -> actor.rol.equals("ADMINISTRADOR")
       || (actor.rol.equals("CLIENTE") && t.clienteId == actor.id)
       || (actor.rol.equals("TECNICO") && t.getTecnicosIds().contains(actor.id)))
     .toList();
   int total = list.size(), open = 0, risk = 0, solved = 0, ontime = 0, closed = 0;
   int incidencias = 0, solicitudes = 0, surveyCount = 0, surveySum = 0;
   Map<String, Integer> categories = new LinkedHashMap<>(), severity = new LinkedHashMap<>(), states = new LinkedHashMap<>();
   List<Object> urgent = new ArrayList<>();
   for (Ticket t : list) {
    Map<String, Object> s = sla.status(t);
    String sl = (String) s.get("estado");
    categories.merge(t.categoria, 1, Integer::sum);
    severity.merge(t.prioridad, 1, Integer::sum);
    states.merge(t.estado, 1, Integer::sum);
    if ("SOLICITUD".equals(t.getTipo())) solicitudes++;
    else incidencias++;
    if (t.encuestaRespondida && t.calificacion >= 1 && t.calificacion <= 5) {
     surveyCount++;
     surveySum += t.calificacion;
    }
    if (!t.estado.equals("CERRADO") && !t.estado.equals("RESUELTO")) {
     open++;
     if (sl.equals("EN_RIESGO") || sl.equals("VENCIDO")) {
      risk++;
      urgent.add(M.of("codigo", t.codigo, "titulo", t.titulo, "tipo", t.getTipo(), "estado", t.estado, "prioridad", t.prioridad, "restanteMin", s.get("restanteMin"), "id", t.id));
     }
    } else {
     solved++;
     if (Boolean.TRUE.equals(s.get("cumplido"))) ontime++;
     if (t.estado.equals("CERRADO")) closed++;
    }
   }
   urgent.sort(Comparator.comparingLong(x -> ((Number) ((Map<?, ?>) x).get("restanteMin")).longValue()));
   double pct = solved == 0 ? 100.0 : Math.round(1000.0 * ontime / solved) / 10.0;
   double avgSat = surveyCount == 0 ? 0.0 : Math.round(10.0 * surveySum / surveyCount) / 10.0;
   return M.of(
     "total", total, "abiertos", open, "riesgo", risk, "resueltos", solved, "cerrados", closed,
     "cumplidos", ontime, "slaPct", pct, "incidencias", incidencias, "solicitudes", solicitudes,
     "encuestasRespondidas", surveyCount, "promedioSatisfaccion", avgSat,
     "categorias", categories, "severidad", severity, "estados", states, "criticos", urgent
   );
  });
 }

 public Map<String, Object> slaReport(User actor, String technician, String range) {
  AuthService.role(actor, "ADMINISTRADOR", "TECNICO");
  return dao.read(db -> {
   LocalDateTime cutoff = switch (range) {
    case "semana" -> LocalDateTime.now().minusDays(7);
    case "trimestre" -> LocalDateTime.now().minusDays(90);
    case "todo" -> LocalDateTime.MIN;
    default -> LocalDateTime.now().minusDays(30);
   };
   List<Object> rows = new ArrayList<>();
   int total = 0, closed = 0, onTime = 0, violations = 0, surveyCount = 0, surveySum = 0;
   Map<String, int[]> byTech = new LinkedHashMap<>(), byPriority = new LinkedHashMap<>();
   for (Ticket t : db.tickets.values()) {
    if (t.creado.isBefore(cutoff)) continue;
    List<Integer> techIds = t.getTecnicosIds();
    if (actor.rol.equals("TECNICO") && !techIds.contains(actor.id)) continue;
    if (!technician.isBlank() && !technician.equals("todos")
      && techIds.stream().noneMatch(id -> String.valueOf(id).equals(technician))) continue;
    total++;

    List<String> techNames = new ArrayList<>();
    for (Integer tid : techIds) {
     User tu = db.usuarios.get(tid);
     if (tu != null) techNames.add(tu.nombre);
    }
    String techLabel = techNames.isEmpty() ? "Sin asignar" : String.join(", ", techNames);

    Map<String, Object> status = sla.status(t);
    boolean done = t.resuelto != null || t.cerrado != null;
    boolean ok = Boolean.TRUE.equals(status.get("cumplido"));
    if (done) {
     closed++;
     if (ok) onTime++;
     else violations++;
    }
    boolean hasSurvey = t.encuestaRespondida && t.calificacion >= 1 && t.calificacion <= 5;
    if (hasSurvey) {
     surveyCount++;
     surveySum += t.calificacion;
    }

    if (techNames.isEmpty()) {
     int[] x = byTech.computeIfAbsent("Sin asignar", k -> new int[5]);
     x[0]++;
     if (done) { x[1]++; if (ok) x[2]++; }
     if (hasSurvey) { x[3] += t.calificacion; x[4]++; }
    } else {
     for (String name : techNames) {
      int[] x = byTech.computeIfAbsent(name, k -> new int[5]);
      x[0]++;
      if (done) { x[1]++; if (ok) x[2]++; }
      if (hasSurvey) { x[3] += t.calificacion; x[4]++; }
     }
    }

    int[] pr = byPriority.computeIfAbsent(t.prioridad, k -> new int[3]);
    pr[0]++;
    if (done) { pr[1]++; if (ok) pr[2]++; }

    rows.add(M.of(
      "codigo", t.codigo,
      "tipo", t.getTipo(),
      "fecha", t.creado.toLocalDate().toString(),
      "cliente", db.usuarios.get(t.clienteId) == null ? "" : db.usuarios.get(t.clienteId).empresa,
      "categoria", t.categoria,
      "prioridad", t.prioridad,
      "tecnico", techLabel,
      "estado", t.estado,
      "sla", status.get("estado"),
      "limiteMin", status.get("limiteMin"),
      "calificacion", hasSurvey ? t.calificacion : null,
      "comentarioEncuesta", t.getComentarioEncuesta()
    ));
   }

   List<Object> people = new ArrayList<>(), priorities = new ArrayList<>();
   for (var e : byTech.entrySet()) {
    int[] x = e.getValue();
    double sat = x[4] == 0 ? 0.0 : Math.round(10.0 * x[3] / x[4]) / 10.0;
    people.add(M.of("nombre", e.getKey(), "asignados", x[0], "resueltos", x[1],
      "cumplimiento", x[1] == 0 ? 100 : Math.round(1000.0 * x[2] / x[1]) / 10.0,
      "encuestas", x[4], "satisfaccion", sat));
   }
   for (var e : byPriority.entrySet()) {
    int[] x = e.getValue();
    priorities.add(M.of("prioridad", e.getKey(), "total", x[0], "resueltos", x[1],
      "cumplimiento", x[1] == 0 ? 100 : Math.round(1000.0 * x[2] / x[1]) / 10.0));
   }
   double avgSat = surveyCount == 0 ? 0.0 : Math.round(10.0 * surveySum / surveyCount) / 10.0;
   return M.of(
     "total", total, "resueltos", closed, "dentro", onTime, "incumplidos", violations,
     "porcentaje", closed == 0 ? 100 : Math.round(1000.0 * onTime / closed) / 10.0,
     "encuestasRespondidas", surveyCount, "promedioSatisfaccion", avgSat,
     "tecnicos", people, "prioridades", priorities, "filas", rows
   );
  });
 }
}
