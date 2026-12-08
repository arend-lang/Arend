package org.arend.frontend.parser;

import org.arend.ext.concrete.definition.ClassFieldKind;
import org.arend.ext.concrete.definition.FunctionKind;
import org.arend.ext.concrete.expr.ConcreteUniverseExpression;
import org.arend.ext.core.context.BindingVariance;
import org.arend.ext.error.ErrorReporter;
import org.arend.ext.error.GeneralError;
import org.arend.ext.module.ModuleLocation;
import org.arend.ext.reference.Precedence;
import org.arend.extImpl.DefaultMetaTypechecker;
import org.arend.frontend.reference.ParsedLocalReferable;
import org.arend.naming.reference.*;
import org.arend.term.Fixity;
import org.arend.term.concrete.Concrete;
import org.arend.term.group.*;
import org.arend.util.StringEscapeUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.*;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.arend.ext.prettyprinting.doc.DocFactory.nullDoc;
import static org.arend.frontend.parser.TokenKind.*;

/**
 * A recursive descent parser of Arend that builds {@link Concrete} directly.
 *
 * <p>The methods name the grammar rules they implement. Every decision looks at one or two tokens,
 * except for a few places where the grammar needs more: there the parser tries one alternative ({@link #speculate}) and
 * falls back to the other.
 *
 * <p>After a syntax error, the parser reports it, skips to the start of the next statement, class element,
 * constructor, coclause or clause, and goes on.
 */
public final class ArendParser {
  private final ModuleLocation myModule;
  private final ErrorReporter myErrorReporter;
  private final ArendTokenizer.Tokens myTokens;
  private int myPos;

  private int mySpeculation;
  private final List<GeneralError> myBufferedErrors = new ArrayList<>();

  private static final class SpeculationFailure extends RuntimeException {
    SpeculationFailure() {
      super(null, null, false, false);
    }
  }

  private static final SpeculationFailure SPECULATION_FAILURE = new SpeculationFailure();

  public ArendParser(@NotNull String text, @NotNull ModuleLocation module, @NotNull ErrorReporter errorReporter) {
    myModule = module;
    myErrorReporter = errorReporter;
    myTokens = ArendTokenizer.tokenize(text, (line, column, message) -> errorReporter.report(new ParserError(new Position(module, line, column), message)));
  }

  // Entry points

  public static @NotNull ConcreteGroup parseModule(@NotNull String text, @NotNull ModuleLocation module, @NotNull ErrorReporter errorReporter) {
    return new ArendParser(text, module, errorReporter).parseStatements();
  }

  /** {@code statements : statement* EOF} */
  public @NotNull ConcreteGroup parseStatements() {
    List<ConcreteStatement> statements = new ArrayList<>();
    ConcreteGroup group = new ConcreteGroup(nullDoc(), new FullModuleReferable(myModule), null, statements, Collections.emptyList(), Collections.emptyList());
    statementList(AccessModifier.PUBLIC, statements, group, null, false);
    return group;
  }

  /** Parses an expression at the start of the text (the rest is ignored); returns null after a syntax error. */
  public @Nullable Concrete.Expression parseExpression() {
    try {
      return expr(true);
    } catch (ParseException e) {
      return null;
    }
  }

  /**
   * Parses a definition at the start of the text; returns null after a syntax error. The rest of the text is ignored if
   * it starts with a token that may follow a definition (EOF, a statement, a class statement or '}').
   */
  public @Nullable ConcreteGroup parseDefinition(@NotNull AccessModifier accessModifier, @NotNull ConcreteGroup parent, @Nullable TCDefReferable enclosingClass) {
    try {
      ConcreteGroup result = definition(accessModifier, parent, enclosingClass);
      if (!canFollowDefinition(kind())) {
        throw syntaxError("a definition or a namespace command");
      }
      return result;
    } catch (ParseException e) {
      return null;
    }
  }

  /** Whether a token may follow the result type of a definition: the start of its body, or the next statement. */
  private static boolean canFollowResultType(TokenKind kind) {
    return canFollowClassStatement(kind) || switch (kind) {
      case FAT_ARROW, COWITH, WITH, ELIM, LBRACE -> true;
      default -> false;
    };
  }

  /** Whether a token may follow a class statement, so it also ends a definition or a field in a class. */
  private static boolean canFollowClassStatement(TokenKind kind) {
    return canFollowDefinition(kind) || kind == WHERE;
  }

  private static boolean canFollowDefinition(TokenKind kind) {
    return isStatementStart(kind) || isDefinitionKeyword(kind) || switch (kind) {
      case EOF, RBRACE, PIPE, FIELD, PROPERTY, OVERRIDE, DEFAULT -> true;
      default -> false;
    };
  }

  // Tokens

  private TokenKind kind() {
    return myTokens.kind(myPos);
  }

  private TokenKind kind(int offset) {
    return myTokens.kind(myPos + offset);
  }

  private TokenKind kindAt(int index) {
    return myTokens.kind(index);
  }

  private boolean at(TokenKind kind) {
    return myTokens.kind(myPos) == kind;
  }

  /** Consumes the current token and returns its index. */
  private int next() {
    int index = myPos;
    if (myTokens.kind(index) != EOF) {
      myPos++;
    }
    return index;
  }

  private int expect(TokenKind kind, String what) {
    if (!at(kind)) {
      throw syntaxError(what);
    }
    return next();
  }

  /** Consumes a closing bracket; a missing one is reported, but does not abort the construct. */
  private void expectClosing(TokenKind kind) {
    if (at(kind)) {
      next();
    } else {
      reportSyntaxError("'" + kind.text + "'");
    }
  }

  private String text(int index) {
    return myTokens.text(index);
  }

  private Position position(int index) {
    return new Position(myModule, myTokens.line(index), myTokens.column(index));
  }

  /** The position right after a token, as that of an incomplete expression. */
  private Position positionAfter(int index) {
    return new Position(myModule, myTokens.line(index), myTokens.column(index) + text(index).length());
  }

  // Errors

  private void report(GeneralError error) {
    if (mySpeculation > 0) {
      myBufferedErrors.add(error);
    } else {
      myErrorReporter.report(error);
    }
  }

  private void error(int token, String message) {
    report(new ParserError(position(token), message));
  }

  private void warning(int token, String message) {
    report(new ParserError(GeneralError.Level.WARNING_UNUSED, position(token), message));
  }

  private String syntaxErrorMessage(String expected) {
    String text = text(myPos);
    return switch (kind()) {
      case INVALID_KEYWORD -> "Unknown keyword '" + text + "'";
      case ERROR_CHAR -> "Unexpected character '" + text + "'";
      case INCOMPLETE_STRING -> "Unclosed string literal";
      case EOF -> "Unexpected end of file" + (expected == null ? "" : ", expected " + expected);
      default -> "Unexpected '" + text + "'" + (expected == null ? "" : ", expected " + expected);
    };
  }

  private void reportSyntaxError(String expected) {
    if (mySpeculation > 0) {
      throw SPECULATION_FAILURE;
    }
    myErrorReporter.report(new ParserError(position(myPos), syntaxErrorMessage(expected)));
  }

  /** Reports a syntax error at the current token; the result is meant to be thrown. */
  private ParseException syntaxError(String expected) {
    reportSyntaxError(expected);
    return new ParseException();
  }

  /**
   * Tries an alternative. If it has a syntax error, nothing is consumed or reported, and the result is null.
   * Other errors that the alternative reports are kept.
   */
  private <T> T speculate(Supplier<T> parser) {
    int pos = myPos;
    int errors = myBufferedErrors.size();
    mySpeculation++;
    boolean failed = false;
    try {
      return parser.get();
    } catch (SpeculationFailure e) {
      failed = true;
      myPos = pos;
      myBufferedErrors.subList(errors, myBufferedErrors.size()).clear();
      return null;
    } finally {
      mySpeculation--;
      if (mySpeculation == 0 && !failed) {
        for (GeneralError error : myBufferedErrors) {
          myErrorReporter.report(error);
        }
        myBufferedErrors.clear();
      }
    }
  }

  /** Whether {@code parser} parses without a syntax error from the current token; consumes and reports nothing. */
  private boolean lookahead(Runnable parser) {
    int pos = myPos;
    int errors = myBufferedErrors.size();
    mySpeculation++;
    try {
      parser.run();
      return true;
    } catch (SpeculationFailure e) {
      return false;
    } catch (ParseException e) {
      return true;
    } finally {
      mySpeculation--;
      myPos = pos;
      myBufferedErrors.subList(errors, myBufferedErrors.size()).clear();
    }
  }

  // Error recovery

  private static boolean isOpening(TokenKind kind) {
    return kind == LPAREN || kind == LBRACE || kind == GOAL_START;
  }

  private static boolean isClosing(TokenKind kind) {
    return kind == RPAREN || kind == RBRACE;
  }

  private static boolean isDefinitionKeyword(TokenKind kind) {
    return switch (kind) {
      case FUNC, SFUNC, LEMMA, TYPE, COERCE, LEVEL, AXIOM, DATA, TRUNCATED, CLASS, RECORD, MODULE, META, INSTANCE, CONS -> true;
      default -> false;
    };
  }

  private static boolean isStatementStart(TokenKind kind) {
    return kind != LEVEL && isDefinitionKeyword(kind) || kind == OPEN || kind == IMPORT || kind == PRIVATE || kind == PROTECTED || kind == ATTR || kind == USE;
  }

  /**
   * Skips the rest of a construct that started at token {@code start} and has a syntax error: stops at a token that
   * satisfies {@code sync} outside of the brackets opened since {@code start}, at a bracket that closes an enclosing
   * construct, or at a definition keyword at the start of a line. Always consumes at least one token.
   */
  private void recover(int start, Predicate<TokenKind> sync) {
    int depth = 0;
    for (int i = start; i < myPos; i++) {
      TokenKind kind = kindAt(i);
      if (isOpening(kind)) {
        depth++;
      } else if (isClosing(kind) && depth > 0) {
        depth--;
      }
    }

    while (true) {
      TokenKind kind = kind();
      if (kind == EOF) break;
      boolean progressed = myPos > start;
      if (progressed && depth == 0 && sync.test(kind)) break;
      if (progressed && isDefinitionKeyword(kind) && myTokens.column(myPos) == 0) break;
      if (isOpening(kind)) {
        depth++;
      } else if (isClosing(kind)) {
        if (depth > 0) {
          depth--;
        } else if (kind == RBRACE && progressed) {
          break;
        }
      }
      myPos++;
    }
  }

  // Statements

  private void statementList(AccessModifier accessModifier, List<ConcreteStatement> statements, ConcreteGroup parent, TCDefReferable enclosingClass, boolean inBraces) {
    while (!at(EOF) && !(inBraces && at(RBRACE))) {
      int start = myPos;
      try {
        statements.addAll(statement(accessModifier, parent, enclosingClass));
      } catch (ParseException e) {
        recover(start, ArendParser::isStatementStart);
      }
    }
  }

  /**
   * <pre>
   * statement : accessMod? attributes? USE? definition                          # statDef
   *           | accessMod '{' statement* '}'                                    # statAccessMod
   *           | nsCmd longName nsUsing? ('\\hiding' '(' scId (',' scId)* ')')?  # statCmd
   * </pre>
   */
  private List<ConcreteStatement> statement(AccessModifier accessModifier, ConcreteGroup parent, TCDefReferable enclosingClass) {
    TokenKind kind = kind();
    if (kind == OPEN || kind == IMPORT) {
      return Collections.singletonList(new ConcreteStatement(null, namespaceCommand()));
    }
    if ((kind == PRIVATE || kind == PROTECTED) && kind(1) == LBRACE) {
      next();
      next();
      List<ConcreteStatement> statements = new ArrayList<>();
      statementList(kind == PRIVATE ? AccessModifier.PRIVATE : AccessModifier.PROTECTED, statements, parent, enclosingClass, true);
      expectClosing(RBRACE);
      return statements;
    }

    if (!isStatementStart(kind) && kind != LEVEL) {
      throw syntaxError("a definition or a namespace command");
    }
    AccessModifier defAccessModifier = accessModifierOpt(accessModifier);
    int attrToken = myPos;
    List<Concrete.ReferenceExpression> attributes = attributesOpt();
    int useToken = at(USE) ? next() : -1;
    ConcreteGroup group = definition(defAccessModifier, parent, enclosingClass);
    applyAttributes(attrToken, attributes, group);
    if (useToken >= 0 && group.definition() instanceof Concrete.Definition def) {
      if (parent.definition() instanceof Concrete.Definition parentDef) {
        def.setUseParent(parentDef.getData());
        parentDef.addUsedDefinition(def.getData());
      } else {
        error(useToken, "\\use must belong to a \\where-block of a definition");
      }
    }
    return Collections.singletonList(new ConcreteStatement(group, null));
  }

  /** {@code accessMod?}: the given modifier if there is none. */
  private AccessModifier accessModifierOpt(AccessModifier defaultModifier) {
    if (at(PRIVATE)) {
      next();
      return AccessModifier.PRIVATE;
    }
    if (at(PROTECTED)) {
      next();
      return AccessModifier.PROTECTED;
    }
    return defaultModifier;
  }

  /** {@code attributes : '\\attr' longName+} */
  private List<Concrete.ReferenceExpression> attributesOpt() {
    if (!at(ATTR)) return null;
    next();
    List<Concrete.ReferenceExpression> attributes = new ArrayList<>();
    do {
      attributes.add(longNameReference());
    } while (at(ID));
    return attributes;
  }

  private void applyAttributes(int attrToken, List<Concrete.ReferenceExpression> attributes, ConcreteGroup group) {
    if (attributes == null) return;
    if (!(group.definition() instanceof Concrete.Definition def)) {
      error(attrToken, "Attributes are not allowed here");
      return;
    }
    def.setAttributes(attributes);
    if (def.getData() instanceof LocatedReferableImpl referable) {
      referable.setHasAttributes(true);
    }
  }

