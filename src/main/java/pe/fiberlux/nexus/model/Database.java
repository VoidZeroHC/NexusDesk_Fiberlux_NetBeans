package pe.fiberlux.nexus.model;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.*;

public class Database implements Serializable {
  private static final long serialVersionUID = 1L;
  public final Map<Integer, User> usuarios = new LinkedHashMap<>();
  public final Map<Integer, Ticket> tickets = new LinkedHashMap<>();
  public final Map<Integer, Comment> comentarios = new LinkedHashMap<>();
  public final Map<Integer, Audit> auditorias = new LinkedHashMap<>();
  public final Map<Integer, Attachment> adjuntos = new LinkedHashMap<>();
  public Map<Integer, Notification> notificaciones = new LinkedHashMap<>();
  public int nextUser = 1, nextTicket = 8921, nextComment = 1, nextAudit = 1, nextAttachment = 1, nextCircuit = 8931, nextNotification = 1;

  public Map<Integer, Notification> getNotificaciones() {
    if (notificaciones == null) notificaciones = new LinkedHashMap<>();
    return notificaciones;
  }

  public static class User implements Serializable {
    private static final long serialVersionUID = 1L;
    public int id;
    public String nombre, correo, passwordHash, rol, empresa, especialidad;
    public boolean activo = true;

    public User() {}
    public User(int i, String n, String e, String h, String r, String emp, String esp) {
      id = i; nombre = n; correo = e; passwordHash = h; rol = r; empresa = emp; especialidad = esp;
    }
  }

  public static class Ticket implements Serializable {
    private static final long serialVersionUID = 1L;
    public int id, clienteId, tecnicoId;
    public String codigo, titulo, descripcion, categoria, prioridad, estado = "ABIERTO", enlace = "", servicio = "", sede = "";
    public String tipo = "INCIDENCIA";
    public List<Integer> tecnicosIds = new ArrayList<>();
    public LocalDateTime creado, actualizado, resuelto, cerrado;
    public boolean conformidad = false;
    public int calificacion = 0;
    public String comentarioEncuesta = "";
    public LocalDateTime fechaEncuesta;
    public boolean encuestaRespondida = false;

    public String getTipo() {
      return (tipo == null || tipo.isBlank()) ? "INCIDENCIA" : tipo;
    }

    public List<Integer> getTecnicosIds() {
      if (tecnicosIds == null) tecnicosIds = new ArrayList<>();
      if (tecnicoId > 0 && !tecnicosIds.contains(tecnicoId)) {
        tecnicosIds.add(0, tecnicoId);
      }
      return tecnicosIds;
    }

    public String getComentarioEncuesta() {
      return comentarioEncuesta == null ? "" : comentarioEncuesta;
    }
  }

  public static class Comment implements Serializable {
    private static final long serialVersionUID = 1L;
    public int id, ticketId, usuarioId;
    public String texto;
    public boolean interno;
    public LocalDateTime creado;
  }

  public static class Audit implements Serializable {
    private static final long serialVersionUID = 1L;
    public int id, ticketId, usuarioId;
    public String accion, detalle;
    public boolean interno = false;
    public LocalDateTime creado;
  }

  public static class Attachment implements Serializable {
    private static final long serialVersionUID = 1L;
    public int id, ticketId, usuarioId;
    public String nombre, mime, storedName;
    public long tamano;
    public LocalDateTime creado;
  }

  public static class Notification implements Serializable {
    private static final long serialVersionUID = 1L;
    public int id, usuarioId, ticketId;
    public String titulo, mensaje, tipo;
    public boolean leida = false;
    public LocalDateTime creado;
  }
}
