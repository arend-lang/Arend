package org.arend.naming;

import org.arend.ext.core.context.BindingVariance;
import org.arend.ext.error.ListErrorReporter;
import org.arend.frontend.parser.ArendParser;
import org.arend.frontend.parser.ArendTokenizer;
import org.arend.frontend.parser.ParserError;
import org.arend.frontend.parser.Position;
import org.arend.naming.reference.GlobalReferable;
import org.arend.naming.reference.LocalReferable;
import org.arend.naming.reference.Referable;
import org.arend.term.Fixity;
import org.arend.term.concrete.Concrete;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import static org.arend.term.concrete.ConcreteExpressionFactory.*;
import static org.junit.Assert.*;

public class ParserTest extends NameResolverTestCase {
  @Test
  public void parserLetToTheRight() {
    Concrete.Expression expr = resolveNamesExpr("\\lam x => \\let | x => \\Type0 \\in x x");
    Concrete.Expression expr1 = resolveNamesExpr("\\let | x => \\Type0 \\in \\lam x => x x");
    LocalReferable x = ref("x");
    LocalReferable x1 = ref("x");
    Concrete.LetClause xClause = clet(x1, cargs(), cUniverse(0));
    assertTrue(compareAbstract(cLam(cName(x), cLet(clets(xClause), cApps(cVar(x1), cVar(x1)))), expr));
    assertTrue(compareAbstract(cLet(clets(xClause), cLam(cName(x), cApps(cVar(x), cVar(x)))), expr1));
  }

  @Test
  public void parseLetMultiple() {
    Concrete.Expression expr = resolveNamesExpr("\\let | x => \\Type0 | y => x \\in y");
    LocalReferable x = ref("x");
    LocalReferable y = ref("y");
    Concrete.LetClause xClause = clet(x, cUniverse(0));
    Concrete.LetClause yClause = clet(y, cVar(x));
    assertTrue(compareAbstract(cLet(clets(xClause, yClause), cVar(y)), expr));
  }

  @Test
  public void parseLetTyped() {
    Concrete.Expression expr = resolveNamesExpr("\\let | x : \\Type1 => \\Type0 \\in x");
    LocalReferable x = ref("x");
    Concrete.LetClause xClause = clet(x, cargs(), cUniverse(1), cUniverse(0));
    assertTrue(compareAbstract(cLet(clets(xClause), cVar(x)), expr));
  }

  @Test
  public void parserLam() {
    Concrete.Expression expr = resolveNamesExpr("\\lam x y z => y");
    LocalReferable x = ref("x");
    LocalReferable y = ref("y");
    LocalReferable z = ref("z");
    boolean res = compareAbstract(cLam(cargs(cName(x), cName(y), cName(z)), cVar(y)), expr);
    assertTrue(res);
  }

  @Test
  public void parserLam2() {
    Concrete.Expression expr = resolveNamesExpr("\\lam x y => (\\lam z w => y z) y");
    LocalReferable x = ref("x");
    LocalReferable y = ref("y");
    LocalReferable z = ref("z");
    LocalReferable w = ref("w");
    assertTrue(compareAbstract(cLam(cargs(cName(x), cName(y)), cApps(cLam(cargs(cName(z), cName(w)), cApps(cVar(y), cVar(z))), cVar(y))), expr));
  }

  @Test
  public void parserLamTele() {
    Concrete.Expression expr = resolveNamesExpr("\\lam p {x t : \\Type0} {y} (a : \\Type0 -> \\Type0) => (\\lam (z w : \\Type0) => y z) y");
    LocalReferable p = ref("p");
    LocalReferable x = ref("x");
    LocalReferable t = ref("t");
    LocalReferable y = ref("y");
    LocalReferable a = ref("a");
    LocalReferable z = ref("z");
    LocalReferable w = ref("w");
    assertTrue(compareAbstract(cLam(cargs(cName(p), cTele(false, cvars(x, t), cUniverse(0)), cName(false, y), cTele(cvars(a), cPi(cUniverse(0), cUniverse(0)))), cApps(cLam(cargs(cTele(cvars(z, w), cUniverse(0))), cApps(cVar(y), cVar(z))), cVar(y))), expr));
  }