  /** {@code longName : ID (DOT ID)*} */
  private List<String> longNamePath() {
    List<String> path = new ArrayList<>();
    path.add(text(expect(ID, "a name")));
    while (at(DOT) && kind(1) == ID) {
      next();
      path.add(text(next()));
    }
    return path;
  }

  private Concrete.ReferenceExpression longNameReference() {
    Position position = position(myPos);
    return new Concrete.ReferenceExpression(position, LongUnresolvedReference.make(position, longNamePath()));
  }

  /** {@code nsCmd longName nsUsing? ('\\hiding' '(' scId (',' scId)* ')')?} */
  private ConcreteNamespaceCommand namespaceCommand() {
    boolean isImport = kindAt(next()) == IMPORT;
    Position position = position(myPos);
    List<String> path = longNamePath();

    boolean hasNsUsing = false;
    boolean hasUsing = false;
    List<ConcreteNamespaceCommand.NameRenaming> opened = Collections.emptyList();
    if (at(USING) || at(LPAREN)) {
      // nsUsing : USING? '(' nsId? (',' nsId)* ')'
      hasNsUsing = true;
      if (at(USING)) {
        next();
        hasUsing = true;
      }
      expect(LPAREN, "'('");
      opened = new ArrayList<>();
      if (!at(RPAREN)) {
        if (!at(COMMA)) {
          opened.add(nameRenaming());
        }
        while (at(COMMA)) {
          next();
          opened.add(nameRenaming());
        }
      }
      expect(RPAREN, "')'");
    }

    List<ConcreteNamespaceCommand.NameHiding> hidden = new ArrayList<>();
    if (at(HIDING)) {
      next();
      expect(LPAREN, "'('");
      hidden.add(nameHiding());
      while (at(COMMA)) {
        next();
        hidden.add(nameHiding());
      }
      expect(RPAREN, "')'");
    }

    return new ConcreteNamespaceCommand(position, isImport, new LongUnresolvedReference(position, null, path), !hasNsUsing || hasUsing, opened, hidden);
  }

  /** {@code nsId : scId (AS precedence ID)?} where {@code scId : DOT? ID} */
  private ConcreteNamespaceCommand.NameRenaming nameRenaming() {
    boolean dot = at(DOT);
    if (dot) next();
    int id = expect(ID, "a name");
    Position position = position(id);
    Precedence precedence = null;
    String newName = null;
    if (at(AS)) {
      next();
      precedence = precedence();
      newName = text(expect(ID, "a name"));
    }
    return new ConcreteNamespaceCommand.NameRenaming(position, !dot, new NamedUnresolvedReference(position, text(id)), precedence, newName);
  }

  private ConcreteNamespaceCommand.NameHiding nameHiding() {
    boolean dot = at(DOT);
    if (dot) next();
    int id = expect(ID, "a name");
    Position position = position(id);
    return new ConcreteNamespaceCommand.NameHiding(position, !dot, new NamedUnresolvedReference(position, text(id)));
  }

  /** {@code where : '\\where' ('{' statement* '}' | statement)} */
  private void where(List<ConcreteStatement> statements, ConcreteGroup parent, TCDefReferable enclosingClass) {
    if (!at(WHERE)) return;
    next();
    if (at(LBRACE)) {
      next();
      statementList(AccessModifier.PUBLIC, statements, parent, enclosingClass, true);
      expectClosing(RBRACE);
    } else {
      int start = myPos;
      try {
        statements.addAll(statement(AccessModifier.PUBLIC, parent, enclosingClass));
      } catch (ParseException e) {
        recover(start, ArendParser::isStatementStart);
      }
    }
  }

  // Definitions

  private record DefId(int token, String name, Precedence precedence, String aliasName, Precedence aliasPrecedence) {}

  /** {@code defId : precedence ID alias?} and {@code alias : '\\alias' precedence ID} */
  private DefId defId() {
    Precedence precedence = precedence();
    int id = expect(ID, "a name");
    String aliasName = null;
    Precedence aliasPrecedence = Precedence.DEFAULT;
    if (at(ALIAS)) {
      next();
      aliasPrecedence = precedence();
      aliasName = text(expect(ID, "a name"));
    }
    return new DefId(id, text(id), precedence, aliasName, aliasPrecedence);
  }

  private static boolean isPrecedenceKeyword(TokenKind kind) {
    return switch (kind) {
      case INFIX_KW, INFIXL, INFIXR, FIX, FIXL, FIXR -> true;
      default -> false;
    };
  }

  /** {@code precedence : | associativity NUMBER} */
  private Precedence precedence() {
    Precedence.Associativity associativity;
    boolean isInfix;
    switch (kind()) {
      case INFIX_KW -> { associativity = Precedence.Associativity.NON_ASSOC; isInfix = true; }
      case INFIXL -> { associativity = Precedence.Associativity.LEFT_ASSOC; isInfix = true; }
      case INFIXR -> { associativity = Precedence.Associativity.RIGHT_ASSOC; isInfix = true; }
      case FIX -> { associativity = Precedence.Associativity.NON_ASSOC; isInfix = false; }
      case FIXL -> { associativity = Precedence.Associativity.LEFT_ASSOC; isInfix = false; }
      case FIXR -> { associativity = Precedence.Associativity.RIGHT_ASSOC; isInfix = false; }
      default -> {
        return Precedence.DEFAULT;
      }
    }
    next();
    int priority;
    try {
      priority = Integer.parseInt(text(expect(NUMBER, "a priority")));
    } catch (NumberFormatException e) {
      priority = -1;
    }
    if (priority < 0 || priority > Precedence.MAX_PRIORITY) {
      priority = Precedence.MAX_PRIORITY + 1;
    }
    return new Precedence(associativity, (byte) priority, isInfix);
  }

  /** {@code levelParams : DOT '{' ID (',' ID)* '}'} */
  private Concrete.LevelParameters levelParamsOpt() {
    if (!(at(DOT) && kind(1) == LBRACE)) return null;
    int start = next();
    next();
    List<LevelReferable> refs = new ArrayList<>();
    while (true) {
      int id = expect(ID, "a level parameter");
      refs.add(new DataLevelReferable(position(id), text(id)));
      if (!at(COMMA)) break;
      next();
    }
    expect(RBRACE, "'}'");
    return new Concrete.LevelParameters(position(start), refs);
  }

  private LocatedReferableImpl makeReferable(DefId defId, AccessModifier accessModifier, LocatedReferable parent, GlobalReferable.Kind kind) {
    return new LocatedReferableImpl(position(defId.token), accessModifier, defId.precedence, defId.name, defId.aliasPrecedence, defId.aliasName, parent, kind);
  }

  /** The parameters of {@code parentDef} that the definitions in its {@code \where} block get. */
  private static List<ParameterReferable> externalParameters(Concrete.ResolvableDefinition parentDef) {
    if (!(parentDef instanceof Concrete.Definition)) return Collections.emptyList();
    List<? extends Concrete.Parameter> parameters = parentDef.getParameters();
    if (parameters.isEmpty()) return Collections.emptyList();

    Set<String> eliminated = new HashSet<>();
    Concrete.FunctionBody body = parentDef instanceof Concrete.BaseFunctionDefinition ? ((Concrete.BaseFunctionDefinition) parentDef).getBody() : null;
    if (body instanceof Concrete.ElimFunctionBody) {
      if (body.getEliminatedReferences().isEmpty()) return Collections.emptyList();
      for (Concrete.ReferenceExpression reference : body.getEliminatedReferences()) {
        eliminated.add(reference.getReferent().getRefName());
      }
    }

    List<ParameterReferable> result = new ArrayList<>();
    int i = 0;
    for (Concrete.Parameter parameter : parameters) {
      for (Referable referable : parameter.getReferableList()) {
        if (referable != null && !eliminated.contains(referable.getRefName())) {
          result.add(new ParameterReferable(parentDef.getData(), i, referable, null));
        }
        i++;
      }
    }
    return result;
  }

  /**
   * <pre>
   * definition  : funcKw topDefId tele* (':' returnExpr2)? functionBody where?                                              # defFunction
   *             | TRUNCATED? '\\data' topDefId tele* (':' expr2)? dataBody where?                                           # defData
   *             | classKw topDefId NO_CLASSIFYING? fieldTele* ('\\extends' superClass (',' superClass)*)? classBody where?  # defClass
   *             | '\\module' ID where?                                                                                      # defModule
   *             | '\\meta' defId levelParams? (tele* '=>' expr)? where?                                                     # defMeta
   *             | instanceKw topDefId tele* (':' returnExpr2)? instanceBody where?                                          # defInstance
   * </pre>
   */
  private ConcreteGroup definition(AccessModifier accessModifier, ConcreteGroup parent, TCDefReferable enclosingClass) {
    return switch (kind()) {
      case FUNC, SFUNC, LEMMA, TYPE, COERCE, LEVEL, AXIOM -> functionDefinition(accessModifier, parent, enclosingClass);
      case TRUNCATED, DATA -> dataDefinition(accessModifier, parent, enclosingClass);
      case CLASS, RECORD -> classDefinition(accessModifier, parent, enclosingClass);
      case MODULE -> moduleDefinition(accessModifier, parent, enclosingClass);
      case META -> metaDefinition(accessModifier, parent, enclosingClass);
      case INSTANCE, CONS -> instanceDefinition(accessModifier, parent, enclosingClass);
      default -> throw syntaxError("a definition");
    };
  }

  private static final Concrete.Expression NO_EXPRESSION = null;

  private record ReturnType(Concrete.Expression type, Concrete.Expression typeLevel, boolean isTypeLevelPlus) {}

  private static final ReturnType NO_RETURN_TYPE = new ReturnType(NO_EXPRESSION, null, false);

  /**
   * <pre>
   * returnExpr  : expr ((LEVEL | LEVEL_PLUS) expr)? | (LEVEL | LEVEL_PLUS) atomFieldsAcc atomFieldsAcc
   * returnExpr2 : expr2 ((LEVEL | LEVEL_PLUS) expr2)? | (LEVEL | LEVEL_PLUS) atomFieldsAcc atomFieldsAcc
   * </pre>
   */
  private ReturnType returnExpr(boolean full) {
    return returnExpr(full, null);
  }

  /**
   * If {@code levelFollow} is not null, this is the result type of a definition or a field, and a '\level' after it
   * may also start the next statement, a '\level' function: it does unless the level is followed by a token in
   * {@code levelFollow}.
   */
  private ReturnType returnExpr(boolean full, Predicate<TokenKind> levelFollow) {
    if (at(LEVEL) || at(LEVEL_PLUS)) {
      boolean plus = kindAt(next()) == LEVEL_PLUS;
      Concrete.Expression type = atomFieldsAcc();
      return new ReturnType(type, atomFieldsAcc(), plus);
    }
    Concrete.Expression type = expr(full);
    if (levelFollow != null && atLevelFunction()) {
      ReturnType result = speculate(() -> {
        next();
        Concrete.Expression level = expr(full);
        if (!levelFollow.test(kind())) {
          throw syntaxError("a definition body");
        }
        return new ReturnType(type, level, false);
      });
      return result != null ? result : new ReturnType(type, null, false);
    }
    if (at(LEVEL) || at(LEVEL_PLUS)) {
      boolean plus = kindAt(next()) == LEVEL_PLUS;
      return new ReturnType(type, expr(full), plus);
    }
    return new ReturnType(type, null, false);
  }

  /** Whether the current token may start a '\\level' function: {@code '\\level' precedence? ID} and a token that may follow. */
  private boolean atLevelFunction() {
    if (!at(LEVEL)) return false;
    if (isPrecedenceKeyword(kind(1))) return true;
    if (kind(1) != ID) return false;
    TokenKind kind = kind(2);
    if (canFollowResultType(kind) || kind == COLON || kind == DOT || kind == ALIAS) return true;
    int pos = myPos;
    myPos += 2;
    boolean result = atTeleStart();
    myPos = pos;
    return result;
  }

  /** {@code elim : '\\with' | '\\elim' ID (',' ID)*} */
  private List<Concrete.ReferenceExpression> elim() {
    List<Concrete.ReferenceExpression> result = new ArrayList<>();
    if (kindAt(next()) == ELIM) {
      while (true) {
        int id = expect(ID, "a variable");
        Position position = position(id);
        result.add(new Concrete.ReferenceExpression(position, new NamedUnresolvedReference(position, text(id))));
        if (!at(COMMA)) break;
        next();
      }
    }
    return result;
  }

  private boolean atElim() {
    return at(WITH) || at(ELIM);
  }

  /** Whether a parameter loop goes on at a '{': not when it opens a block of clauses or coclauses. */
  private boolean atBraceBlock() {
    return at(LBRACE) && (kind(1) == PIPE || kind(1) == RBRACE);
  }

  /** {@code funcKw topDefId tele* (':' returnExpr2)? functionBody where?} */
  private ConcreteGroup functionDefinition(AccessModifier accessModifier, ConcreteGroup parent, TCDefReferable enclosingClass) {
    int kwToken = next();
    FunctionKind kind = switch (kindAt(kwToken)) {
      case COERCE -> FunctionKind.COERCE;
      case LEVEL -> FunctionKind.LEVEL;
      case LEMMA -> FunctionKind.LEMMA;
      case TYPE -> FunctionKind.TYPE;
      case SFUNC -> FunctionKind.SFUNC;
      case AXIOM -> FunctionKind.AXIOM;
      default -> FunctionKind.FUNC;
    };
    DefId defId = defId();
    Concrete.LevelParameters levelParams = levelParamsOpt();
    LocatedReferableImpl referable = makeReferable(defId, accessModifier, parent.referable(), GlobalReferable.Kind.FUNCTION);

    List<Concrete.Parameter> parameters = new ArrayList<>();
    while (atTeleStart() && !atBraceBlock()) {
      // '{' may also open the clauses of the function
      if (at(LBRACE)) {
        if (speculate(() -> { lamTele(true, parameters); return true; }) == null) break;
      } else {
        lamTele(true, parameters);
      }
    }
    ReturnType returnType = NO_RETURN_TYPE;
    if (at(COLON)) {
      next();
      returnType = returnExpr(false, ArendParser::canFollowResultType);
    }

    // functionBody : '=>' expr | '\\cowith' coClauses | elim? clauses
    Concrete.FunctionBody body;
    boolean cowith = false;
    if (at(FAT_ARROW)) {
      next();
      body = new Concrete.TermFunctionBody(position(kwToken), expr(true));
    } else if (at(COWITH)) {
      body = new Concrete.CoelimFunctionBody(position(next()), new ArrayList<>());
      cowith = true;
    } else {
      int bodyStart = myPos;
      List<Concrete.ReferenceExpression> eliminated = atElim() ? elim() : new ArrayList<>();
      body = new Concrete.ElimFunctionBody(position(bodyStart), eliminated, functionClauses());
    }

    Concrete.FunctionDefinition definition = new Concrete.FunctionDefinition(kind, referable, levelParams, parameters, returnType.type, returnType.typeLevel, body);
    definition.setGroupoidalLevelProof(returnType.isTypeLevelPlus);
    List<ConcreteStatement> statements = new ArrayList<>();
    ConcreteGroup group = new ConcreteGroup(nullDoc(), referable, definition, statements, Collections.emptyList(), externalParameters(parent.definition()));
    if (cowith) {
      coClausesWithStatements(statements, group, referable, enclosingClass, body.getCoClauseElements());
    }
    definition.enclosingClass = enclosingClass;
    where(statements, group, enclosingClass);
    return group;
  }

