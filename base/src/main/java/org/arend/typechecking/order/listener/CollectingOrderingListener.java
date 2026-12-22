package org.arend.typechecking.order.listener;

import org.arend.term.concrete.Concrete;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class CollectingOrderingListener implements OrderingListener {
  public interface Element {
    void feedTo(OrderingListener listener);
    List<? extends Concrete.ResolvableDefinition> getAllDefinitions();
    Element replace(List<? extends Concrete.ResolvableDefinition> definitions);
  }

  private record MyHeader(Concrete.ResolvableDefinition definition) implements Element {
    @Override
    public void feedTo(OrderingListener listener) {
      listener.headerFound(definition);
    }

    @Override
    public List<? extends Concrete.ResolvableDefinition> getAllDefinitions() {
      return Collections.singletonList(definition);
    }

    @Override
    public Element replace(List<? extends Concrete.ResolvableDefinition> definitions) {
      if (definitions.size() != 1) {
        throw new IllegalArgumentException();
      }
      return new MyHeader(definitions.getFirst());
    }
  }

  private record MyUnit(Concrete.ResolvableDefinition definition, boolean withLoops) implements Element {
    @Override
    public void feedTo(OrderingListener listener) {
      listener.unitFound(definition, withLoops);
    }

    @Override
    public List<? extends Concrete.ResolvableDefinition> getAllDefinitions() {
      return Collections.singletonList(definition);
    }

    @Override
    public Element replace(List<? extends Concrete.ResolvableDefinition> definitions) {
      if (definitions.size() != 1) {
        throw new IllegalArgumentException();
      }
      return new MyUnit(definitions.getFirst(), withLoops);
    }
  }

  private record MyDefinitions(List<? extends Concrete.ResolvableDefinition> definitions, CollectingOrderingListener.MyDefinitions.Kind kind) implements Element {
    enum Kind { CYCLE, PRE_BODIES, BODIES }

    @SuppressWarnings("unchecked")
    @Override
    public void feedTo(OrderingListener listener) {
      switch (kind) {
        case CYCLE -> listener.cycleFound((List<Concrete.ResolvableDefinition>) definitions);
        case PRE_BODIES -> listener.preBodiesFound((List<Concrete.ResolvableDefinition>) definitions);
        case BODIES -> listener.bodiesFound((List<Concrete.ResolvableDefinition>) definitions);
      }
    }

    @Override
    public List<? extends Concrete.ResolvableDefinition> getAllDefinitions() {
      return definitions;
    }

    @Override
    public Element replace(List<? extends Concrete.ResolvableDefinition> definitions) {
      return new MyDefinitions(definitions, kind);
    }
  }

  private final List<Element> myElements = new ArrayList<>();

  public boolean isEmpty() {
    return myElements.isEmpty();
  }

  public void clear() {
    myElements.clear();
  }

  public List<Element> getElements() {
    return myElements;
  }

  /**
   * Splits elements into parts that can be fed to different listeners.
   * All elements of a group of mutually recursive definitions belong to the same part.
   */
  public List<List<Element>> getParts() {
    List<List<Element>> result = new ArrayList<>();
    List<Element> current = null;
    for (Element element : myElements) {
      MyDefinitions.Kind kind = element instanceof MyDefinitions definitions ? definitions.kind : null;
      if (kind == MyDefinitions.Kind.PRE_BODIES) {
        current = new ArrayList<>();
        result.add(current);
      }
      if (current == null) {
        result.add(Collections.singletonList(element));
      } else {
        current.add(element);
      }
      if (kind == MyDefinitions.Kind.BODIES) {
        current = null;
      }
    }
    return result;
  }

  @Override
  public void unitFound(Concrete.ResolvableDefinition unit, boolean recursive) {
    myElements.add(new MyUnit(unit, recursive));
  }

  @Override
  public void cycleFound(List<Concrete.ResolvableDefinition> definitions) {
    myElements.add(new MyDefinitions(definitions, MyDefinitions.Kind.CYCLE));
  }

  @Override
  public void preBodiesFound(List<Concrete.ResolvableDefinition> definitions) {
    myElements.add(new MyDefinitions(definitions, MyDefinitions.Kind.PRE_BODIES));
  }

  @Override
  public void headerFound(Concrete.ResolvableDefinition definition) {
    myElements.add(new MyHeader(definition));
  }

  @Override
  public void bodiesFound(List<Concrete.ResolvableDefinition> bodies) {
    myElements.add(new MyDefinitions(bodies, MyDefinitions.Kind.BODIES));
  }

  public void feed(OrderingListener listener) {
    for (Element element : myElements) {
      element.feedTo(listener);
    }
  }
}