  @Test
  public void parserPi() {
    Concrete.Expression expr = resolveNamesExpr("\\Pi (x y z : \\Type0) (w t : \\Type0 -> \\Type0) -> \\Pi (a b : \\Pi (c : \\Type0) -> x c) -> x b y w");
    LocalReferable x = ref("x");
    LocalReferable y = ref("y");
    LocalReferable z = ref("z");
    LocalReferable w = ref("w");
    LocalReferable t = ref("t");
    LocalReferable a = ref("a");
    LocalReferable b = ref("b");
    LocalReferable c = ref("c");
    assertTrue(compareAbstract(cPi(ctypeArgs(cTele(cvars(x, y, z), cUniverse(0)), cTele(cvars(w, t), cPi(cUniverse(0), cUniverse(0)))), cPi(ctypeArgs(cTele(cvars(a, b), cPi(c, cUniverse(0), cApps(cVar(x), cVar(c))))), cApps(cVar(x), cVar(b), cVar(y), cVar(w)))), expr));
  }

  @Test
  public void parserDottedPi() {
    Concrete.Expression expr = resolveNamesExpr("\\Pi (x :+ \\Type0) (y : \\Type0) -> \\Type0");
    Concrete.PiExpression pi = (Concrete.PiExpression) expr;
    assertEquals(2, pi.getParameters().size());
    assertEquals(BindingVariance.COVARIANT, pi.getParameters().get(0).getVariance());
    assertEquals(BindingVariance.INVARIANT, pi.getParameters().get(1).getVariance());
  }

  @Test
  public void parserDottedSigmaParses() {
    Concrete.Expression expr = parseExpr("\\Sigma (x :+ \\Type0)");
    Concrete.SigmaExpression sigma = (Concrete.SigmaExpression) expr;
    assertEquals(BindingVariance.INVARIANT, sigma.getVariance());
    assertEquals(BindingVariance.COVARIANT, sigma.getParameters().getFirst().getVariance());
  }

  @Test
  public void parserSigmaPlusParses() {
    Concrete.Expression expr = parseExpr("\\Sigma+ (x : \\Type0) \\Type0");
    Concrete.SigmaExpression sigma = (Concrete.SigmaExpression) expr;
    assertEquals(BindingVariance.COVARIANT, sigma.getVariance());
    assertEquals(2, sigma.getParameters().size());
    assertEquals(BindingVariance.INVARIANT, sigma.getParameters().getFirst().getVariance());
  }

  @Test
  public void parserSigmaPlusUnicodeParses() {
    Concrete.Expression expr = parseExpr("\\Sigma⁺ Type0");
    assertEquals(BindingVariance.COVARIANT, ((Concrete.SigmaExpression) expr).getVariance());
  }

  @Test
  public void parserSigmaParses() {
    Concrete.Expression expr = parseExpr("\\Sigma (x : \\Type0) \\Type0");
    assertEquals(BindingVariance.INVARIANT, ((Concrete.SigmaExpression) expr).getVariance());
  }

  @Test
  public void parserDottedLetParses() {
    Concrete.Expression expr = parseExpr("\\let f (x :+ \\Type0) => x \\in f");
    Concrete.LetExpression let = (Concrete.LetExpression) expr;
    assertEquals(BindingVariance.COVARIANT, let.getClauses().getFirst().getParameters().getFirst().getVariance());
  }