  private void coClausesWithStatements(List<ConcreteStatement> statements, ConcreteGroup group, TCDefReferable enclosingDefinition, TCDefReferable enclosingClass, List<Concrete.CoClauseElement> elements) {
    List<ConcreteGroup> dynamicGroups = new ArrayList<>();
    coClauses(dynamicGroups, group, enclosingDefinition, enclosingClass, elements);
    for (ConcreteGroup dynamicGroup : dynamicGroups) {
      statements.add(new ConcreteStatement(dynamicGroup, null));
    }
  }

  /** {@code clauses : '{' clause? ('|' clause)* '}' | ('|' clause)*} */
  private List<Concrete.FunctionClause> functionClauses() {
    if (at(LBRACE)) {
      next();
      return braceClauses();
    }
    List<Concrete.FunctionClause> clauses = new ArrayList<>();
    while (at(PIPE)) {
      next();
      clauseWithRecovery(clauses);
    }
    return clauses;
  }

  /** {@code clause? ('|' clause)* '}'} after a '{' */
  private List<Concrete.FunctionClause> braceClauses() {
    List<Concrete.FunctionClause> clauses = new ArrayList<>();
    if (!at(PIPE) && !at(RBRACE)) {
      clauseWithRecovery(clauses);
    }
    while (at(PIPE)) {
      next();
      clauseWithRecovery(clauses);
    }
    expectClosing(RBRACE);
    return clauses;
  }

  private static boolean isClauseSync(TokenKind kind) {
    return kind == PIPE || kind == WHERE || isStatementStart(kind);
  }

  private void clauseWithRecovery(List<Concrete.FunctionClause> clauses) {
    if (mySpeculation > 0) {
      clauses.add(clause());
      return;
    }
    int start = myPos;
    try {
      clauses.add(clause());
    } catch (ParseException e) {
      recover(start, ArendParser::isClauseSync);
    }
  }

  /** {@code clause : pattern (',' pattern)* ('=>' expr)?} */
  private Concrete.FunctionClause clause() {
    int start = myPos;
    List<Concrete.Pattern> patterns = new ArrayList<>();
    patterns.add(pattern());
    while (at(COMMA)) {
      next();
      patterns.add(pattern());
    }
    Concrete.Expression expression = null;
    if (at(FAT_ARROW)) {
      next();
      expression = expr(true);
    }
    return new Concrete.FunctionClause(position(start), patterns, expression);
  }

  /** {@code withBody : '\\with' '{' clause? ('|' clause)* '}'} */
  private List<Concrete.FunctionClause> withBody() {
    next();
    expect(LBRACE, "'{'");
    return braceClauses();
  }

  /** {@code '\\meta' defId levelParams? (tele* '=>' expr)? where?} */
  private ConcreteGroup metaDefinition(AccessModifier accessModifier, ConcreteGroup parent, TCDefReferable enclosingClass) {
    next();
    DefId defId = defId();
    Concrete.LevelParameters levelParams = levelParamsOpt();
    MetaReferable referable = new MetaReferable(position(defId.token), accessModifier, defId.precedence, defId.name, defId.aliasPrecedence, defId.aliasName, new DefaultMetaTypechecker(), null, parent.referable());
    Concrete.MetaDefinition definition = null;
    if (atTeleStart() || at(FAT_ARROW)) {
      List<Concrete.Parameter> parameters = new ArrayList<>();
      while (atTeleStart()) {
        lamTele(false, parameters);
      }
      expect(FAT_ARROW, "'=>'");
      definition = new Concrete.MetaDefinition(referable, levelParams, parameters, expr(true));
    }
    List<ConcreteStatement> statements = at(WHERE) ? new ArrayList<>() : Collections.emptyList();
    ConcreteGroup group = new ConcreteGroup(nullDoc(), referable, definition, statements, Collections.emptyList(), Collections.emptyList());
    where(statements, group, enclosingClass);
    return group;
  }

  /** {@code '\\module' ID where?} */
  private ConcreteGroup moduleDefinition(AccessModifier accessModifier, ConcreteGroup parent, TCDefReferable enclosingClass) {
    next();
    int id = expect(ID, "a name");
    LocatedReferableImpl referable = new LocatedReferableImpl(position(id), accessModifier, Precedence.DEFAULT, text(id), Precedence.DEFAULT, null, parent.referable(), GlobalReferable.Kind.OTHER);
    List<ConcreteStatement> statements = at(WHERE) ? new ArrayList<>() : Collections.emptyList();
    ConcreteGroup group = new ConcreteGroup(nullDoc(), referable, null, statements, Collections.emptyList(), Collections.emptyList());
    where(statements, group, enclosingClass);
    return group;
  }

  /**
   * <pre>
   * instanceKw topDefId tele* (':' returnExpr2)? instanceBody where?
   * instanceBody : '=>' expr | elim clauses | '\\cowith' coClauses | ('|' coClause)*
   * </pre>
   */
  private ConcreteGroup instanceDefinition(AccessModifier accessModifier, ConcreteGroup parent, TCDefReferable enclosingClass) {
    int kwToken = next();
    boolean isInstance = kindAt(kwToken) == INSTANCE;
    DefId defId = defId();
    Concrete.LevelParameters levelParams = levelParamsOpt();
    List<Concrete.Parameter> parameters = new ArrayList<>();
    while (atTeleStart()) {
      lamTele(true, parameters);
    }
    LocatedReferableImpl referable = makeReferable(defId, accessModifier, parent.referable(), isInstance ? GlobalReferable.Kind.INSTANCE : GlobalReferable.Kind.DEFINED_CONSTRUCTOR);
    ReturnType returnType = NO_RETURN_TYPE;
    if (at(COLON)) {
      next();
      returnType = returnExpr(false, ArendParser::canFollowResultType);
    }

    Concrete.FunctionBody body;
    boolean coclauses = false;
    boolean bracedCoclauses = false;
    if (at(FAT_ARROW)) {
      next();
      body = new Concrete.TermFunctionBody(position(kwToken), expr(true));
    } else if (atElim()) {
      int bodyStart = myPos;
      List<Concrete.ReferenceExpression> eliminated = elim();
      body = new Concrete.ElimFunctionBody(position(bodyStart), eliminated, functionClauses());
    } else {
      body = new Concrete.CoelimFunctionBody(position(myPos), new ArrayList<>());
      if (at(COWITH)) {
        next();
        bracedCoclauses = true;
      }
      coclauses = true;
    }

    Concrete.FunctionDefinition definition = new Concrete.FunctionDefinition(isInstance ? FunctionKind.INSTANCE : FunctionKind.CONS, referable, levelParams, parameters, returnType.type, returnType.typeLevel, body);
    definition.setGroupoidalLevelProof(returnType.isTypeLevelPlus);
    List<ConcreteStatement> statements = new ArrayList<>();
    ConcreteGroup group = new ConcreteGroup(nullDoc(), referable, definition, statements, Collections.emptyList(), externalParameters(parent.definition()));
    if (coclauses) {
      List<ConcreteGroup> dynamicGroups = new ArrayList<>();
      if (bracedCoclauses) {
        coClauses(dynamicGroups, group, referable, enclosingClass, body.getCoClauseElements());
      } else {
        coClauseList(dynamicGroups, group, referable, enclosingClass, body.getCoClauseElements());
      }
      for (ConcreteGroup dynamicGroup : dynamicGroups) {
        statements.add(new ConcreteStatement(dynamicGroup, null));
      }
    }
    definition.enclosingClass = enclosingClass;
    where(statements, group, enclosingClass);
    return group;
  }

  // Coclauses

  /** {@code coClauses : ('|' coClause)* | '{' ('|' coClause)* '}'} */
  private void coClauses(List<? super ConcreteGroup> dynamicGroups, ConcreteGroup parentGroup, TCDefReferable enclosingDefinition, TCDefReferable enclosingClass, List<Concrete.CoClauseElement> result) {
    if (at(LBRACE)) {
      next();
      coClauseList(dynamicGroups, parentGroup, enclosingDefinition, enclosingClass, result);
      expectClosing(RBRACE);
    } else {
      coClauseList(dynamicGroups, parentGroup, enclosingDefinition, enclosingClass, result);
    }
  }

  /** {@code ('|' coClause)*} */
  private void coClauseList(List<? super ConcreteGroup> dynamicGroups, ConcreteGroup parentGroup, TCDefReferable enclosingDefinition, TCDefReferable enclosingClass, List<Concrete.CoClauseElement> result) {
    while (at(PIPE)) {
      next();
      if (mySpeculation > 0) {
        result.add(coClause(dynamicGroups, parentGroup, enclosingClass, enclosingDefinition, false));
        continue;
      }
      int start = myPos;
      try {
        result.add(coClause(dynamicGroups, parentGroup, enclosingClass, enclosingDefinition, false));
      } catch (ParseException e) {
        recover(start, ArendParser::isClauseSync);
      }
    }
  }

  /**
   * <pre>
   * coClause : longName (AS precedence ID)? coClauseBody
   * coClauseBody : '{' ('|' localCoClause)* '}'                     # coClauseRec
   *              | lamParam* (COLON returnExpr2)? coClauseDefBody   # coClauseDef
   * coClauseDefBody : '=>' expr | '\\cowith' coClauses | elim? ('{' clause? ('|' clause)* '}')?
   * </pre>
   */
  private Concrete.CoClauseElement coClause(List<? super ConcreteGroup> dynamicGroups, ConcreteGroup parentGroup, TCDefReferable enclosingClass, TCDefReferable enclosingDefinition, boolean isDefault) {
    int start = myPos;
    Position position = position(start);
    List<String> path = longNamePath();
    int precedenceToken = -1;
    Precedence precedence = null;
    String newName = null;
    if (at(AS)) {
      next();
      precedenceToken = myPos;
      precedence = precedence();
      newName = text(expect(ID, "a name"));
    }

    if (at(LBRACE) && kind(1) == RBRACE || at(LBRACE) && kind(1) == PIPE) {
      int braceToken = myPos;
      List<Concrete.ClassFieldImpl> subClauses = kind(1) == RBRACE ? localCoClauseBlock() : speculate(this::localCoClauseBlock);
      if (subClauses != null) {
        if (precedenceToken >= 0 && precedenceToken < myPos && kindAt(precedenceToken) != ID) {
          error(precedenceToken, "Precedence is ignored");
        }
        return new Concrete.ClassFieldImpl(position, LongUnresolvedReference.make(position, path), null, new Concrete.Coclauses(position(braceToken), subClauses), isDefault);
      }
    }

    // The parameters of a coclause function get a referable even if they are '_', since the function may eliminate
    // them; those of a coclause implemented by an expression are those of a lambda.
    int firstParam = myPos;
    List<Concrete.Parameter> parameters = new ArrayList<>();
    List<Concrete.Pattern> patterns = lamParams(parameters, false, true, false);
    if (at(FAT_ARROW) && newName == null && precedenceToken < 0) {
      next();
      Concrete.Expression term = expr(true);
      if (!parameters.isEmpty() || !patterns.isEmpty()) {
        parameters.replaceAll(ArendParser::withoutUnnamedReferables);
        term = Concrete.PatternLamExpression.make(position(firstParam), parameters, patterns, BindingVariance.INVARIANT, term);
      }
      return new Concrete.ClassFieldImpl(position, LongUnresolvedReference.make(position, path), term, null, isDefault);
    }
    ReturnType returnType = NO_RETURN_TYPE;
    if (at(COLON)) {
      next();
      returnType = returnExpr(false, ArendParser::canFollowResultType);
    }

    LocatedReferableImpl referable = new LocatedReferableImpl(position, AccessModifier.PROTECTED, precedence == null ? Precedence.DEFAULT : precedence, newName != null ? newName : path.getLast(), Precedence.DEFAULT, null, parentGroup.referable(), GlobalReferable.Kind.COCLAUSE_FUNCTION);
    Referable fieldRef = LongUnresolvedReference.make(position, path);
    Concrete.FunctionBody body;
    boolean cowith = false;
    int bodyStart = myPos;
    if (at(FAT_ARROW)) {
      next();
      body = new Concrete.TermFunctionBody(position(bodyStart), expr(true));
    } else if (at(COWITH)) {
      next();
      body = new Concrete.CoelimFunctionBody(position(bodyStart), new ArrayList<>());
      cowith = true;
    } else {
      List<Concrete.ReferenceExpression> eliminated = atElim() ? elim() : new ArrayList<>();
      List<Concrete.FunctionClause> clauses;
      if (at(LBRACE)) {
        next();
        clauses = braceClauses();
      } else {
        clauses = new ArrayList<>();
      }
      body = new Concrete.ElimFunctionBody(position(bodyStart), eliminated, clauses);
    }
    for (Concrete.Pattern pattern : patterns) {
      if (pattern != null) {
        error(pattern, "Patterns are not allowed in coclause functions");
        break;
      }
    }

    Concrete.CoClauseFunctionDefinition definition = new Concrete.CoClauseFunctionDefinition(isDefault ? FunctionKind.CLASS_COCLAUSE : FunctionKind.FUNC_COCLAUSE, referable, enclosingDefinition, fieldRef, parameters, returnType.type, returnType.typeLevel, body);
    definition.setGroupoidalLevelProof(returnType.isTypeLevelPlus);
    ConcreteGroup group = new ConcreteGroup(nullDoc(), referable, definition, Collections.emptyList(), Collections.emptyList(), externalParameters(parentGroup.definition()));
    if (cowith) {
      coClauses(dynamicGroups, group, referable, enclosingClass, body.getCoClauseElements());
    }
    dynamicGroups.add(group);
    definition.enclosingClass = enclosingClass;
    return new Concrete.CoClauseFunctionReference(fieldRef, referable, isDefault);
  }

