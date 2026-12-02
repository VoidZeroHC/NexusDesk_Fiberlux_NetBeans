package pe.fiberlux.nexus.util;

import java.util.logging.*;

/**
 * Integraciones de Apache Commons, Guava y SLF4J/Logback con soporte de niveles y MDC.
 * Mantiene respaldo a java.util.logging para ejecución offline sin dependencias externas.
 */
public final class Integrations {
 private static final Logger JUL = Logger.getLogger("Fiberlux.NexusDesk");
 private static final Class<?> SLF4J_FACTORY;
 private static final Class<?> SLF4J_LOGGER;
 private static final Class<?> SLF4J_MDC;

 static {
  Class<?> f = null, l = null, m = null;
  try {
   f = Class.forName("org.slf4j.LoggerFactory");
   l = Class.forName("org.slf4j.Logger");
   m = Class.forName("org.slf4j.MDC");
  } catch (Exception ignored) {
  }
  SLF4J_FACTORY = f;
  SLF4J_LOGGER = l;
  SLF4J_MDC = m;
 }

 private Integrations() {}

 public static String clean(String input) {
  String s = input == null ? "" : input.trim();
  try {
   Class<?> c = Class.forName("org.apache.commons.lang3.StringUtils");
   s = (String) c.getMethod("normalizeSpace", String.class).invoke(null, s);
  } catch (Exception ex) {
   s = s.replaceAll("\\s+", " ");
  }
  try {
   Class<?> c = Class.forName("com.google.common.base.CharMatcher");
   Object matcher = c.getMethod("whitespace").invoke(null);
   s = (String) c.getMethod("trimAndCollapseFrom", CharSequence.class, char.class).invoke(matcher, s, ' ');
  } catch (Exception ignored) {
  }
  return s;
 }

 public static void log(String msg) {
  info(msg);
 }

 public static void debug(String msg) {
  emit("debug", Level.FINE, msg, null);
 }

 public static void info(String msg) {
  emit("info", Level.INFO, msg, null);
 }

 public static void warn(String msg) {
  emit("warn", Level.WARNING, msg, null);
 }

 public static void error(String msg) {
  emit("error", Level.SEVERE, msg, null);
 }

 public static void error(String msg, Throwable ex) {
  emit("error", Level.SEVERE, msg, ex);
 }

 public static void setMdc(String key, String value) {
  if (SLF4J_MDC == null || key == null) return;
  try {
   if (value == null) {
    SLF4J_MDC.getMethod("remove", String.class).invoke(null, key);
   } else {
    SLF4J_MDC.getMethod("put", String.class, String.class).invoke(null, key, value);
   }
  } catch (Exception ignored) {
  }
 }

 public static void clearMdc() {
  if (SLF4J_MDC == null) return;
  try {
   SLF4J_MDC.getMethod("clear").invoke(null);
  } catch (Exception ignored) {
  }
 }

 private static void emit(String slf4jMethod, Level julLevel, String msg, Throwable ex) {
  String safeMsg = sanitize(msg);
  if (SLF4J_FACTORY != null && SLF4J_LOGGER != null) {
   try {
    Object logger = SLF4J_FACTORY.getMethod("getLogger", String.class).invoke(null, "NexusDesk");
    if (ex != null) {
     SLF4J_LOGGER.getMethod(slf4jMethod, String.class, Throwable.class).invoke(logger, safeMsg, ex);
    } else {
     SLF4J_LOGGER.getMethod(slf4jMethod, String.class).invoke(logger, safeMsg);
    }
    return;
   } catch (Exception ignored) {
   }
  }
  if (ex != null) JUL.log(julLevel, safeMsg, ex);
  else JUL.log(julLevel, safeMsg);
 }

 private static String sanitize(String msg) {
  if (msg == null) return "";
  return msg.replace('\r', ' ').replace('\n', ' ');
 }
}