  @Test
  public void parserPi2() {
    Concrete.Expression expr = resolveNamesExpr("\\Pi (x y : \\Type0) (z : x x -> y y) -> z z y x");
    LocalReferable x = ref("x");
    LocalReferable y = ref("y");
    LocalReferable z = ref("z");
    assertTrue(compareAbstract(cPi(ctypeArgs(cTele(cvars(x, y), cUniverse(0)), cTele(cvars(z), cPi(cApps(cVar(x), cVar(x)), cApps(cVar(y), cVar(y))))), cApps(cVar(z), cVar(z), cVar(y), cVar(x))), expr));
  }

  @Test
  public void parserLamOpenError() {
    assertNotNull(resolveNamesExpr("\\lam x => (\\Pi (y : \\Type0) -> (\\lam y => y)) y", 1));
  }

  @Test
  public void parserPiOpenError() {
    assertNotNull(resolveNamesExpr("\\Pi (X : \\Type) (a b : X a) -> X a b", 1));
  }

  @Test
  public void parserImplicit() {
    resolveNamesDef("\\class X { | f : \\Pi (x y : \\Type1) {z w : \\Type1} (t : \\Type1) {r : \\Type1} (A : \\Type1 -> \\Type1 -> \\Type1 -> \\Type1 -> \\Type1 -> \\Type1 -> \\Type0) -> A x y z w t r }");
    Concrete.ClassField def = (Concrete.ClassField) ((Concrete.ClassDefinition) Objects.requireNonNull(getConcrete("X"))).getElements().getFirst();
    Concrete.PiExpression pi = (Concrete.PiExpression) def.getResultType();
    assertEquals(5, pi.getParameters().size());
    assertTrue(pi.getParameters().get(0).isExplicit());
    assertFalse(pi.getParameters().get(1).isExplicit());
    assertTrue(pi.getParameters().get(2).isExplicit());
    assertFalse(pi.getParameters().get(3).isExplicit());
    assertTrue(pi.getParameters().get(4).isExplicit());
    LocalReferable A = ref("A");
    LocalReferable x = ref("x");
    LocalReferable y = ref("y");
    LocalReferable z = ref("z");
    LocalReferable w = ref("w");
    LocalReferable t = ref("t");
    LocalReferable r = ref("r");
    List<Concrete.TypeParameter> params = new ArrayList<>();
    params.add(cTele(cvars(x, y), cUniverse(1)));
    params.add(cTele(false, cvars(z, w), cUniverse(1)));
    params.add(cTele(cvars(t), cUniverse(1)));
    params.add(cTele(false, cvars(r), cUniverse(1)));
    params.add(cTele(cvars(A), cPi(cUniverse(1), cPi(cUniverse(1), cPi(cUniverse(1), cPi(cUniverse(1), cPi(cUniverse(1), cPi(cUniverse(1), cUniverse(0)))))))));
    assertTrue(compareAbstract(cPi(params, cApps(cVar(A), cVar(x), cVar(y), cVar(z), cVar(w), cVar(t), cVar(r))), pi));
  }

  @Test
  public void letUnnamedParameters() {
    Concrete.LetExpression let = (Concrete.LetExpression) parseExpr("\\let f (_ : Nat) {_ : Nat} _ => 0 \\in f");
    List<Concrete.Parameter> parameters = let.getClauses().getFirst().getParameters();
    assertEquals(3, parameters.size());
    for (Concrete.Parameter parameter : parameters) {
      assertEquals(Collections.singletonList(null), parameter.getReferableList());
    }
  }