  private void error(Concrete.Pattern pattern, String message) {
    report(new ParserError((Position) pattern.getData(), message));
  }

  /** The referable of a '_' binder. */
  private static boolean isUnnamed(Referable referable) {
    return referable != null && "_".equals(referable.getRefName());
  }

  /** Replaces the unnamed referables of '_' by null. */
  private static Concrete.Parameter withoutUnnamedReferables(Concrete.Parameter parameter) {
    if (parameter instanceof Concrete.NameParameter name) {
      Referable referable = name.getReferable();
      return isUnnamed(referable) ? new Concrete.NameParameter(name.getData(), name.isExplicit(), null, name.getVariance()) : name;
    }
    if (parameter instanceof Concrete.TelescopeParameter tele) {
      List<Referable> referables = new ArrayList<>(tele.getReferableList().size());
      for (Referable referable : tele.getReferableList()) {
        referables.add(isUnnamed(referable) ? null : referable);
      }
      tele.setReferableList(referables);
    }
    return parameter;
  }

  /** {@code '{' ('|' localCoClause)* '}'} */
  private List<Concrete.ClassFieldImpl> localCoClauseBlock() {
    expect(LBRACE, "'{'");
    List<Concrete.ClassFieldImpl> result = new ArrayList<>();
    while (at(PIPE)) {
      next();
      result.add(localCoClause());
    }
    expect(RBRACE, "'}'");
    return result;
  }

  /** {@code localCoClause : longName lamParam* ('=>' expr | '{' ('|' localCoClause)* '}')} */
  private Concrete.ClassFieldImpl localCoClause() {
    int start = myPos;
    Position position = position(start);
    List<String> path = longNamePath();
    int firstParam = myPos;
    List<Concrete.Parameter> parameters = new ArrayList<>();
    List<Concrete.Pattern> patterns = lamParams(parameters, true);
    if (at(FAT_ARROW)) {
      next();
      Concrete.Expression term = expr(true);
      if (!parameters.isEmpty() || !patterns.isEmpty()) {
        term = Concrete.PatternLamExpression.make(position(firstParam), parameters, patterns, BindingVariance.INVARIANT, term);
      }
      return new Concrete.ClassFieldImpl(position, LongUnresolvedReference.make(position, path), term, null, false);
    }
    if (!at(LBRACE)) {
      throw syntaxError("'=>' or '{'");
    }
    if (!parameters.isEmpty() || !patterns.isEmpty()) {
      error(firstParam, "Parameters are allowed only before '=> <expression>'");
    }
    List<Concrete.ClassFieldImpl> subClauses = localCoClauseBlock();
    return new Concrete.ClassFieldImpl(position, LongUnresolvedReference.make(position, path), null, new Concrete.Coclauses(position, subClauses), false);
  }

  // Data types

  /**
   * <pre>
   * TRUNCATED? '\\data' topDefId tele* (':' expr2)? dataBody where?
   * dataBody : elim constructorClauses | ('=>' '|'? constructor)? ('|' constructor)*
   * </pre>
   */
  private ConcreteGroup dataDefinition(AccessModifier accessModifier, ConcreteGroup parent, TCDefReferable enclosingClass) {
    boolean isTruncated = false;
    if (at(TRUNCATED)) {
      next();
      isTruncated = true;
    }
    expect(DATA, "'\\data'");
    DefId defId = defId();
    Concrete.LevelParameters levelParams = levelParamsOpt();
    List<Concrete.TypeParameter> parameters = new ArrayList<>();
    while (atTeleStart()) {
      typeTele(true, parameters);
    }
    Concrete.UniverseExpression universe = null;
    if (at(COLON)) {
      next();
      int typeStart = myPos;
      Concrete.Expression type = expr(false);
      if (type instanceof Concrete.UniverseExpression universeExpression) {
        universe = universeExpression;
      } else {
        error(typeStart, "Specified type of the data definition is not a universe");
      }
    }

    LocatedReferableImpl referable = makeReferable(defId, accessModifier, parent.referable(), GlobalReferable.Kind.DATA);
    List<Concrete.ReferenceExpression> eliminated = atElim() ? elim() : null;
    Concrete.DataDefinition definition = new Concrete.DataDefinition(referable, levelParams, parameters, eliminated, isTruncated, universe, new ArrayList<>());
    definition.enclosingClass = enclosingClass;
    if (eliminated != null) {
      constructorClauses(definition, accessModifier);
    } else {
      int bodyStart = myPos;
      List<Concrete.Constructor> constructors = new ArrayList<>();
      if (at(FAT_ARROW)) {
        next();
        if (at(PIPE)) next();
        constructorWithRecovery(definition, constructors, accessModifier);
      }
      while (at(PIPE)) {
        if (enclosingClass != null) {
          // In a class, '|' may also start the next class statement: it does unless the constructor is followed by a
          // token that may follow a class statement.
          Concrete.Constructor constructor = speculate(() -> {
            next();
            Concrete.Constructor result = constructor(definition, accessModifier);
            if (!canFollowClassStatement(kind())) {
              throw syntaxError("'|' or '}'");
            }
            return result;
          });
          if (constructor == null) break;
          constructors.add(constructor);
          continue;
        }
        next();
        constructorWithRecovery(definition, constructors, accessModifier);
      }
      definition.getConstructorClauses().add(new Concrete.ConstructorClause(position(bodyStart), null, constructors));
    }

    List<ConcreteStatement> statements = new ArrayList<>();
    ConcreteGroup group = new ConcreteGroup(nullDoc(), referable, definition, statements, Collections.emptyList(), externalParameters(parent.definition()));
    where(statements, group, enclosingClass);
    return group;
  }

  /**
   * <pre>
   * constructorClauses : '{' constructorClause* '}' | constructorClause*
   * constructorClause : '|' pattern (',' pattern)* '=>' (constructor | '{' '|'? constructor ('|' constructor)* '}')
   * </pre>
   */
  private void constructorClauses(Concrete.DataDefinition definition, AccessModifier dataAccessModifier) {
    boolean braces = at(LBRACE);
    if (braces) next();
    while (at(PIPE)) {
      int start = next();
      try {
        List<Concrete.Pattern> patterns = new ArrayList<>();
        patterns.add(pattern());
        while (at(COMMA)) {
          next();
          patterns.add(pattern());
        }
        expect(FAT_ARROW, "'=>'");
        List<Concrete.Constructor> constructors = new ArrayList<>();
        if (at(LBRACE)) {
          next();
          if (at(PIPE)) next();
          constructorWithRecovery(definition, constructors, dataAccessModifier);
          while (at(PIPE)) {
            next();
            constructorWithRecovery(definition, constructors, dataAccessModifier);
          }
          expectClosing(RBRACE);
        } else {
          constructorWithRecovery(definition, constructors, dataAccessModifier);
        }
        definition.getConstructorClauses().add(new Concrete.ConstructorClause(position(start), patterns, constructors));
      } catch (ParseException e) {
        if (mySpeculation > 0) throw e;
        recover(start, ArendParser::isClauseSync);
      }
    }
    if (braces) {
      expectClosing(RBRACE);
    }
  }

  private void constructorWithRecovery(Concrete.DataDefinition definition, List<Concrete.Constructor> constructors, AccessModifier dataAccessModifier) {
    int start = myPos;
    try {
      constructors.add(constructor(definition, dataAccessModifier));
    } catch (ParseException e) {
      if (mySpeculation > 0) throw e;
      recover(start, ArendParser::isClauseSync);
    }
  }

  /** {@code constructor : accessMod? COERCE? defId tele* (':' expr2)? (elim? '{' clause? ('|' clause)* '}')?} */
  private Concrete.Constructor constructor(Concrete.DataDefinition definition, AccessModifier dataAccessModifier) {
    int accessToken = myPos;
    AccessModifier accessModifier = accessModifierOpt(AccessModifier.PUBLIC);
    boolean isCoerce = false;
    if (at(COERCE)) {
      next();
      isCoerce = true;
    }
    DefId defId = defId();
    List<Concrete.TypeParameter> parameters = new ArrayList<>();
    while (atTeleStart() && !atBraceBlock()) {
      // '{' may also open the clauses of the constructor
      if (at(LBRACE)) {
        if (speculate(() -> { typeTele(true, parameters); return true; }) == null) break;
      } else {
        typeTele(true, parameters);
      }
    }
    Concrete.Expression resultType = null;
    if (at(COLON)) {
      next();
      resultType = expr(false);
    }
    List<Concrete.ReferenceExpression> eliminated = new ArrayList<>();
    List<Concrete.FunctionClause> clauses = new ArrayList<>();
    if (atElim()) {
      eliminated = elim();
      expect(LBRACE, "'{'");
      clauses = braceClauses();
    } else if (at(LBRACE)) {
      next();
      clauses = braceClauses();
    }

    if (accessModifier != AccessModifier.PUBLIC && accessModifier.compareTo(dataAccessModifier) <= 0) {
      warning(accessToken, "Access modifier is redundant");
    }
    InternalReferableImpl referable = new InternalReferableImpl(position(defId.token), accessModifier.max(dataAccessModifier), defId.precedence, defId.name, defId.aliasPrecedence, defId.aliasName, true, definition.getData(), GlobalReferable.Kind.CONSTRUCTOR);
    Concrete.Constructor constructor = new Concrete.Constructor(referable, parameters, eliminated, clauses, isCoerce);
    if (resultType != null) {
      constructor.setResultType(resultType);
    }
    return constructor;
  }

  // Classes

  /** {@code classKw topDefId NO_CLASSIFYING? fieldTele* ('\\extends' superClass (',' superClass)*)? classBody where?} */
  private ConcreteGroup classDefinition(AccessModifier accessModifier, ConcreteGroup parent, TCDefReferable enclosingClass) {
    boolean isRecord = kindAt(next()) == RECORD;
    DefId defId = defId();
    Concrete.LevelParameters levelParams = levelParamsOpt();
    boolean withoutClassifying = false;
    if (at(NO_CLASSIFYING)) {
      next();
      withoutClassifying = true;
    }
    LocatedReferableImpl referable = makeReferable(defId, accessModifier, parent.referable(), isRecord ? GlobalReferable.Kind.RECORD : GlobalReferable.Kind.CLASS);
    List<Concrete.ReferenceExpression> superClasses = new ArrayList<>();
    List<Concrete.ClassElement> elements = new ArrayList<>();
    Concrete.ClassDefinition definition = new Concrete.ClassDefinition(referable, levelParams, isRecord, withoutClassifying, superClasses, elements);
    List<ConcreteGroup> dynamicSubgroups = new ArrayList<>();
    ConcreteGroup bodyGroup = new ConcreteGroup(nullDoc(), referable, definition, Collections.emptyList(), dynamicSubgroups, Collections.emptyList());

    while (at(LPAREN) || at(LBRACE) && !atBraceBlock()) {
      FieldTele fieldTele = at(LPAREN) ? fieldTele() : speculate(this::fieldTele);
      if (fieldTele == null) break;
      addFieldTele(fieldTele, definition, elements);
    }
    if (at(EXTENDS)) {
      next();
      superClasses.add(superClass());
      while (at(COMMA)) {
        next();
        superClasses.add(superClass());
      }
    }

    // classBody : '{' classStat* '}' | ('|' classFieldOrImpl)*
    if (at(LBRACE)) {
      next();
      while (!at(RBRACE) && !at(EOF)) {
        int start = myPos;
        try {
          classStatement(definition, elements, dynamicSubgroups, bodyGroup);
        } catch (ParseException e) {
          if (mySpeculation > 0) throw e;
          recover(start, ArendParser::isClassStatementSync);
        }
      }
      expectClosing(RBRACE);
    } else {
      while (at(PIPE)) {
        next();
        int start = myPos;
        try {
          classFieldOrImpl(definition, elements);
        } catch (ParseException e) {
          if (mySpeculation > 0) throw e;
          recover(start, ArendParser::isClassStatementSync);
        }
      }
    }

    for (Concrete.ClassElement element : elements) {
      if (element instanceof Concrete.CoClauseFunctionReference) {
        definition.addUsedDefinition(((Concrete.CoClauseFunctionReference) element).getFunctionReference());
      }
    }

    List<ConcreteStatement> statements = at(WHERE) ? new ArrayList<>() : Collections.emptyList();
    ConcreteGroup group = new ConcreteGroup(nullDoc(), referable, definition, statements, dynamicSubgroups, externalParameters(parent.definition()));
    where(statements, group, enclosingClass);
    return group;
  }

  private static boolean isClassStatementSync(TokenKind kind) {
    return kind == PIPE || kind == FIELD || kind == PROPERTY || kind == OVERRIDE || kind == DEFAULT || isStatementStart(kind);
  }

  private record FieldTele(boolean explicit, AccessModifier accessModifier, boolean isClassifying, boolean isCoerce, List<Integer> names, Concrete.Expression type) {}

