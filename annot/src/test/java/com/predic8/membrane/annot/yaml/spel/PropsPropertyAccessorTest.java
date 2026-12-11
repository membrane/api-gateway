/* Copyright 2026 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.annot.yaml.spel;

import org.junit.jupiter.api.Test;

import static com.predic8.membrane.annot.yaml.spel.PropsPropertyAccessor.toBracketAccess;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PropsPropertyAccessorTest {

    @Test
    void dottedPathBecomesBracketAccess() {
        assertEquals("#{props['db.url'] ?: 'x'}", toBracketAccess("#{props.db.url ?: 'x'}"));
    }

    @Test
    void nonAsciiLettersArePartOfTheKey() {
        assertEquals("#{props['größe.café_1']}", toBracketAccess("#{props.größe.café_1}"));
    }

    @Test
    void everyPathInAnExpressionIsRewritten() {
        assertEquals("#{props['a'] == props['b.c']}-#{props['d']}", toBracketAccess("#{props.a == props.b.c}-#{props.d}"));
    }

    @Test
    void textOutsideOfExpressionsIsKept() {
        assertEquals("props.a #{props['a']}", toBracketAccess("props.a #{props.a}"));
    }

    @Test
    void stringLiteralsAreKept() {
        assertEquals("#{'props.a' + \"props.b\" + 'it''s props.c' + props['d']}",
                toBracketAccess("#{'props.a' + \"props.b\" + 'it''s props.c' + props.d}"));
    }

    @Test
    void pathsNotStartingAtPropsAreKept() {
        assertEquals("#{env.props.a ?: myprops.b}", toBracketAccess("#{env.props.a ?: myprops.b}"));
    }

    @Test
    void bracketAccessAndBarePropsAreKept() {
        assertEquals("#{props['db-url'] ?: props}", toBracketAccess("#{props['db-url'] ?: props}"));
    }

    @Test
    void nestedBracesStayInsideTheExpression() {
        assertEquals("#{{1,2}.size() > 0 ? props['a.b'] : 'x'} props.c", toBracketAccess("#{{1,2}.size() > 0 ? props.a.b : 'x'} props.c"));
    }
}
