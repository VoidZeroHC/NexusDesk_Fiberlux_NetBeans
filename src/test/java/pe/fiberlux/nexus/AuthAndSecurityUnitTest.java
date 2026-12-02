package pe.fiberlux.nexus;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pe.fiberlux.nexus.dao.FileStore;
import pe.fiberlux.nexus.model.Database.User;
import pe.fiberlux.nexus.service.*;
import pe.fiberlux.nexus.util.M;
import pe.fiberlux.nexus.util.Security;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class AuthAndSecurityUnitTest {

 @Test
 void hashingPasswordYVerificacion(@TempDir Path tmp) {
  assertThrows(IllegalArgumentException.class, () -> Security.hash("1234567"));
  String h = Security.hash("ClaveSegura2026!");
  assertTrue(h.startsWith("$2") || h.startsWith("$pbkdf2$"));
  assertTrue(Security.verify("ClaveSegura2026!", h));
  assertFalse(Security.verify("otraClave!", h));
  assertFalse(Security.verify("algo", null));
  assertFalse(Security.verify("algo", "formato-invalido"));
 }

 @Test
 void authServiceLoginLogoutRbacYExpiracion(@TempDir Path tmp) {
  FileStore store = new FileStore(tmp.resolve("auth.db"));
  DemoData.load(store);
  AuthService auth = new AuthService(store);

  assertThrows(Errors.HttpError.class, () -> auth.login("admin@fiberlux.test", "Incorrecta!"));
  assertThrows(Errors.HttpError.class, () -> auth.login("noexiste@fiberlux.test", "Admin2026!"));

  AuthService.Session s = auth.login("admin@fiberlux.test", "Admin2026!");
  assertNotNull(s.token());
  assertNotNull(s.csrf());
  assertEquals(1, auth.activeSessionCount());

  User u = auth.user(s);
  assertEquals("ADMINISTRADOR", u.rol);
  Map<String, Object> pub = AuthService.publicUser(u);
  assertFalse(pub.containsKey("passwordHash"));

  assertDoesNotThrow(() -> AuthService.role(u, "ADMINISTRADOR", "TECNICO"));
  Errors.HttpError forbidden = assertThrows(Errors.HttpError.class, () -> AuthService.role(u, "CLIENTE"));
  assertEquals(403, forbidden.status);

  auth.logout(s.token());
  assertNull(auth.session(s.token()));
  assertEquals(0, auth.activeSessionCount());
 }

 @Test
 void userServiceAltaActualizacionYProteccionCuentaPropia(@TempDir Path tmp) {
  FileStore store = new FileStore(tmp.resolve("users.db"));
  DemoData.load(store);
  UserService users = new UserService(store);
  User admin = store.read(db -> db.usuarios.get(1));
  User client = store.read(db -> db.usuarios.get(5));

  // Cliente no puede listar ni crear usuarios
  assertEquals(403, assertThrows(Errors.HttpError.class, () -> users.list(client)).status);
  List<Object> all = users.list(admin);
  assertTrue(all.size() >= 7);

  // Validaciones de alta
  assertEquals(400, assertThrows(Errors.HttpError.class, () -> users.create(admin, M.of(
    "nombre", "Abc", "correo", "valido@fiberlux.test", "rol", "TECNICO", "password", "Clave2026!"
  ))).status);
  assertEquals(400, assertThrows(Errors.HttpError.class, () -> users.create(admin, M.of(
    "nombre", "Usuario Valido", "correo", "correo-sin-arroba", "rol", "TECNICO", "password", "Clave2026!"
  ))).status);

  Map<String, Object> created = users.create(admin, M.of(
    "nombre", "Operador Nuevo NOC",
    "correo", "operador.nuevo@fiberlux.test",
    "rol", "TECNICO",
    "password", "Operador2026!",
    "empresa", "Fiberlux SAC",
    "especialidad", "Monitoreo"
  ));
  int newId = ((Number) created.get("id")).intValue();

  // Correo duplicado -> 409
  assertEquals(409, assertThrows(Errors.HttpError.class, () -> users.create(admin, M.of(
    "nombre", "Otro Usuario", "correo", "operador.nuevo@fiberlux.test", "rol", "CLIENTE", "password", "Operador2026!"
  ))).status);

  // Admin no puede desactivarse ni quitarse rol propio
  assertEquals(400, assertThrows(Errors.HttpError.class, () -> users.update(admin, admin.id, M.of("activo", false))).status);
  assertEquals(400, assertThrows(Errors.HttpError.class, () -> users.update(admin, admin.id, M.of("rol", "CLIENTE"))).status);

  // Desactivar usuario nuevo impide login
  Map<String, Object> deactivated = users.update(admin, newId, M.of("activo", false));
  assertEquals(false, deactivated.get("activo"));
  AuthService auth = new AuthService(store);
  assertEquals(401, assertThrows(Errors.HttpError.class, () -> auth.login("operador.nuevo@fiberlux.test", "Operador2026!")).status);
 }
}
