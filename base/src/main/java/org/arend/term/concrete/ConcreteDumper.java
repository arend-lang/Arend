package org.arend.term.concrete;

import org.arend.error.SourcePosition;
import org.arend.ext.prettyprinting.doc.Doc;
import org.arend.ext.error.SourceInfo;
import org.arend.ext.reference.DataContainer;
import org.arend.ext.reference.Precedence;
import org.arend.naming.reference.*;
import org.arend.term.group.ConcreteGroup;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Writes a parsed {@link Concrete} tree (or a whole {@link ConcreteGroup}) as indented text, one node per line,
 * with the source position of every node. It is used to check that two front ends (the CLI parser and the
 * IntelliJ PSI + {@link org.arend.term.abs.ConcreteBuilder}) produce the same trees.
 *
 * <p>The traversal is reflective, so that no field of any node kind is missed: every non-static field of every
 * object from the {@code org.arend.term}, {@code org.arend.naming} and {@code org.arend.ext} packages is written, sorted by name. The exceptions are:
 * <ul>
 *   <li>{@link Referable}s are leaves: their text, their kind and (for global ones) precedence and alias are
 *       written, but not their parents or typechecking state;</li>
 *   <li>{@link Doc}s are skipped (the CLI parser ignores doc comments);</li>
 *   <li>fields named {@code data}/{@code myData}, and any object from another package (such as a PSI element),
 *       are written as positions, next to the class name of the node.</li>
 * </ul>
 * References are written unresolved, as the parser produces them.
 */
public class ConcreteDumper {
  private static final Map<Class<?>, List<Field>> FIELDS = new ConcurrentHashMap<>();

  private final StringBuilder myBuilder = new StringBuilder();
  private final Function<Object, String> myPosition;
  private final Set<Object> myInProgress = Collections.newSetFromMap(new IdentityHashMap<>());

  /**
   * @param position maps the {@code data} of a node to {@code line:column} (both 1-based), or returns null if it
   *                 does not know the object; {@link SourcePosition}s and {@link DataContainer}s are handled before
   *                 it is called.
   */
  public ConcreteDumper(@NotNull Function<Object, String> position) {
    myPosition = position;
  }

  public ConcreteDumper() {
    this(obj -> null);
  }

  public static String dump(Object object, Function<Object, String> position) {
    ConcreteDumper dumper = new ConcreteDumper(position);
    dumper.write(object, 0);
    return dumper.myBuilder.toString();
  }

  public static String dump(Object object) {
    return dump(object, obj -> null);
  }

  public String getResult() {
    return myBuilder.toString();
  }

  public void write(Object object, int indent) {
    writeValue(object, indent);
    myBuilder.append('\n');
  }

  private void indent(int indent) {
    myBuilder.repeat("  ", indent);
  }

  private String position(Object data) {
    for (int i = 0; i < 8 && data != null; i++) {
      if (data instanceof SourcePosition pos) {
        return pos.line + ":" + pos.column;
      }
      String result = myPosition.apply(data);
      if (result != null) {
        return result;
      }
      if (data instanceof Referable && data instanceof SourceInfo info && !(data instanceof DataContainer)) {
        return info.positionTextRepresentation();
      }
      if (data instanceof DataContainer container && container.getData() != data) {
        data = container.getData();
      } else {
        break;
      }
    }
    return data == null ? "-" : "?" + data.getClass().getSimpleName();
  }

  private static boolean isLeaf(Object value) {
    return value instanceof String || value instanceof Number || value instanceof Boolean || value instanceof Character || value instanceof Enum<?>;
  }

  private static String precedence(Precedence prec) {
    return prec == null ? "null" : prec.toString();
  }

  private void writeReferable(Referable ref) {
    myBuilder.append("ref '").append(ref.textRepresentation()).append('\'');
    if (ref instanceof LongUnresolvedReference longRef) {
      myBuilder.append(" path=").append(String.join(".", longRef.getPath()));
    }
    if (ref instanceof ParameterReferable paramRef) {
      myBuilder.append(" param#").append(paramRef.getIndex());
    }
    if (ref instanceof GlobalReferable global) {
      myBuilder.append(" kind=").append(global.getKind());
      myBuilder.append(" prec=").append(precedence(global.getPrecedence()));
      if (global.getAliasName() != null) {
        myBuilder.append(" alias='").append(global.getAliasName()).append("' aliasPrec=").append(precedence(global.getAliasPrecedence()));
      }
    } else {
      myBuilder.append(" local=").append(ref.isLocalRef());
    }
    if (ref instanceof DataContainer container) {
      myBuilder.append(" @").append(position(container.getData()));
    } else if (ref instanceof SourceInfo info) {
      myBuilder.append(" @").append(info.positionTextRepresentation());
    }
  }

