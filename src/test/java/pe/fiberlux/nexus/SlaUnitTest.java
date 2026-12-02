package pe.fiberlux.nexus;

import org.junit.jupiter.api.Test;
import pe.fiberlux.nexus.model.Database.Ticket;
import pe.fiberlux.nexus.service.SlaService;
import java.time.LocalDateTime;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

public class SlaUnitTest {
 @Test
 void tiemposPorPrioridad() {
  SlaService s = new SlaService();
  assertEquals(120, s.minutes("P1"));
  assertEquals(240, s.minutes("P2"));
  assertEquals(480, s.minutes("P3"));
  assertEquals(1440, s.minutes("P4"));
 }

 @Test
 void resueltoAntesDelVencimiento() {
  Ticket t = new Ticket();
  t.prioridad = "P1";
  t.creado = LocalDateTime.now().minusMinutes(100);
  t.resuelto = t.creado.plusMinutes(70);
  Map<String, Object> st = new SlaService().status(t);
  assertEquals("CUMPLIDO", st.get("estado"));
  assertEquals(true, st.get("cumplido"));
 }

 @Test
 void resueltoFueraDeSla() {
  Ticket t = new Ticket();
  t.prioridad = "P2";
  t.creado = LocalDateTime.now().minusHours(6);
  t.resuelto = t.creado.plusHours(5);
  Map<String, Object> st = new SlaService().status(t);
  assertEquals("INCUMPLIDO", st.get("estado"));
  assertEquals(false, st.get("cumplido"));
 }

 @Test
 void ticketAbiertoEnRiesgoYVencido() {
  SlaService sla = new SlaService();
  Ticket riesgo = new Ticket();
  riesgo.prioridad = "P1"; // 120 min
  riesgo.creado = LocalDateTime.now().minusMinutes(90); // 30 min left <= 45
  assertEquals("EN_RIESGO", sla.status(riesgo).get("estado"));

  Ticket vencido = new Ticket();
  vencido.prioridad = "P1";
  vencido.creado = LocalDateTime.now().minusMinutes(150);
  assertEquals("VENCIDO", sla.status(vencido).get("estado"));
 }
}
