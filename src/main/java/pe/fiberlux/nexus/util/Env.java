package pe.fiberlux.nexus.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Cargador seguro de variables de entorno (.env y variables del sistema). */
public final class Env {
 private final Map<String, String> values;

 private Env(Map<String, String> values) {
  this.values = Collections.unmodifiableMap(values);
 }

 public static Env loadDefault() {
  String custom = System.getenv("NEXUSDESK_ENV_FILE");
  Path envPath = (custom != null && !custom.isBlank()) ? Path.of(custom) : Path.of(".env");
  return load(envPath);
 }

 public static Env load(Path envFile) {
  Map<String, String> map = new LinkedHashMap<>();
  if (envFile != null && Files.isRegularFile(envFile)) {
   try {
    for (String rawLine : Files.readAllLines(envFile, StandardCharsets.UTF_8)) {
     String line = rawLine.trim();
     if (line.isEmpty() || line.startsWith("#")) continue;
     if (line.startsWith("export ")) line = line.substring(7).trim();
     int eq = line.indexOf('=');
     if (eq <= 0) continue;
     String key = line.substring(0, eq).trim();
     String val = line.substring(eq + 1).trim();
     if ((val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2)
       || (val.startsWith("'") && val.endsWith("'") && val.length() >= 2)) {
      val = val.substring(1, val.length() - 1);
     }
     if (!key.isEmpty() && !key.contains(" ")) {
      map.put(key, val);
     }
    }
   } catch (IOException e) {
    throw new IllegalStateException("No se pudo leer el archivo de entorno: " + envFile, e);
   }
  }
  return new Env(map);
 }

 public String get(String key, String defaultValue) {
  if (key == null || key.isBlank()) return defaultValue;
  String sys = System.getenv(key);
  if (sys != null && !sys.isBlank()) return sys.trim();
  String fileVal = values.get(key);
  if (fileVal != null && !fileVal.isBlank()) return fileVal.trim();
  return defaultValue;
 }

 /** Resuelve y verifica/crea un directorio seguro configurado por variable de entorno. */
 public Path resolveDirectory(String key, Path fallback) {
  String configured = get(key, null);
  Path dir;
  if (configured == null || configured.isBlank()) {
   dir = fallback;
  } else {
   if (configured.indexOf('\0') >= 0) {
    throw new IllegalArgumentException("Ruta de entorno inválida para " + key);
   }
   dir = Path.of(configured);
  }
  return ensureDirectory(dir, key);
 }

 public static Path ensureDirectory(Path dir, String label) {
  try {
   Path normalized = dir.toAbsolutePath().normalize();
   if (Files.exists(normalized) && !Files.isDirectory(normalized)) {
    throw new IllegalStateException("La ruta configurada en " + label + " existe pero no es una carpeta: " + normalized);
   }
   Files.createDirectories(normalized);
   if (!Files.isDirectory(normalized) || !Files.isWritable(normalized)) {
    throw new IllegalStateException("La carpeta " + label + " no tiene permisos de escritura: " + normalized);
   }
   return normalized;
  } catch (IOException e) {
   throw new IllegalStateException("No se pudo verificar o crear la carpeta " + label + ": " + dir, e);
  }
 }
}