  @Test
  public void parserImplicit2() {
    resolveNamesDef("\\class X { | f : \\Pi {x : \\Type1} (_ : \\Type1) {y z : \\Type1} (A : \\Type1 -> \\Type1 -> \\Type1 -> \\Type0) (_ : A x y z) -> \\Type1 }");
    Concrete.ClassField def = (Concrete.ClassField) ((Concrete.ClassDefinition) Objects.requireNonNull(getConcrete("X"))).getElements().getFirst();
    Concrete.PiExpression pi = (Concrete.PiExpression) def.getResultType();
    assertEquals(5, pi.getParameters().size());
    assertFalse(pi.getParameters().get(0).isExplicit());
    assertTrue(pi.getParameters().get(1).isExplicit());
    assertFalse(pi.getParameters().get(2).isExplicit());
    assertTrue(pi.getParameters().get(3).isExplicit());
    assertTrue(pi.getParameters().get(4).isExplicit());
    LocalReferable A = ref("A");
    LocalReferable x = ref("x");
    LocalReferable y = ref("y");
    LocalReferable z = ref("z");
    List<Concrete.TypeParameter> params = new ArrayList<>();
    params.add(cTele(false, cvars(x), cUniverse(1)));
    params.add(cTypeArg(cUniverse(1)));
    params.add(cTele(false, cvars(y, z), cUniverse(1)));
    params.add(cTele(cvars(A), cPi(cUniverse(1), cPi(cUniverse(1), cPi(cUniverse(1), cUniverse(0))))));
    params.add(cTypeArg(cApps(cVar(A), cVar(x), cVar(y), cVar(z))));
    assertTrue(compareAbstract(cPi(params, cUniverse(1)), pi));
  }

  @Test
  public void parseCase() {
    parseModule(
      "\\data Nat | zero | suc Nat\n" +
      "\\func f => \\case 2 \\with { zero => zero | suc x' => x' }");
  }

  @Test
  public void parseCaseFail() {
    parseModule(
      "\\data Nat | zero | suc Nat\n" +
      "\\func f => \\case 2 | zero => zero | suc x' => x'", -1);
  }

  @Test
  public void parseIncorrectPi() {
    parseExpr("\\Pi (: Nat) -> Nat", -1);
  }

  @Test
  public void whereFieldError() {
    parseModule("\\func f => 0 \\where | x : \\Type0", 1);
  }

  @Test
  public void implementInFunctionError() {
    parseModule(
      """
        \\class X {
          | x : Nat
        } \\where {
          \\func f => 0
            \\where
              | x => 1
        }
        """, 1);
  }

  @Test
  public void incorrectDefinitionName() {
    parseModule("\\func | => \\Prop", -1);
  }

  @Test
  public void lineComment() {
    parseModule("\\func f => -- ^_^ @_@ >.<\n  \\Prop");
  }

  @Test
  public void blockComment() {
    parseModule("\\func f => {- ^_^ @_@ >.< wow!!!-}\n  \\Prop");
  }

  @Test
  public void lineCommentLastLine() {
    parseModule("\\func f => \\Prop  -- ^_^ @_@ >.< wow!!!");
  }

  @Test
  public void elimUnderLetError() {
    parseModule("\\func test (n : Nat) : Nat => \\let x => 0 \\in \\elim n | _ => 0", -1);
  }

  @Test
  public void testSide() {
    parseModule("\\func test (n : Nat) => suc (\\elim n | suc n => n | zero => 0)", 1);
  }

  private void postfixTest(String name) {
    resolveNamesModule(
      "\\func \\fix 5 " + name + " (A : \\Prop) => A\n" +
      "\\func \\infixl 5 $ (A B : \\Prop) => A\n" +
      "\\func f (A B C : \\Prop) => A $ B `" + name + " $ C");
    GlobalReferable named = get(name);
    GlobalReferable d = get("$");
    Concrete.FunctionDefinition function = (Concrete.FunctionDefinition) getConcrete("f");
    assertNotNull(function);
    List<? extends Referable> refs = function.getParameters().getFirst().getReferableList();
    Concrete.Expression actualTerm = ((Concrete.TermFunctionBody) function.getBody()).getTerm();
    Concrete.Expression expectedTerm = cApps(cVar(d), cApps(new Concrete.FixityReferenceExpression(null, named, Fixity.NONFIX), cApps(cVar(d), cVar(refs.get(0)), cVar(refs.get(1)))), cVar(refs.get(2)));
    assertTrue(compareAbstract(actualTerm, expectedTerm));
  }