  /** {@code fieldTele : '(' accessMod? (CLASSIFYING | COERCE)? ID+ COLON expr ')' | '{' ... '}'} */
  private FieldTele fieldTele() {
    boolean explicit = kindAt(next()) == LPAREN;
    AccessModifier accessModifier = accessModifierOpt(AccessModifier.PUBLIC);
    boolean isClassifying = false;
    boolean isCoerce = false;
    if (at(CLASSIFYING)) {
      next();
      isClassifying = true;
    } else if (at(COERCE)) {
      next();
      isCoerce = true;
    }
    List<Integer> names = new ArrayList<>();
    names.add(expect(ID, "a field name"));
    while (at(ID)) {
      names.add(next());
    }
    expect(COLON, "':'");
    Concrete.Expression type = expr(true);
    expect(explicit ? RPAREN : RBRACE, explicit ? "')'" : "'}'");
    return new FieldTele(explicit, accessModifier, isClassifying, isCoerce, names, type);
  }

  private void addFieldTele(FieldTele tele, Concrete.ClassDefinition definition, List<Concrete.ClassElement> elements) {
    for (int name : tele.names) {
      FieldReferableImpl fieldRef = new FieldReferableImpl(position(name), tele.accessModifier, Precedence.DEFAULT, text(name), Precedence.DEFAULT, null, tele.explicit, true, false, definition.getData());
      elements.add(new Concrete.ClassField(fieldRef, tele.explicit, ClassFieldKind.ANY, new ArrayList<>(), tele.type, null, tele.isCoerce));
      if (tele.isClassifying || tele.explicit) {
        setClassifyingField(definition, fieldRef, tele.isClassifying);
      }
    }
  }

  private void setClassifyingField(Concrete.ClassDefinition classDef, FieldReferableImpl field, boolean isForced) {
    if (isForced && classDef.isForcedClassifyingField()) {
      report(new ParserError((Position) field.getData(), "Class can have at most one classifying field"));
    } else if (isForced || classDef.getClassifyingField() == null) {
      classDef.setClassifyingField(field, isForced);
    }
  }

  /** {@code superClass : longName (DOT levelArgs)?} */
  private Concrete.ReferenceExpression superClass() {
    Concrete.ReferenceExpression result = longNameReference();
    if (at(DOT) && kind(1) == LBRACE) {
      next();
      result.setLevels(levelArgs());
    }
    return result;
  }

  /**
   * <pre>
   * classStat : '|' classFieldOrImpl                        # classFieldOrImplStat
   *           | accessMod? attributes? USE? definition      # classDefinitionStat
   *           | fieldMod classFieldDef                      # classFieldStat
   *           | '\\override' longName tele* ':' returnExpr  # classOverrideStat
   *           | '\\default' coClause                        # classDefaultStat
   * </pre>
   */
  private void classStatement(Concrete.ClassDefinition definition, List<Concrete.ClassElement> elements, List<ConcreteGroup> dynamicSubgroups, ConcreteGroup group) {
    switch (kind()) {
      case PIPE -> {
        next();
        classFieldOrImpl(definition, elements);
      }
      case FIELD, PROPERTY -> elements.add(classFieldDef(kindAt(next()) == FIELD ? ClassFieldKind.FIELD : ClassFieldKind.PROPERTY, definition));
      case OVERRIDE -> {
        int start = next();
        Position namePosition = position(myPos);
        List<String> path = longNamePath();
        List<Concrete.TypeParameter> parameters = new ArrayList<>();
        while (atTeleStart()) {
          typeTele(false, parameters);
        }
        expect(COLON, "':'");
        ReturnType returnType = returnExpr(true, ArendParser::canFollowClassStatement);
        Concrete.OverriddenField field = new Concrete.OverriddenField(position(start), LongUnresolvedReference.make(namePosition, path), parameters, returnType.type, returnType.typeLevel);
        field.setGroupoidalLevelProof(returnType.isTypeLevelPlus);
        elements.add(field);
      }
      case DEFAULT -> {
        next();
        elements.add(coClause(dynamicSubgroups, group, definition.getData(), definition.getData(), true));
      }
      default -> {
        AccessModifier accessModifier = accessModifierOpt(AccessModifier.PUBLIC);
        int attrToken = myPos;
        List<Concrete.ReferenceExpression> attributes = attributesOpt();
        int useToken = at(USE) ? next() : -1;
        ConcreteGroup subgroup = definition(accessModifier, group, definition.getData());
        applyAttributes(attrToken, attributes, subgroup);
        if (useToken >= 0 && subgroup.definition() instanceof Concrete.Definition def) {
          def.setUseParent(definition.getData());
          definition.addUsedDefinition(def.getData());
        }
        dynamicSubgroups.add(subgroup);
      }
    }
  }

  /** {@code classFieldOrImpl : classFieldDef | localCoClause} */
  private void classFieldOrImpl(Concrete.ClassDefinition definition, List<Concrete.ClassElement> elements) {
    if (isClassFieldDef()) {
      elements.add(classFieldDef(ClassFieldKind.ANY, definition));
    } else {
      elements.add(localCoClause());
    }
  }

  /** Whether a {@code classFieldOrImpl} is a field: its parameters are followed by ':', those of an implementation by '=>' or '{'. */
  private boolean isClassFieldDef() {
    switch (kind()) {
      case PRIVATE, PROTECTED, CLASSIFYING, COERCE, INFIX_KW, INFIXL, INFIXR, FIX, FIXL, FIXR -> {
        return true;
      }
      case ID -> {}
      default -> {
        return false;
      }
    }
    int depth = 0;
    for (int i = myPos + 1; ; i++) {
      TokenKind kind = kindAt(i);
      if (kind == EOF) return true;
      if (depth > 0) {
        if (isOpening(kind)) depth++;
        else if (isClosing(kind)) depth--;
        continue;
      }
      switch (kind) {
        case COLON, ALIAS -> {
          return true;
        }
        case FAT_ARROW -> {
          return false;
        }
        case LBRACE -> {
          TokenKind next = kindAt(i + 1);
          if (next == PIPE || next == RBRACE) return false;
          depth++;
        }
        case LPAREN, GOAL_START -> depth++;
        case ID, UNDERSCORE, APPLY_HOLE, NUMBER, NEGATIVE_NUMBER, STRING, INFIX, POSTFIX, DOT, PROP, THIS,
             UNIVERSE, TRUNCATED_UNIVERSE, SET, CAT_UNIVERSE -> {}
        default -> {
          return true;
        }
      }
    }
  }

  /** {@code classFieldDef : accessMod? (CLASSIFYING | COERCE)? defId tele* COLON returnExpr} */
  private Concrete.ClassField classFieldDef(ClassFieldKind kind, Concrete.ClassDefinition parentClass) {
    int accessToken = myPos;
    AccessModifier accessModifier = accessModifierOpt(AccessModifier.PUBLIC);
    boolean isClassifying = false;
    boolean isCoerce = false;
    if (at(CLASSIFYING)) {
      next();
      isClassifying = true;
    } else if (at(COERCE)) {
      next();
      isCoerce = true;
    }
    DefId defId = defId();
    List<Concrete.TypeParameter> parameters = new ArrayList<>();
    while (atTeleStart()) {
      typeTele(false, parameters);
    }
    expect(COLON, "':'");
    ReturnType returnType = returnExpr(true, ArendParser::canFollowClassStatement);

    AccessModifier classAccessModifier = parentClass.getData().getAccessModifier();
    if (accessModifier != AccessModifier.PUBLIC && accessModifier.compareTo(classAccessModifier) <= 0) {
      warning(accessToken, "Access modifier is redundant");
    }
    FieldReferableImpl referable = new FieldReferableImpl(position(defId.token), accessModifier.max(classAccessModifier), defId.precedence, defId.name, defId.aliasPrecedence, defId.aliasName, true, false, false, parentClass.getData());
    Concrete.ClassField field = new Concrete.ClassField(referable, true, kind, parameters, returnType.type, returnType.typeLevel, isCoerce);
    field.setGroupoidalLevelProof(returnType.isTypeLevelPlus);
    if (isClassifying) {
      setClassifyingField(parentClass, referable, true);
    }
    return field;
  }

  // Parameters

  private boolean atUniverse() {
    TokenKind kind = kind();
    return kind == UNIVERSE || kind == TRUNCATED_UNIVERSE || kind == SET || kind == CAT_UNIVERSE;
  }

  /** {@code tele : '(' typedExpr ')' | '{' typedExpr '}' | universeAtom | atomFieldsAcc} */
  private boolean atTeleStart() {
    return at(LBRACE) || atUniverse() || atAtomStart();
  }

  /**
   * If the tokens from the current one are identifiers or '_' followed by a token of kind {@code end1} or
   * {@code end2}, returns the index of that token, else -1.
   */
  private int namesEnd(TokenKind end1, TokenKind end2, TokenKind end3) {
    int i = myPos;
    while (kindAt(i) == ID || kindAt(i) == UNDERSCORE) i++;
    if (i == myPos) return -1;
    TokenKind kind = kindAt(i);
    return kind == end1 || kind == end2 || kind == end3 ? i : -1;
  }

  /** Consumes the names that {@link #namesEnd} found; '_' gives an unnamed referable. */
  private void names(int end, List<Referable> vars, List<Position> positions) {
    while (myPos < end) {
      int token = next();
      Position position = position(token);
      vars.add(new ParsedLocalReferable(position, kindAt(token) == UNDERSCORE ? null : text(token)));
      if (positions != null) positions.add(position);
    }
  }

  private void checkStrict(int attrToken) {
    if (attrToken >= 0 && kindAt(attrToken) == STRICT) {
      error(attrToken, "\\strict is not allowed here");
    }
  }

  /** {@code paramAttr : (STRICT | PROPERTY)?}: the index of the token or -1. */
  private int paramAttr() {
    return at(STRICT) || at(PROPERTY) ? next() : -1;
  }

  private boolean isProperty(int attrToken) {
    return attrToken >= 0 && kindAt(attrToken) == PROPERTY;
  }

  /** A typed expression that should have been a list of variables: reported, and the construct is dropped. */
  private ParseException notVariables(int start) {
    error(start, "Expected a list of variables");
    return new ParseException();
  }

  /**
   * Whether a '(' starts an {@code atomFieldsAcc} rather than {@code '(' typedExpr ')'}: the parentheses are followed
   * by a field access, or contain a tuple.
   */
  private boolean isParenthesizedAtom() {
    if (!at(LPAREN)) return false;
    if (kind(1) == RPAREN) return true;
    int depth = 0;
    boolean comma = false;
    boolean caseExpr = false;
    for (int i = myPos; ; i++) {
      TokenKind kind = kindAt(i);
      if (kind == EOF) return false;
      if (isOpening(kind)) {
        depth++;
      } else if (isClosing(kind)) {
        if (--depth == 0) {
          if (kindAt(i + 1) == DOT) return true;
          break;
        }
      } else if (depth == 1) {
        if (kind == COMMA) comma = true;
        else if (kind == CASE || kind == SCASE) caseExpr = true;
      }
    }
    if (!comma) return false;
    if (!caseExpr) return true;
    // The commas may separate the arguments of a \case: try to parse a typed expression.
    return !lookahead(() -> {
      next();
      paramAttr();
      expr(true);
      if (at(COLON) || at(COLON_PLUS)) {
        next();
        expr(true);
      }
      expect(RPAREN, "')'");
    });
  }

  /** A parameter of a function, meta, instance or let clause: names may be given without types. */
  private void lamTele(boolean isDefinition, List<Concrete.Parameter> parameters) {
    if (at(LPAREN) && !isParenthesizedAtom() || at(LBRACE)) {
      int start = next();
      boolean explicit = kindAt(start) == LPAREN;
      TokenKind closing = explicit ? RPAREN : RBRACE;
      int attr = paramAttr();
      int end = namesEnd(COLON, COLON_PLUS, closing);
      List<Referable> vars = new ArrayList<>();
      List<Position> positions = new ArrayList<>();
      if (end >= 0 && kindAt(end) != closing) {
        names(end, vars, positions);
        BindingVariance variance = kindAt(next()) == COLON_PLUS ? BindingVariance.COVARIANT : BindingVariance.INVARIANT;
        Concrete.Expression type = expr(true);
        expect(closing, "'" + closing.text + "'");
        if (isDefinition && attr >= 0 && kindAt(attr) == STRICT) {
          parameters.add(new Concrete.DefinitionTelescopeParameter(position(start), explicit, true, vars, type, isProperty(attr), variance));
        } else {
          checkStrict(attr);
          parameters.add(new Concrete.TelescopeParameter(position(start), explicit, vars, type, isProperty(attr), variance));
        }
      } else if (end >= 0) {
        names(end, vars, positions);
        next();
        if (!isDefinition) {
          checkStrict(attr);
        }
        for (int i = 0; i < vars.size(); i++) {
          parameters.add(new Concrete.NameParameter(positions.get(i), explicit, vars.get(i)));
        }
      } else {
        int exprStart = myPos;
        expr(true);
        if (at(COLON) || at(COLON_PLUS)) {
          next();
          expr(true);
        }
        expect(closing, "'" + closing.text + "'");
        throw notVariables(exprStart);
      }
      return;
    }

    int start = myPos;
    if ((at(ID) || at(UNDERSCORE)) && kind(1) != DOT) {
      next();
      Position position = position(start);
      parameters.add(new Concrete.NameParameter(position, true, kindAt(start) == UNDERSCORE ? null : new ParsedLocalReferable(position, text(start))));
      return;
    }
    if (atUniverse()) {
      universeAtom();
    } else {
      atomFieldsAcc();
    }
    error(start, "Unexpected token, expected an identifier");
    throw new ParseException();
  }

