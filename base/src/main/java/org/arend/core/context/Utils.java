package org.arend.core.context;

import org.arend.core.context.binding.Binding;
import org.arend.naming.reference.Referable;
import org.arend.term.prettyprint.LocalExpressionPrettifier;

import java.util.*;

public class Utils {
  public static void trimToSize(List<?> list, int size) {
    if (size < list.size()) {
      list.subList(size, list.size()).clear();
    }
  }

  public static class RefContextSaver implements AutoCloseable {
    private final Map<Referable, Binding> myMap;
    private final LocalExpressionPrettifier myPrettifier;
    private final Set<Referable> myOriginalSet;

    public RefContextSaver(Map<Referable, Binding> map, LocalExpressionPrettifier prettifier) {
      myMap = map;
      myPrettifier = prettifier;
      myOriginalSet = new HashSet<>(map.keySet());
    }

    @Override
    public void close() {
      for (Iterator<Map.Entry<Referable, Binding>> iterator = myMap.entrySet().iterator(); iterator.hasNext(); ) {
        Map.Entry<Referable, Binding> entry = iterator.next();
        if (!myOriginalSet.contains(entry.getKey())) {
          myPrettifier.removeBinding(entry.getValue());
          iterator.remove();
        }
      }
    }
  }

  public static class ContextSaver implements AutoCloseable {
    private final List<?> myContext;
    private final int myOldContextSize;

    public ContextSaver(List<?> context) {
      myContext = context;
      myOldContextSize = context != null ? context.size() : 0;
    }

    @Override
    public void close() {
      if (myContext != null) {
        trimToSize(myContext, myOldContextSize);
      }
    }
  }

  public static class CompleteMapContextSaver<K, V> implements AutoCloseable {
    private final Map<K, V> myContext;
    private final Map<K, V> myOldContext;

    public CompleteMapContextSaver(Map<K, V> context) {
      myContext = context;
      myOldContext = new LinkedHashMap<>(context);
    }

    @Override
    public void close() {
      myContext.clear();
      myContext.putAll(myOldContext);
    }
  }
}