  private static List<Field> getFields(Class<?> clazz) {
    return FIELDS.computeIfAbsent(clazz, c -> {
      List<Field> result = new ArrayList<>();
      for (Class<?> cur = c; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
        for (Field field : cur.getDeclaredFields()) {
          if (Modifier.isStatic(field.getModifiers()) || Modifier.isTransient(field.getModifiers()) || field.isSynthetic() || Doc.class.isAssignableFrom(field.getType())) {
            continue;
          }
          field.setAccessible(true);
          result.add(field);
        }
      }
      result.sort(Comparator.comparing(Field::getName).thenComparing(f -> f.getDeclaringClass().getName()));
      return result;
    });
  }

  private static boolean isNode(Object value) {
    String name = value.getClass().getName();
    return (name.startsWith("org.arend.term.") || name.startsWith("org.arend.ext.") || name.startsWith("org.arend.naming.")) && !(value instanceof Doc);
  }

  private void writeValue(@Nullable Object value, int indent) {
    if (value == null) {
      myBuilder.append("null");
    } else if (isLeaf(value)) {
      myBuilder.append(value instanceof String ? "'" + value + "'" : value.toString());
    } else if (value instanceof SourcePosition pos) {
      myBuilder.append('@').append(position(pos));
    } else if (value instanceof Referable ref) {
      writeReferable(ref);
    } else if (value instanceof Precedence prec) {
      myBuilder.append(precedence(prec));
    } else if (value instanceof Doc) {
      myBuilder.append("<doc>");
    } else if (value instanceof Collection<?> || value instanceof Object[]) {
      Collection<?> collection = value instanceof Collection<?> c ? c : Arrays.asList((Object[]) value);
      if (collection.isEmpty()) {
        myBuilder.append("[]");
        return;
      }
      myBuilder.append('[');
      for (Object item : collection) {
        myBuilder.append('\n');
        indent(indent + 1);
        writeValue(item, indent + 1);
      }
      myBuilder.append('\n');
      indent(indent);
      myBuilder.append(']');
    } else if (value instanceof Map<?, ?> map) {
      writeValue(new ArrayList<>(map.entrySet()), indent);
    } else if (value instanceof Map.Entry<?, ?> entry) {
      myBuilder.append("entry {\n");
      indent(indent + 1);
      myBuilder.append("key = ");
      writeValue(entry.getKey(), indent + 1);
      myBuilder.append('\n');
      indent(indent + 1);
      myBuilder.append("value = ");
      writeValue(entry.getValue(), indent + 1);
      myBuilder.append('\n');
      indent(indent);
      myBuilder.append('}');
    } else if (isNode(value)) {
      if (!myInProgress.add(value)) {
        myBuilder.append("^").append(value.getClass().getSimpleName());
        return;
      }
      try {
        myBuilder.append(value.getClass().getSimpleName());
        List<Field> fields = getFields(value.getClass());
        for (Field field : fields) {
          if (isDataField(field, get(field, value))) {
            myBuilder.append(" @").append(position(get(field, value)));
          }
        }
        myBuilder.append(" {");
        boolean empty = true;
        for (Field field : fields) {
          Object fieldValue = get(field, value);
          if (isDataField(field, fieldValue) || fieldValue == null || Boolean.FALSE.equals(fieldValue) || fieldValue instanceof Collection<?> c && c.isEmpty() || fieldValue instanceof Map<?, ?> m && m.isEmpty()) {
            // Defaults are omitted to keep dumps small; both front ends omit them alike.
            continue;
          }
          myBuilder.append('\n');
          indent(indent + 1);
          myBuilder.append(field.getName()).append(" = ");
          writeValue(fieldValue, indent + 1);
          empty = false;
        }
        if (!empty) {
          myBuilder.append('\n');
          indent(indent);
        }
        myBuilder.append('}');
      } finally {
        myInProgress.remove(value);
      }
    } else {
      myBuilder.append('@').append(position(value));
    }
  }

  private static Object get(Field field, Object object) {
    try {
      return field.get(object);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  private static boolean isDataField(Field field, Object fieldValue) {
    return field.getName().equals("myData") || field.getName().equals("data");
  }
}