  /** A parameter of a data type, constructor, field, Pi or Sigma type: a type, possibly with names. */
  private void typeTele(boolean isDefinition, List<Concrete.TypeParameter> parameters) {
    if (at(LPAREN) && !isParenthesizedAtom() || at(LBRACE)) {
      int start = next();
      Position position = position(start);
      boolean explicit = kindAt(start) == LPAREN;
      TokenKind closing = explicit ? RPAREN : RBRACE;
      int attr = paramAttr();
      boolean strict = isDefinition && attr >= 0 && kindAt(attr) == STRICT;
      int end = namesEnd(COLON, COLON_PLUS, null);
      if (end >= 0) {
        List<Referable> vars = new ArrayList<>();
        names(end, vars, null);
        BindingVariance variance = kindAt(next()) == COLON_PLUS ? BindingVariance.COVARIANT : BindingVariance.INVARIANT;
        Concrete.Expression type = expr(true);
        expect(closing, "'" + closing.text + "'");
        if (vars.size() == 1 && isUnnamed(vars.getFirst())) {
          if (strict) {
            parameters.add(new Concrete.DefinitionTelescopeParameter(position, explicit, true, Collections.singletonList(null), type, isProperty(attr), variance));
          } else {
            checkStrict(attr);
            parameters.add(new Concrete.TypeParameter(position, explicit, type, isProperty(attr), variance));
          }
        } else if (strict) {
          parameters.add(new Concrete.DefinitionTelescopeParameter(position, explicit, true, vars, type, isProperty(attr), variance));
        } else {
          checkStrict(attr);
          parameters.add(new Concrete.TelescopeParameter(position, explicit, vars, type, isProperty(attr), variance));
        }
        return;
      }

      int exprStart = myPos;
      Concrete.Expression type = expr(true);
      if (at(COLON) || at(COLON_PLUS)) {
        next();
        expr(true);
        expect(closing, "'" + closing.text + "'");
        throw notVariables(exprStart);
      }
      expect(closing, "'" + closing.text + "'");
      if (strict) {
        parameters.add(new Concrete.DefinitionTelescopeParameter(position, explicit, true, Collections.singletonList(null), type, isProperty(attr), BindingVariance.INVARIANT));
      } else {
        checkStrict(attr);
        parameters.add(new Concrete.TypeParameter(position, explicit, type, isProperty(attr), BindingVariance.INVARIANT));
      }
      return;
    }

    Concrete.Expression type = atUniverse() ? universeAtom() : atomFieldsAcc();
    parameters.add(new Concrete.TypeParameter(true, type, false, BindingVariance.INVARIANT));
  }

  /** The parameters of a {@code \Pi} with '->+' are covariant. */
  private static Concrete.TypeParameter covariant(Concrete.TypeParameter parameter) {
    if (parameter instanceof Concrete.TelescopeParameter tele) {
      return new Concrete.TelescopeParameter(tele.getData(), tele.isExplicit(), tele.getReferableList(), tele.type, tele.isProperty(), BindingVariance.COVARIANT);
    }
    return new Concrete.TypeParameter(parameter.getData(), parameter.isExplicit(), parameter.type, parameter.isProperty(), BindingVariance.COVARIANT);
  }

  /** The parameters of a {@code \lam} with '=>+' are covariant. */
  private static Concrete.Parameter covariant(Concrete.Parameter parameter) {
    if (parameter instanceof Concrete.NameParameter name) {
      return new Concrete.NameParameter(name.getData(), name.isExplicit(), name.getReferable(), BindingVariance.COVARIANT);
    }
    return covariant((Concrete.TypeParameter) parameter);
  }

  private boolean atLamParamStart() {
    return switch (kind()) {
      case ID, UNDERSCORE, LPAREN, NUMBER, NEGATIVE_NUMBER, INFIX, POSTFIX -> true;
      case LBRACE -> !atBraceBlock();
      default -> false;
    };
  }

  /**
   * {@code lamParam*}: {@code lamParam : nameTele | atomPattern}. Returns the patterns, aligned with the parameters
   * (null for a parameter), or an empty list if there are none.
   *
   * @param allowNullRefs whether '_' gives no referable (rather than an unnamed one)
   */
  private List<Concrete.Pattern> lamParams(List<Concrete.Parameter> parameters, boolean allowNullRefs) {
    return lamParams(parameters, allowNullRefs, false, false);
  }

  /**
   * If {@code braceMayEnd}, a '{' that does not start a parameter ends the parameters (it opens a block of clauses).
   * If {@code bracketMayEnd}, so does a '(', a '{' or a long name after the first parameter (the lambda ends before an
   * argument).
   */
  private List<Concrete.Pattern> lamParams(List<Concrete.Parameter> parameters, boolean allowNullRefs, boolean braceMayEnd, boolean bracketMayEnd) {
    List<Concrete.Pattern> patterns = Collections.emptyList();
    for (int count = 0; atLamParamStart(); count++) {
      Concrete.Pattern pattern;
      if (braceMayEnd && at(LBRACE) || bracketMayEnd && count > 0 && (at(LPAREN) || at(LBRACE) || at(ID) && kind(1) == DOT)) {
        List<Concrete.Parameter> newParameters = new ArrayList<>();
        Concrete.Pattern[] result = speculate(() -> new Concrete.Pattern[] { lamParam(newParameters, allowNullRefs) });
        if (result == null) break;
        parameters.addAll(newParameters);
        pattern = result[0];
      } else {
        pattern = lamParam(parameters, allowNullRefs);
      }
      if (pattern == null) {
        if (!patterns.isEmpty()) patterns.add(null);
      } else {
        if (patterns.isEmpty()) {
          patterns = new ArrayList<>();
          for (Concrete.Parameter ignored : parameters) {
            patterns.add(null);
          }
        }
        patterns.add(pattern);
      }
    }
    return patterns;
  }

  /** Adds a {@code nameTele} to {@code parameters} and returns null, or returns an {@code atomPattern}. */
  private Concrete.Pattern lamParam(List<Concrete.Parameter> parameters, boolean allowNullRefs) {
    int start = myPos;
    switch (kind()) {
      case ID, UNDERSCORE -> {
        if (kind(1) == DOT) return atomPattern();
        next();
        Position position = position(start);
        parameters.add(new Concrete.NameParameter(position, true, nameTeleReferable(start, start, allowNullRefs)));
        return null;
      }
      case LPAREN, LBRACE -> {
        boolean explicit = at(LPAREN);
        int i = myPos + 1;
        if (kindAt(i) == STRICT || kindAt(i) == PROPERTY) i++;
        int namesStart = i;
        while (kindAt(i) == ID || kindAt(i) == UNDERSCORE) i++;
        if (i > namesStart) {
          TokenKind end = kindAt(i);
          if (end == COLON || end == COLON_PLUS) {
            List<Concrete.Parameter> result = speculate(() -> typedNameTele(explicit, allowNullRefs));
            if (result != null) {
              parameters.addAll(result);
              return null;
            }
          } else if (!explicit && end == RBRACE && i == namesStart + 1) {
            next();
            if (at(STRICT) || at(PROPERTY)) next();
            int id = next();
            next();
            parameters.add(new Concrete.NameParameter(position(id), false, nameTeleReferable(id, start, allowNullRefs)));
            return null;
          }
        }
        return atomPattern();
      }
      default -> {
        return atomPattern();
      }
    }
  }

  private Referable nameTeleReferable(int token, int teleStart, boolean allowNullRefs) {
    if (kindAt(token) == ID) {
      return new ParsedLocalReferable(position(token), text(token));
    }
    return allowNullRefs ? null : new ParsedLocalReferable(position(teleStart), null);
  }

  /** {@code '(' paramAttr idOrUnknown+ (COLON | COLON_PLUS) expr ')'} or the same in braces. */
  private List<Concrete.Parameter> typedNameTele(boolean explicit, boolean allowNullRefs) {
    int start = next();
    int attr = paramAttr();
    List<Referable> vars = new ArrayList<>();
    while (at(ID) || at(UNDERSCORE)) {
      vars.add(nameTeleReferable(next(), start, allowNullRefs));
    }
    BindingVariance variance = kindAt(next()) == COLON_PLUS ? BindingVariance.COVARIANT : BindingVariance.INVARIANT;
    Concrete.Expression type = expr(true);
    expect(explicit ? RPAREN : RBRACE, explicit ? "')'" : "'}'");
    return Collections.singletonList(new Concrete.TelescopeParameter(position(start), explicit, vars, type, isProperty(attr), variance));
  }

  // Patterns

  private boolean atAtomPatternStart() {
    return switch (kind()) {
      case ID, INFIX, POSTFIX, LPAREN, LBRACE, NUMBER, NEGATIVE_NUMBER, UNDERSCORE -> true;
      default -> false;
    };
  }

  /** {@code pattern : atomPattern+ (AS ID)? (':' expr)?} */
  private Concrete.Pattern pattern() {
    int start = myPos;
    Position position = position(start);
    List<Concrete.Pattern> atoms = new ArrayList<>();
    do {
      atoms.add(atomPattern());
    } while (atAtomPatternStart());
    int asToken = -1;
    int id = -1;
    if (at(AS)) {
      asToken = next();
      id = expect(ID, "a name");
    }
    int typeStart = -1;
    Concrete.Expression type = null;
    if (at(COLON)) {
      next();
      typeStart = myPos;
      type = expr(true);
    }

    Concrete.Pattern base = atoms.getFirst();
    if (atoms.size() == 1 && base instanceof Concrete.NamePattern namePattern && id < 0) {
      return new Concrete.NamePattern(position, base.isExplicit(), namePattern.getRef(), type != null ? type : namePattern.type);
    }
    if (atoms.size() == 1) {
      if (id < 0) {
        return base;
      }
      if (base.getAsReferable() != null) {
        warning(asToken, "\\as binding is ignored");
      } else {
        base.setAsReferable(new Concrete.TypedReferable(position, new ParsedLocalReferable(position, text(id)), type));
      }
      return base;
    }

    if (type != null && id < 0) {
      error(typeStart, "Type annotation is allowed only for variables");
    }
    List<Concrete.BinOpSequenceElem<Concrete.Pattern>> sequence = new ArrayList<>(atoms.size());
    for (Concrete.Pattern atom : atoms) {
      sequence.add(new Concrete.BinOpSequenceElem<>(atom, Fixity.NONFIX, atom.isExplicit()));
    }
    Concrete.TypedReferable asReferable = null;
    if (id >= 0) {
      Position idPosition = position(id);
      asReferable = new Concrete.TypedReferable(idPosition, new ParsedLocalReferable(idPosition, text(id)), type);
    }
    return new Concrete.UnparsedConstructorPattern(position, true, sequence, asReferable);
  }

  /**
   * <pre>
   * atomPattern : (longName DOT)? (INFIX | POSTFIX | ID) # patternID
   *             | '(' (pattern (',' pattern)*)? ')'      # patternExplicit
   *             | '{' pattern '}'                        # patternImplicit
   *             | NUMBER                                 # patternNumber
   *             | NEGATIVE_NUMBER                        # patternNegativeNumber
   *             | '_'                                    # patternAny
   * </pre>
   */
  private Concrete.Pattern atomPattern() {
    int start = myPos;
    switch (kind()) {
      case ID, INFIX, POSTFIX -> {
        List<String> names = new ArrayList<>();
        int target = next();
        while (kindAt(target) == ID && at(DOT) && (kind(1) == ID || kind(1) == INFIX || kind(1) == POSTFIX)) {
          names.add(text(target));
          next();
          target = next();
        }
        if (kindAt(target) == ID && at(DOT)) {
          next();
          throw syntaxError("a name");
        }
        TokenKind targetKind = kindAt(target);
        Fixity fixity = targetKind == INFIX ? Fixity.INFIX : targetKind == POSTFIX ? Fixity.POSTFIX : Fixity.NONFIX;
        String refText = targetKind == INFIX ? infixText(target) : targetKind == POSTFIX ? postfixText(target) : text(target);
        Referable referable;
        if (names.isEmpty()) {
          referable = new NamedUnresolvedReference(position(target), refText);
        } else {
          names.add(refText);
          referable = LongUnresolvedReference.make(position(start), names);
        }
        return new Concrete.NamePattern(position(start), true, referable, null, fixity);
      }
      case LPAREN -> {
        next();
        if (at(RPAREN)) {
          next();
          return new Concrete.TuplePattern(position(start), Collections.emptyList(), null);
        }
        List<Concrete.Pattern> patterns = new ArrayList<>();
        patterns.add(pattern());
        while (at(COMMA)) {
          next();
          patterns.add(pattern());
        }
        expect(RPAREN, "')'");
        return patterns.size() == 1 ? patterns.getFirst() : new Concrete.TuplePattern(position(start), patterns, null);
      }
      case LBRACE -> {
        next();
        Concrete.Pattern pattern = pattern();
        expect(RBRACE, "'}'");
        pattern.setExplicit(false);
        return pattern;
      }
      case NUMBER -> {
        String text = text(next());
        int value = text.length() >= 10 ? Concrete.NumberPattern.MAX_VALUE : Integer.parseInt(text, 10);
        return new Concrete.NumberPattern(position(start), value, null);
      }
      case NEGATIVE_NUMBER -> {
        String text = text(next());
        int value = text.length() >= 9 ? -Concrete.NumberPattern.MAX_VALUE : Integer.parseInt(text, 10);
        return new Concrete.NumberPattern(position(start), value, null);
      }
      case UNDERSCORE -> {
        next();
        return new Concrete.NamePattern(position(start), true, null, null);
      }
      default -> throw syntaxError("a pattern");
    }
  }

  private String infixText(int token) {
    String text = text(token);
    return text.substring(1, text.length() - 1);
  }

  private String postfixText(int token) {
    return text(token).substring(1);
  }

  // Expressions

  private boolean atAtomStart() {
    return switch (kind()) {
      case ID, PROP, UNDERSCORE, INFIX, POSTFIX, GOAL_START, LPAREN, NUMBER, STRING, APPLY_HOLE, NEGATIVE_NUMBER, THIS -> true;
      default -> false;
    };
  }

  private boolean atExprStart() {
    return switch (kind()) {
      case PI, SIGMA, SIGMA_PLUS, LAM, LET, LETS, HAVE, HAVES, CASE, SCASE, EVAL, PEVAL, NEW, BOX,
           UNIVERSE, TRUNCATED_UNIVERSE, SET, CAT_UNIVERSE -> true;
      default -> atAtomStart();
    };
  }

  private boolean atCase() {
    TokenKind kind = kind();
    return kind == CASE || kind == SCASE || (kind == EVAL || kind == PEVAL) && (kind(1) == CASE || kind(1) == SCASE);
  }