  @Test
  public void postfixTest() {
    postfixTest("#");
    incModification();
    postfixTest("foo");
  }

  private void postfixError(String name) {
    resolveNamesModule(
      "\\func \\fix 5 " + name + " (A : \\Prop) => A\n" +
      "\\func \\infix 5 $ (A B : \\Prop) => A\n" +
      "\\func f (A B : \\Prop) => A $ B `" + name, 1);
  }

  @Test
  public void postfixError1() {
    postfixError("#");
  }

  @Test
  public void postfixError2() {
    postfixError("foo");
  }

  private void postfixTest2(String name) {
    resolveNamesModule(
      "\\func \\fix 5 " + name + " (A : \\Prop) => A\n" +
      "\\func \\infixr 5 $ (A B : \\Prop) => A\n" +
      "\\func f (A B C : \\Prop) => A $ B `" + name + " $ C");
    GlobalReferable named = get(name);
    GlobalReferable d = get("$");
    Concrete.FunctionDefinition function = (Concrete.FunctionDefinition) getConcrete("f");
    assertNotNull(function);
    List<? extends Referable> refs = function.getParameters().getFirst().getReferableList();
    Concrete.Expression actualTerm = ((Concrete.TermFunctionBody) function.getBody()).getTerm();
    Concrete.Expression expectedTerm = cApps(cVar(d), cVar(refs.get(0)), cApps(cVar(d), cApps(new Concrete.FixityReferenceExpression(null, named, Fixity.NONFIX), cVar(refs.get(1))), cVar(refs.get(2))));
    assertTrue(compareAbstract(actualTerm, expectedTerm));
  }

  @Test
  public void postfixTest2() {
    postfixTest2("#");
    incModification();
    postfixTest2("foo");
  }

  private void postfixTest3(String name) {
    resolveNamesModule(
      "\\func \\fix 6 " + name + " (A : \\Prop) => A\n" +
      "\\func \\infix 5 $ (A B : \\Prop) => A\n" +
      "\\func f (A B : \\Prop) => A $ B `" + name);
    GlobalReferable named = get(name);
    GlobalReferable d = get("$");
    Concrete.FunctionDefinition function = (Concrete.FunctionDefinition) getConcrete("f");
    assertNotNull(function);
    List<? extends Referable> refs = function.getParameters().getFirst().getReferableList();
    Concrete.Expression actualTerm = ((Concrete.TermFunctionBody) function.getBody()).getTerm();
    Concrete.Expression expectedTerm = cApps(cVar(d), cVar(refs.get(0)), cApps(new Concrete.FixityReferenceExpression(null, named, Fixity.NONFIX), cVar(refs.get(1))));
    assertTrue(compareAbstract(actualTerm, expectedTerm));
  }

  @Test
  public void postfixTest3() {
    postfixTest3("#");
    incModification();
    postfixTest3("foo");
  }

  private void postfixTest4(String name) {
    resolveNamesModule(
      "\\func \\fix 4 " + name + " (A : \\Prop) => A\n" +
      "\\func \\infix 5 $ (A B : \\Prop) => A\n" +
      "\\func f (A B : \\Prop) => A $ B `" + name);
    GlobalReferable named = get(name);
    GlobalReferable d = get("$");
    Concrete.FunctionDefinition function = (Concrete.FunctionDefinition) getConcrete("f");
    assertNotNull(function);
    List<? extends Referable> refs = function.getParameters().getFirst().getReferableList();
    Concrete.Expression actualTerm = ((Concrete.TermFunctionBody) function.getBody()).getTerm();
    Concrete.Expression expectedTerm = cApps(new Concrete.FixityReferenceExpression(null, named, Fixity.NONFIX), cApps(cVar(d), cVar(refs.get(0)), cVar(refs.get(1))));
    assertTrue(compareAbstract(actualTerm, expectedTerm));
  }

  @Test
  public void postfixTest4() {
    postfixTest4("#");
    incModification();
    postfixTest4("foo");
  }

