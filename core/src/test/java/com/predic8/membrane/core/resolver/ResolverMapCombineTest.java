/* Copyright 2024 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.resolver;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Paths;
import java.security.InvalidParameterException;

import static com.predic8.membrane.core.resolver.ResolverMap.combine;
import static com.predic8.membrane.test.TestUtil.wl;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class ResolverMapCombineTest {
    /**
     * Current directory.
     */
    static String current;

    @BeforeAll
    static void setup() {
        current = String.valueOf(Paths.get("").toAbsolutePath());
    }

    @Test
    void notEnoughParameters() {
        assertThrows(InvalidParameterException.class, () -> combine("array.yml"));
    }

    // Normal paths

    @Test
    void relativePlusFile() {
        assertEquals(wl(current + "\\a\\c",
                current + "/a/c"), combine("a/b","c"));
    }

    @Test
    void relativeWithSlashPlusFile() {
        assertEquals(wl(
                current + "/a/b/c".replaceAll("/", "\\\\"),
                current + "/a/b/c"
                ), combine("a/b/","c"));
    }

    @Test
    void relativeWithSpacePlusFile() {
        assertEquals(current + wl("\\a b\\e","/a b/e"), combine("a b/c d","e"));
    }

    @Test
    void absolutePlusFileWithSpace() {
        assertEquals("/foo/b c/d.json", combine("/foo/", "b c/d.json"));
    }

    /**
     * The file resolver decodes the location when it opens it, so combine must keep escapes.
     */
    @Test
    void absolutePlusEscapedFile() {
        assertEquals("/foo/animal%2Btype.json", combine("/foo/", "animal%2Btype.json"));
        assertEquals("/foo/100%25.json", combine("/foo/", "100%25.json"));
    }

    @Test
    void kubernetesLocationIsKept() {
        assertEquals("kubernetes:secret:ns/name/key", combine("/foo/", "kubernetes:secret:ns/name/key"));
        assertEquals("kubernetes:secret:ns/name/key", combine("file:/a/b", "kubernetes:secret:ns/name/key"));
    }

    // File paths

    @Test
    void fileSingleSlashPlusFile() {
        assertEquals(wl("file:/C:/chi/gnat",
                "file:/chi/gnat"), combine("file:/chi/elm","gnat"));
    }

    @Test
    void fileRelativePlusFile() {
        assertEquals(wl("file:/C:/chi/gnat",
                "file:/chi/gnat"),
                combine("file:///chi/elm","gnat"));
    }

    @Test
    void fileRelativeWithSlashPlusFile() {
        assertEquals(wl("file:/C:/chi/elm/gnat",
                "file:/chi/elm/gnat"), combine("file:///chi/elm/","gnat"));
    }

    /**
     * The file resolver decodes the location when it opens it, so combine must keep the escapes of the parent, too.
     */
    @Test
    void fileWithEscapedPercentPlusFile() {
        assertEquals(wl("file:/C:/100%25/login/index.html",
                "file:/100%25/login/index.html"), combine("file:///100%25/login/", "index.html"));
        assertEquals(wl("file:/C:/conf%2541/a%2Bb.json",
                "file:/conf%2541/a%2Bb.json"), combine("file:///conf%2541/apis.yaml", "a%2Bb.json"));
    }

    @Test
    void fileWithAbsoluteChild() {
        assertEquals(wl(
                "file:/C:/array.yml",
                "file:/array.yml"
                ), combine("file://src/test/resources/openapi/specs", "/array.yml"));
    }

    @Test
    void fileUriPlusAbsolutePath() {
        assertEquals(wl(
                "file:/C:/chi/elm",
                "file:/chi/elm"
                 ), combine("file:///foo","/chi/elm"));
    }


    @Test
    void fileWithSpacheAbsoluteChild() {
        assertEquals(wl("file:/C:/tang%20ting/yap%20lob.yml",
                "file:/tang%20ting/yap%20lob.yml"), combine("file:///tang%20ting/slob", "yap lob.yml"));
    }

    // URLS

    @Test
    void httpPlusHttp() {
        assertEquals("http://predic8.de/chi/gnat", combine("http://predic8.de/chi/elm","gnat"));
    }

    @Test
    void uriPlusSlash() {
        assertEquals("http://predic8.de/", combine("http://predic8.de/chi/elm","/"));
    }

    @Test
    void uriPlusAsolutePath() {
        assertEquals("http://predic8.de/cha", combine("http://predic8.de/chi/elm","/cha"));
    }

    @Test
    void pathPlusUrl() {
        assertEquals("http://predic8.de/chi/elm", combine("/foo","http://predic8.de/chi/elm"));
    }

    // Special

    @Test
    void pathMergeWithParent() {
        assertEquals(wl("C:\\membrane\\conf\\ArticleType.xsd",
                        "/membrane/conf/ArticleType.xsd"),
                combine(wl("C:\\membrane\\conf\\ArticleService.wsdl",
                        "/membrane/conf/ArticleService.wsdl"), "../conf/ArticleType.xsd"));
    }

    @Test
    void moreThanTwoParameters() {
        assertEquals(wl(current + "\\src\\test\\resources\\openapi\\specs\\array.yml",
                current + "/src/test/resources/openapi/specs/array.yml"), combine("src/test/resources/", "openapi/specs/foo", "array.yml"));
    }

    @Test
    void combineParentFileProtocolWithRelativeChildWithoutTrailingSlash() {
        assertEquals( wl("file:/C:/src/test/resources/openapi/array.yml",
                "file:/src/test/resources/openapi/array.yml"), combine("file://src/test/resources/openapi/specs.wsdl", "array.yml"));
    }

    @Test
    void combineParentWithNonFileProtocolAndRelativeChild() {
        assertEquals("https://api.predic8.de/shop/v2/api-docs", combine("https://api.predic8.de/shop/", "v2/api-docs"));
    }

    @Test
    void combineParentWithInvalidURI() {
        assertThrows(RuntimeException.class, () ->
                combine("http://invalid:path{", "array.yml"));
    }

    @Test
    void combineRelativeParentWithRelativeChild() {
        assertEquals(wl(
                current + "\\src\\test\\resources\\openapi\\specs\\array.yml",
                current + "/src/test/resources/openapi/specs/array.yml"
                ), combine("src/test/resources/openapi/specs/", "array.yml"));
    }

    @Test
    void combineRelativeParentWithRelativeChildParentDoesNotEndWithSlash() {
        assertEquals(wl(
                current + "\\src\\test\\resources\\openapi\\specs\\array.yml",
                current + "/src/test/resources/openapi/specs/array.yml"
                ), combine("src/test/resources/openapi/specs/foo", "array.yml"));
    }

    @Test
    void combineRelativeParentWithRelativeProtocolChild() {
        assertEquals("file://array.yml", combine("src/test/resources/openapi/specs/", "file://array.yml"));
    }

    // Tests with spaces

    @Test
    void relativeWithSlashPlusFileWithSpace() {
        assertEquals(wl(
                current + "\\a\\chi cha\\cock lock",
                current + "/a/chi cha/cock lock"
                ), combine("a/chi cha/","cock lock"));
    }

    @Test
    void fileSingleSlashPlusFileSpace() {
        assertEquals("file:/cock%20lock", combine("file:/chi%cha","file:/cock%20lock"));
    }

    @Test
    void filePlusPathSpace() {
        assertEquals(wl(
                "file:/C:/cock%20lock",
                        "file:/cock%20lock"),
                combine("file:/chi","cock lock"));
    }

    @Test
    void pathPlusPathSpace() {
        assertEquals(wl(
                current + "\\chi cha\\cock lock",
                current + "/chi cha/cock lock"
                ), combine("chi cha/cock","cock lock"));
    }

    @Test
    void urlPlusPathSpace() {
        assertEquals("http://localhost:2000/cock%20lock", combine("http://localhost:2000/chip","cock lock"));
    }
}