  /**
   * {@code expr} (if {@code full}) or {@code expr2}: the same, except that an application in {@code expr2} has no
   * {@code withBody}, and a lambda or a let expression has an {@code expr2} body.
   * <pre>
   * expr  : appPrefix? appExpr (implementStatements argument*)? withBody?     # app
   *       | <assoc=right> expr (ARROW | ARROW_PLUS) expr                       # arr
   *       | '\\Pi' tele+ (ARROW | ARROW_PLUS) expr                             # pi
   *       | ('\\Sigma' | SIGMA_PLUS) tele*                                    # sigma
   *       | lamExpr                                                           # lam
   *       | letExpr                                                           # let
   *       | caseExpr                                                          # case
   * </pre>
   */
  private Concrete.Expression expr(boolean full) {
    Concrete.Expression result = switch (kind()) {
      case PI -> piExpr(full);
      case SIGMA, SIGMA_PLUS -> {
        int start = next();
        List<Concrete.TypeParameter> parameters = new ArrayList<>();
        while (atTeleStart()) {
          typeTele(false, parameters);
        }
        yield new Concrete.SigmaExpression(position(start), parameters, kindAt(start) == SIGMA_PLUS ? BindingVariance.COVARIANT : BindingVariance.INVARIANT);
      }
      case LAM -> lamExpr(full);
      case LET, LETS, HAVE, HAVES -> letExpr(full);
      default -> atCase() ? caseExpr() : appExpr(full);
    };

    if (at(ARROW) || at(ARROW_PLUS)) {
      int arrow = next();
      Concrete.Expression codomain = expr(full);
      List<Concrete.TypeParameter> parameters = new ArrayList<>(1);
      parameters.add(new Concrete.TypeParameter(result.getData(), true, result, false, kindAt(arrow) == ARROW_PLUS ? BindingVariance.COVARIANT : BindingVariance.INVARIANT));
      return new Concrete.PiExpression(position(arrow), parameters, codomain);
    }
    return result;
  }

  /** {@code '\\Pi' tele+ (ARROW | ARROW_PLUS) expr} */
  private Concrete.Expression piExpr(boolean full) {
    int start = next();
    List<Concrete.TypeParameter> parameters = new ArrayList<>();
    do {
      typeTele(false, parameters);
    } while (atTeleStart());
    if (!at(ARROW) && !at(ARROW_PLUS)) {
      throw syntaxError("'->'");
    }
    if (kindAt(next()) == ARROW_PLUS) {
      parameters.replaceAll(ArendParser::covariant);
    }
    return new Concrete.PiExpression(position(start), parameters, expr(full));
  }

  /** {@code lamExpr : '\\lam' lamParam+ (('=>' | FAT_ARROW_PLUS) expr?)?} */
  private Concrete.Expression lamExpr(boolean full) {
    int start = next();
    if (!atLamParamStart()) {
      throw syntaxError("a parameter");
    }
    List<Concrete.Parameter> parameters = new ArrayList<>();
    List<Concrete.Pattern> patterns = lamParams(parameters, true, false, true);
    int last = myPos - 1;
    BindingVariance variance = BindingVariance.INVARIANT;
    Concrete.Expression body = null;
    if (at(FAT_ARROW) || at(FAT_ARROW_PLUS)) {
      last = next();
      if (kindAt(last) == FAT_ARROW_PLUS) {
        variance = BindingVariance.COVARIANT;
        parameters.replaceAll(ArendParser::covariant);
      }
      if (atExprStart()) {
        body = expr(full);
      }
    }
    if (body == null) {
      body = new Concrete.IncompleteExpression(positionAfter(last));
    }
    return Concrete.PatternLamExpression.make(position(start), parameters, patterns, variance, body);
  }

  /**
   * <pre>
   * letExpr : letKw '|'? letClause ('|' letClause)* ('\\in' expr?)?
   * letKw : HAVE | LET | HAVES | LETS
   * </pre>
   */
  private Concrete.Expression letExpr(boolean full) {
    int start = next();
    TokenKind kw = kindAt(start);
    if (at(PIPE)) next();
    List<Concrete.LetClause> clauses = new ArrayList<>();
    clauses.add(letClause());
    while (at(PIPE)) {
      next();
      clauses.add(letClause());
    }
    int last = myPos - 1;
    Concrete.Expression body = null;
    if (at(IN)) {
      last = next();
      if (atExprStart()) {
        body = expr(full);
      }
    }
    if (body == null) {
      body = new Concrete.IncompleteExpression(positionAfter(last));
    }
    return new Concrete.LetExpression(position(start), kw == HAVE || kw == HAVES, kw == LETS || kw == HAVES, clauses, body);
  }

  /** {@code letClause : (ID tele* | atomPattern) typeAnnotation? ('=>' | FAT_ARROW_PLUS) expr} */
  private Concrete.LetClause letClause() {
    int start = myPos;
    if (at(ID) && kind(1) != DOT) {
      next();
      List<Concrete.Parameter> parameters = new ArrayList<>();
      while (atTeleStart()) {
        lamTele(false, parameters);
      }
      // '_' parameters have no name, as in lambdas
      parameters.replaceAll(ArendParser::withoutUnnamedReferables);
      Concrete.Expression resultType = typeAnnotationOpt();
      boolean isCovariant = letArrow();
      return new Concrete.LetClause(new ParsedLocalReferable(position(start), text(start)), parameters, resultType, expr(true), isCovariant);
    }
    Concrete.Pattern pattern = atomPattern();
    Concrete.Expression resultType = typeAnnotationOpt();
    boolean isCovariant = letArrow();
    return new Concrete.LetClause(pattern.toConstructor(), resultType, expr(true), isCovariant);
  }

  private Concrete.Expression typeAnnotationOpt() {
    if (!at(COLON)) return null;
    next();
    return expr(true);
  }

  private boolean letArrow() {
    if (!at(FAT_ARROW) && !at(FAT_ARROW_PLUS)) {
      throw syntaxError("'=>'");
    }
    return kindAt(next()) == FAT_ARROW_PLUS;
  }

  /**
   * <pre>
   * caseExpr : (EVAL | PEVAL)? (CASE | SCASE) caseArg (',' caseArg)* ('\\return' returnExpr2)? withBody?
   * caseArg : caseArgExprAs ((COLON | COLON_PLUS) expr2)?
   * caseArgExprAs : '\\elim' (ID | APPLY_HOLE) | expr2 (AS ID)?
   * </pre>
   */
  private Concrete.Expression caseExpr() {
    int start = myPos;
    boolean isEval = false;
    boolean isPEval = false;
    if (at(EVAL)) {
      next();
      isEval = true;
    } else if (at(PEVAL)) {
      next();
      isPEval = true;
    }
    boolean isSCase = kindAt(next()) == SCASE;
    List<Concrete.CaseArgument> arguments = new ArrayList<>();
    arguments.add(caseArgument());
    while (at(COMMA)) {
      next();
      arguments.add(caseArgument());
    }
    ReturnType returnType = NO_RETURN_TYPE;
    if (at(RETURN)) {
      next();
      returnType = returnExpr(false);
    }
    List<Concrete.FunctionClause> clauses = at(WITH) && kind(1) == LBRACE ? withBody() : new ArrayList<>();
    Concrete.CaseExpression result = new Concrete.CaseExpression(position(start), isSCase, arguments, returnType.type, returnType.typeLevel, clauses);
    result.setGroupoidalLevelProof(returnType.isTypeLevelPlus);
    return isEval || isPEval ? new Concrete.EvalExpression(result.getData(), isPEval, result) : result;
  }

  private Concrete.CaseArgument caseArgument() {
    if (at(ELIM)) {
      next();
      int token = myPos;
      if (!at(ID) && !at(APPLY_HOLE)) {
        throw syntaxError("a variable");
      }
      next();
      Position position = position(token);
      Concrete.Expression type = null;
      BindingVariance variance = BindingVariance.INVARIANT;
      if (at(COLON) || at(COLON_PLUS)) {
        variance = kindAt(next()) == COLON_PLUS ? BindingVariance.COVARIANT : BindingVariance.INVARIANT;
        type = expr(false);
      }
      return kindAt(token) == ID
        ? new Concrete.CaseArgument(new Concrete.ReferenceExpression(position, new NamedUnresolvedReference(position, text(token))), type, variance)
        : new Concrete.CaseArgument(new Concrete.ApplyHoleExpression(position), type, variance);
    }

    Concrete.Expression expression = expr(false);
    Referable referable = null;
    if (at(AS)) {
      next();
      int id = expect(ID, "a name");
      referable = new ParsedLocalReferable(position(id), text(id));
    }
    Concrete.Expression type = null;
    BindingVariance variance = BindingVariance.INVARIANT;
    if (at(COLON) || at(COLON_PLUS)) {
      variance = kindAt(next()) == COLON_PLUS ? BindingVariance.COVARIANT : BindingVariance.INVARIANT;
      type = expr(false);
    }
    return new Concrete.CaseArgument(expression, referable, type, variance);
  }

  /** {@code appPrefix? appExpr (implementStatements argument*)? withBody?} */
  private Concrete.Expression appExpr(boolean full) {
    int newToken = -1;
    int prefixToken = -1;
    if (at(NEW)) {
      newToken = next();
      if (at(EVAL)) prefixToken = next();
    } else if (at(EVAL) || at(PEVAL) || at(BOX)) {
      prefixToken = next();
    }

    if (!atUniverse() && !atAtomStart()) {
      throw syntaxError("an expression");
    }
    int appStart = myPos;
    Concrete.Expression expr = appExprWithoutPrefix();
    Concrete.Expression classExt = classExtOpt(appStart, expr);
    boolean hasImplementations = classExt != null;
    if (classExt != null) {
      expr = classExt;
    }
    expr = withPrefix(expr, newToken, prefixToken);

    List<Concrete.BinOpSequenceElem<Concrete.Expression>> arguments = Collections.emptyList();
    if (hasImplementations && atArgumentStart()) {
      arguments = new ArrayList<>();
      while (atArgumentStart()) {
        arguments.add(argument());
      }
    }
    int withToken = myPos;
    List<Concrete.FunctionClause> clauses = full && at(WITH) && kind(1) == LBRACE ? withBody() : null;

    if (!arguments.isEmpty() || clauses != null) {
      Concrete.FunctionClauses functionClauses = clauses == null ? null : new Concrete.FunctionClauses(position(withToken), clauses);
      if (expr instanceof Concrete.BinOpSequenceExpression binOp && arguments.isEmpty()) {
        return new Concrete.BinOpSequenceExpression(expr.getData(), binOp.getSequence(), functionClauses);
      }
      List<Concrete.BinOpSequenceElem<Concrete.Expression>> sequence = new ArrayList<>(arguments.size() + 1);
      sequence.add(new Concrete.BinOpSequenceElem<>(expr));
      sequence.addAll(arguments);
      return new Concrete.BinOpSequenceExpression(expr.getData(), sequence, functionClauses);
    }
    return expr;
  }

  /**
   * {@code implementStatements : '{' ('|' localCoClause)* '}'} applied to {@code expr}, or null if there are none. A
   * block that does not parse as implementations is left to the enclosing rule: it may be the clauses of a coclause
   * function after its result type.
   */
  private Concrete.Expression classExtOpt(int appStart, Concrete.Expression expr) {
    if (!atBraceBlock()) return null;
    int braceToken = myPos;
    List<Concrete.ClassFieldImpl> implementations = kind(1) == RBRACE ? localCoClauseBlock() : speculate(this::localCoClauseBlock);
    return implementations == null ? null : Concrete.ClassExtExpression.make(position(appStart), expr, new Concrete.Coclauses(position(braceToken), implementations));
  }

  /** {@code appPrefix : NEW EVAL? | EVAL | PEVAL | BOX} applied to {@code expr}. */
  private Concrete.Expression withPrefix(Concrete.Expression expr, int newToken, int prefixToken) {
    if (prefixToken >= 0) {
      Position position = position(prefixToken);
      expr = switch (kindAt(prefixToken)) {
        case BOX -> new Concrete.BoxExpression(position, expr);
        case PEVAL -> new Concrete.EvalExpression(position, true, expr);
        default -> new Concrete.EvalExpression(position, false, expr);
      };
    }
    if (newToken >= 0) {
      expr = new Concrete.NewExpression(position(newToken), expr);
    }
    return expr;
  }

  /**
   * <pre>
   * appExpr : argumentAppExpr                         # appArgument
   *         | TRUNCATED_UNIVERSE levelAtom?           # truncatedUniverse
   *         | UNIVERSE levelAtom?                     # universe
   *         | SET levelAtom?                          # setUniverse
   *         | CAT_UNIVERSE levelAtom?                 # catUniverse
   * argumentAppExpr : atomFieldsAcc argument*
   * </pre>
   */
  private Concrete.Expression appExprWithoutPrefix() {
    if (atUniverse()) {
      return universeWithLevel();
    }
    int start = myPos;
    Concrete.Expression head = atomFieldsAcc();
    if (!atArgumentStart()) {
      return head;
    }
    List<Concrete.BinOpSequenceElem<Concrete.Expression>> sequence = new ArrayList<>();
    sequence.add(new Concrete.BinOpSequenceElem<>(head, isName(start, head) ? Fixity.UNKNOWN : Fixity.NONFIX, true));
    while (atArgumentStart()) {
      sequence.add(argument());
    }
    return new Concrete.BinOpSequenceExpression(head.getData(), sequence, null);
  }

  /** Whether an {@code atomFieldsAcc} that starts at {@code start} is a reference whose atom is a name. */
  private boolean isName(int start, Concrete.Expression expr) {
    TokenKind kind = kindAt(start);
    return expr instanceof Concrete.ReferenceExpression && (kind == ID || kind == INFIX || kind == POSTFIX);
  }

  private boolean atArgumentStart() {
    return switch (kind()) {
      case NEW, EVAL, PEVAL, BOX, UNIVERSE, TRUNCATED_UNIVERSE, SET, CAT_UNIVERSE, LAM, CASE, SCASE, LET, LETS, HAVE, HAVES -> true;
      case LBRACE -> !atBraceBlock();
      default -> atAtomStart();
    };
  }