  private void postfixTest5(String name1, String name2, String pr1, String pr2) {
    incModification();
    resolveNamesModule(
      "\\func " + pr1 + " " + name1 + " (A : \\Prop) => A\n" +
      "\\func " + pr2 + " " + name2 + " (A : \\Prop) => A\n" +
      "\\func f (A : \\Prop) => A `" + name1 + " `" + name2);
    GlobalReferable named1 = get(name1);
    GlobalReferable named2 = get(name2);
    Concrete.FunctionDefinition function = (Concrete.FunctionDefinition) getConcrete("f");
    assertNotNull(function);
    Referable refA = function.getParameters().getFirst().getReferableList().getFirst();
    Concrete.Expression actualTerm = ((Concrete.TermFunctionBody) function.getBody()).getTerm();
    Concrete.Expression expectedTerm = cApps(new Concrete.FixityReferenceExpression(null, named2, Fixity.NONFIX), cApps(new Concrete.FixityReferenceExpression(null, named1, Fixity.NONFIX), cVar(refA)));
    assertTrue(compareAbstract(actualTerm, expectedTerm));
  }

  @Test
  public void postfixTest5() {
    postfixTest5("#", "$", "\\fix 5", "\\fix 5");
    postfixTest5("foo", "$", "\\fix 6", "\\fix 5");
    postfixTest5("#", "bar", "\\fix 5", "\\fix 6");
    postfixTest5("foo", "bar", "\\fixl 5", "\\fix 5");
    postfixTest5("foo", "$", "\\fix 5", "\\fixl 5");
    postfixTest5("#", "bar", "\\fixr 5", "\\fixl 5");
    postfixTest5("foo", "$", "\\fixl 6", "\\fixr 5");
    postfixTest5("#", "$", "\\fixl 5", "\\fixr 6");
  }

  @Test
  public void keyword() {
    parseExpr("\\lamx => x", 1);
  }

  @Test
  public void postfixTest6() {
    resolveNamesModule(
      """
        \\func \\infixr 1 >== (A B : \\Prop) => A
        \\func \\infix 2 ==< (A B : \\Prop) => A
        \\func \\fix 2 qed (A : \\Prop) => A
        \\func g (A : \\Prop) => A
        \\func f (A B C : \\Prop) => g A ==< g B >== g C `qed
        """);
    GlobalReferable rightP = get(">==");
    GlobalReferable leftP = get("==<");
    GlobalReferable qed = get("qed");
    GlobalReferable g = get("g");
    Concrete.FunctionDefinition function = (Concrete.FunctionDefinition) getConcrete("f");
    assertNotNull(function);
    List<? extends Referable> refs = function.getParameters().getFirst().getReferableList();

    Concrete.Expression actualTerm = ((Concrete.TermFunctionBody) function.getBody()).getTerm();
    Concrete.Expression expectedTerm = cApps(cVar(rightP), cApps(cVar(leftP), cApps(cVar(g), cVar(refs.get(0))), cApps(cVar(g), cVar(refs.get(1)))), cApps(new Concrete.FixityReferenceExpression(null, qed, Fixity.NONFIX), cApps(cVar(g), cVar(refs.get(2)))));
    assertTrue(compareAbstract(actualTerm, expectedTerm));
  }

  @Test
  public void infixTest() {
    resolveNamesModule(
      """
        \\func \\infixr 1 >== (A B : \\Prop) => A
        \\func \\infix 2 ==< (A B : \\Prop) => A
        \\func \\infix 2 qed (A : \\Prop) => A
        \\func g (A : \\Prop) => A
        \\func f (A B C : \\Prop) => g A ==< g B >== g C qed
        """, 1);
  }