  /**
   * <pre>
   * argument : atomFieldsAcc                            # argumentExplicit
   *          | appPrefix appExpr implementStatements?   # argumentNew
   *          | universeAtom                             # argumentUniverse
   *          | '{' tupleExpr (',' tupleExpr)* ','? '}'  # argumentImplicit
   *          | lamExpr                                  # argumentLam
   *          | caseExpr                                 # argumentCase
   *          | letExpr                                  # argumentLet
   * </pre>
   */
  private Concrete.BinOpSequenceElem<Concrete.Expression> argument() {
    switch (kind()) {
      case NEW, EVAL, PEVAL, BOX -> {
        if (atCase()) {
          return new Concrete.BinOpSequenceElem<>(caseExpr(), Fixity.NONFIX, true);
        }
        int newToken = -1;
        int prefixToken = -1;
        if (at(NEW)) {
          newToken = next();
          if (at(EVAL)) prefixToken = next();
        } else {
          prefixToken = next();
        }
        if (!atUniverse() && !atAtomStart()) {
          throw syntaxError("an expression");
        }
        int appStart = myPos;
        Concrete.Expression expr = appExprWithoutPrefix();
        Concrete.Expression classExt = classExtOpt(appStart, expr);
        if (classExt != null) {
          expr = classExt;
        }
        return new Concrete.BinOpSequenceElem<>(withPrefix(expr, newToken, prefixToken), Fixity.NONFIX, true);
      }
      case UNIVERSE, TRUNCATED_UNIVERSE, SET, CAT_UNIVERSE -> {
        return new Concrete.BinOpSequenceElem<>(universeAtom(), Fixity.NONFIX, true);
      }
      case LBRACE -> {
        int start = next();
        return new Concrete.BinOpSequenceElem<>(tupleExprs(start, RBRACE, false), Fixity.NONFIX, false);
      }
      case LAM -> {
        return new Concrete.BinOpSequenceElem<>(lamExpr(true), Fixity.NONFIX, true);
      }
      case CASE, SCASE -> {
        return new Concrete.BinOpSequenceElem<>(caseExpr(), Fixity.NONFIX, true);
      }
      case LET, LETS, HAVE, HAVES -> {
        return new Concrete.BinOpSequenceElem<>(letExpr(true), Fixity.NONFIX, true);
      }
      default -> {
        int start = myPos;
        Concrete.Expression expr = atomFieldsAcc();
        return new Concrete.BinOpSequenceElem<>(expr, isName(start, expr) ? Fixity.UNKNOWN : Fixity.NONFIX, true);
      }
    }
  }

  /**
   * {@code (tupleExpr (',' tupleExpr)* ','?)? closing} after the opening bracket {@code start}; a single expression
   * without a comma is itself. With {@code allowEmpty} false, there must be at least one expression.
   */
  private Concrete.Expression tupleExprs(int start, TokenKind closing, boolean allowEmpty) {
    List<Concrete.Expression> fields = new ArrayList<>();
    if (at(closing) && allowEmpty) {
      next();
      return new Concrete.TupleExpression(position(start), fields);
    }
    fields.add(tupleExpr());
    int commas = 0;
    int lastComma = -1;
    while (at(COMMA)) {
      lastComma = next();
      commas++;
      if (at(closing)) break;
      fields.add(tupleExpr());
    }
    expect(closing, "'" + closing.text + "'");
    if (fields.size() == 1 && commas == 0) {
      return fields.getFirst();
    }
    if (commas == fields.size()) {
      fields.add(new Concrete.IncompleteExpression(position(lastComma)));
    }
    return new Concrete.TupleExpression(position(start), fields);
  }

  /** {@code tupleExpr : expr (':' expr)?} */
  private Concrete.Expression tupleExpr() {
    Concrete.Expression expr = expr(true);
    if (at(COLON)) {
      next();
      return new Concrete.TypedExpression(expr.getData(), expr, expr(true));
    }
    return expr;
  }

  /**
   * <pre>
   * atomFieldsAcc : atom (DOT fieldAcc)* (DOT (INFIX | POSTFIX))?
   * fieldAcc : NUMBER | ID | levelArgs
   * </pre>
   * A name followed by field names is a long name.
   */
  private Concrete.Expression atomFieldsAcc() {
    Concrete.Expression expression;
    if (at(ID)) {
      int id = next();
      List<String> names = new ArrayList<>();
      names.add(text(id));
      int positionToken = id;
      while (at(DOT) && kind(1) == ID) {
        next();
        positionToken = next();
        names.add(text(positionToken));
      }
      List<Concrete.LevelExpression> levels = null;
      if (at(DOT) && kind(1) == LBRACE) {
        next();
        positionToken = myPos;
        levels = levelArgs();
      }
      boolean moreFields = at(DOT) && (kind(1) == NUMBER || kind(1) == ID || kind(1) == LBRACE);
      if (!moreFields) {
        Fixity fixity = null;
        Position position = position(positionToken);
        if (at(DOT) && (kind(1) == INFIX || kind(1) == POSTFIX)) {
          next();
          int token = next();
          position = position(token);
          fixity = kindAt(token) == INFIX ? Fixity.INFIX : Fixity.POSTFIX;
          names.add(fixity == Fixity.INFIX ? infixText(token) : postfixText(token));
        } else if (at(DOT)) {
          next();
          throw syntaxError("a field name");
        }
        return Concrete.FixityReferenceExpression.make(position, LongUnresolvedReference.make(position, names), fixity, levels);
      }
      Position position = position(positionToken);
      expression = new Concrete.ReferenceExpression(position, Objects.requireNonNull(LongUnresolvedReference.make(position, names)), levels);
    } else {
      expression = atom();
    }

    while (at(DOT)) {
      TokenKind kind = kind(1);
      if (kind == NUMBER) {
        next();
        int token = next();
        int index;
        try {
          index = Integer.parseInt(text(token));
        } catch (NumberFormatException e) {
          index = Integer.MAX_VALUE;
        }
        expression = new Concrete.ProjExpression(position(token), expression, index - 1);
      } else if (kind == ID) {
        next();
        int token = next();
        Position position = position(token);
        expression = new Concrete.FieldCallExpression(position, new NamedUnresolvedReference(position, text(token)), Fixity.UNKNOWN, expression);
      } else if (kind == LBRACE) {
        next();
        int token = myPos;
        levelArgs();
        warning(token, "Level aruments are ignored");
      } else if (kind == INFIX || kind == POSTFIX) {
        next();
        int token = next();
        Position position = position(token);
        return new Concrete.FieldCallExpression(position, new NamedUnresolvedReference(position, kind == INFIX ? infixText(token) : postfixText(token)), kind == INFIX ? Fixity.INFIX : Fixity.POSTFIX, expression);
      } else {
        next();
        throw syntaxError("a field name");
      }
    }
    return expression;
  }

  /**
   * <pre>
   * atom  : literal | '(' (tupleExpr (',' tupleExpr)* ','?)? ')' | NUMBER | STRING | APPLY_HOLE | NEGATIVE_NUMBER | '\\this'
   * literal : ID | '\\Prop' | '_' | INFIX | POSTFIX | '{?' ID? ('(' expr? ')')? '}'
   * </pre>
   */
  private Concrete.Expression atom() {
    int token = myPos;
    Position position = position(token);
    switch (kind()) {
      case ID -> {
        next();
        return new Concrete.ReferenceExpression(position, new NamedUnresolvedReference(position, text(token)));
      }
      case PROP -> {
        next();
        return new Concrete.UniverseExpression(position, new Concrete.NumberLevelExpression(position, BigInteger.ZERO), BigInteger.valueOf(-1), ConcreteUniverseExpression.Kind.TYPE);
      }
      case UNDERSCORE -> {
        next();
        return new Concrete.HoleExpression(position);
      }
      case INFIX -> {
        next();
        return new Concrete.FixityReferenceExpression(position, new NamedUnresolvedReference(position, infixText(token)), Fixity.INFIX);
      }
      case POSTFIX -> {
        next();
        return new Concrete.FixityReferenceExpression(position, new NamedUnresolvedReference(position, postfixText(token)), Fixity.POSTFIX);
      }
      case GOAL_START -> {
        next();
        String name = at(ID) ? text(next()) : null;
        Concrete.Expression expression = null;
        if (at(LPAREN)) {
          next();
          if (!at(RPAREN)) {
            expression = expr(true);
          }
          expect(RPAREN, "')'");
        }
        expect(RBRACE, "'}'");
        return new Concrete.GoalExpression(position, name, expression);
      }
      case LPAREN -> {
        next();
        return tupleExprs(token, RPAREN, true);
      }
      case NUMBER, NEGATIVE_NUMBER -> {
        next();
        return new Concrete.NumericLiteral(position, new BigInteger(text(token), 10));
      }
      case STRING -> {
        next();
        String unescaped = StringEscapeUtils.unescapeStringCharacters(text(token));
        return new Concrete.StringLiteral(position, unescaped.substring(1, unescaped.length() - 1));
      }
      case APPLY_HOLE -> {
        next();
        return new Concrete.ApplyHoleExpression(position);
      }
      case THIS -> {
        next();
        return new Concrete.ThisExpression(position, null);
      }
      default -> throw syntaxError("an expression");
    }
  }

  // Universes and levels

  /** {@code universeAtom : TRUNCATED_UNIVERSE | UNIVERSE | SET | CAT_UNIVERSE}: a universe without a level argument. */
  private Concrete.UniverseExpression universeAtom() {
    int token = next();
    Position position = position(token);
    String text = text(token);
    return switch (kindAt(token)) {
      case TRUNCATED_UNIVERSE -> new Concrete.UniverseExpression(position, numberLevel(position, text.substring(text.indexOf('T') + "Type".length())), truncatedLevel(text), ConcreteUniverseExpression.Kind.TYPE);
      case SET -> new Concrete.UniverseExpression(position, numberLevel(position, text.substring("\\Set".length())), BigInteger.ZERO, ConcreteUniverseExpression.Kind.TYPE);
      case CAT_UNIVERSE -> new Concrete.UniverseExpression(position, numberLevel(position, text.substring("\\Cat".length())), null, ConcreteUniverseExpression.Kind.CAT);
      default -> new Concrete.UniverseExpression(position, numberLevel(position, text.substring("\\Type".length())), null, ConcreteUniverseExpression.Kind.TYPE);
    };
  }

  private static Concrete.LevelExpression numberLevel(Position position, String digits) {
    return digits.isEmpty() ? null : new Concrete.NumberLevelExpression(position, new BigInteger(digits, 10));
  }

  private static BigInteger truncatedLevel(String text) {
    return new BigInteger(text.substring(1, text.indexOf('-')), 10);
  }

  /** A universe followed by an optional {@code levelAtom}, at the head of an application. */
  private Concrete.UniverseExpression universeWithLevel() {
    int token = next();
    Position position = position(token);
    String text = text(token);
    TokenKind kind = kindAt(token);
    int levelToken = myPos;
    Concrete.LevelExpression levelAtom = null;
    if (at(NUMBER) || at(ID)) {
      levelAtom = levelAtom();
    } else if (at(LPAREN)) {
      levelAtom = speculate(this::levelAtom);
    }

    String digits = switch (kind) {
      case TRUNCATED_UNIVERSE -> text.substring(text.indexOf('T') + "Type".length());
      case SET -> text.substring("\\Set".length());
      case CAT_UNIVERSE -> text.substring("\\Cat".length());
      default -> text.substring("\\Type".length());
    };
    Concrete.LevelExpression level = numberLevel(position, digits);
    if (levelAtom != null) {
      if (level == null) {
        level = levelAtom;
      } else {
        error(levelToken, kind == UNIVERSE ? "The level is already specified" : "level is already specified");
      }
    }
    return switch (kind) {
      case TRUNCATED_UNIVERSE -> new Concrete.UniverseExpression(position, level, truncatedLevel(text), ConcreteUniverseExpression.Kind.TYPE);
      case SET -> new Concrete.UniverseExpression(position, level, BigInteger.ZERO, ConcreteUniverseExpression.Kind.TYPE);
      case CAT_UNIVERSE -> new Concrete.UniverseExpression(position, level, null, ConcreteUniverseExpression.Kind.CAT);
      default -> new Concrete.UniverseExpression(position, level, null, ConcreteUniverseExpression.Kind.TYPE);
    };
  }

  /** {@code levelAtom : NUMBER | ID | '(' levelExpr ')'} */
  private Concrete.LevelExpression levelAtom() {
    int token = myPos;
    Position position = position(token);
    switch (kind()) {
      case NUMBER -> {
        next();
        return new Concrete.NumberLevelExpression(position, new BigInteger(text(token), 10));
      }
      case ID -> {
        next();
        return new Concrete.VarLevelExpression(position, new NamedUnresolvedReference(position, text(token)));
      }
      case LPAREN -> {
        next();
        Concrete.LevelExpression result = levelExpr();
        expect(RPAREN, "')'");
        return result;
      }
      default -> throw syntaxError("a level");
    }
  }

  /** {@code levelExpr : levelAtom | '\\suc' levelAtom | '\\max' levelAtom levelAtom} */
  private Concrete.LevelExpression levelExpr() {
    if (at(SUC)) {
      int token = next();
      return new Concrete.SucLevelExpression(position(token), levelAtom());
    }
    if (at(MAX)) {
      int token = next();
      Concrete.LevelExpression left = levelAtom();
      return new Concrete.MaxLevelExpression(position(token), left, levelAtom());
    }
    return levelAtom();
  }

  /** {@code levelArgs : '{' levelExpr (',' levelExpr)* '}'} */
  private List<Concrete.LevelExpression> levelArgs() {
    expect(LBRACE, "'{'");
    List<Concrete.LevelExpression> result = new ArrayList<>();
    result.add(levelExpr());
    while (at(COMMA)) {
      next();
      result.add(levelExpr());
    }
    expect(RBRACE, "'}'");
    return result;
  }
}