  @Test
  public void commentTest() {
    resolveNamesModule(
      """
        \\func f => 0
        ------------
        \\func g => 0
        ------------ foo
        \\func g1 => 0
        -- foobar
        \\func g2 => 0
        ------------ foo
        \\func g3 => 0
        -- |
        \\func g4 => 0
        --\\x
        \\func g5 => 0
        --`
        \\func g6 => 0
        -- %--x
        {------
        bar
        ------}
        \\func h => f g g1 g2 g3 g4 g5 g6
        --
        """);
    assertNotNull(get("h"));
  }

  @Test
  public void commentDefTest() {
    resolveNamesModule(
      """
        \\func x-- => |------
        \\func %-----y => x--
        \\func |------ => %-----y
        """);
  }

  @Test
  public void idTest() {
    resolveNamesModule(
      """
        \\func :: => -33+7
        \\func ->x => ::
        \\func x:Nat => ->x
        \\func -5b => x:Nat
        \\func -33+7 => -5b
        """);
  }

  @Test
  public void numberTest() {
    resolveNamesModule("\\func f => 5f");
  }

  @Test
  public void stringTest() {
    resolveNamesModule("\\func f => \"996.icu\"");
  }

  @Test
  public void nestedCommentsTest() {
    parseModule(
      """
        \\func f => 0 {- \\x
        {- \\y -}
        \\z -}
        \\func g => 1
        """);
  }

  private void unclosedComment(String text, int line, int column) {
    ListErrorReporter errorReporter = new ListErrorReporter();
    ArendParser.parseModule(text, MODULE, errorReporter);
    assertEquals(1, errorReporter.getErrorList().size());
    ParserError error = (ParserError) errorReporter.getErrorList().getFirst();
    assertEquals(ArendTokenizer.UNCLOSED_COMMENT_MESSAGE, error.message);
    assertEquals(line, error.position.line);
    assertEquals(column, error.position.column);
  }

  @Test
  public void implicitNegativeArgumentIsComment() {
    unclosedComment("\\func g => f {-1}", 1, 14);
  }

  @Test
  public void implicitNegativeArgumentBeforeComment() {
    unclosedComment("\\func g => f {-1} {- lol -}", 1, 14);
  }

  @Test
  public void implicitNegativeArgument() {
    parseModule("\\func g => f { -1}");
  }

  @Test
  public void unbalancedNestedComment() {
    unclosedComment("\\func f => 0 {- a {- b -}\n\\func g => 1", 1, 14);
  }

  @Test
  public void nestedCommentInLatex() {
    unclosedComment("{- | $A^{-1}$ -}\n\\func f => 0", 1, 1);
  }

  @Test
  public void unclosedCommentPosition() {
    unclosedComment("\\func f => 0\n  {- a\n  b", 2, 3);
  }

  @Test
  public void positionAfterComment() {
    ListErrorReporter errorReporter = new ListErrorReporter();
    ArendParser.parseModule("{- a\n  {- b -}\n -} \\func f => )", MODULE, errorReporter);
    assertFalse(errorReporter.getErrorList().isEmpty());
    Position position = ((ParserError) errorReporter.getErrorList().getFirst()).position;
    assertEquals(3, position.line);
    assertEquals(16, position.column);
  }

  @Test
  public void notLineComment() {
    parseModule(
      "\\func --| => 0\n" +
      "\\func g => --|");
  }

  @Test
  public void notLineComment2() {
    parseModule(
      """
        \\func ----| => 0 --
        \\func ----x => ----| ---- \\x
        \\func --x => ----| --\s
        """);
  }

  @Test
  public void notLineComment3() {
    parseModule(
      """
        \\func ----| => 0 --`
        \\func ----x => ----| --\\func
        \\func --x => ----| -----\\
        """);
  }

  @Test
  public void idBackslashTest() {
    parseModule("\\func x\\y => 0", 1);
  }

  @Test
  public void parseImplicitTuple() {
    parseExpr("f {1,2,3}");
  }

  @Test
  public void parseImplicitTyped() {
    parseExpr("f {1 : Nat}");
  }
}
